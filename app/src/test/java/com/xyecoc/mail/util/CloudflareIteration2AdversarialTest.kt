package com.xyecoc.mail.util

import com.xyecoc.mail.data.model.MailDetails
import com.xyecoc.mail.data.model.MailItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudflareIteration2AdversarialTest {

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

    // =========================================================================
    // 1. Multi-line email-decode script tags and script guard bypass
    // =========================================================================

    @Test
    fun testMultilineEmailDecodeScriptStripping() {
        val email = "worker@cloudflare.com"
        val hex = encodeEmail(email, 0x3d)

        // 1.1 Script tag with newlines between attributes
        val multiLineAttrScript = """
            <div>
                <script
                    type="text/javascript"
                    data-cfasync="false"
                    src="/cdn-cgi/scripts/5c5dd728/cloudflare-static/email-decode.min.js">
                    /* multi-line comment
                       another line */
                    alert('xss_multi_line');
                </script>
                <p>Contact: <span data-cfemail="$hex">[email&#160;protected]</span></p>
            </div>
        """.trimIndent()

        val cleanedAttr = CloudflareUtils.cleanHtml(multiLineAttrScript)
        assertFalse("Script tag with multi-line attributes must be stripped", cleanedAttr.contains("<script"))
        assertFalse("email-decode.min.js must not remain", cleanedAttr.contains("email-decode"))
        assertFalse("Script body must be stripped", cleanedAttr.contains("xss_multi_line"))
        assertTrue("Email must be decoded", cleanedAttr.contains("href=\"mailto:$email\""))
        assertTrue("Surrounding div must be preserved", cleanedAttr.contains("<div>") && cleanedAttr.contains("</div>"))

        // 1.2 Script tag with CRLF (\r\n) line endings
        val crlfScript = "<script\r\n  src=\"/cdn-cgi/scripts/5c5dd728/cloudflare-static/email-decode.min.js\">\r\n  window.cf = true;\r\n</script>"
        val cleanedCrlf = CloudflareUtils.cleanHtml(crlfScript)
        assertFalse("CRLF script must be stripped", cleanedCrlf.contains("email-decode"))
        assertFalse("CRLF script body must be stripped", cleanedCrlf.contains("window.cf"))

        // 1.3 Uppercase multi-line script tag
        val upperScript = "<SCRIPT\n  SRC=\"/cdn-cgi/scripts/5c5dd728/cloudflare-static/EMAIL-DECODE.MIN.JS\">\n  console.log('upper');\n</SCRIPT>"
        val cleanedUpper = CloudflareUtils.cleanHtml(upperScript)
        assertFalse("Uppercase script must be stripped", cleanedUpper.contains("EMAIL-DECODE", ignoreCase = true))
        assertFalse("Uppercase script body must be stripped", cleanedUpper.contains("console.log"))

        // 1.4 Multiple multi-line script tags surrounding content
        val multipleScripts = """
            <html>
            <body>
                <script
                    src="/cdn-cgi/scripts/5c5dd728/cloudflare-static/email-decode.min.js">
                    var init1 = 1;
                </script>
                <p>Middle <span data-cfemail="$hex">[email&#160;protected]</span></p>
                <script
                    src="https://ajax.cloudflare.com/cdn-cgi/scripts/email-protection.min.js">
                    var init2 = 2;
                </script>
            </body>
            </html>
        """.trimIndent()

        val cleanedMultiple = CloudflareUtils.cleanHtml(multipleScripts)
        assertFalse("First script must be stripped", cleanedMultiple.contains("init1"))
        assertFalse("Second script must be stripped", cleanedMultiple.contains("init2"))
        assertFalse("No script tags must remain", cleanedMultiple.contains("<script", ignoreCase = true))
        assertTrue("Protected span must be decoded to mailto link", cleanedMultiple.contains("href=\"mailto:$email\""))
    }

    @Test
    fun testScriptGuardBypassVariations() {
        // 2.1 HTML contains ONLY email-decode script (no other CF tokens)
        val standaloneScript = """<script data-cfasync="false" src="/cdn-cgi/scripts/5c5dd728/cloudflare-static/email-decode.min.js"></script>"""
        val cleanedStandalone = CloudflareUtils.cleanHtml(standaloneScript)
        assertEquals("Standalone email-decode script should be stripped completely", "", cleanedStandalone.trim())

        // 2.2 Case variations in script source
        val mixedCaseScript = """<script src="/cdn-cgi/scripts/Email-Decode.min.js"></script>"""
        val cleanedMixedCase = CloudflareUtils.cleanHtml(mixedCaseScript)
        assertEquals("Mixed-case email-decode script should be stripped", "", cleanedMixedCase.trim())

        // 2.3 Innocent text mentioning "email-decode" outside of script tag
        val innocentHtml = "<p>Please consult the email-decode documentation for instructions.</p>"
        val cleanedInnocent = CloudflareUtils.cleanHtml(innocentHtml)
        assertEquals("Innocent text mentioning email-decode must not be altered", innocentHtml, cleanedInnocent)

        // 2.4 Multi-line script tag in cleanText
        val email = "alert@xyecoc.com"
        val hex = encodeEmail(email, 0x12)
        val plainTextWithScript = """
            Header Info
            <script
               src="/cdn-cgi/scripts/5c5dd728/cloudflare-static/email-decode.min.js">
               doSomething();
            </script>
            Contact: $hex
        """.trimIndent()

        val cleanedPlainText = CloudflareUtils.cleanText(plainTextWithScript)
        assertFalse("Script tag in plain text must be stripped", cleanedPlainText.contains("email-decode"))
        assertFalse("Script body in plain text must be stripped", cleanedPlainText.contains("doSomething"))
        assertTrue("Email hex in plain text must be decoded", cleanedPlainText.contains(email))
    }

    // =========================================================================
    // 2. Unquoted data-cfemail and href attributes in HTML anchors and spans
    // =========================================================================

    @Test
    fun testUnquotedAttributesInSpans() {
        val email = "unquoted-span@example.com"
        val hex = encodeEmail(email, 0x4a)

        // 2.1 Bare unquoted data-cfemail with placeholder
        val span1 = "<span data-cfemail=$hex>[email&#160;protected]</span>"
        val cleaned1 = CloudflareUtils.cleanHtml(span1)
        assertEquals("""<a href="mailto:$email">$email</a>""", cleaned1)

        // 2.2 Unquoted data-cfemail with custom text
        val span2 = "<span data-cfemail=$hex>Send feedback</span>"
        val cleaned2 = CloudflareUtils.cleanHtml(span2)
        assertEquals("""<a href="mailto:$email">Send feedback</a>""", cleaned2)

        // 2.3 Unquoted class followed by unquoted data-cfemail
        val span3 = "<span class=cf_protect data-cfemail=$hex>[email protected]</span>"
        val cleaned3 = CloudflareUtils.cleanHtml(span3)
        assertEquals("""<a href="mailto:$email">$email</a>""", cleaned3)

        // 2.4 Unquoted data-cfemail followed by unquoted id and style
        val span4 = "<span data-cfemail=$hex id=sec-span style=color:green>[email&#160;protected]</span>"
        val cleaned4 = CloudflareUtils.cleanHtml(span4)
        assertEquals("""<a href="mailto:$email">$email</a>""", cleaned4)

        // 2.5 Uppercase unquoted hex
        val spanUpper = "<span data-cfemail=${hex.uppercase()}>[email protected]</span>"
        val cleanedUpper = CloudflareUtils.cleanHtml(spanUpper)
        assertEquals("""<a href="mailto:$email">$email</a>""", cleanedUpper)

        // 2.6 Cyrillic email in unquoted span
        val cyrillicEmail = "служба@домен.рус"
        val cyrillicHex = encodeEmail(cyrillicEmail, 0x6e)
        val spanCyrillic = "<span data-cfemail=$cyrillicHex>[email&#160;protected]</span>"
        val cleanedCyrillic = CloudflareUtils.cleanHtml(spanCyrillic)
        assertEquals("""<a href="mailto:$cyrillicEmail">$cyrillicEmail</a>""", cleanedCyrillic)
    }

    @Test
    fun testUnquotedAttributesInAnchors() {
        val email = "unquoted-anchor@example.com"
        val hex = encodeEmail(email, 0x5b)

        // 2.7 Unquoted href with custom text
        val a1 = "<a href=/cdn-cgi/l/email-protection#$hex>Click Here</a>"
        val cleaned1 = CloudflareUtils.cleanHtml(a1)
        assertEquals("""<a href="mailto:$email">Click Here</a>""", cleaned1)

        // 2.8 Unquoted href with placeholder
        val a2 = "<a href=/cdn-cgi/l/email-protection#$hex>[email protected]</a>"
        val cleaned2 = CloudflareUtils.cleanHtml(a2)
        assertEquals("""<a href="mailto:$email">$email</a>""", cleaned2)

        // 2.9 Unquoted class, unquoted href, unquoted style
        val a3 = "<a class=btn href=/cdn-cgi/l/email-protection#$hex style=color:blue>Email Us</a>"
        val cleaned3 = CloudflareUtils.cleanHtml(a3)
        assertTrue("Must contain mailto", cleaned3.contains("href=\"mailto:$email\""))
        assertTrue("Must preserve unquoted class", cleaned3.contains("class=btn"))
        assertTrue("Must preserve unquoted style", cleaned3.contains("style=color:blue"))
        assertTrue("Must preserve link text", cleaned3.contains(">Email Us</a>"))

        // 2.10 Unquoted data-cfemail in anchor
        val a4 = "<a data-cfemail=$hex class=btn>Support</a>"
        val cleaned4 = CloudflareUtils.cleanHtml(a4)
        assertTrue("Must contain mailto link", cleaned4.contains("href=\"mailto:$email\""))
        assertTrue("Must preserve class", cleaned4.contains("class=btn"))
        assertTrue("Must preserve link text", cleaned4.contains(">Support</a>"))

        // 2.11 Anchor with BOTH unquoted href and unquoted data-cfemail
        val a5 = "<a href=/cdn-cgi/l/email-protection data-cfemail=$hex class=link>[email&#160;protected]</a>"
        val cleaned5 = CloudflareUtils.cleanHtml(a5)
        assertTrue("Must decode to mailto", cleaned5.contains("href=\"mailto:$email\""))
        assertFalse("Must remove old href", cleaned5.contains("email-protection"))
        assertFalse("Must remove data-cfemail", cleaned5.contains("data-cfemail"))
        assertTrue("Must replace placeholder text with email", cleaned5.contains(">$email</a>"))
    }

    @Test
    fun testMixedQuotedAndUnquotedAttributesInSameDocument() {
        val email1 = "first@corp.com"
        val hex1 = encodeEmail(email1, 0x11)
        val email2 = "second@corp.com"
        val hex2 = encodeEmail(email2, 0x22)
        val email3 = "third@corp.com"
        val hex3 = encodeEmail(email3, 0x33)

        val doc = """
            <div class="emails">
                <p>1: <a href=/cdn-cgi/l/email-protection#$hex1 class=unquoted>One</a></p>
                <p>2: <a href="/cdn-cgi/l/email-protection#$hex2" class="double">Two</a></p>
                <p>3: <span data-cfemail='$hex3'>[email protected]</span></p>
            </div>
        """.trimIndent()

        val cleaned = CloudflareUtils.cleanHtml(doc)
        assertTrue("email 1 must be decoded", cleaned.contains("href=\"mailto:$email1\""))
        assertTrue("email 2 must be decoded", cleaned.contains("href=\"mailto:$email2\""))
        assertTrue("email 3 must be decoded", cleaned.contains("href=\"mailto:$email3\""))
        assertTrue("One text preserved", cleaned.contains(">One</a>"))
        assertTrue("Two text preserved", cleaned.contains(">Two</a>"))
        assertTrue("Placeholder replaced for 3", cleaned.contains(">$email3</a>"))
    }

    // =========================================================================
    // 3. RFC 5322 bracket-wrapped email headers (<hex>, Name <hex>)
    // =========================================================================

    @Test
    fun testRfc5322BracketWrappedEmailHeaders() {
        val email = "rfc5322@example.com"
        val hex = encodeEmail(email, 0x44)

        // 3.1 Direct bracketed hex
        val bracketOnly = "<$hex>"
        assertEquals("<$email>", CloudflareUtils.cleanText(bracketOnly))

        // 3.2 Bracketed hex with hash
        val bracketHash = "<#$hex>"
        assertEquals("<$email>", CloudflareUtils.cleanText(bracketHash))

        // 3.3 Name with bracketed hex
        val nameWithBracket = "Customer Care <$hex>"
        assertEquals("Customer Care <$email>", CloudflareUtils.cleanText(nameWithBracket))

        // 3.4 Quoted name with bracketed hex
        val quotedName = "\"Support Desk\" <$hex>"
        assertEquals("\"Support Desk\" <$email>", CloudflareUtils.cleanText(quotedName))

        // 3.5 Cyrillic name with bracketed hex
        val cyrillicName = "Отдел Заботы <$hex>"
        assertEquals("Отдел Заботы <$email>", CloudflareUtils.cleanText(cyrillicName))

        // 3.6 Multiple recipients with bracketed hex in comma/semicolon list
        val email2 = "manager@example.com"
        val hex2 = encodeEmail(email2, 0x55)
        val email3 = "audit@example.com"
        val hex3 = encodeEmail(email3, 0x66)

        val multiRecipients = "Alice <$hex>, \"Bob Ross\" <$hex2>; <$hex3>"
        val cleanedMulti = CloudflareUtils.cleanText(multiRecipients)
        assertEquals("Alice <$email>, \"Bob Ross\" <$email2>; <$email3>", cleanedMulti)

        // 3.7 Multiple headers across lines
        val headers = """
            From: Support <$hex>
            To: Manager <$hex2>
            Reply-To: <$hex3>
        """.trimIndent()
        val cleanedHeaders = CloudflareUtils.cleanText(headers)
        assertTrue(cleanedHeaders.contains("From: Support <$email>"))
        assertTrue(cleanedHeaders.contains("To: Manager <$email2>"))
        assertTrue(cleanedHeaders.contains("Reply-To: <$email3>"))
    }

    @Test
    fun testMailItemWithRfc5322Headers() {
        val email = "header-test@example.com"
        val hex = encodeEmail(email, 0x72)

        val mail = MailItem(
            id = 701L,
            subject = "Re: Ticket #1234 (<$hex>)",
            snippet = "From <$hex> received update",
            sender = "<$hex>",
            fromName = "Tech Support <$hex>",
            fromEmail = "<$hex>",
            to = "client@xyecoc.com, Team <$hex>",
            createdAt = "2026-10-16T05:00:00Z"
        )

        val cleaned = CloudflareUtils.cleanMailItem(mail)
        assertEquals("Re: Ticket #1234 (<$email>)", cleaned.subject)
        assertEquals("From <$email> received update", cleaned.snippet)
        assertEquals("<$email>", cleaned.sender)
        assertEquals("Tech Support <$email>", cleaned.fromName)
        assertEquals("<$email>", cleaned.fromEmail)
        assertEquals("client@xyecoc.com, Team <$email>", cleaned.to)
        assertEquals("Tech Support <$email>", cleaned.getDisplayName())
    }

    @Test
    fun testMailDetailsWithRfc5322Headers() {
        val email = "details@example.com"
        val hex = encodeEmail(email, 0x2e)

        val details = MailDetails(
            id = 702L,
            subject = "Query from <$hex>",
            snippet = "Snippet text",
            sender = "Sender <$hex>",
            fromName = "Sender <$hex>",
            fromEmail = "<$hex>",
            to = "Receiver <$hex>",
            createdAt = "2026-10-16T05:00:00Z"
        )

        val cleaned = CloudflareUtils.cleanMailDetails(details)
        assertEquals("Query from <$email>", cleaned.subject)
        assertEquals("Sender <$email>", cleaned.sender)
        assertEquals("Sender <$email>", cleaned.fromName)
        assertEquals("<$email>", cleaned.fromEmail)
        assertEquals("Receiver <$email>", cleaned.to)
        assertEquals("Sender <$email>", cleaned.getDisplayName())
    }

    // =========================================================================
    // 4. Resilience, non-deobfuscation preservation, and stress tests
    // =========================================================================

    @Test
    fun testNonHexAndLegitimateAttributesPreserved() {
        // Git commit SHA in text should not be altered (fails email decoding)
        val sha = "4a3b2c1d0e5f6a7b8c9d0e1f2a3b4c5d6e7f8a9b"
        assertEquals("Git commit hash must remain unchanged", "Commit: $sha", CloudflareUtils.cleanText("Commit: $sha"))

        // Standard mailto link in HTML should not be mangled
        val standardHtml = """<a href="mailto:already@done.com" class="link">already@done.com</a>"""
        assertEquals(standardHtml, CloudflareUtils.cleanHtml(standardHtml))

        // Normal HTML with unquoted attributes but NO Cloudflare tokens
        val innocentUnquoted = """<p class=normal id=first>Hello world</p>"""
        assertEquals(innocentUnquoted, CloudflareUtils.cleanHtml(innocentUnquoted))
    }

    @Test(timeout = 3000)
    fun testStressLongHtmlWithMixedTokens() {
        val email = "stress@xyecoc.com"
        val hex = encodeEmail(email, 0x1f)

        // Large HTML document with multiple script tags, unquoted spans, and headers
        val sb = StringBuilder()
        sb.append("<html><body>")
        for (i in 0 until 50) {
            sb.append("<p>Paragraph $i with <span data-cfemail=$hex>[email&#160;protected]</span></p>\n")
            sb.append("<script\n  src=\"/cdn-cgi/scripts/5c5dd728/cloudflare-static/email-decode.min.js\">\n  var x = $i;\n</script>\n")
            sb.append("<a href=/cdn-cgi/l/email-protection#$hex class=item-$i>Link $i</a>\n")
        }
        sb.append("</body></html>")

        val largeHtml = sb.toString()
        val cleaned = CloudflareUtils.cleanHtml(largeHtml)

        assertNotNull(cleaned)
        assertFalse("All scripts must be stripped", cleaned.contains("<script", ignoreCase = true))
        assertFalse("All placeholders must be replaced", cleaned.contains("[email"))
        assertTrue("Cleaned HTML must contain decoded mailto links", cleaned.contains("href=\"mailto:$email\""))
    }
}
