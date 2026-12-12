package com.xyecoc.mail.service

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.NotificationCompat
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.xyecoc.mail.MainActivity
import com.xyecoc.mail.XyecocApp
import com.xyecoc.mail.receiver.NotificationActionReceiver
import com.xyecoc.mail.util.FirebaseUserHelper
import com.xyecoc.mail.util.NotificationHelper
import com.xyecoc.mail.worker.MailSyncWorker

class XyecocFirebaseMessagingService : FirebaseMessagingService() {

    companion object {
        private const val TAG = "XyecocFCM"
        const val CHANNEL_ID = NotificationHelper.CHANNEL_ID

        internal fun isMailSync(data: Map<String, String>, hasNotification: Boolean): Boolean {
            if (data["action"] in setOf("sync", "new_mail", "mail_sync")) return true
            return !hasNotification && ("mail_id" in data || "mailId" in data) &&
                listOf("title", "body", "message").all { data[it].isNullOrBlank() }
        }
    }

    override fun onNewToken(token: String) {
        super.onNewToken(token)
        Log.d(TAG, "New FCM token received (length=${token.length})")
        FirebaseUserHelper.updateToken(token)
    }

    override fun onDeletedMessages() {
        val prefs = XyecocApp.instance.securePrefs
        if (prefs.getNotificationsEnabled() && !prefs.getToken().isNullOrBlank()) {
            MailSyncWorker.enqueueCheck(applicationContext)
        }
    }

    override fun onMessageReceived(remoteMessage: RemoteMessage) {
        super.onMessageReceived(remoteMessage)
        Log.d(TAG, "FCM message received")

        // Проверяем отключены ли уведомления пользователем в настройках
        val prefs = XyecocApp.instance.securePrefs
        if (!prefs.getNotificationsEnabled() || prefs.getToken().isNullOrBlank()) {
            Log.d(TAG, "Notifications disabled by user, skipping FCM display")
            return
        }

        if (isMailSync(remoteMessage.data, remoteMessage.notification != null)) {
            MailSyncWorker.enqueueCheck(
                applicationContext,
                highPriority = remoteMessage.priority == RemoteMessage.PRIORITY_HIGH,
            )
            return
        }
        if (!NotificationHelper.canNotify(this)) return

        val rawTitle = remoteMessage.notification?.title
            ?: remoteMessage.data["title"]
            ?: "Xyecoc Mail"
        val rawBody = remoteMessage.notification?.body
            ?: remoteMessage.data["body"]
            ?: remoteMessage.data["message"]
            ?: "У вас новое сообщение"

        val title = com.xyecoc.mail.util.CloudflareUtils.cleanText(rawTitle).ifBlank { "Xyecoc Mail" }
        val body = com.xyecoc.mail.util.CloudflareUtils.cleanText(rawBody).ifBlank { "У вас новое сообщение" }

        val mailId = remoteMessage.data["mail_id"]?.toLongOrNull()
            ?: remoteMessage.data["mailId"]?.toLongOrNull()
            ?: remoteMessage.data["id"]?.toLongOrNull()

        // Дедупликация: если это письмо уже показано (WebSocket / опрос), не дублируем уведомление
        if (mailId != null && mailId > 0L && !com.xyecoc.mail.util.NotificationHelper.markNotified(mailId)) {
            Log.d(TAG, "Mail $mailId already notified, skipping duplicate FCM notification")
            return
        }

        showNotification(title, body, mailId)
    }

    private fun showNotification(title: String, body: String, mailId: Long?) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            if (mailId != null && mailId > 0) {
                putExtra(NotificationActionReceiver.EXTRA_MAIL_ID, mailId)
                putExtra("mail_id", mailId)
            }
        }
        val safeNotifyId = com.xyecoc.mail.util.NotificationHelper.getNotificationId(mailId ?: System.currentTimeMillis())
        val pendingIntent = PendingIntent.getActivity(
            this,
            safeNotifyId,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setSmallIcon(android.R.drawable.ic_dialog_email)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .build()

        manager.notify(safeNotifyId, notification)
    }
}
