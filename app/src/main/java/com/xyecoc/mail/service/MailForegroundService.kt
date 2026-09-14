package com.xyecoc.mail.service

import android.app.Service
import android.content.Intent
import android.os.IBinder

/**
 * Устаревший сервис. Заменен на WorkManager (MailSyncWorker) и Firebase Cloud Messaging.
 * Оставлен исключительно как безопасная заглушка для автоматического снятия старых уведомлений
 * и немедленного завершения при обновлении приложения, предотвращая
 * ForegroundServiceStartNotAllowedException на Android 14+ (включая Nothing OS).
 */
class MailForegroundService : Service() {

    override fun onCreate() {
        super.onCreate()
        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (_: Throwable) {
        }
        stopSelf()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (_: Throwable) {
        }
        stopSelf()
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
