package com.xyecoc.mail.util

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Base64
import android.util.Log
import androidx.core.content.IntentCompat
import com.xyecoc.mail.data.model.Attachment
import com.xyecoc.mail.receiver.NotificationActionReceiver
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

data class PendingComposeData(
    val to: String = "",
    val subject: String = "",
    val body: String = "",
    val attachmentUris: List<Uri> = emptyList(),
)

object MailIntentHandler {
    private const val TAG = "MailIntentHandler"

    private val _pendingCompose = MutableStateFlow<PendingComposeData?>(null)
    val pendingCompose = _pendingCompose.asStateFlow()

    private val _pendingMailId = MutableStateFlow<Long?>(null)
    val pendingMailId = _pendingMailId.asStateFlow()

    fun handleIntent(intent: Intent?, context: Context) {
        if (intent == null) return

        // 1. Check for notification click with mail_id
        val mailId =
            when {
                intent.hasExtra(NotificationActionReceiver.EXTRA_MAIL_ID) ->
                    intent.getLongExtra(NotificationActionReceiver.EXTRA_MAIL_ID, -1L)
                intent.hasExtra("mail_id") -> intent.getLongExtra("mail_id", -1L)
                intent.hasExtra("mailId") -> intent.getStringExtra("mailId")?.toLongOrNull() ?: -1L
                else -> -1L
            }
        if (mailId > 0) {
            _pendingMailId.value = mailId
        }

        // 2. Check for mailto: or mailto:// and "Отправить с помощью" (ACTION_SEND /
        // ACTION_SEND_MULTIPLE)
        val parsedCompose = parseIntent(intent, context)
        if (parsedCompose != null) {
            _pendingCompose.value = parsedCompose
        }
    }

    fun consumePending(): PendingComposeData? {
        val current = _pendingCompose.value
        _pendingCompose.value = null
        return current
    }

    fun consumePendingMailId(): Long? {
        val current = _pendingMailId.value
        _pendingMailId.value = null
        return current
    }

    fun setPendingMailId(id: Long) {
        _pendingMailId.value = id
    }

    fun parseIntent(intent: Intent, context: Context): PendingComposeData? {
        val action = intent.action ?: return null
        val data = intent.data

        // 1. Check mailto: and mailto:// via ACTION_VIEW or ACTION_SENDTO
        if (
            (action == Intent.ACTION_VIEW || action == Intent.ACTION_SENDTO) &&
                data != null &&
                data.scheme.equals("mailto", ignoreCase = true)
        ) {
            val mail = parseMailtoUri(data)
            return mail.copy(
                to = mail.to.ifBlank { extractEmails(intent) },
                subject = mail.subject.ifBlank { intent.getStringExtra(Intent.EXTRA_SUBJECT).orEmpty() },
                body = mail.body.ifBlank { intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty() },
            )
        }

        // 2. Check ACTION_SEND ("Отправить с помощью" / Share single item)
        if (action == Intent.ACTION_SEND) {
            val to = extractEmails(intent)
            val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT) ?: ""
            val body = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString() ?: ""
            val streamUri =
                IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
            val attachments = if (streamUri != null) listOf(streamUri) else emptyList()

            if (
                to.isNotBlank() ||
                    subject.isNotBlank() ||
                    body.isNotBlank() ||
                    attachments.isNotEmpty()
            ) {
                return PendingComposeData(
                    to = to,
                    subject = subject,
                    body = body,
                    attachmentUris = attachments,
                )
            }
        }

        // 3. Check ACTION_SEND_MULTIPLE ("Отправить с помощью" / Share multiple items)
        if (action == Intent.ACTION_SEND_MULTIPLE) {
            val to = extractEmails(intent)
            val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT) ?: ""
            val body = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString() ?: ""
            val streamUris =
                IntentCompat.getParcelableArrayListExtra(
                    intent,
                    Intent.EXTRA_STREAM,
                    Uri::class.java,
                ) ?: emptyList<Uri>()

            if (
                to.isNotBlank() ||
                    subject.isNotBlank() ||
                    body.isNotBlank() ||
                    streamUris.isNotEmpty()
            ) {
                return PendingComposeData(
                    to = to,
                    subject = subject,
                    body = body,
                    attachmentUris = streamUris,
                )
            }
        }

        return null
    }

    fun parseMailtoUri(uri: Uri): PendingComposeData {
        // Standard mailto: URIs are opaque on Android. Split before decoding so
        // escaped '&', '?' and '=' stay in the value and '+' stays a literal plus.
        val encoded = uri.encodedSchemeSpecificPart.orEmpty()
        val recipients = linkedSetOf<String>()
        fun addRecipients(value: String) {
            Uri.decode(value).split(',', ';').map { it.trim() }
                .filterTo(recipients) { it.isNotBlank() && '\r' !in it && '\n' !in it }
        }
        addRecipients(encoded.substringBefore('?').trim('/'))
        var subject: String? = null
        var body: String? = null
        for (field in encoded.substringAfter('?', "").splitToSequence('&')) {
            val value = field.substringAfter('=', "")
            when (Uri.decode(field.substringBefore('=')).lowercase()) {
                "to", "cc" -> addRecipients(value)
                "subject" -> if (subject == null) subject = Uri.decode(value)
                "body" -> if (body == null) body = Uri.decode(value)
            }
        }
        return PendingComposeData(
            to = recipients.joinToString(", "),
            subject = subject.orEmpty().replace('\r', ' ').replace('\n', ' '),
            body = body.orEmpty(),
        )
    }

    private fun extractEmails(intent: Intent): String {
        val emailsList = mutableListOf<String>()
        intent.getStringArrayExtra(Intent.EXTRA_EMAIL)?.let { emailsList.addAll(it) }
        if (emailsList.isEmpty()) {
            intent.getStringArrayListExtra(Intent.EXTRA_EMAIL)?.let { emailsList.addAll(it) }
        }
        if (emailsList.isEmpty()) {
            intent.getStringExtra(Intent.EXTRA_EMAIL)?.let {
                if (it.isNotBlank()) emailsList.add(it)
            }
        }
        return emailsList.filter { it.isNotBlank() }.joinToString(", ")
    }

    fun loadAttachmentFromUri(context: Context, uri: Uri): Attachment? {
        return try {
            var name = "file"
            var declaredSize: Long? = null
            val maxSizeMb = RemoteConfigManager.maxAttachmentSizeMb.coerceAtLeast(1L)
            val maxSizeBytes = maxSizeMb * 1024L * 1024L
            val contentResolver = context.contentResolver
            contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIndex =
                        cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                    if (nameIndex != -1) {
                        name = cursor.getString(nameIndex) ?: name
                    }
                    val sizeIndex = cursor.getColumnIndex(android.provider.OpenableColumns.SIZE)
                    if (sizeIndex != -1 && !cursor.isNull(sizeIndex)) {
                        declaredSize = cursor.getLong(sizeIndex)
                    }
                }
            }
            if (name == "file") {
                uri.lastPathSegment?.let { seg ->
                    val clean = seg.substringAfterLast("/")
                    if (clean.isNotBlank()) name = clean
                }
            }
            val size = declaredSize
            if (size != null && size > maxSizeBytes) {
                Log.w(
                    TAG,
                    "File $name is too large: $size bytes > limit ${maxSizeMb}MB",
                )
                return null
            }

            contentResolver.openInputStream(uri)?.use { inputStream ->
                val initialCapacity = size?.coerceIn(4096L, 65536L)?.toInt() ?: 8192
                val output = java.io.ByteArrayOutputStream(initialCapacity)
                val buffer = ByteArray(8192)
                var totalBytes = 0L
                while (true) {
                    val read = inputStream.read(buffer)
                    if (read == -1) break
                    totalBytes += read
                    if (totalBytes > maxSizeBytes) {
                        Log.w(
                            TAG,
                            "File $name is too large: > limit ${maxSizeMb}MB",
                        )
                        return null
                    }
                    output.write(buffer, 0, read)
                }
                val bytes = output.toByteArray()
                val base64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
                val extension = name.substringAfterLast('.', "")
                Attachment(
                    fileName = name,
                    fileSize = bytes.size.toLong(),
                    extension = extension,
                    content = base64,
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error loading attachment from $uri", e)
            null
        }
    }
}
