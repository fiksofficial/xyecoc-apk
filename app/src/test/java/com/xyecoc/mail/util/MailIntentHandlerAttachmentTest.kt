package com.xyecoc.mail.util

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.util.Base64
import io.mockk.*
import java.io.ByteArrayInputStream
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class MailIntentHandlerAttachmentTest {
    @Before
    fun setUp() {
        mockkObject(RemoteConfigManager)
        every { RemoteConfigManager.maxAttachmentSizeMb } returns 25L
        mockkStatic(Base64::class)
        every { Base64.encodeToString(any<ByteArray>(), Base64.NO_WRAP) } answers
            {
                java.util.Base64.getEncoder().encodeToString(firstArg())
            }
    }

    @After
    fun tearDown() {
        unmockkStatic(Base64::class)
        unmockkObject(RemoteConfigManager)
    }

    @Test
    fun selectedFileKeepsActualByteCountEvenWithoutProviderMetadata() {
        val bytes = ByteArray(2051) { it.toByte() }
        val context = mockk<Context>()
        val resolver = mockk<ContentResolver>()
        val uri = mockk<Uri>()
        every { context.contentResolver } returns resolver
        every { resolver.query(uri, null, null, null, null) } returns null
        every { uri.lastPathSegment } returns "files/document.pdf"
        every { resolver.openInputStream(uri) } returns ByteArrayInputStream(bytes)

        val attachment = MailIntentHandler.loadAttachmentFromUri(context, uri)

        assertNotNull(attachment)
        assertEquals("document.pdf", attachment!!.fileName)
        assertEquals(bytes.size.toLong(), attachment.fileSize)
        assertArrayEquals(bytes, java.util.Base64.getDecoder().decode(attachment.content))
        assertEquals("2.0 KB", AttachmentUtils.formatSize(attachment))
    }

    @Test
    fun oversizedStreamStopsReadingImmediatelyAndReturnsNull() {
        every { RemoteConfigManager.maxAttachmentSizeMb } returns 1L
        val limitBytes = 1024 * 1024
        var totalBytesRead = 0L
        val endlessStream =
            object : java.io.InputStream() {
                override fun read(): Int {
                    totalBytesRead++
                    return 0x41
                }

                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    totalBytesRead += len
                    return len
                }
            }
        val context = mockk<Context>()
        val resolver = mockk<ContentResolver>()
        val uri = mockk<Uri>()
        every { context.contentResolver } returns resolver
        every { resolver.query(uri, null, null, null, null) } returns null
        every { uri.lastPathSegment } returns "huge.bin"
        every { resolver.openInputStream(uri) } returns endlessStream

        val attachment = MailIntentHandler.loadAttachmentFromUri(context, uri)

        assertNull(attachment)
        assertTrue(
            "Stream read must halt right after exceeding 1MB limit, read=$totalBytesRead",
            totalBytesRead <= limitBytes + 16_384L,
        )
    }
}
