package com.xyecoc.mail.service

import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder

/**
 * Отключенная служба: удаляет уведомление "Служба быстрой доставки писем активна"
 * и завершает работу, освобождая ресурсы и строку состояния.
 */
class MailForegroundService : Service() {

    companion object {
        const val CHANNEL_ID = "xyecoc_sync_channel"
        const val NOTIFICATION_ID = 8877

        fun start(context: Context) {
            // Отключено по запросу пользователя: убираем постоянное уведомление
            stop(context)
        }

        fun stop(context: Context) {
            try {
                val intent = Intent(context, MailForegroundService::class.java)
                context.stopService(intent)
            } catch (_: Exception) {}

            try {
                val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                manager.cancel(NOTIFICATION_ID)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    manager.deleteNotificationChannel(CHANNEL_ID)
                }
            } catch (_: Exception) {}
        }
    }

    override fun onCreate() {
        super.onCreate()
        stop(this)
        stopSelf()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        stop(this)
        stopSelf()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        stop(this)
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
