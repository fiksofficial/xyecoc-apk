package com.xyecoc.mail.worker

import android.content.Context
import android.os.Build
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.xyecoc.mail.XyecocApp
import com.xyecoc.mail.data.local.AppDatabase
import com.xyecoc.mail.data.model.MailItem
import com.xyecoc.mail.data.repository.MailRepository
import com.xyecoc.mail.receiver.MailAlarmReceiver
import com.xyecoc.mail.util.NotificationHelper
import com.xyecoc.mail.util.RemoteConfigManager
import com.xyecoc.mail.util.SecurePrefs
import kotlinx.coroutines.CancellationException

class MailSyncWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        return performSync(
            context = applicationContext,
            prefs = runCatching { XyecocApp.instance.securePrefs }.getOrNull(),
            db = runCatching { XyecocApp.instance.database }.getOrNull(),
            mailRepoProvider = { MailRepository() },
            attempt = runAttemptCount,
        )
    }

    companion object {
        const val CHECK_NOW = "mail_check_now"

        fun enqueueCheck(context: Context, highPriority: Boolean = false) {
            val request = OneTimeWorkRequestBuilder<MailSyncWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            if (highPriority && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                request.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            }
            // Multiple alarms while offline should result in just one fetch on reconnect.
            WorkManager.getInstance(context).enqueueUniqueWork(CHECK_NOW, ExistingWorkPolicy.KEEP, request.build())
        }

        suspend fun performSync(
            context: Context,
            prefs: SecurePrefs?,
            db: AppDatabase?,
            mailRepoProvider: () -> MailRepository = { MailRepository() },
            pushPollEnabled: Boolean = runCatching { RemoteConfigManager.pushPollEnabled }.getOrDefault(true),
            attempt: Int = 0,
            notifyAction: (Context, MailItem) -> Unit = { ctx, mail ->
                NotificationHelper.showNewMailNotification(ctx, mail)
            }
        ): Result {
            return try {
                MailAlarmReceiver.performAlarmCheck(
                    context, prefs, db, mailRepoProvider, pushPollEnabled, notifyAction,
                )
                Result.success()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("MailSyncWorker", "Background mail sync failed", e)
                if (attempt < 2) Result.retry() else Result.failure()
            }
        }
    }
}
