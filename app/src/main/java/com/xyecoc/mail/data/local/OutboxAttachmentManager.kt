package com.xyecoc.mail.data.local

import android.content.Context
import android.util.Base64
import com.xyecoc.mail.data.model.Attachment
import com.xyecoc.mail.data.model.OutboxAttachmentMeta
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

class OutboxAttachmentManager(private val context: Context) {

    private val outboxDir: File
        get() = File(context.filesDir, "outbox_attachments").apply { if (!exists()) mkdirs() }

    suspend fun persistAttachments(attachments: List<Attachment>): List<OutboxAttachmentMeta> = withContext(Dispatchers.IO) {
        attachments.map { attach ->
            val safeName = attach.fileName
                .substringAfterLast('/')
                .substringAfterLast('\\')
                .replace("..", "_")
                .ifBlank { "attachment" }
            val uniqueName = "${UUID.randomUUID()}_$safeName"
            val targetFile = File(outboxDir, uniqueName)
            if (!attach.content.isNullOrBlank()) {
                val bytes = Base64.decode(attach.content, Base64.DEFAULT)
                FileOutputStream(targetFile).use { it.write(bytes) }
            } else {
                targetFile.createNewFile()
            }
            OutboxAttachmentMeta(
                fileName = attach.fileName,
                filePath = targetFile.absolutePath,
                sizeBytes = targetFile.length()
            )
        }
    }

    suspend fun loadAttachmentAsBase64(meta: OutboxAttachmentMeta): String = withContext(Dispatchers.IO) {
        val file = File(meta.filePath)
        require(file.isFile && file.exists()) { "Attachment file is missing: ${meta.fileName}" }
        val bytes = file.readBytes()
        require(bytes.isNotEmpty()) { "Attachment file is empty: ${meta.fileName}" }
        Base64.encodeToString(bytes, Base64.NO_WRAP)
    }

    suspend fun cleanup(attachments: List<OutboxAttachmentMeta>) = withContext(Dispatchers.IO) {
        for (meta in attachments) {
            try {
                val file = File(meta.filePath)
                if (file.exists()) file.delete()
            } catch (_: Exception) {}
        }
    }
}
