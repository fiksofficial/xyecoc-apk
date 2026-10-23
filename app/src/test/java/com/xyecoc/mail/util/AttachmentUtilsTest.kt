package com.xyecoc.mail.util

import com.google.gson.Gson
import com.xyecoc.mail.data.model.Attachment
import java.util.Base64
import org.junit.Assert.*
import org.junit.Test

class AttachmentUtilsTest {
    @Test
    fun readsApiSizeAsNumberOrStringAndPreservesLargeFiles() {
        for (json in
            listOf(
                """{"file_size":4294967296}""",
                """{"file_size":"4294967296"}""",
                """{"size":4294967296}""",
            )) {
            val attachment = Gson().fromJson(json, Attachment::class.java)
            assertEquals(4294967296L, AttachmentUtils.sizeBytes(attachment))
        }
    }

    @Test
    fun serverMetadataTakesPriorityOverContent() {
        assertEquals(
            4096L,
            AttachmentUtils.sizeBytes(Attachment(fileSize = 4096, content = "YQ==")),
        )
        assertEquals("4.0 KB", AttachmentUtils.formatSize(Attachment(fileSize = 4096)))
    }

    @Test
    fun recoversExactDraftSizesForPaddedAndUnpaddedContent() {
        for (size in listOf(0, 1, 2, 3, 1024, 1025, 1026)) {
            val encoded = Base64.getEncoder().encodeToString(ByteArray(size) { it.toByte() })
            for (content in
                listOf(encoded, encoded.trimEnd('='), encoded.chunked(76).joinToString("\r\n"))) {
                assertEquals(
                    size.toLong(),
                    AttachmentUtils.sizeBytes(Attachment(content = content)),
                )
            }
        }
    }

    @Test
    fun absentOrMalformedContentDoesNotPretendFileIsEmpty() {
        for (attachment in
            listOf(
                Attachment(),
                Attachment(fileSize = -1),
                Attachment(content = "not base64!"),
                Attachment(content = "A"),
                Attachment(content = "YQ="),
                Attachment(content = "=YQ="),
                Attachment(content = "YQ==="),
            )) {
            assertNull(AttachmentUtils.sizeBytes(attachment))
            assertEquals("Размер неизвестен", AttachmentUtils.formatSize(attachment))
        }
        assertEquals("0 B", AttachmentUtils.formatSize(Attachment(content = "")))
    }
}
