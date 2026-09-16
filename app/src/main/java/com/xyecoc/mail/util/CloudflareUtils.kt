package com.xyecoc.mail.util

import android.content.Context
import android.content.Intent
import android.net.Uri

object CloudflareUtils {

    /**
     * Decodes a Cloudflare hex string (e.g. from data-cfemail or /cdn-cgi/l/email-protection#HEX).
     * Cloudflare uses a 1-byte XOR cipher where the first byte is the key.
     */
    fun decodeEmail(hex: String): String? {
        val cleanHex = hex.trim().removePrefix("#")
        if (cleanHex.length < 4 || cleanHex.length % 2 != 0) return null
        return try {
            val key = cleanHex.substring(0, 2).toInt(16)
            val sb = StringBuilder()
            for (i in 2 until cleanHex.length step 2) {
                val byteVal = cleanHex.substring(i, i + 2).toInt(16)
                val charVal = (byteVal xor key).toChar()
                sb.append(charVal)
            }
            val email = sb.toString().trim()
            if (email.contains("@") && email.contains(".")) email else null
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Extracts hex from a URL like ".../cdn-cgi/l/email-protection#HEX" and decodes it.
     */
    fun extractAndDecodeEmail(url: String): String? {
        if (!url.contains("email-protection")) return null
        val hashIndex = url.indexOf('#')
        if (hashIndex != -1 && hashIndex + 1 < url.length) {
            val hex = url.substring(hashIndex + 1).takeWhile { it.isLetterOrDigit() }
            val decoded = decodeEmail(hex)
            if (decoded != null) return decoded
        }
        return null
    }

    /**
     * Cleans HTML from Cloudflare email protection tags and replaces them with standard mailto links.
     */
    fun cleanHtml(html: String): String {
        if (html.isBlank() || (!html.contains("email-protection") && !html.contains("__cf_email__") && !html.contains("data-cfemail"))) {
            return html
        }

        var result = html

        // 1. Replace <a ... data-cfemail="HEX" ...>...</a> and <span ... data-cfemail="HEX" ...>...</span>
        val cfEmailTagRegex = Regex(
            """<(?:a|span)[^>]*data-cfemail=["']([0-9a-fA-F]+)["'][^>]*>.*?<\/(?:a|span)>""",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
        )
        result = cfEmailTagRegex.replace(result) { match ->
            val hex = match.groupValues[1]
            val email = decodeEmail(hex)
            if (email != null) {
                """<a href="mailto:$email">$email</a>"""
            } else {
                match.value
            }
        }

        // 2. Replace <a ... href="...email-protection#HEX" ...>...</a>
        val cfHrefTagRegex = Regex(
            """<a[^>]*href=["'][^"']*email-protection#([0-9a-fA-F]+)["'][^>]*>(.*?)<\/a>""",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
        )
        result = cfHrefTagRegex.replace(result) { match ->
            val hex = match.groupValues[1]
            val email = decodeEmail(hex)
            if (email != null) {
                """<a href="mailto:$email">$email</a>"""
            } else {
                match.value
            }
        }

        // 3. Replace any remaining standalone /cdn-cgi/l/email-protection#HEX in href attributes
        val standaloneHrefRegex = Regex(
            """(?:https?://[^"'\s]+)?/cdn-cgi/l/email-protection#([0-9a-fA-F]+)""",
            RegexOption.IGNORE_CASE
        )
        result = standaloneHrefRegex.replace(result) { match ->
            val hex = match.groupValues[1]
            val email = decodeEmail(hex)
            if (email != null) {
                "mailto:$email"
            } else {
                match.value
            }
        }

        // 4. Remove any remaining [email protected] or [email&#160;protected] text
        result = result.replace("[email&#160;protected]", "")
            .replace("[email&nbsp;protected]", "")
            .replace("[email protected]", "")

        return result
    }

    /**
     * Intercepts URL loading. If the URL is a Cloudflare email protection link,
     * decodes the email and opens an email client via mailto: intent.
     * Returns true if handled.
     */
    fun handleUrl(context: Context, url: String): Boolean {
        if (!url.contains("email-protection")) return false

        val email = extractAndDecodeEmail(url)
        if (email != null) {
            try {
                val mailtoIntent = Intent(Intent.ACTION_SENDTO).apply {
                    data = Uri.parse("mailto:$email")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(mailtoIntent)
            } catch (_: Exception) {}
        }
        // Always consume the URL so the user is never sent to the broken Cloudflare page
        return true
    }
}
