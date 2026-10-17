package com.xyecoc.mail.util

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.xyecoc.mail.XyecocApp
import com.xyecoc.mail.receiver.MailAlarmReceiver

object MailAlarmScheduler {
    private const val TAG = "MailAlarmScheduler"
    const val REQUEST_CODE = 9988

    fun scheduleNextAlarm(
        context: Context,
        prefsOverride: SecurePrefs? = null,
        pushPollEnabled: Boolean = runCatching { RemoteConfigManager.pushPollEnabled }.getOrDefault(true)
    ) {
        val prefs = prefsOverride ?: runCatching { XyecocApp.instance.securePrefs }.getOrNull()
        val isEnabled = prefs?.getNotificationsEnabled() ?: false
        val token = prefs?.getToken()

        if (!isEnabled || !pushPollEnabled || token.isNullOrBlank()) {
            cancelAlarm(context)
            return
        }

        val userMinutes = (prefs.getPollInterval()).coerceAtLeast(1L)
        val intervalMillis = userMinutes * 60 * 1000L
        val triggerAtMillis = System.currentTimeMillis() + intervalMillis

        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val intent = Intent(context, MailAlarmReceiver::class.java).apply {
            action = MailAlarmReceiver.ACTION_CHECK_MAIL
        }
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            REQUEST_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (alarmManager.canScheduleExactAlarms()) {
                    alarmManager.setExactAndAllowWhileIdle(
                        AlarmManager.RTC_WAKEUP,
                        triggerAtMillis,
                        pendingIntent
                    )
                } else {
                    alarmManager.setAndAllowWhileIdle(
                        AlarmManager.RTC_WAKEUP,
                        triggerAtMillis,
                        pendingIntent
                    )
                }
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                alarmManager.setExactAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    triggerAtMillis,
                    pendingIntent
                )
            } else {
                alarmManager.set(
                    AlarmManager.RTC_WAKEUP,
                    triggerAtMillis,
                    pendingIntent
                )
            }
            Log.d(TAG, "Scheduled next mail alarm in $userMinutes min via setExactAndAllowWhileIdle")
        } catch (e: SecurityException) {
            Log.w(TAG, "Exact alarm permission denied, falling back to setAndAllowWhileIdle", e)
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    alarmManager.setAndAllowWhileIdle(
                        AlarmManager.RTC_WAKEUP,
                        triggerAtMillis,
                        pendingIntent
                    )
                } else {
                    alarmManager.set(
                        AlarmManager.RTC_WAKEUP,
                        triggerAtMillis,
                        pendingIntent
                    )
                }
            } catch (e2: Exception) {
                Log.e(TAG, "Fallback alarm scheduling failed", e2)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to schedule mail alarm", e)
        }
    }

    fun cancelAlarm(context: Context) {
        try {
            val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            val intent = Intent(context, MailAlarmReceiver::class.java).apply {
                action = MailAlarmReceiver.ACTION_CHECK_MAIL
            }
            val pendingIntent = PendingIntent.getBroadcast(
                context,
                REQUEST_CODE,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            if (pendingIntent != null) {
                alarmManager.cancel(pendingIntent)
            }
            Log.d(TAG, "Cancelled mail alarm")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to cancel alarm", e)
        }
    }
}
