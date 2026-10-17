package com.xyecoc.mail.worker

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.xyecoc.mail.XyecocApp
import com.xyecoc.mail.data.local.AppDatabase
import com.xyecoc.mail.data.model.MailItem
import com.xyecoc.mail.data.repository.MailRepository
import com.xyecoc.mail.util.NotificationHelper
import com.xyecoc.mail.util.RemoteConfigManager
import com.xyecoc.mail.util.SecurePrefs

class MailSyncWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        return performSync(
            context = applicationContext,
            prefs = runCatching { XyecocApp.instance.securePrefs }.getOrNull(),
            db = runCatching { XyecocApp.instance.database }.getOrNull(),
            mailRepoProvider = { MailRepository() }
        )
    }

    companion object {
        suspend fun performSync(
            context: Context,
            prefs: SecurePrefs?,
            db: AppDatabase?,
            mailRepoProvider: () -> MailRepository = { MailRepository() },
            pushPollEnabled: Boolean = runCatching { RemoteConfigManager.pushPollEnabled }.getOrDefault(true),
            notifyAction: (Context, MailItem) -> Unit = { ctx, mail ->
                NotificationHelper.showNewMailNotification(ctx, mail)
            }
        ): Result {
            return try {
                val token = prefs?.getToken()
                val isEnabled = prefs?.getNotificationsEnabled() ?: false
                if (token.isNullOrBlank() || !isEnabled || !pushPollEnabled) {
                    return Result.success()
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
                    )
                    for (mail in newMails.take(5)) {
                        notifyAction(context, mail)
                    }
                }
                Result.success()
            } catch (e: Exception) {
                e.printStackTrace()
                Result.retry()
            }
        }
    }
}
