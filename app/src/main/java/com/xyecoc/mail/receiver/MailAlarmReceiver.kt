package com.xyecoc.mail.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.util.Log
import com.xyecoc.mail.XyecocApp
import com.xyecoc.mail.data.local.AppDatabase
import com.xyecoc.mail.data.model.MailItem
import com.xyecoc.mail.data.repository.MailRepository
import com.xyecoc.mail.util.MailAlarmScheduler
import com.xyecoc.mail.util.NotificationHelper
import com.xyecoc.mail.util.RemoteConfigManager
import com.xyecoc.mail.util.SecurePrefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class MailAlarmReceiver : BroadcastReceiver() {
    companion object {
        private const val TAG = "MailAlarmReceiver"
        const val ACTION_CHECK_MAIL = "com.xyecoc.mail.ACTION_CHECK_MAIL"

        suspend fun performAlarmCheck(
            context: Context,
            prefs: SecurePrefs?,
            db: AppDatabase?,
            mailRepoProvider: () -> MailRepository = { MailRepository() },
            pushPollEnabled: Boolean = runCatching { RemoteConfigManager.pushPollEnabled }.getOrDefault(true),
            notifyAction: (Context, MailItem) -> Unit = { ctx, mail ->
                NotificationHelper.showNewMailNotification(ctx, mail)
            }
        ): List<MailItem> {
            val token = prefs?.getToken()
            val isEnabled = prefs?.getNotificationsEnabled() ?: false
            if (token.isNullOrBlank() || !isEnabled || !pushPollEnabled) {
                return emptyList()
            }

            val knownIds = db?.mailDao()?.getMailIdsByFolder("inbox")?.toHashSet() ?: emptySet()
            val maxKnownId = db?.mailDao()?.getMaxMailId("inbox") ?: 0L

            val mailRepo = mailRepoProvider()
            val response = mailRepo.fetchMails(folder = "inbox", page = 1)
            if (response.error == null && response.mails != null) {
                val newMails = NotificationHelper.filterNewUnreadMails(
                    mails = response.mails,
                    knownIds = knownIds,
                    maxKnownId = maxKnownId
                ).take(5)
                Log.d(TAG, "Fetched ${response.mails.size} mails, found ${newMails.size} new unread mails")
                for (mail in newMails) {
                    notifyAction(context, mail)
                }
                return newMails
            }
            return emptyList()
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        Log.d(TAG, "onReceive action=$action")

        if (action == Intent.ACTION_BOOT_COMPLETED || action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            MailAlarmScheduler.scheduleNextAlarm(context)
            com.xyecoc.mail.service.MailForegroundService.stop(context)
            return
        }

        val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val wakeLock = powerManager?.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "xyecoc:MailAlarmWakeLock"
        )?.apply {
            acquire(25_000L) // 25 sec
        }

        val pendingResult = goAsync()

        CoroutineScope(Dispatchers.IO).launch {
            try {
                performAlarmCheck(
                    context = context,
                    prefs = runCatching { XyecocApp.instance.securePrefs }.getOrNull(),
                    db = runCatching { XyecocApp.instance.database }.getOrNull()
                )
            } catch (e: Exception) {
                Log.e(TAG, "Error in background mail check", e)
            } finally {
                MailAlarmScheduler.scheduleNextAlarm(context)
                try {
                    if (wakeLock != null && wakeLock.isHeld) {
                        wakeLock.release()
                    }
                } catch (_: Exception) {}
                pendingResult?.finish()
            }
        }
    }
}
