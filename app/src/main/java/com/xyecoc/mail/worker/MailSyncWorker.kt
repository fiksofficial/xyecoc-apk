package com.xyecoc.mail.worker

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.xyecoc.mail.data.repository.MailRepository
import com.xyecoc.mail.util.NotificationHelper
import com.xyecoc.mail.XyecocApp

class MailSyncWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        try {
            val token = XyecocApp.instance.securePrefs.getToken()
            val isEnabled = XyecocApp.instance.securePrefs.getNotificationsEnabled()
            if (token.isNullOrBlank() || !isEnabled) {
                return Result.success()
            }

            val db = XyecocApp.instance.database
            val knownIds = db.mailDao().getMailIdsByFolder("inbox").toHashSet()
            val maxKnownId = db.mailDao().getMaxMailId("inbox") ?: 0L

            val mailRepo = MailRepository()
            val response = mailRepo.fetchMails(folder = "inbox", page = 1)
            
            if (response.error == null && response.mails != null) {
                val newMails = response.mails.filter { mail ->
                    (mail.id !in knownIds || mail.id > maxKnownId) && !mail.read
                }
                for (mail in newMails.take(5)) {
                    NotificationHelper.showNewMailNotification(applicationContext, mail)
                }
            }
            return Result.success()
        } catch (e: Exception) {
            e.printStackTrace()
            return Result.retry()
        }
    }
}
