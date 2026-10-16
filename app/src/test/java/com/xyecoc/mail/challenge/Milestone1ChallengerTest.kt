package com.xyecoc.mail.challenge

import com.google.gson.Gson
import com.xyecoc.mail.data.api.ApiService
import com.xyecoc.mail.data.api.SocketManager
import com.xyecoc.mail.data.local.AppDatabase
import com.xyecoc.mail.data.local.FolderDao
import com.xyecoc.mail.data.local.MailDao
import com.xyecoc.mail.data.local.TagDao
import com.xyecoc.mail.data.model.ApiResponse
import com.xyecoc.mail.data.model.MailDetails
import com.xyecoc.mail.data.model.MailItem
import com.xyecoc.mail.data.repository.AuthRepository
import com.xyecoc.mail.data.repository.MailRepository
import com.xyecoc.mail.data.repository.SettingsRepository
import com.xyecoc.mail.data.repository.SupportRepository
import com.xyecoc.mail.util.CloudflareUtils
import com.xyecoc.mail.util.DateUtils
import io.mockk.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class Milestone1ChallengerTest {

    private val gson = Gson()

    private fun encodeEmail(email: String, key: Int): String {
        val bytes = email.toByteArray(Charsets.UTF_8)
        val sb = StringBuilder()
        sb.append(String.format("%02x", key))
        for (b in bytes) {
            val xored = (b.toInt() and 0xFF) xor key
            sb.append(String.format("%02x", xored))
        }
        return sb.toString()
    }

    /**
     * Challenge 1: cleanMailItem and cleanMailDetails with null and empty fields.
     * Verifies that null deserialized fields (via Gson or constructor) and empty fields
     * do not throw NullPointerException and fallback gracefully.
     */
    @Test
    fun testCleanMailItemAndDetailsNullAndEmptySafety() {
        // 1. MailDetails with all null fields
        val nullDetails = MailDetails(
            id = 1L,
            subject = null,
            snippet = null,
            sender = null,
            fromName = null,
            fromEmail = null,
            to = null,
            message = null,
            createdAt = null
        )

        val cleanedNullDetails = CloudflareUtils.cleanMailDetails(nullDetails)
        assertEquals(1L, cleanedNullDetails.id)
        assertNull(cleanedNullDetails.subject)
        assertNull(cleanedNullDetails.snippet)
        assertNull(cleanedNullDetails.sender)
        assertNull(cleanedNullDetails.fromName)
        assertNull(cleanedNullDetails.fromEmail)
        assertNull(cleanedNullDetails.to)
        assertNull(cleanedNullDetails.message)
        assertEquals("Неизвестный", cleanedNullDetails.getDisplayName())
        assertEquals("Без темы", cleanedNullDetails.getDisplaySubject())

        // 2. MailDetails with all empty strings
        val emptyDetails = MailDetails(
            id = 2L,
            subject = "",
            snippet = "",
            sender = "",
            fromName = "",
            fromEmail = "",
            to = "",
            message = "",
            createdAt = ""
        )
        val cleanedEmptyDetails = CloudflareUtils.cleanMailDetails(emptyDetails)
        assertEquals("", cleanedEmptyDetails.subject)
        assertEquals("", cleanedEmptyDetails.snippet)
        assertEquals("", cleanedEmptyDetails.sender)
        assertEquals("", cleanedEmptyDetails.fromName)
        assertEquals("", cleanedEmptyDetails.fromEmail)
        assertEquals("", cleanedEmptyDetails.to)
        assertEquals("", cleanedEmptyDetails.message)
        assertEquals("Неизвестный", cleanedEmptyDetails.getDisplayName())
        assertEquals("Без темы", cleanedEmptyDetails.getDisplaySubject())

        // 3. MailItem deserialized from JSON with null obfuscated fields but valid createdAt
        val jsonWithNullFields = """
            {
                "id": 99,
                "subject": null,
                "snippet": null,
                "sender": null,
                "from_name": null,
                "from_email": null,
                "to": null,
                "message": null,
                "created_at": "2026-10-16T04:00:00Z",
                "folder": "inbox"
            }
        """.trimIndent()
        val mailItemWithNulls = gson.fromJson(jsonWithNullFields, MailItem::class.java)

        val cleanedMailItem = CloudflareUtils.cleanMailItem(mailItemWithNulls)
        assertNotNull(cleanedMailItem)
        assertEquals("", cleanedMailItem.subject)
        assertEquals("", cleanedMailItem.snippet)
        assertEquals("", cleanedMailItem.sender)
        assertEquals("", cleanedMailItem.fromName)
        assertEquals("", cleanedMailItem.fromEmail)
        assertEquals("", cleanedMailItem.to)
        assertNull(cleanedMailItem.message)
        assertEquals("Неизвестный", cleanedMailItem.getDisplayName())
        assertEquals("Без темы", cleanedMailItem.getDisplaySubject())
    }

    /**
     * REGRESSION TEST: cleanMailItem safely handles backend JSON with missing or null created_at or folder
     * without throwing NullPointerException during synthetic copy().
     */
    @Test
    fun testCleanMailItemHandlesNullCreatedAtInJsonGracefully() {
        val jsonMissingCreatedAt = """
            {
                "id": 100,
                "subject": "Тест",
                "created_at": null,
                "folder": null
            }
        """.trimIndent()
        val parsedMail = gson.fromJson(jsonMissingCreatedAt, MailItem::class.java)

        val cleaned = CloudflareUtils.cleanMailItem(parsedMail, defaultFolder = "inbox")
        assertNotNull(cleaned)
        assertEquals(100L, cleaned.id)
        assertEquals("Тест", cleaned.subject)
        assertEquals("", cleaned.createdAt)
        assertEquals("inbox", cleaned.folder)
    }

    /**
     * REGRESSION TEST: MailRepository, AuthRepository, SettingsRepository, and SupportRepository
     * default constructors must safely instantiate without NPE or illegal cast even when XyecocApp.instance is uninitialized.
     */
    @Test
    fun testAllRepositoriesDefaultConstructorsSafeWhenAppNotInitialized() {
        val mailRepo = MailRepository()
        assertNotNull(mailRepo)

        val authRepo = AuthRepository()
        assertNotNull(authRepo)

        val settingsRepo = SettingsRepository()
        assertNotNull(settingsRepo)

        val supportRepo = SupportRepository()
        assertNotNull(supportRepo)
    }

    /**
     * REGRESSION TEST: MailRepository.fetchMails returns de-obfuscated MailItems in memory
     * so background notification handlers (MailSyncWorker, MailAlarmReceiver) never leak
     * [email protected] or Cloudflare tokens into system notifications.
     */
    @Test
    fun testFetchMailsReturnsCleanedMailsInMemory() = runTest {
        val mockDb = mockk<AppDatabase>(relaxed = true)
        val mockMailDao = mockk<MailDao>(relaxed = true)
        val mockFolderDao = mockk<FolderDao>(relaxed = true)
        val mockTagDao = mockk<TagDao>(relaxed = true)
        val mockApi = mockk<ApiService>(relaxed = true)
        val mockPrefs = mockk<com.xyecoc.mail.util.SecurePrefs>(relaxed = true)
        val mockSocketManager = mockk<SocketManager>(relaxed = true)

        every { mockDb.transactionExecutor } returns Dispatchers.Unconfined.asExecutor()
        every { mockDb.mailDao() } returns mockMailDao
        every { mockDb.folderDao() } returns mockFolderDao
        every { mockDb.tagDao() } returns mockTagDao
        every { mockPrefs.getToken() } returns "test_token"

        val dirtyEmail = "alert@protected.com"
        val dirtyHex = encodeEmail(dirtyEmail, 0x4f)
        val rawMail = MailItem(
            id = 201L,
            subject = "Тест: /cdn-cgi/l/email-protection#$dirtyHex",
            snippet = "Резерв: [email protected] контакт",
            sender = "/cdn-cgi/l/email-protection#$dirtyHex",
            fromName = "Администратор <span data-cfemail=\"$dirtyHex\">[email protected]</span>",
            fromEmail = dirtyHex,
            to = "user@xyecoc.com, /cdn-cgi/l/email-protection#$dirtyHex",
            createdAt = "2026-10-16T04:00:00Z"
        )

        val dirtyApiResponse = ApiResponse<Any>(
            status = 1,
            mails = listOf(rawMail)
        )
        coEvery { mockApi.request<Any>(any(), any(), any()) } returns dirtyApiResponse

        val mailRepo = MailRepository(
            api = mockApi,
            socketManager = mockSocketManager,
            db = mockDb,
            prefs = mockPrefs
        )

        val response = mailRepo.fetchMails(folder = "inbox", page = 1)

        assertNotNull("Response mails must not be null", response.mails)
        assertEquals(1, response.mails!!.size)
        val cleaned = response.mails!!.first()

        assertEquals("Тест: $dirtyEmail", cleaned.subject)
        assertEquals("Резерв: контакт", cleaned.snippet)
        assertEquals(dirtyEmail, cleaned.sender)
        assertEquals("Администратор $dirtyEmail", cleaned.fromName)
        assertEquals(dirtyEmail, cleaned.fromEmail)
        assertEquals("user@xyecoc.com, $dirtyEmail", cleaned.to)
        assertFalse("Memory mail snippet must not contain [email protected]", cleaned.snippet.contains("[email protected]"))
        assertFalse("Memory mail subject must not contain email-protection", cleaned.subject.contains("email-protection"))
    }

    /**
     * Challenge 2: Strings with mixed plain text, multiple email addresses,
     * and combinations of formats in cleanMailItem and cleanMailDetails.
     */
    @Test
    fun testMixedPlainTextWithMultipleEmailAddresses() {
        val email1 = "alice@corp.com"
        val hex1 = encodeEmail(email1, 0x1a)
        val email2 = "bob@partner.org"
        val hex2 = encodeEmail(email2, 0x3f)
        val plainEmail = "carol@external.net"

        val mixedTo = "$plainEmail, /cdn-cgi/l/email-protection#$hex1, <span class=\"__cf_email__\" data-cfemail=\"$hex2\">[email&#160;protected]</span>"
        val cleanedTo = CloudflareUtils.cleanText(mixedTo)

        assertTrue("Must contain plain email $plainEmail", cleanedTo.contains(plainEmail))
        assertTrue("Must contain decoded email $email1", cleanedTo.contains(email1))
        assertTrue("Must contain decoded email $email2", cleanedTo.contains(email2))
        assertFalse("Must not contain email-protection URL", cleanedTo.contains("email-protection"))
        assertFalse("Must not contain data-cfemail tag", cleanedTo.contains("data-cfemail"))
        assertFalse("Must not contain placeholder", cleanedTo.contains("[email"))

        val mixedSnippet = "Уведомление: отправлено на $plainEmail и /cdn-cgi/l/email-protection#$hex1. Резерв: [email protected]."
        val cleanedSnippet = CloudflareUtils.cleanText(mixedSnippet)

        assertTrue(cleanedSnippet.contains(plainEmail))
        assertTrue(cleanedSnippet.contains(email1))
        assertFalse(cleanedSnippet.contains("[email protected]"))
        assertFalse(cleanedSnippet.contains("email-protection"))

        // Inside MailDetails
        val details = MailDetails(
            id = 55L,
            to = mixedTo,
            snippet = mixedSnippet,
            subject = "Re: Вопрос от $plainEmail и /cdn-cgi/l/email-protection#$hex1"
        )
        val cleanedDetails = CloudflareUtils.cleanMailDetails(details)
        assertTrue(cleanedDetails.to!!.contains(email1))
        assertTrue(cleanedDetails.to!!.contains(email2))
        assertTrue(cleanedDetails.to!!.contains(plainEmail))
        assertTrue(cleanedDetails.subject!!.contains(email1))
        assertTrue(cleanedDetails.subject!!.contains(plainEmail))
    }

    /**
     * Challenge 3: Cyrillic sender names and internationalized emails with obfuscated emails.
     * Verifies that Cyrillic characters are never stripped, corrupted, or mangled.
     */
    @Test
    fun testCyrillicSenderNamesWithObfuscatedEmails() {
        val asciiEmail = "support@xyecoc.com"
        val asciiHex = encodeEmail(asciiEmail, 0x55)

        val cyrillicEmail = "поддержка@домен.рф"
        val cyrillicHex = encodeEmail(cyrillicEmail, 0x7a)

        // 1. Cyrillic name with span-obfuscated email
        val fromName1 = "Алексей Смирнов <span class=\"__cf_email__\" data-cfemail=\"$asciiHex\">[email protected]</span>"
        val cleanedFromName1 = CloudflareUtils.cleanText(fromName1)
        assertEquals("Алексей Смирнов $asciiEmail", cleanedFromName1)

        // 2. Cyrillic company name with URL-obfuscated email
        val fromName2 = "ООО \"Технологии Будущего\" </cdn-cgi/l/email-protection#$asciiHex>"
        val cleanedFromName2 = CloudflareUtils.cleanText(fromName2)
        assertEquals("ООО \"Технологии Будущего\" <$asciiEmail>", cleanedFromName2)

        // 3. Cyrillic name with Cyrillic obfuscated email (IDN / UTF-8 multi-byte)
        val fromName3 = "Служба Заботы <span data-cfemail=\"$cyrillicHex\">[email&#160;protected]</span>"
        val cleanedFromName3 = CloudflareUtils.cleanText(fromName3)
        assertEquals("Служба Заботы $cyrillicEmail", cleanedFromName3)

        // 4. MailItem integration with Cyrillic sender and subject
        val mail = MailItem(
            id = 77L,
            subject = "Отчёт для ООО \"Вектор\" (/cdn-cgi/l/email-protection#$asciiHex)",
            fromName = fromName1,
            fromEmail = asciiHex,
            sender = "/cdn-cgi/l/email-protection#$cyrillicHex",
            snippet = "Здравствуйте, Алексей! Ваш заказ передан в отдел доставки."
        )
        val cleanedMail = CloudflareUtils.cleanMailItem(mail)
        assertEquals("Отчёт для ООО \"Вектор\" ($asciiEmail)", cleanedMail.subject)
        assertEquals("Алексей Смирнов $asciiEmail", cleanedMail.fromName)
        assertEquals(asciiEmail, cleanedMail.fromEmail)
        assertEquals(cyrillicEmail, cleanedMail.sender)
        assertEquals("Здравствуйте, Алексей! Ваш заказ передан в отдел доставки.", cleanedMail.snippet)
        assertEquals("Алексей Смирнов $asciiEmail", cleanedMail.getDisplayName())
    }

    /**
     * Challenge 4: Verify that MailRepository cannot accidentally insert
     * un-deobfuscated emails when receiving dirty socket updates.
     */
    @Test
    fun testMailRepositoryRejectsDirtySocketUpdates() = runTest {
        val mockDb = mockk<AppDatabase>(relaxed = true)
        val mockMailDao = mockk<MailDao>(relaxed = true)
        val mockFolderDao = mockk<FolderDao>(relaxed = true)
        val mockTagDao = mockk<TagDao>(relaxed = true)
        val mockApi = mockk<ApiService>(relaxed = true)
        val mockSocketManager = mockk<SocketManager>(relaxed = true)

        every { mockDb.mailDao() } returns mockMailDao
        every { mockDb.folderDao() } returns mockFolderDao
        every { mockDb.tagDao() } returns mockTagDao

        val mockPrefs = mockk<com.xyecoc.mail.util.SecurePrefs>(relaxed = true)
        val mailRepo = MailRepository(
            api = mockApi,
            socketManager = mockSocketManager,
            db = mockDb,
            prefs = mockPrefs
        )

        val dirtyEmail = "dirty@attacker.com"
        val dirtyHex = encodeEmail(dirtyEmail, 0x4d)

        val rawDirtyMails = listOf(
            MailItem(
                id = 101L,
                subject = "Обновление: /cdn-cgi/l/email-protection#$dirtyHex",
                snippet = "Срочно перейдите по ссылке [email protected]",
                sender = "/cdn-cgi/l/email-protection#$dirtyHex",
                fromName = "Взломщик <span data-cfemail=\"$dirtyHex\">[email protected]</span>",
                fromEmail = dirtyHex,
                to = "victim@xyecoc.com, /cdn-cgi/l/email-protection#$dirtyHex",
                message = "<p>Пишите на <a href=\"/cdn-cgi/l/email-protection#$dirtyHex\">[email protected]</a></p>",
                folder = "spam" // Should be forced to "inbox" on socket update
            )
        )

        val dirtySocketResponse = ApiResponse<Any>(
            status = 1,
            mails = rawDirtyMails
        )

        val insertedMailsSlot = slot<List<MailItem>>()
        coEvery { mockMailDao.insertMails(capture(insertedMailsSlot)) } just Runs

        mailRepo.applySocketUpdate(dirtySocketResponse)

        coVerify(exactly = 1) { mockMailDao.insertMails(any()) }
        assertTrue("Must have captured inserted mails", insertedMailsSlot.isCaptured)

        val insertedMails = insertedMailsSlot.captured
        assertEquals(1, insertedMails.size)
        val inserted = insertedMails.first()

        assertEquals("Обновление: $dirtyEmail", inserted.subject)
        assertEquals("Срочно перейдите по ссылке", inserted.snippet)
        assertEquals(dirtyEmail, inserted.sender)
        assertEquals("Взломщик $dirtyEmail", inserted.fromName)
        assertEquals(dirtyEmail, inserted.fromEmail)
        assertEquals("victim@xyecoc.com, $dirtyEmail", inserted.to)
        assertEquals("inbox", inserted.folder)
        assertTrue(inserted.message!!.contains("href=\"mailto:$dirtyEmail\""))
        assertFalse(inserted.message!!.contains("email-protection"))
        assertFalse(inserted.message!!.contains("[email protected]"))
        assertFalse(inserted.fromName.contains("data-cfemail"))
    }

    /**
     * Challenge 5: Verify ReaderScreen quote generation does not crash on empty/null sender
     * fields and generates valid, well-formed HTML.
     */
    @Test
    fun testReaderScreenQuoteGenerationWithNullAndEmptyFields() {
        val testCases = listOf(
            // 1. All fields null
            MailDetails(id = 1L, fromEmail = null, fromName = null, sender = null, to = null, subject = null, createdAt = null),
            // 2. All fields empty
            MailDetails(id = 2L, fromEmail = "", fromName = "", sender = "", to = "", subject = "", createdAt = ""),
            // 3. Obfuscated sender and Cyrillic name
            MailDetails(
                id = 3L,
                fromEmail = encodeEmail("sender@test.com", 0x33),
                fromName = "Сергей <span data-cfemail=\"${encodeEmail("sender@test.com", 0x33)}\">[email protected]</span>",
                to = "user@xyecoc.com",
                subject = "Вопрос по заказу",
                createdAt = "2026-10-15T14:30:00.000Z"
            ),
            // 4. Special characters in sender and subject (< > & ")
            MailDetails(
                id = 4L,
                fromEmail = "valid@test.com",
                fromName = "Команда <Разработки> & QA",
                to = "client@xyecoc.com",
                subject = "Re: Запрос #100 <Важно!>",
                createdAt = "2026-10-15T10:00:00"
            )
        )

        for ((index, details) in testCases.withIndex()) {
            val htmlContent = if (index % 2 == 0) "" else "<p>Исходное сообщение с <a href=\"/cdn-cgi/l/email-protection#${encodeEmail("link@test.com", 0x22)}\">ссылкой</a></p>"

            // Replicate the exact logic from ReaderScreen.kt:72-83
            val cleanSenderEmail = CloudflareUtils.cleanText(details.fromEmail ?: "")
            val cleanSenderName = details.getDisplayName()
            val cleanTo = CloudflareUtils.cleanText(details.to ?: "")
            val cleanSub = details.getDisplaySubject()
            val replySubject = if (cleanSub.startsWith("Re:", ignoreCase = true)) cleanSub else "Re: " + cleanSub

            val quote = "<br><br><blockquote style=\"margin-left: 10px; padding-left: 10px; border-left: 3px solid #ccc; color: #555;\">" +
                    "<b>От:</b> " + cleanSenderName + " &lt;" + cleanSenderEmail + "&gt;<br>" +
                    "<b>Кому:</b> " + cleanTo + "<br>" +
                    "<b>Дата:</b> " + DateUtils.formatDate(details.createdAt ?: "") + "<br>" +
                    "<b>Тема:</b> " + cleanSub + "<br><br>" +
                    CloudflareUtils.cleanHtml(htmlContent) + "</blockquote>"

            // Assertions for stability and validity
            assertNotNull("Quote must not be null for case $index", quote)
            assertTrue("Quote must start with <br><br><blockquote", quote.startsWith("<br><br><blockquote"))
            assertTrue("Quote must end with </blockquote>", quote.endsWith("</blockquote>"))
            assertTrue("Quote must contain От:", quote.contains("<b>От:</b>"))
            assertTrue("Quote must contain Кому:", quote.contains("<b>Кому:</b>"))
            assertTrue("Quote must contain Дата:", quote.contains("<b>Дата:</b>"))
            assertTrue("Quote must contain Тема:", quote.contains("<b>Тема:</b>"))
            assertTrue("Quote must have &lt; and &gt; around sender email", quote.contains("&lt;") && quote.contains("&gt;"))
            assertFalse("Quote must not contain un-decoded email-protection", quote.contains("email-protection"))
            assertFalse("Quote must not contain [email protected]", quote.contains("[email protected]"))
            assertTrue("Reply subject must start with Re:", replySubject.startsWith("Re:"))

            // If subject already had Re:, verify no double "Re: Re:"
            if (details.subject?.startsWith("Re:", ignoreCase = true) == true) {
                assertFalse("Must not produce double Re: Re:", replySubject.startsWith("Re: Re:"))
            }
        }
    }
}
