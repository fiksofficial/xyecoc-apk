package com.xyecoc.mail.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import com.xyecoc.mail.MainActivity
import com.xyecoc.mail.XyecocApp
import com.xyecoc.mail.data.api.SocketManager
import com.xyecoc.mail.data.repository.MailRepository
import com.xyecoc.mail.util.NotificationHelper
import kotlinx.coroutines.*

/**
 * Фоновая служба для непрерывного поддержания соединения (WebSocket) и быстрого опроса.
 * Позволяет получать уведомления за 1–2 секунды даже при закрытом приложении, как в FairEmail и K-9 Mail.
 */
class MailForegroundService : Service() {

    companion object {
        private const val TAG = "MailForegroundService"
        const val CHANNEL_ID = "xyecoc_sync_channel"
        const val NOTIFICATION_ID = 8877

        fun start(context: Context) {
            try {
                val intent = Intent(context, MailForegroundService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to start MailForegroundService", e)
            }
        }

        fun stop(context: Context) {
            try {
                val intent = Intent(context, MailForegroundService::class.java)
                context.stopService(intent)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to stop MailForegroundService", e)
            }
        }
    }

    private val serviceScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        startInForeground()
        startLiveSync()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Фоновая служба Xyecoc",
                NotificationManager.IMPORTANCE_MIN
            ).apply {
                description = "Поддержание соединения для мгновенной доставки писем"
                setShowBadge(false)
            }
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(channel)
        }
    }

    private fun startInForeground() {
        val intent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this, 0, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Xyecoc Mail")
            .setContentText("Служба быстрой доставки писем активна")
            .setSmallIcon(android.R.drawable.ic_dialog_email)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .build()

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to startForeground", e)
        }
    }

    private fun startLiveSync() {
        val prefs = XyecocApp.instance.securePrefs
        val token = prefs.getToken()

        // 1. Непрерывное WebSocket соединение
        if (!token.isNullOrBlank()) {
            SocketManager.shared.connect(token)
        }

        // 2. Мгновенные уведомления о новых письмах из WebSocket
        serviceScope.launch {
            SocketManager.shared.mailUpdatesFlow.collect { update ->
                if (update.error == null && update.mails != null) {
                    val unread = update.mails.filter { !it.read }
                    for (mail in unread.take(5)) {
                        NotificationHelper.showNewMailNotification(applicationContext, mail)
                    }
                }
            }
        }

        // 3. Фоновый опрос по интервалу пользователя
        serviceScope.launch {
            // Быстрая первоначальная проверка через 3 сек после запуска службы
            delay(3000L)
            while (isActive) {
                try {
                    val currentToken = prefs.getToken()
                    val isEnabled = prefs.getNotificationsEnabled()
                    if (!currentToken.isNullOrBlank() && isEnabled) {
                        val db = XyecocApp.instance.database
                        val knownIds = db.mailDao().getMailIdsByFolder("inbox").toHashSet()
                        val maxKnownId = db.mailDao().getMaxMailId("inbox") ?: 0L

                        val mailRepo = MailRepository()
                        val response = mailRepo.fetchMails(folder = "inbox", page = 1)
                        if (response.error == null && response.mails != null) {
                            val newMails = response.mails.filter { mail ->
                                (mail.id !in knownIds || mail.id > maxKnownId) && !mail.read
                            }
                            Log.d(TAG, "Foreground check: ${newMails.size} new unread mails found")
                            for (mail in newMails.take(5)) {
                                NotificationHelper.showNewMailNotification(applicationContext, mail)
                            }
                        }
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Error in foreground service periodic check", e)
                }

                val intervalMinutes = prefs.getPollInterval().coerceAtLeast(1L)
                delay(intervalMinutes * 60 * 1000L)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val token = XyecocApp.instance.securePrefs.getToken()
        if (!token.isNullOrBlank()) {
            SocketManager.shared.connect(token)
        }
        return START_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        serviceScope.cancel()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
