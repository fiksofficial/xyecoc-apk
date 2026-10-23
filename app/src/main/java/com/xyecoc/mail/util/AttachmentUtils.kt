package com.xyecoc.mail.util

import com.xyecoc.mail.data.model.Attachment

object AttachmentUtils {
    fun formatSize(attachment: Attachment): String =
        sizeBytes(attachment)?.let(DateUtils::formatFileSize) ?: "Размер неизвестен"

    fun sizeBytes(attachment: Attachment): Long? {
        if (attachment.fileSize > 0) return attachment.fileSize
        val content = attachment.content ?: return null
        // Drafts can include Base64 content without file_size. Count bytes without
        // allocating another decoded copy of the entire attachment.
        var symbols = 0L
        var padding = 0
        for (char in content) {
            when (char) {
                ' ',
                '\t',
                '\r',
                '\n' -> Unit
                '=' -> if (++padding > 2) return null
                in 'A'..'Z',
                in 'a'..'z',
                in '0'..'9',
                '+',
                '/' -> {
                    if (padding > 0) return null
                    symbols++
                }
                else -> return null
            }
        }
        if (symbols % 4 == 1L) return null
        if (padding > 0 && (symbols + padding) % 4 != 0L) return null
        return symbols * 6 / 8
    }
}
