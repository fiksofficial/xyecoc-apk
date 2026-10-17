package com.xyecoc.mail

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import com.xyecoc.mail.ui.navigation.AppNavGraph
import com.xyecoc.mail.ui.theme.XyecocMailTheme

import android.os.Build
import androidx.activity.result.contract.ActivityResultContracts
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit
import com.xyecoc.mail.worker.MailSyncWorker
import com.xyecoc.mail.util.RemoteConfigManager

class MainActivity : ComponentActivity() {
    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted: Boolean ->
        // Permission result handled
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Request Notification Permission on Android 13+
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            requestPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }

        // Обработка входящих интентов (mailto://, "Отправить с помощью", клики по уведомлениям)
        com.xyecoc.mail.util.MailIntentHandler.handleIntent(intent, this)

        // Stop legacy Foreground Service if it was previously running
        try {
            val serviceIntent = android.content.Intent(this, com.xyecoc.mail.service.MailForegroundService::class.java)
            stopService(serviceIntent)
        } catch (_: Exception) {
        }

        // Запуск фонового опроса почты через WorkManager (уведомления без сервера)
        // Интервал берётся из Remote Config (по умолчанию 5 минут)
        scheduleMailPolling()

        enableEdgeToEdge()
        setContent {
            val configTick by RemoteConfigManager.configUpdates.collectAsState()
            val themeMode by XyecocApp.instance.securePrefs.themeModeFlow.collectAsState(initial = "system")
            val forceTheme = RemoteConfigManager.forceTheme
            val effectiveTheme = if (forceTheme.isNotBlank()) forceTheme else themeMode
            val darkTheme = when (effectiveTheme) {
                "dark", "oled" -> true
                "light" -> false
                else -> isSystemInDarkTheme()
            }
            val isOled = effectiveTheme == "oled"

            val isUpdateRequired = RemoteConfigManager.isUpdateRequired(BuildConfig.VERSION_CODE)

            XyecocMailTheme(darkTheme = darkTheme, isOled = isOled) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    AppNavGraph()

                    // Окно запроса разрешений (уведомления и фоновая работа)
                    com.xyecoc.mail.ui.components.RequiredPermissionsDialog()

                    if (isUpdateRequired) {
                        val context = androidx.compose.ui.platform.LocalContext.current
                        androidx.compose.material3.AlertDialog(
                            onDismissRequest = {},
                            title = { androidx.compose.material3.Text("Требуется обновление") },
                            text = { androidx.compose.material3.Text(RemoteConfigManager.updateRequiredMessage) },
                            confirmButton = {
                                androidx.compose.material3.Button(onClick = {
                                    val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(RemoteConfigManager.updateUrl))
                                    context.startActivity(intent)
                                }) {
                                    androidx.compose.material3.Text("Обновить")
                                }
                            }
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

            // Быстрая проверка почты через AlarmManager (1-15 мин, в обход 15-минутного лимита WorkManager)
            com.xyecoc.mail.util.MailAlarmScheduler.scheduleNextAlarm(context)

            val userInterval = prefs.getPollInterval()
            val intervalMinutes = userInterval.coerceAtLeast(15) // WorkManager минимум 15 минут

            val constraints = androidx.work.Constraints.Builder()
                .setRequiredNetworkType(androidx.work.NetworkType.CONNECTED)
                .build()

            val request = androidx.work.PeriodicWorkRequestBuilder<com.xyecoc.mail.worker.MailSyncWorker>(
                intervalMinutes, java.util.concurrent.TimeUnit.MINUTES
            )
                .setConstraints(constraints)
                .build()

            androidx.work.WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                "mail_poll",
                androidx.work.ExistingPeriodicWorkPolicy.UPDATE,
                request
            )
        }
    }
}
