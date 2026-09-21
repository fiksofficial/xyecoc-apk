package com.xyecoc.mail.util

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.xyecoc.mail.MainActivity
import com.xyecoc.mail.XyecocApp
import com.xyecoc.mail.receiver.MailAlarmReceiver

object MailAlarmScheduler {
    private const val TAG = "MailAlarmScheduler"
    private const val REQUEST_CODE = 9988

    fun scheduleNextAlarm(context: Context) {
        val prefs = XyecocApp.instance.securePrefs
        val isEnabled = prefs.getNotificationsEnabled()
        val token = prefs.getToken()

        if (!isEnabled || token.isNullOrBlank()) {
            cancelAlarm(context)
            return
        }

        val userMinutes = prefs.getPollInterval().coerceAtLeast(1L)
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
            // Используем setAlarmClock для точного пробуждения без троттлинга Doze (обход Doze и гарантия 1-мин интервала)
            val showIntent = PendingIntent.getActivity(
                context,
                0,
                Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            alarmManager.setAlarmClock(
                AlarmManager.AlarmClockInfo(triggerAtMillis, showIntent),
                pendingIntent
            )
            Log.d(TAG, "Scheduled next exact mail alarm in $userMinutes min via setAlarmClock")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to schedule exact mail alarm via setAlarmClock, trying fallback", e)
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
            } catch (e2: Exception) {
                Log.e(TAG, "Fallback also failed", e2)
            }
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
            alarmManager.cancel(pendingIntent)
            Log.d(TAG, "Cancelled mail alarm")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to cancel alarm", e)
        }
    }
}
