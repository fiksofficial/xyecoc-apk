package com.xyecoc.mail

import android.os.Bundle
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.xyecoc.mail.ui.components.LocalPermissionAccess
import com.xyecoc.mail.ui.components.PermissionAccess
import com.xyecoc.mail.ui.components.PermissionUtils
import com.xyecoc.mail.ui.navigation.AppNavGraph
import com.xyecoc.mail.ui.theme.XyecocMailTheme
import com.xyecoc.mail.util.RemoteConfigManager
import com.xyecoc.mail.worker.MailSyncWorker
import java.util.concurrent.TimeUnit

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.decorView.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS

        // Обработка входящих интентов (mailto://, "Отправить с помощью", клики по уведомлениям)
        com.xyecoc.mail.util.MailIntentHandler.handleIntent(intent, this)

        // Stop legacy Foreground Service if it was previously running
        try {
            val serviceIntent =
                android.content.Intent(
                    this,
                    com.xyecoc.mail.service.MailForegroundService::class.java,
                )
            stopService(serviceIntent)
        } catch (_: Exception) {}

        // Запуск фонового опроса почты через WorkManager (уведомления без сервера)
        // Интервал берётся из Remote Config (по умолчанию 5 минут)
        scheduleMailPolling()

        enableEdgeToEdge()
        setContent {
            var permissionsGranted by remember {
                mutableStateOf(PermissionUtils.hasRequiredPermissions(this))
            }
            var permissionRequest by rememberSaveable { mutableIntStateOf(0) }
            val configTick by RemoteConfigManager.configUpdates.collectAsState()
            val themeMode by
                XyecocApp.instance.securePrefs.themeModeFlow.collectAsState(initial = "system")
            val forceTheme =
                androidx.compose.runtime.remember(configTick) { RemoteConfigManager.forceTheme }
            val effectiveTheme = if (forceTheme.isNotBlank()) forceTheme else themeMode
            val darkTheme =
                when (effectiveTheme) {
                    "dark",
                    "oled" -> true
                    "light" -> false
                    else -> isSystemInDarkTheme()
                }
            val isOled = effectiveTheme == "oled"
            androidx.compose.runtime.SideEffect {
                androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
                    .apply {
                        isAppearanceLightStatusBars = !darkTheme
                        isAppearanceLightNavigationBars = !darkTheme
                    }
            }

            val isUpdateRequired = RemoteConfigManager.isUpdateRequired(BuildConfig.VERSION_CODE)

            XyecocMailTheme(darkTheme = darkTheme, isOled = isOled) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    CompositionLocalProvider(
                        LocalPermissionAccess provides
                            PermissionAccess(
                                permissionsGranted,
                                { permissionRequest++ },
                            ),
                    ) {
                        AppNavGraph()
                    }
                    key(permissionRequest) {
                        com.xyecoc.mail.ui.components.RequiredPermissionsDialog(
                            onPermissionsChanged = { permissionsGranted = it },
                        )
                    }

                    if (isUpdateRequired) {
                        val context = androidx.compose.ui.platform.LocalContext.current
                        androidx.compose.material3.AlertDialog(
                            onDismissRequest = {},
                            title = { androidx.compose.material3.Text("Требуется обновление") },
                            text = {
                                androidx.compose.material3.Text(
                                    RemoteConfigManager.updateRequiredMessage,
                                )
                            },
                            confirmButton = {
                                androidx.compose.material3.Button(
                                    onClick = {
                                        com.xyecoc.mail.util.ExternalLinks.open(
                                            context,
                                            RemoteConfigManager.updateUrl,
                                        )
                                    },
                                ) {
                                    androidx.compose.material3.Text("Обновить")
                                }
                            },
                        )
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        com.xyecoc.mail.util.MailIntentHandler.handleIntent(intent, this)
    }

    override fun onStop() {
        super.onStop()
        if (RemoteConfigManager.pushPollEnabled) {
            com.xyecoc.mail.util.MailAlarmScheduler.scheduleNextAlarm(this)
        } else {
            com.xyecoc.mail.util.MailAlarmScheduler.cancelAlarm(this)
        }
    }

    private fun scheduleMailPolling() {
        syncPeriodicWork(this)
    }

    companion object {
        fun syncPeriodicWork(context: android.content.Context) {
            val prefs = com.xyecoc.mail.XyecocApp.instance.securePrefs
            val isEnabled = prefs.getNotificationsEnabled()
            val isRemoteEnabled = com.xyecoc.mail.util.RemoteConfigManager.pushPollEnabled

            if (!isEnabled || !isRemoteEnabled) {
                androidx.work.WorkManager.getInstance(context).cancelUniqueWork("mail_poll")
                com.xyecoc.mail.util.MailAlarmScheduler.cancelAlarm(context)
                com.xyecoc.mail.service.MailForegroundService.stop(context)
                return
            }

            // Убеждаемся, что постоянная фоновая служба остановлена и не показывает уведомление
            com.xyecoc.mail.service.MailForegroundService.stop(context)

            // Быстрая проверка почты через AlarmManager (1-15 мин, в обход 15-минутного лимита
            // WorkManager)
            com.xyecoc.mail.util.MailAlarmScheduler.scheduleNextAlarm(context)

            val userInterval = prefs.getPollInterval()
            val intervalMinutes = userInterval.coerceAtLeast(15) // WorkManager минимум 15 минут

            val constraints =
                androidx.work.Constraints.Builder()
                    .setRequiredNetworkType(androidx.work.NetworkType.CONNECTED)
                    .build()

            val request =
                androidx.work
                    .PeriodicWorkRequestBuilder<com.xyecoc.mail.worker.MailSyncWorker>(
                        intervalMinutes,
                        java.util.concurrent.TimeUnit.MINUTES,
                    )
                    .setConstraints(constraints)
                    .build()

            androidx.work.WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork(
                    "mail_poll",
                    androidx.work.ExistingPeriodicWorkPolicy.UPDATE,
                    request,
                )
        }
    }
}
