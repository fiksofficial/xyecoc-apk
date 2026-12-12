package com.xyecoc.mail.util

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.xyecoc.mail.MainActivity
import com.xyecoc.mail.data.model.MailItem
import com.xyecoc.mail.receiver.NotificationActionReceiver

object NotificationHelper {
    const val CHANNEL_ID = "xyecoc_mail_channel"
    private const val MAX_NOTIFIED_HISTORY = 500
    private val notifiedLock = Any()
    private val notifiedMailIds = LinkedHashSet<Long>()

    data class NotificationContent(
        val notificationId: Int,
        val title: String,
        val text: String,
        val subText: String,
        val bigText: String
    )

    fun getNotificationId(mailId: Long): Int {
        val id = (mailId % 100000L).toInt()
        val positive = if (id < 0) -id else id
        return if (positive == 0) 1 else positive
    }

    fun wasAlreadyNotified(mailId: Long): Boolean = synchronized(notifiedLock) {
        notifiedMailIds.contains(mailId)
    }

    fun markNotified(mailId: Long): Boolean = synchronized(notifiedLock) {
        if (mailId <= 0L) return false
        if (notifiedMailIds.contains(mailId)) return false
        if (notifiedMailIds.size >= MAX_NOTIFIED_HISTORY) {
            val iterator = notifiedMailIds.iterator()
            if (iterator.hasNext()) {
                iterator.next()
                iterator.remove()
            }
        }
        notifiedMailIds.add(mailId)
        true
    }

    fun clearNotifiedHistory() = synchronized(notifiedLock) {
        notifiedMailIds.clear()
    }

    /**
     * Gson may leave non-null Kotlin fields as null; never call String extensions on them directly.
     */
    @Suppress("USELESS_CAST")
    internal fun safeFolder(mail: MailItem): String =
        (mail.folder as String?)?.takeIf { it.isNotBlank() } ?: "inbox"

    /**
     * New-mail rule: when the local cache already has mail (maxKnownId > 0) only ids strictly
     * greater than the newest cached id are new; otherwise fall back to "not in known ids".
     */
    fun isNewUnreadMail(
        mail: MailItem,
        knownIds: Set<Long>,
        maxKnownId: Long = 0L,
        checkNotifiedHistory: Boolean = true
    ): Boolean {
        if (mail.read || mail.id <= 0L) return false
        val isNew = if (maxKnownId > 0L) mail.id > maxKnownId else mail.id !in knownIds
        if (!isNew) return false
        if (checkNotifiedHistory && wasAlreadyNotified(mail.id)) return false
        return true
    }

    fun filterNewUnreadMails(
        mails: List<MailItem>?,
        knownIds: Set<Long> = emptySet(),
        maxKnownId: Long = 0L,
        checkNotifiedHistory: Boolean = true
    ): List<MailItem> {
        if (mails.isNullOrEmpty()) return emptyList()
        return mails
            .asSequence()
            .filter { isNewUnreadMail(it, knownIds, maxKnownId, checkNotifiedHistory) }
            .distinctBy { it.id }
            .map { CloudflareUtils.cleanMailItem(it, defaultFolder = safeFolder(it)) }
            .toList()
    }

    fun buildNotificationContent(mail: MailItem): NotificationContent {
        val cleaned = CloudflareUtils.cleanMailItem(mail, defaultFolder = safeFolder(mail))
        return buildNotificationContentFromCleaned(cleaned)
    }

    private fun buildNotificationContentFromCleaned(cleaned: MailItem): NotificationContent {
        val title = cleaned.getDisplayName().ifBlank { "Неизвестный" }
        val subject = cleaned.getDisplaySubject().ifBlank { "Без темы" }
        val cleanSnippet = cleaned.snippet.takeIf { it.isNotBlank() }
        val subText = cleanSnippet ?: "Новое сообщение"
        val bigText = cleanSnippet ?: subject
        return NotificationContent(
            notificationId = getNotificationId(cleaned.id),
            title = title,
            text = subject,
            subText = subText,
            bigText = bigText
        )
    }

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val notificationManager = context.getSystemService(NotificationManager::class.java) ?: return
            if (notificationManager.getNotificationChannel(CHANNEL_ID) != null) return
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Новые письма",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Уведомления о новых входящих письмах"
                enableLights(true)
                enableVibration(true)
            }
            notificationManager.createNotificationChannel(channel)
        }
    }

    fun canNotify(context: Context): Boolean {
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            ensureChannel(context)
            return context.getSystemService(NotificationManager::class.java)
                ?.getNotificationChannel(CHANNEL_ID)?.importance != NotificationManager.IMPORTANCE_NONE
        }
        return true
    }

    fun showNewMailNotification(context: Context, mail: MailItem) {
        if (mail.read || !markNotified(mail.id)) return
        val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (!canNotify(context)) {
            synchronized(notifiedLock) { notifiedMailIds.remove(mail.id) }
            return
        }
        val cleanedMail = CloudflareUtils.cleanMailItem(mail, defaultFolder = safeFolder(mail))
        val content = buildNotificationContentFromCleaned(cleanedMail)

        val safeNotifyId = content.notificationId

        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
            putExtra(NotificationActionReceiver.EXTRA_MAIL_ID, cleanedMail.id)
            putExtra("mail_id", cleanedMail.id)
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            safeNotifyId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        // Mark as read action
        val readIntent = Intent(context, NotificationActionReceiver::class.java).apply {
            action = NotificationActionReceiver.ACTION_MARK_READ
            putExtra(NotificationActionReceiver.EXTRA_MAIL_ID, cleanedMail.id)
        }
        val readPendingIntent = PendingIntent.getBroadcast(
            context,
            safeNotifyId * 3 + 1,
            readIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        // Delete action
        val deleteIntent = Intent(context, NotificationActionReceiver::class.java).apply {
            action = NotificationActionReceiver.ACTION_DELETE
            putExtra(NotificationActionReceiver.EXTRA_MAIL_ID, cleanedMail.id)
        }
        val deletePendingIntent = PendingIntent.getBroadcast(
            context,
            safeNotifyId * 3 + 2,
            deleteIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_email)
            .setContentTitle(content.title)
            .setContentText(content.text)
            .setSubText(content.subText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(content.bigText))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .setOngoing(false)
            .addAction(android.R.drawable.ic_menu_view, "Прочитано", readPendingIntent)
            .addAction(android.R.drawable.ic_menu_delete, "Удалить", deletePendingIntent)
            .build()

        try {
            notificationManager.notify(safeNotifyId, notification)
        } catch (_: SecurityException) {
            synchronized(notifiedLock) { notifiedMailIds.remove(mail.id) }
        }
    }
}
