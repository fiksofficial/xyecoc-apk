package com.xyecoc.mail.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.xyecoc.mail.MainActivity
import com.xyecoc.mail.XyecocApp
import com.xyecoc.mail.receiver.NotificationActionReceiver
import com.xyecoc.mail.util.FirebaseUserHelper

class XyecocFirebaseMessagingService : FirebaseMessagingService() {

    companion object {
        private const val TAG = "XyecocFCM"
        const val CHANNEL_ID = "xyecoc_mail_channel"
        const val CHANNEL_NAME = "Новые письма и уведомления"
    }

    override fun onNewToken(token: String) {
        super.onNewToken(token)
        Log.d(TAG, "New FCM Token received: $token")
        FirebaseUserHelper.updateToken(token)
    }

    override fun onMessageReceived(remoteMessage: RemoteMessage) {
        super.onMessageReceived(remoteMessage)
        Log.d(TAG, "FCM Message received from: ${remoteMessage.from}, data: ${remoteMessage.data}")

        // Проверяем отключены ли уведомления пользователем в настройках
        val prefs = XyecocApp.instance.securePrefs
        val notificationsEnabled = prefs.getNotificationsEnabled()
        val isForced = remoteMessage.data["force"]?.toBoolean() ?: false
        if (!notificationsEnabled && !isForced) {
            Log.d(TAG, "Notifications disabled by user, skipping FCM display")
            return
        }

        // Если пришла команда синхронизации
        if (remoteMessage.data["action"] == "sync") {
            try {
                com.xyecoc.mail.MainActivity.syncPeriodicWork(applicationContext)
            } catch (_: Exception) {}
        }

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

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                CHANNEL_NAME,
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Уведомления о новых письмах и системных событиях Xyecoc"
                enableLights(true)
                enableVibration(true)
            }
            manager.createNotificationChannel(channel)
        }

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
