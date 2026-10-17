package com.xyecoc.mail.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudflareUtilsAdversarialTest {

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

    // ==========================================
    // 1. decodeEmail: Odd-length, non-hex, truncated, single-char, null/empty
    // ==========================================

    @Test
    fun testDecodeEmailNullEmptyBlank() {
        assertNull(CloudflareUtils.decodeEmail(null))
        assertNull(CloudflareUtils.decodeEmail(""))
        assertNull(CloudflareUtils.decodeEmail("   "))
        assertNull(CloudflareUtils.decodeEmail("\t\n\r"))
    }

    @Test
    fun testDecodeEmailSingleCharAndTruncated() {
        assertNull(CloudflareUtils.decodeEmail("a"))
        assertNull(CloudflareUtils.decodeEmail("1"))
        assertNull(CloudflareUtils.decodeEmail("#"))
        assertNull(CloudflareUtils.decodeEmail("12"))
        assertNull(CloudflareUtils.decodeEmail("#12"))
        assertNull(CloudflareUtils.decodeEmail("###"))
    }

    @Test
    fun testDecodeEmailOddLength() {
        val validHex = "2a595f5a5a45585e6a4946455f4e4c464b584f04494547" // 48 chars
        val oddHex = validHex.substring(0, validHex.length - 1) // 47 chars
        assertNull("Odd length hex must return null", CloudflareUtils.decodeEmail(oddHex))
        assertNull(CloudflareUtils.decodeEmail("123"))
        assertNull(CloudflareUtils.decodeEmail("abcde"))
        assertNull(CloudflareUtils.decodeEmail("1234567"))
    }

    @Test
    fun testDecodeEmailNonHexCharacters() {
        assertNull(CloudflareUtils.decodeEmail("2azz5f"))
        assertNull(CloudflareUtils.decodeEmail("2a 595f5a5a45585e6a4946455f4e4c464b584f04494547"))
        assertNull(CloudflareUtils.decodeEmail("2a\u0000595f5a5a45585e6a4946455f4e4c464b584f04494547"))
        assertNull(CloudflareUtils.decodeEmail("2a-595f5a5a45585e6a4946455f4e4c464b584f04494547"))
        assertNull(CloudflareUtils.decodeEmail("2a+595f5a5a45585e6a4946455f4e4c464b584f04494547"))
        assertNull(CloudflareUtils.decodeEmail("!@#$%^&*()_+-="))
        assertNull(CloudflareUtils.decodeEmail("gg001122334455"))
    }

    // ==========================================
    // 2. decodeEmail: Binary non-UTF-8 bytes
    // ==========================================

    @Test
    fun testDecodeEmailBinaryNonUtf8Bytes() {
        // Construct hex strings that decode via XOR to invalid UTF-8 sequences
        val invalidStartByteHex = "00ff41424340646f6d61696e2e636f6d" // 0xFF, "ABC@domain.com"
        assertNull("Invalid UTF-8 start byte 0xFF must be rejected", CloudflareUtils.decodeEmail(invalidStartByteHex))

        val loneContinuationByteHex = "00806140646f6d61696e2e636f6d" // 0x80, "a@domain.com"
        assertNull("Lone continuation byte must be rejected", CloudflareUtils.decodeEmail(loneContinuationByteHex))

        val truncated2ByteHex = "00c240646f6d61696e2e636f6d" // 0xC2, "@domain.com"
        assertNull("Truncated 2-byte sequence must be rejected", CloudflareUtils.decodeEmail(truncated2ByteHex))

        val surrogateHex = "00eda08040646f6d61696e2e636f6d"
        assertNull("Surrogate code point must be rejected", CloudflareUtils.decodeEmail(surrogateHex))

        val overlongHex = "00c0af40646f6d61696e2e636f6d"
        assertNull("Overlong UTF-8 sequence must be rejected", CloudflareUtils.decodeEmail(overlongHex))
    }

    // ==========================================
    // 3. decodeEmail: Extreme lengths & stress
    // ==========================================

    @Test(timeout = 5000)
    fun testDecodeEmailExtremeLengths() {
        val longHex10k = "00" + "61".repeat(5000)
        assertNull("Long hex without '@' must return null quickly", CloudflareUtils.decodeEmail(longHex10k))

        val longHex100k = "00" + "61".repeat(50000)
        assertNull("100k hex without '@' must return null quickly", CloudflareUtils.decodeEmail(longHex100k))

        val longEmail = "user" + "a".repeat(5000) + "@domain.com"
        val encodedLongEmail = encodeEmail(longEmail, 0x55)
        val decodedLongEmail = CloudflareUtils.decodeEmail(encodedLongEmail)
        assertEquals("Extreme length email must decode correctly", longEmail, decodedLongEmail)
    }

    // ==========================================
    // 4. cleanHtml: Prompt's specific vector:
    // <a href="/cdn-cgi/l/email-protection#HEX" class="btn" style="color:red"><span>Text</span></a>
    // ==========================================

    @Test
    fun testCleanHtmlPromptSpecificVector() {
        val email = "support@cloudflare.com"
        val hex = encodeEmail(email, 0x2a)

        val input = """<a href="/cdn-cgi/l/email-protection#$hex" class="btn" style="color:red"><span>Text</span></a>"""
        val output = CloudflareUtils.cleanHtml(input)

        assertTrue("Must contain mailto:$email", output.contains("href=\"mailto:$email\""))
        assertTrue("Must preserve class=\"btn\"", output.contains("class=\"btn\""))
        assertTrue("Must preserve style=\"color:red\"", output.contains("style=\"color:red\""))
        assertTrue("Must preserve <span>Text</span>", output.contains("<span>Text</span>"))
        assertFalse("Must not contain email-protection", output.contains("email-protection"))
    }

    // ==========================================
    // 5. cleanHtml: Attributes with single quotes / double quotes
    // ==========================================

    @Test
    fun testCleanHtmlAttributesDoubleQuotes() {
        val email = "double@example.com"
        val hex = encodeEmail(email, 0x33)

        val inputA = """<a href="/cdn-cgi/l/email-protection#$hex" class="primary">Contact</a>"""
        val outputA = CloudflareUtils.cleanHtml(inputA)
        assertTrue(outputA.contains("href=\"mailto:$email\""))
        assertTrue(outputA.contains("class=\"primary\""))
        assertTrue(outputA.contains(">Contact</a>"))

        val inputData = """<a data-cfemail="$hex" class="btn">Help</a>"""
        val outputData = CloudflareUtils.cleanHtml(inputData)
        assertTrue(outputData.contains("href=\"mailto:$email\""))
        assertTrue(outputData.contains("class=\"btn\""))
        assertTrue(outputData.contains(">Help</a>"))

        val inputSpan = """<span class="__cf_email__" data-cfemail="$hex">[email&#160;protected]</span>"""
        val outputSpan = CloudflareUtils.cleanHtml(inputSpan)
        assertEquals("""<a href="mailto:$email">$email</a>""", outputSpan)
    }

    @Test
    fun testCleanHtmlAttributesSingleQuotes() {
        val email = "single@example.com"
        val hex = encodeEmail(email, 0x44)

        val inputA = """<a href='/cdn-cgi/l/email-protection#$hex' class='primary'>Contact</a>"""
        val outputA = CloudflareUtils.cleanHtml(inputA)
        assertTrue("Single-quoted href must be decoded", outputA.contains("href=\"mailto:$email\""))
        assertTrue("Single-quoted class must be preserved", outputA.contains("class='primary'"))
        assertTrue(outputA.contains(">Contact</a>"))

        val inputData = """<a data-cfemail='$hex' class='btn'>Help</a>"""
        val outputData = CloudflareUtils.cleanHtml(inputData)
        assertTrue("Single-quoted data-cfemail must be decoded", outputData.contains("href=\"mailto:$email\""))
        assertTrue("Single-quoted class must be preserved", outputData.contains("class='btn'"))
        assertTrue(outputData.contains(">Help</a>"))

        val inputSpan = """<span class='__cf_email__' data-cfemail='$hex'>[email&#160;protected]</span>"""
        val outputSpan = CloudflareUtils.cleanHtml(inputSpan)
        assertEquals("""<a href="mailto:$email">$email</a>""", outputSpan)
    }

    // ==========================================
    // 6. cleanHtml: Attributes with NO QUOTES
    // ==========================================

    @Test
    fun testCleanHtmlAttributesNoQuotesDecoding() {
        val email = "noquotes@example.com"
        val hex = encodeEmail(email, 0x55)

        // Case 1: <a href=/cdn-cgi/l/email-protection#HEX class=btn>Contact</a>
        val inputA = """<a href=/cdn-cgi/l/email-protection#$hex class=btn>Contact</a>"""
        val outputA = CloudflareUtils.cleanHtml(inputA)
        assertTrue("Unquoted href should decode to mailto link: got $outputA", outputA.contains("mailto:$email"))

        // Case 2: <a href=/cdn-cgi/l/email-protection#HEX>[email protected]</a>
        val inputPlaceholder = """<a href=/cdn-cgi/l/email-protection#$hex>[email protected]</a>"""
        val outputPlaceholder = CloudflareUtils.cleanHtml(inputPlaceholder)
        assertTrue("Unquoted href with placeholder must contain decoded email: got $outputPlaceholder", outputPlaceholder.contains(email))

        // Case 3: <span data-cfemail=HEX>[email protected]</span>
        val inputSpan = """<span data-cfemail=$hex>[email protected]</span>"""
        val outputSpan = CloudflareUtils.cleanHtml(inputSpan)
        assertTrue("Unquoted span must decode to email: got $outputSpan", outputSpan.contains(email))
    }

    // ==========================================
    // 7. cleanHtml: Nested anchor tags and malformed HTML
    // ==========================================

    @Test
    fun testCleanHtmlNestedAnchorTags() {
        val email = "nested@example.com"
        val hex = encodeEmail(email, 0x1a)

        val input = """<a href="https://example.com">Outer Link <a href="/cdn-cgi/l/email-protection#$hex">Email Us</a> End Outer</a>"""
        val output = CloudflareUtils.cleanHtml(input)

        assertNotNull(output)
        assertTrue("Must decode email in nested structure", output.contains("mailto:$email"))
        assertFalse("Must not leave email-protection URL", output.contains("email-protection"))
    }

    @Test
    fun testCleanHtmlMalformedTags() {
        val email = "malformed@example.com"
        val hex = encodeEmail(email, 0x2b)

        val unclosed = """<a href="/cdn-cgi/l/email-protection#$hex" class="broken">No closing tag"""
        val cleanedUnclosed = CloudflareUtils.cleanHtml(unclosed)
        assertNotNull(cleanedUnclosed)

        val unclosedWithSibling = """<p><a href="/cdn-cgi/l/email-protection#$hex">[email protected]<p>Next paragraph</p>"""
        val cleanedSibling = CloudflareUtils.cleanHtml(unclosedWithSibling)
        assertNotNull(cleanedSibling)

        val extraClose = """<a href="/cdn-cgi/l/email-protection#$hex">Link</a></a></div>"""
        val cleanedExtra = CloudflareUtils.cleanHtml(extraClose)
        assertTrue(cleanedExtra.contains("mailto:$email"))

        val truncatedAttr = """<a data-cfemail="""
        val cleanedTruncated = CloudflareUtils.cleanHtml(truncatedAttr)
        assertEquals(truncatedAttr, cleanedTruncated)
    }

    // ==========================================
    // 8. cleanHtml: Script injections & XSS vectors
    // ==========================================

    @Test
    fun testCleanHtmlScriptInjections() {
        val email = "script@example.com"
        val hex = encodeEmail(email, 0x7e)

        // Cloudflare email-decode script with injected body
        val cfDecodeScript = """
            <p>Test</p>
            <script data-cfasync="false" src="/cdn-cgi/scripts/5c5dd728/cloudflare-static/email-decode.min.js">
                alert('xss_decode');
            </script>
        """.trimIndent()
        val cleanedDecode = CloudflareUtils.cleanHtml(cfDecodeScript)
        assertFalse("email-decode script must be stripped completely", cleanedDecode.contains("email-decode"))
        assertFalse("injected alert must be stripped", cleanedDecode.contains("alert('xss_decode')"))

        // Cloudflare email-protection script
        val cfProtectionScript = """
            <script src="https://ajax.cloudflare.com/cdn-cgi/scripts/email-protection.min.js">evil();</script>
        """.trimIndent()
        val cleanedProtection = CloudflareUtils.cleanHtml(cfProtectionScript)
        assertFalse("email-protection script must be stripped", cleanedProtection.contains("email-protection"))
        assertFalse("evil() must be stripped", cleanedProtection.contains("evil()"))

        // Script tag inside anchor inner
        val innerScript = """<a href="/cdn-cgi/l/email-protection#$hex"><script>alert('inner')</script></a>"""
        val cleanedInner = CloudflareUtils.cleanHtml(innerScript)
        assertTrue("Must contain mailto:$email", cleanedInner.contains("href=\"mailto:$email\""))

        // XSS payload inside data-cfemail
        val xssCfemail = """<a data-cfemail="<script>alert(1)</script>">Contact</a>"""
        val cleanedXssCfemail = CloudflareUtils.cleanHtml(xssCfemail)
        assertFalse("Malformed data-cfemail must not execute or decode", cleanedXssCfemail.contains("mailto:"))
    }

    // ==========================================
    // 9. cleanText: RFC 5322 bracket-wrapped email headers
    // ==========================================

    @Test
    fun testCleanTextRfc5322BracketedHeaders() {
        val email = "header@example.com"
        val hex = encodeEmail(email, 0x6a)

        // Direct hex
        assertEquals(email, CloudflareUtils.cleanText(hex))
        assertEquals(email, CloudflareUtils.cleanText("#$hex"))

        // RFC 5322 angle bracket wrapped email: <HEX>
        val wrappedBracket = "<$hex>"
        val cleanedBracket = CloudflareUtils.cleanText(wrappedBracket)
        assertTrue("Bracketed hex <HEX> must decode to contain email: got '$cleanedBracket'", cleanedBracket.contains(email))

        // Full header: "Support Team <HEX>"
        val fullHeader = "Support Team <$hex>"
        val cleanedFullHeader = CloudflareUtils.cleanText(fullHeader)
        assertTrue("Full header 'Name <HEX>' must decode to contain email: got '$cleanedFullHeader'", cleanedFullHeader.contains(email))
    }
}
