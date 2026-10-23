package com.xyecoc.mail.util

import com.xyecoc.mail.data.model.MailDetails
import org.junit.Assert.*
import org.junit.Test

class MailPresentationTest {
    @Test
    fun plainTextKeepsLineBreaksAndLiteralHtmlCharacters() {
        assertEquals(
            "2 &lt; 3 &amp; 4<br>next<br>last<br>end",
            MailPresentation.plainTextHtml("2 < 3 & 4\r\nnext\rlast\nend"),
        )
    }

    @Test
    fun quotesInUserTextCannotBecomeHtmlAttributes() {
        assertEquals(
            "&lt;img src=&quot;x&quot; onerror=&#39;bad()&#39;&gt;",
            MailPresentation.escapeHtml("<img src=\"x\" onerror='bad()'>"),
        )
    }

    @Test
    fun replyExtractsAddressFromSenderWhenFromEmailMissing() {
        assertEquals(
            "alice@example.com",
            MailPresentation.replyAddress(MailDetails(sender = "Alice <alice@example.com>")),
        )
    }

    @Test
    fun replyEscapesHeaderCharactersButKeepsBodyMarkup() {
        val quote =
            MailPresentation.replyQuote(
                MailDetails(
                    fromEmail = "alice@example.com",
                    fromName = "Alice & Bob",
                    subject = "A & B",
                    to = "me@example.com",
                ),
                "<p>Original</p>",
            )
        assertTrue(quote.contains("Alice &amp; Bob"))
        assertTrue(quote.contains("A &amp; B"))
        assertTrue(quote.contains("<p>Original</p>"))
        assertTrue(quote.endsWith("</blockquote>"))
    }
}
