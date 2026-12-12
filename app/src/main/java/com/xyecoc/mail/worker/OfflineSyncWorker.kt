package com.xyecoc.mail.worker

import android.content.Context
import android.util.Log
import androidx.work.*
import com.xyecoc.mail.XyecocApp
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException

class OfflineSyncWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        return try {
            val dispatcher = XyecocApp.instance.offlineActionDispatcher
            dispatcher.dispatchPendingActions()
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("OfflineSyncWorker", "Offline queue dispatch failed, scheduling retry", e)
            Result.retry()
        }
    }

    companion object {
        private const val UNIQUE_WORK_NAME = "xyecoc_offline_sync"

        fun enqueue(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val workRequest = OneTimeWorkRequestBuilder<OfflineSyncWorker>()
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
                .build()

            WorkManager.getInstance(context).enqueueUniqueWork(
                UNIQUE_WORK_NAME,
                ExistingWorkPolicy.KEEP,
                workRequest
            )
        }
    }
}
