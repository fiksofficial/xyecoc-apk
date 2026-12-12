package com.xyecoc.mail.receiver

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.xyecoc.mail.data.repository.MailRepository
import com.xyecoc.mail.util.NotificationHelper
import com.xyecoc.mail.worker.OfflineSyncWorker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class NotificationActionReceiver : BroadcastReceiver() {
    companion object {
        private const val TAG = "NotificationAction"
        const val ACTION_MARK_READ = "com.xyecoc.mail.ACTION_MARK_READ"
        const val ACTION_DELETE = "com.xyecoc.mail.ACTION_DELETE"
        const val EXTRA_MAIL_ID = "extra_mail_id"
    }

    override fun onReceive(context: Context, intent: Intent) {
        val mailId = intent.getLongExtra(EXTRA_MAIL_ID, -1L)
        if (mailId == -1L) return

        val pendingResult = goAsync()
        val appContext = context.applicationContext
        val mailRepo = MailRepository()

        CoroutineScope(Dispatchers.IO).launch {
            try {
                when (intent.action) {
                    ACTION_MARK_READ -> {
                        mailRepo.performMailAction(mailId, "read")
                        OfflineSyncWorker.enqueue(appContext)
                    }
                    ACTION_DELETE -> {
                        mailRepo.performMailAction(mailId, "delete")
                        OfflineSyncWorker.enqueue(appContext)
                    }
                }

                // Cancel notification
                val notificationManager =
                    appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                notificationManager?.cancel(NotificationHelper.getNotificationId(mailId))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed to handle notification action ${intent.action} for mailId=$mailId", e)
            } finally {
                pendingResult?.finish()
            }
        }
    }
}
