package com.xyecoc.mail

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.xyecoc.mail.service.MailForegroundService
import com.xyecoc.mail.ui.components.LocalPermissionAccess
import com.xyecoc.mail.ui.components.PermissionAccess
import com.xyecoc.mail.ui.components.PermissionUtils
import com.xyecoc.mail.ui.components.RequiredPermissionsDialog
import com.xyecoc.mail.ui.navigation.AppNavGraph
import com.xyecoc.mail.ui.theme.XyecocMailTheme
import com.xyecoc.mail.util.ExternalLinks
import com.xyecoc.mail.util.MailAlarmScheduler
import com.xyecoc.mail.util.MailIntentHandler
import com.xyecoc.mail.util.RemoteConfigManager
import com.xyecoc.mail.worker.MailSyncWorker
import java.util.concurrent.TimeUnit

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            window.decorView.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        }

        // Обработка входящих интентов (mailto://, "Отправить с помощью", клики по уведомлениям)
        if (savedInstanceState == null) MailIntentHandler.handleIntent(intent, this)

        enableEdgeToEdge()
        setContent {
            var permissionsGranted by remember {
                mutableStateOf(PermissionUtils.hasRequiredPermissions(this))
            }
            var permissionRequest by rememberSaveable { mutableIntStateOf(0) }
            val configTick by RemoteConfigManager.configUpdates.collectAsStateWithLifecycle()
            val themeMode by XyecocApp.instance.securePrefs.themeModeFlow.collectAsStateWithLifecycle()
            val forceTheme = remember(configTick) { RemoteConfigManager.forceTheme }
            val effectiveTheme = if (forceTheme.isNotBlank()) forceTheme else themeMode
            val darkTheme =
                when (effectiveTheme) {
                    "dark",
                    "oled" -> true
                    "light" -> false
                    else -> isSystemInDarkTheme()
                }
            val isOled = effectiveTheme == "oled"
            SideEffect {
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !darkTheme
                    isAppearanceLightNavigationBars = !darkTheme
                }
            }

            val isUpdateRequired =
                remember(configTick) {
                    RemoteConfigManager.isUpdateRequired(BuildConfig.VERSION_CODE)
                }
            val permissionAccess =
                remember(permissionsGranted) {
                    PermissionAccess(permissionsGranted) { permissionRequest++ }
                }

            XyecocMailTheme(darkTheme = darkTheme, isOled = isOled) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    CompositionLocalProvider(LocalPermissionAccess provides permissionAccess) {
                        AppNavGraph()
                    }
                    key(permissionRequest) {
                        RequiredPermissionsDialog(
                            onPermissionsChanged = { permissionsGranted = it },
                        )
                    }

                    if (isUpdateRequired) {
                        val context = LocalContext.current
                        AlertDialog(
                            onDismissRequest = {},
                            title = { Text("Требуется обновление") },
                            text = { Text(RemoteConfigManager.updateRequiredMessage) },
                            confirmButton = {
                                Button(
                                    onClick = {
                                        ExternalLinks.open(
                                            context,
                                            RemoteConfigManager.updateUrl,
                                        )
                                    },
                                ) {
                                    Text("Обновить")
                                }
                            },
                        )
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        MailIntentHandler.handleIntent(intent, this)
    }

    companion object {
        fun syncPeriodicWork(context: Context) {
            val prefs = XyecocApp.instance.securePrefs
            val isEnabled = prefs.getNotificationsEnabled()
            val isRemoteEnabled = RemoteConfigManager.pushPollEnabled

            if (!isEnabled || !isRemoteEnabled || prefs.getToken().isNullOrBlank()) {
                WorkManager.getInstance(context).cancelUniqueWork("mail_poll")
                WorkManager.getInstance(context).cancelUniqueWork(MailSyncWorker.CHECK_NOW)
                MailAlarmScheduler.cancelAlarm(context)
                MailForegroundService.stop(context)
                return
            }

            // Убеждаемся, что постоянная фоновая служба остановлена и не показывает уведомление
            MailForegroundService.stop(context)

            // Android can defer the selected interval in idle mode.
            MailAlarmScheduler.scheduleNextAlarm(context)

            val userInterval = prefs.getPollInterval()
            val intervalMinutes = userInterval.coerceAtLeast(15) // WorkManager минимум 15 минут

            val constraints =
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()

            val request =
                PeriodicWorkRequestBuilder<MailSyncWorker>(
                    intervalMinutes,
                    TimeUnit.MINUTES,
                )
                    .setConstraints(constraints)
                    .setInitialDelay(intervalMinutes, TimeUnit.MINUTES)
                    .build()

            WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork(
                    "mail_poll",
                    ExistingPeriodicWorkPolicy.UPDATE,
                    request,
                )
        }
    }
}
