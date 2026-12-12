package com.xyecoc.mail.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.app.AlarmManager
import android.util.Log
import com.xyecoc.mail.MainActivity
import com.xyecoc.mail.data.local.AppDatabase
import com.xyecoc.mail.data.model.MailItem
import com.xyecoc.mail.data.repository.MailRepository
import com.xyecoc.mail.util.MailAlarmScheduler
import com.xyecoc.mail.util.NotificationHelper
import com.xyecoc.mail.util.RemoteConfigManager
import com.xyecoc.mail.util.SecurePrefs
import com.xyecoc.mail.worker.MailSyncWorker
import java.io.IOException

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

            val maxKnownId = db?.mailDao()?.getMaxMailId("inbox") ?: 0L
            val knownIds = if (maxKnownId > 0L) emptySet()
                else db?.mailDao()?.getMailIdsByFolder("inbox")?.toHashSet() ?: emptySet()

            val mailRepo = mailRepoProvider()
            val response = mailRepo.fetchMails(folder = "inbox", page = 1)
            if (prefs.getToken().isNullOrBlank() || !prefs.getNotificationsEnabled()) return emptyList()
            val code = response.httpStatusCode
            if (response.error != null && (code == null || code == 429 || code >= 500) &&
                !response.error.contains("auth", ignoreCase = true)) {
                throw IOException("Background mail request failed")
            }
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

        when (action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED,
            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED ->
                MainActivity.syncPeriodicWork(context)
            ACTION_CHECK_MAIL -> {
                // Rearm before doing any network work. WorkManager survives this receiver
                // and holds the request until a connection becomes available.
                MailAlarmScheduler.scheduleNextAlarm(context)
                MailSyncWorker.enqueueCheck(context)
            }
        }
    }
}
