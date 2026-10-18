package com.xyecoc.mail.util

import com.xyecoc.mail.data.model.MailDetails
import com.xyecoc.mail.data.model.MailItem
import com.xyecoc.mail.data.model.MailPreview
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudflareUtilsUnitTest {

    /**
     * Helper to encode an email into a Cloudflare 1-byte XOR hex string.
     */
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

    @Test
    fun testStandardHexDecoding() {
        val email = "support@cloudflare.com"
        // Key 0x2a: official Cloudflare documentation test vector
        val hex2a = "2a595f5a5a45585e6a4946455f4e4c464b584f04494547"
        val decoded2a = CloudflareUtils.decodeEmail(hex2a)
        assertEquals(email, decoded2a)

        // Multiple XOR keys (0x00, 0x12, 0x7f, 0xaa, 0xff)
        val keys = listOf(0x00, 0x12, 0x7f, 0xaa, 0xff)
        for (key in keys) {
            val generatedHex = encodeEmail(email, key)
            val decoded = CloudflareUtils.decodeEmail(generatedHex)
            assertEquals("Failed for key 0x${Integer.toHexString(key)}", email, decoded)
        }

        // Leading '#' prefix
        val withHash = "#$hex2a"
        assertEquals(email, CloudflareUtils.decodeEmail(withHash))

        // Uppercase hex
        val uppercaseHex = hex2a.uppercase()
        assertEquals(email, CloudflareUtils.decodeEmail(uppercaseHex))
    }

    @Test
    fun testUtf8CyrillicEmailDecoding() {
        val cyrillicEmails = listOf(
            "тест@домен.рф",
            "инфо@компания.москва",
            "пользователь@почта.рус",
            "admin@сайт.онлайн"
        )
        val testKeys = listOf(0x2b, 0x42, 0x77, 0xdb)

        for (email in cyrillicEmails) {
            for (key in testKeys) {
                val hex = encodeEmail(email, key)
                val decoded = CloudflareUtils.decodeEmail(hex)
                assertNotNull("Failed to decode Cyrillic email $email with key $key", decoded)
                assertEquals("Cyrillic email corrupted for key 0x${Integer.toHexString(key)}", email, decoded)
            }
        }
    }

    @Test
    fun testCorruptedHexHandledGracefully() {
        // Null, empty, blank
        assertNull(CloudflareUtils.decodeEmail(null))
        assertNull(CloudflareUtils.decodeEmail(""))
        assertNull(CloudflareUtils.decodeEmail("   "))

        // Odd length hex
        assertNull(CloudflareUtils.decodeEmail("123"))
        assertNull(CloudflareUtils.decodeEmail("2a595f5a5a45585e6a4946455f4e4c464b584f0449454"))

        // Too short (< 4 chars)
        assertNull(CloudflareUtils.decodeEmail("1"))
        assertNull(CloudflareUtils.decodeEmail("12"))
        assertNull(CloudflareUtils.decodeEmail("#"))

        // Malformed non-hex
        assertNull(CloudflareUtils.decodeEmail("2azz5f"))
        assertNull(CloudflareUtils.decodeEmail("invalid-hex-string"))

        // Valid hex but decodes to non-email string (no '@')
        val notEmail = "Hello World"
        val notEmailHex = encodeEmail(notEmail, 0x33)
        assertNull(CloudflareUtils.decodeEmail(notEmailHex))

        // Valid hex but missing domain dot (e.g., user@localhost)
        val noDotEmail = "user@localhost"
        val noDotHex = encodeEmail(noDotEmail, 0x44)
        assertNull(CloudflareUtils.decodeEmail(noDotHex))

        // Control characters / CRLF header injection attempt
        val injection = "user@domain.com\r\nBcc: victim@domain.com"
        val injectionHex = encodeEmail(injection, 0x11)
        assertNull(CloudflareUtils.decodeEmail(injectionHex))
    }

    @Test
    fun testAnchorTagReplacementPreservesCustomTextAndAttributes() {
        val email = "support@xyecoc.com"
        val hex = encodeEmail(email, 0x37)

        // 1. Anchor with href="...email-protection#HEX", custom Russian inner text, class and style attributes
        val inputHtml = """
            <div class="content">
                <a class="btn primary" id="support-btn" style="color: blue; font-weight: bold;" href="/cdn-cgi/l/email-protection#$hex">Напишите нам</a>
            </div>
        """.trimIndent()

        val cleaned = CloudflareUtils.cleanHtml(inputHtml)

        assertTrue("Cleaned HTML should contain mailto:$email", cleaned.contains("href=\"mailto:$email\""))
        assertTrue("Custom link text 'Напишите нам' must be preserved", cleaned.contains(">Напишите нам</a>"))
        assertTrue("Class attribute must be preserved", cleaned.contains("class=\"btn primary\""))
        assertTrue("Id attribute must be preserved", cleaned.contains("id=\"support-btn\""))
        assertTrue("Style attribute must be preserved", cleaned.contains("style=\"color: blue; font-weight: bold;\""))
        assertFalse("Must not contain email-protection URL", cleaned.contains("email-protection"))

        // 2. Anchor with data-cfemail="HEX", custom text, and attributes
        val inputDataCfemail = """
            <p>
                <a data-cfemail="$hex" class="help-link" href="#" style="text-decoration: underline;">Служба поддержки</a>
            </p>
        """.trimIndent()

        val cleanedData = CloudflareUtils.cleanHtml(inputDataCfemail)
        assertTrue(cleanedData.contains("href=\"mailto:$email\""))
        assertTrue(cleanedData.contains(">Служба поддержки</a>"))
        assertTrue(cleanedData.contains("class=\"help-link\""))
        assertTrue(cleanedData.contains("style=\"text-decoration: underline;\""))

        // 3. Anchor containing nested image/icon
        val inputWithImg = """
            <a href="/cdn-cgi/l/email-protection#$hex" class="icon-link"><img src="mail.png" alt="Email"/> Support Team</a>
        """.trimIndent()
        val cleanedWithImg = CloudflareUtils.cleanHtml(inputWithImg)
        assertTrue(cleanedWithImg.contains("href=\"mailto:$email\""))
        assertTrue(cleanedWithImg.contains("<img src=\"mail.png\" alt=\"Email\"/> Support Team</a>"))
    }

    @Test
    fun testAnchorTagReplacementWithPlaceholders() {
        val email = "contact@xyecoc.com"
        val hex = encodeEmail(email, 0x5a)

        // Placeholder [email&#160;protected]
        val htmlNbsp = """<a href="/cdn-cgi/l/email-protection#$hex">[email&#160;protected]</a>"""
        val cleanedNbsp = CloudflareUtils.cleanHtml(htmlNbsp)
        assertEquals("""<a href="mailto:$email">$email</a>""", cleanedNbsp)

        // Placeholder [email protected]
        val htmlPlain = """<a href="https://xyecoc.com/cdn-cgi/l/email-protection#$hex">[email protected]</a>"""
        val cleanedPlain = CloudflareUtils.cleanHtml(htmlPlain)
        assertEquals("""<a href="mailto:$email">$email</a>""", cleanedPlain)

        // Anchor with data-cfemail and placeholder inner text
        val htmlData = """<a class="cf_email" data-cfemail="$hex" href="/cdn-cgi/l/email-protection">[email&nbsp;protected]</a>"""
        val cleanedData = CloudflareUtils.cleanHtml(htmlData)
        assertTrue(cleanedData.contains("href=\"mailto:$email\""))
        assertTrue(cleanedData.contains(">$email</a>"))
        assertTrue(cleanedData.contains("class=\"cf_email\""))
    }

    @Test
    fun testSpanTagReplacement() {
        val email = "info@xyecoc.com"
        val hex = encodeEmail(email, 0x48)

        val inputSpan = """<span class="__cf_email__" data-cfemail="$hex">[email&#160;protected]</span>"""
        val cleanedSpan = CloudflareUtils.cleanHtml(inputSpan)
        assertEquals("""<a href="mailto:$email">$email</a>""", cleanedSpan)

        // Cyrillic email inside span
        val cyrillicEmail = "поддержка@домен.рф"
        val cyrillicHex = encodeEmail(cyrillicEmail, 0x62)
        val inputCyrillic = """<span class="__cf_email__" data-cfemail="$cyrillicHex">[email protected]</span>"""
        val cleanedCyrillic = CloudflareUtils.cleanHtml(inputCyrillic)
        assertEquals("""<a href="mailto:$cyrillicEmail">$cyrillicEmail</a>""", cleanedCyrillic)
    }

    @Test
    fun testScriptTagRemoval() {
        val email = "dev@xyecoc.com"
        val hex = encodeEmail(email, 0x19)

        val inputHtml = """
            <html>
            <head><title>Test</title></head>
            <body>
                <p>Contact: <span class="__cf_email__" data-cfemail="$hex">[email protected]</span></p>
                <script data-cfasync="false" src="/cdn-cgi/scripts/5c5dd728/cloudflare-static/email-decode.min.js"></script>
                <script src="https://ajax.cloudflare.com/cdn-cgi/scripts/email-protection.min.js"></script>
            </body>
            </html>
        """.trimIndent()

        val cleaned = CloudflareUtils.cleanHtml(inputHtml)
        assertFalse("email-decode.min.js script tag must be removed", cleaned.contains("email-decode.min.js"))
        assertFalse("email-protection.min.js script tag must be removed", cleaned.contains("email-protection.min.js"))
        assertFalse("Script tags must not remain", cleaned.contains("<script"))
        assertTrue("Email link must be present", cleaned.contains("href=\"mailto:$email\""))
        assertTrue("Surrounding body tag must remain", cleaned.contains("<body>") && cleaned.contains("</body>"))
    }

    @Test
    fun testUnlinkedPlaceholderRemoval() {
        // Raw placeholder without hex should be stripped cleanly without leaving double spaces
        val input = "<p>Please contact [email protected] for technical support.</p>"
        val cleaned = CloudflareUtils.cleanHtml(input)
        assertEquals("<p>Please contact for technical support.</p>", cleaned)

        val inputNbsp = "<p>Support: [email&#160;protected]</p>"
        val cleanedNbsp = CloudflareUtils.cleanHtml(inputNbsp)
        assertEquals("<p>Support:</p>", cleanedNbsp)

        val inputAlone = "[email protected]"
        val cleanedAlone = CloudflareUtils.cleanHtml(inputAlone)
        assertEquals("", cleanedAlone)
    }

    @Test
    fun testPlainTextCleanTextHeaders() {
        val email1 = "alice@xyecoc.com"
        val hex1 = encodeEmail(email1, 0x7c)
        val email2 = "bob@xyecoc.com"
        val hex2 = encodeEmail(email2, 0x51)

        // 1. Direct hex string in fromEmail
        assertEquals(email1, CloudflareUtils.cleanText(hex1))
        assertEquals(email1, CloudflareUtils.cleanText("#$hex1"))

        // 2. Standalone URL in fromEmail
        assertEquals(email1, CloudflareUtils.cleanText("/cdn-cgi/l/email-protection#$hex1"))
        assertEquals(email1, CloudflareUtils.cleanText("https://xyecoc.com/cdn-cgi/l/email-protection#$hex1"))

        // 3. Normal email address preserved unchanged
        assertEquals("normal@xyecoc.com", CloudflareUtils.cleanText("normal@xyecoc.com"))

        // 4. Multiple emails in 'to' header with comma separation
        val toHeader = "admin@xyecoc.com, /cdn-cgi/l/email-protection#$hex1, /cdn-cgi/l/email-protection#$hex2"
        val cleanedTo = CloudflareUtils.cleanText(toHeader)
        assertEquals("admin@xyecoc.com, $email1, $email2", cleanedTo)

        // 5. Embedded tag in 'fromName'
        val fromName = "John Doe <span class=\"__cf_email__\" data-cfemail=\"$hex1\">[email protected]</span>"
        val cleanedFromName = CloudflareUtils.cleanText(fromName)
        assertEquals("John Doe $email1", cleanedFromName)

        // 6. Snippet containing obfuscation and plain text
        val snippet = "Здравствуйте, пожалуйста ответьте на /cdn-cgi/l/email-protection#$hex1 для продолжения."
        val cleanedSnippet = CloudflareUtils.cleanText(snippet)
        assertEquals("Здравствуйте, пожалуйста ответьте на $email1 для продолжения.", cleanedSnippet)

        // 7. Snippet with unlinked placeholder
        val rawSnippet = "Пишите нам на [email protected] в любое время."
        val cleanedRawSnippet = CloudflareUtils.cleanText(rawSnippet)
        assertEquals("Пишите нам на в любое время.", cleanedRawSnippet)

        // 8. Null and blank handling
        assertEquals("", CloudflareUtils.cleanText(null))
        assertEquals("", CloudflareUtils.cleanText(""))
        assertEquals("", CloudflareUtils.cleanText("   "))
    }

    @Test
    fun testCleanMailItem() {
        val email = "client@xyecoc.com"
        val hex = encodeEmail(email, 0x24)

        val mail = MailItem(
            id = 42L,
            subject = "Важный вопрос: /cdn-cgi/l/email-protection#$hex",
            snippet = "Напишите на [email protected] или позвоните",
            sender = "/cdn-cgi/l/email-protection#$hex",
            fromName = "Support Team <span data-cfemail=\"$hex\">[email protected]</span>",
            fromEmail = hex,
            to = "info@xyecoc.com, /cdn-cgi/l/email-protection#$hex",
            message = "<p>Здравствуйте! Нажмите <a href=\"/cdn-cgi/l/email-protection#$hex\">Написать</a></p>"
        )

        val cleaned = CloudflareUtils.cleanMailItem(mail)

        assertEquals(42L, cleaned.id)
        assertEquals("Важный вопрос: $email", cleaned.subject)
        assertEquals("Напишите на или позвоните", cleaned.snippet)
        assertEquals(email, cleaned.sender)
        assertEquals("Support Team $email", cleaned.fromName)
        assertEquals(email, cleaned.fromEmail)
        assertEquals("info@xyecoc.com, $email", cleaned.to)
        assertTrue(cleaned.message!!.contains("href=\"mailto:$email\""))
        assertTrue(cleaned.message!!.contains(">Написать</a>"))
        assertFalse(cleaned.message!!.contains("email-protection"))
    }

    @Test
    fun testCleanMailDetails() {
        val email = "partner@xyecoc.com"
        val hex = encodeEmail(email, 0x67)

        val details = MailDetails(
            id = 100L,
            subject = "Тема: #$hex",
            snippet = "Текст сообщения [email&#160;protected]",
            sender = "/cdn-cgi/l/email-protection#$hex",
            fromName = "Партнер",
            fromEmail = hex,
            to = "/cdn-cgi/l/email-protection#$hex",
            message = "<div>Связь: <span class=\"__cf_email__\" data-cfemail=\"$hex\">[email&#160;protected]</span></div>"
        )

        val cleaned = CloudflareUtils.cleanMailDetails(details)

        assertEquals(100L, cleaned.id)
        assertEquals("Тема: $email", cleaned.subject)
        assertEquals("Текст сообщения", cleaned.snippet)
        assertEquals(email, cleaned.sender)
        assertEquals("Партнер", cleaned.fromName)
        assertEquals(email, cleaned.fromEmail)
        assertEquals(email, cleaned.to)
        assertEquals("<div>Связь: <a href=\"mailto:$email\">$email</a></div>", cleaned.message)

        // Null fields in MailDetails handled safely
        val nullDetails = MailDetails(id = 101L)
        val cleanedNull = CloudflareUtils.cleanMailDetails(nullDetails)
        assertEquals(101L, cleanedNull.id)
        assertNull(cleanedNull.subject)
        assertNull(cleanedNull.snippet)
        assertNull(cleanedNull.fromEmail)
        assertNull(cleanedNull.message)
    }

    @Test
    fun testCleanMailPreview() {
        val email = "preview@xyecoc.com"
        val hex = encodeEmail(email, 0x1e)

        val preview = MailPreview(
            id = 55L,
            subject = "Preview /cdn-cgi/l/email-protection#$hex",
            snippet = "Snippet [email protected]",
            sender = hex,
            fromName = "Sender",
            fromEmail = "/cdn-cgi/l/email-protection#$hex",
            to = "recipient@xyecoc.com"
        )

        val cleaned = CloudflareUtils.cleanMailPreview(preview)

        assertEquals("Preview $email", cleaned.subject)
        assertEquals("Snippet", cleaned.snippet)
        assertEquals(email, cleaned.sender)
        assertEquals("Sender", cleaned.fromName)
        assertEquals(email, cleaned.fromEmail)
        assertEquals("recipient@xyecoc.com", cleaned.to)
    }

    @Test
    fun testExtractAndDecodeEmail() {
        val email = "help@xyecoc.com"
        val hex = encodeEmail(email, 0x4f)

        assertEquals(email, CloudflareUtils.extractAndDecodeEmail("/cdn-cgi/l/email-protection#$hex"))
        assertEquals(email, CloudflareUtils.extractAndDecodeEmail("https://xyecoc.com/cdn-cgi/l/email-protection#$hex"))
        assertEquals(email, CloudflareUtils.extractAndDecodeEmail("mailto:/cdn-cgi/l/email-protection#$hex"))
        assertEquals(email, CloudflareUtils.extractAndDecodeEmail("email-protection#$hex"))

        assertNull(CloudflareUtils.extractAndDecodeEmail(null))
        assertNull(CloudflareUtils.extractAndDecodeEmail(""))
        assertNull(CloudflareUtils.extractAndDecodeEmail("https://xyecoc.com/about"))
        assertNull(CloudflareUtils.extractAndDecodeEmail("email-protection#invalid"))
    }

    @Test
    fun testMaskedEmailPlaceholderInTagDecodesToFullEmail() {
        val email = "fiks@xyecoc.com"
        val hex = encodeEmail(email, 0x3d)

        // 1. Span with data-cfemail and masked inner text "f**s@xyecoc.com"
        val spanHtml = """<span class="__cf_email__" data-cfemail="$hex">f**s@xyecoc.com</span>"""
        assertEquals(email, CloudflareUtils.cleanText(spanHtml))
        assertEquals("""<a href="mailto:$email">$email</a>""", CloudflareUtils.cleanHtml(spanHtml))

        // 2. Anchor with href="...email-protection#HEX" and masked inner text "f****s@xyecoc.com"
        val aHrefHtml = """<a href="/cdn-cgi/l/email-protection#$hex">f****s@xyecoc.com</a>"""
        assertEquals(email, CloudflareUtils.cleanText(aHrefHtml))
        assertEquals("""<a href="mailto:$email">$email</a>""", CloudflareUtils.cleanHtml(aHrefHtml))

        // 3. Anchor with data-cfemail and masked inner text
        val aDataHtml = """<a data-cfemail="$hex">f**s@xyecoc.com</a>"""
        assertEquals(email, CloudflareUtils.cleanText(aDataHtml))
        assertEquals("""<a href="mailto:$email">$email</a>""", CloudflareUtils.cleanHtml(aDataHtml))

        // 4. Div / generic tag with data-cfemail and masked inner text
        val divHtml = """<div class="__cf_email__" data-cfemail="$hex">f**s@xyecoc.com</div>"""
        assertEquals(email, CloudflareUtils.cleanText(divHtml))
        assertEquals("""<a href="mailto:$email">$email</a>""", CloudflareUtils.cleanHtml(divHtml))

        // 5. Preserves legitimate custom button text while decoding href
        val buttonHtml = """<a href="/cdn-cgi/l/email-protection#$hex" class="btn">Напишите нам</a>"""
        val cleanedButton = CloudflareUtils.cleanHtml(buttonHtml)
        assertTrue(cleanedButton.contains("href=\"mailto:$email\""))
        assertTrue(cleanedButton.contains(">Напишите нам</a>"))
    }

    @Test
    fun testMatchesMaskedAndUnmaskText() {
        val realEmail = "fiks@xyecoc.com"

        // Masked patterns matching fiks@xyecoc.com
        assertTrue(CloudflareUtils.matchesMasked("f**s@xyecoc.com", realEmail))
        assertTrue(CloudflareUtils.matchesMasked("f****s@xyecoc.com", realEmail))
        assertTrue(CloudflareUtils.matchesMasked("f*s@xyecoc.com", realEmail))
        assertTrue(CloudflareUtils.matchesMasked("***@xyecoc.com", realEmail))
        assertTrue(CloudflareUtils.matchesMasked("f**s", "fiks"))

        // Non-matching
        assertFalse(CloudflareUtils.matchesMasked("other@xyecoc.com", realEmail))
        assertFalse(CloudflareUtils.matchesMasked("f**s@other.com", realEmail))
        assertFalse(CloudflareUtils.matchesMasked("a**z@xyecoc.com", realEmail))

        // unmaskText
        val textWithMasked = "Пожалуйста, подтвердите почту f**s@xyecoc.com в аккаунте."
        val unmasked = CloudflareUtils.unmaskText(textWithMasked, listOf(realEmail))
        assertEquals("Пожалуйста, подтвердите почту $realEmail в аккаунте.", unmasked)
    }

    @Test
    fun testExtractEmailFromJwt() {
        // Valid JWT with payload: {"email":"fiks@xyecoc.com","user_id":123}
        val header = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString("""{"alg":"HS256","typ":"JWT"}""".toByteArray())
        val payloadEmail = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString("""{"email":"fiks@xyecoc.com","user_id":123}""".toByteArray())
        val jwt1 = "$header.$payloadEmail.fake_signature"
        assertEquals("fiks@xyecoc.com", CloudflareUtils.extractEmailFromJwt(jwt1))

        // JWT with payload: {"username":"fiks"}
        val payloadUser = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString("""{"username":"fiks"}""".toByteArray())
        val jwt2 = "$header.$payloadUser.fake_signature"
        assertEquals("fiks@xyecoc.com", CloudflareUtils.extractEmailFromJwt(jwt2))

        // Invalid JWT
        assertNull(CloudflareUtils.extractEmailFromJwt(null))
        assertNull(CloudflareUtils.extractEmailFromJwt(""))
        assertNull(CloudflareUtils.extractEmailFromJwt("not.a.jwt"))
    }

    @Test
    fun testDisplayNamePrioritizesUnmaskedEmailOverMaskedName() {
        val mail = MailItem(
            id = 1L,
            fromName = "f**s@xyecoc.com",
            fromEmail = "fiks@xyecoc.com",
            sender = "f**s@xyecoc.com"
        )
        assertEquals("fiks@xyecoc.com", mail.getDisplayName())

        val preview = MailPreview(
            id = 2L,
            fromName = "f**s@xyecoc.com",
            fromEmail = "fiks@xyecoc.com"
        )
        assertEquals("fiks@xyecoc.com", preview.getDisplayName())

        val details = MailDetails(
            id = 3L,
            fromName = "f**s@xyecoc.com",
            fromEmail = "fiks@xyecoc.com"
        )
        assertEquals("fiks@xyecoc.com", details.getDisplayName())
    }

    @Test
    fun testCleanMailItemUnmasksFields() {
        val email = "fiks@xyecoc.com"
        val hex = encodeEmail(email, 0x1f)

        val item = MailItem(
            id = 10L,
            subject = "Тема для f**s@xyecoc.com",
            snippet = "Текст для f**s@xyecoc.com",
            fromName = "f**s@xyecoc.com",
            fromEmail = hex,
            sender = hex,
            to = "f**s@xyecoc.com"
        )

        val cleaned = CloudflareUtils.cleanMailItem(item)
        assertEquals(email, cleaned.fromEmail)
        assertEquals(email, cleaned.sender)
        assertEquals(email, cleaned.fromName)
        assertEquals(email, cleaned.to)
        assertEquals("Тема для $email", cleaned.subject)
        assertEquals("Текст для $email", cleaned.snippet)
    }
}
