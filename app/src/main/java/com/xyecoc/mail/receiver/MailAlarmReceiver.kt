package com.xyecoc.mail.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.util.Log
import com.xyecoc.mail.XyecocApp
import com.xyecoc.mail.data.repository.MailRepository
import com.xyecoc.mail.util.MailAlarmScheduler
import com.xyecoc.mail.util.NotificationHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch

class MailAlarmReceiver : BroadcastReceiver() {
    companion object {
        private const val TAG = "MailAlarmReceiver"
        const val ACTION_CHECK_MAIL = "com.xyecoc.mail.ACTION_CHECK_MAIL"
    }

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        Log.d(TAG, "onReceive action=$action")

        if (action == Intent.ACTION_BOOT_COMPLETED || action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            MailAlarmScheduler.scheduleNextAlarm(context)
            return
        }

        val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val wakeLock = powerManager?.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "xyecoc:MailAlarmWakeLock"
        )?.apply {
            acquire(15_000L) // 15 sec timeout
        }

        val pendingResult = goAsync()

        CoroutineScope(Dispatchers.IO).launch {
            try {
                val prefs = XyecocApp.instance.securePrefs
                val token = prefs.getToken()
                val isEnabled = prefs.getNotificationsEnabled()

                if (!token.isNullOrBlank() && isEnabled) {
                    val mailRepo = MailRepository()
                    val db = XyecocApp.instance.database
                    val oldMails = db.mailDao().getMailsByFolder("inbox").firstOrNull() ?: emptyList()
                    val oldIds = oldMails.map { it.id }.toSet()

                    val response = mailRepo.fetchMails(folder = "inbox", page = 1)
                    if (response.error == null && response.mails != null) {
                        val newMails = response.mails.filter { it.id !in oldIds && !it.read }
                        for (mail in newMails.take(5)) {
                            NotificationHelper.showNewMailNotification(context, mail)
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error in background mail check", e)
            } finally {
                // Schedule next alarm to keep repeating at user interval
                MailAlarmScheduler.scheduleNextAlarm(context)
                try {
                    if (wakeLock != null && wakeLock.isHeld) {
                        wakeLock.release()
                    }
                } catch (_: Exception) {}
                pendingResult.finish()
            }
        }
    }
}
