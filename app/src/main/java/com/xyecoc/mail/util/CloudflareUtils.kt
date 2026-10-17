package com.xyecoc.mail.util

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.xyecoc.mail.data.model.MailDetails
import com.xyecoc.mail.data.model.MailItem
import com.xyecoc.mail.data.model.MailPreview
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

object CloudflareUtils {

    private val CF_SCRIPT_REGEX = Regex(
        """<script\b[^>]*(?:email-decode|email-protection)[^>]*>[\s\S]*?<\/script>""",
        RegexOption.IGNORE_CASE
    )

    private val CF_A_DATA_CFEMAIL_REGEX = Regex(
        """<a\b(?<pre>[^>]*)data-cfemail=(?<quote>["']?)(?<hex>[0-9a-fA-F]+)\k<quote>(?<post>[^>]*)>(?<inner>[\s\S]*?)<\/a>""",
        RegexOption.IGNORE_CASE
    )

    private val CF_A_HREF_REGEX = Regex(
        """<a\b(?<pre>[^>]*)href=(?<quote>["']?)(?:[^"'\s>]*?)email-protection[^"'#\s>]*#(?<hex>[0-9a-fA-F]+)[^"'#\s>]*\k<quote>(?<post>[^>]*)>(?<inner>[\s\S]*?)<\/a>""",
        RegexOption.IGNORE_CASE
    )

    private val CF_SPAN_DATA_REGEX = Regex(
        """<span\b[^>]*data-cfemail=(?<quote>["']?)(?<hex>[0-9a-fA-F]+)\k<quote>[^>]*>(?<inner>[\s\S]*?)<\/span>""",
        RegexOption.IGNORE_CASE
    )

    private val STANDALONE_HREF_REGEX = Regex(
        """(?:https?://[^"'\s<>]+)?(?:/cdn-cgi/l/email-protection|email-protection)[^"'#\s<>]*#(?<hex>[0-9a-fA-F]+)""",
        RegexOption.IGNORE_CASE
    )

    private val STANDALONE_HEX_REGEX = Regex(
        """(?<=[\s,:;<]|^)#?(?<hex>[0-9a-fA-F]{10,})(?=[^\w]|$)"""
    )

    private val CF_PLACEHOLDER_REGEX = Regex(
        """[ \t]*\[email(?:&#160;|&nbsp;|&#xA0;|&#xa0;|\u00a0|\s)?protected\][ \t]*""",
        RegexOption.IGNORE_CASE
    )

    /**
     * Decodes a Cloudflare 1-byte XOR hex string into a UTF-8 email address.
     * Uses ByteArray and Charsets.UTF_8 so Cyrillic and internationalized email addresses
     * are never corrupted.
     * Returns null if hex is invalid, odd-length, malformed, or does not decode to a valid email address.
     */
    fun decodeEmail(hex: String?): String? {
        if (hex.isNullOrBlank()) return null
        val cleanHex = hex.trim().removePrefix("#").trim()
        if (cleanHex.length < 4 || cleanHex.length % 2 != 0) return null

        return try {
            val key = cleanHex.substring(0, 2).toInt(16)
            val byteCount = (cleanHex.length - 2) / 2
            val bytes = ByteArray(byteCount)
            var byteIdx = 0
            for (i in 2 until cleanHex.length step 2) {
                val byteVal = cleanHex.substring(i, i + 2).toInt(16)
                bytes[byteIdx++] = (byteVal xor key).toByte()
            }
            val decoder = Charsets.UTF_8.newDecoder()
            decoder.onMalformedInput(CodingErrorAction.REPORT)
            decoder.onUnmappableCharacter(CodingErrorAction.REPORT)
            val decoded = decoder.decode(ByteBuffer.wrap(bytes)).toString().trim()

            val atIdx = decoded.indexOf('@')
            val lastDotIdx = decoded.lastIndexOf('.')
            val isValidEmail = atIdx > 0 &&
                    decoded.count { it == '@' } == 1 &&
                    lastDotIdx > atIdx + 1 &&
                    lastDotIdx < decoded.length - 1 &&
                    decoded.all { it.code > 32 && it.code != 127 }
            if (isValidEmail) decoded else null
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Extracts hex from a URL or string containing "email-protection#HEX" and decodes it.
     */
    fun extractAndDecodeEmail(url: String?): String? {
        if (url.isNullOrBlank() || !url.contains("email-protection", ignoreCase = true)) return null
        val hashIndex = url.indexOf('#')
        if (hashIndex != -1 && hashIndex + 1 < url.length) {
            val hex = url.substring(hashIndex + 1).takeWhile { it.isLetterOrDigit() }
            val decoded = decodeEmail(hex)
            if (decoded != null) return decoded
        }
        val match = STANDALONE_HREF_REGEX.find(url)
        if (match != null) {
            val hex = match.groups["hex"]?.value
            val decoded = decodeEmail(hex)
            if (decoded != null) return decoded
        }
        return null
    }

    /**
     * Checks if inner content represents an obfuscated placeholder string.
     * Preserves images or custom non-placeholder text.
     */
    fun isPlaceholder(content: String): Boolean {
        val trimmed = content.trim()
        if (trimmed.isEmpty()) return true
        if (trimmed.contains("<img", ignoreCase = true) || trimmed.contains("<svg", ignoreCase = true)) {
            return false
        }
        val textOnly = trimmed.replace(Regex("<[^>]*>"), "").trim()
        if (textOnly.isEmpty()) return true
        val placeholderPattern = Regex(
            """^\[email(?:&#160;|&nbsp;|&#xA0;|&#xa0;|\u00a0|\s)?protected\]$""",
            RegexOption.IGNORE_CASE
        )
        return placeholderPattern.matches(textOnly)
    }

    /**
     * Cleans plain text metadata fields (fromEmail, fromName, sender, to, replyTo, subject, snippet).
     * Replaces hex strings, URLs, and CF tags with the raw decoded email address without HTML tags.
     * Removes raw [email protected] placeholders while preserving surrounding text.
     */
    fun cleanText(text: String?): String {
        if (text.isNullOrBlank()) return ""
        val trimmed = text.trim()

        // 1. Direct hex string check
        val directDecoded = decodeEmail(trimmed)
        if (directDecoded != null) return directDecoded

        var result = trimmed

        // 2. Remove script tags if present
        result = CF_SCRIPT_REGEX.replace(result, "")

        // 3. Decode <a ... data-cfemail="HEX" ...>inner</a>
        result = CF_A_DATA_CFEMAIL_REGEX.replace(result) { match ->
            val hex = match.groups["hex"]?.value.orEmpty()
            val email = decodeEmail(hex)
            if (email != null) {
                val inner = match.groups["inner"]?.value.orEmpty()
                if (isPlaceholder(inner)) email else inner
            } else {
                match.value
            }
        }

        // 4. Decode <a ... href="...email-protection#HEX" ...>inner</a>
        result = CF_A_HREF_REGEX.replace(result) { match ->
            val hex = match.groups["hex"]?.value.orEmpty()
            val email = decodeEmail(hex)
            if (email != null) {
                val inner = match.groups["inner"]?.value.orEmpty()
                if (isPlaceholder(inner)) email else inner
            } else {
                match.value
            }
        }

        // 5. Decode <span ... data-cfemail="HEX" ...>inner</span>
        result = CF_SPAN_DATA_REGEX.replace(result) { match ->
            val hex = match.groups["hex"]?.value.orEmpty()
            val email = decodeEmail(hex)
            if (email != null) {
                val inner = match.groups["inner"]?.value.orEmpty()
                if (isPlaceholder(inner)) email else inner
            } else {
                match.value
            }
        }

        // 6. Decode standalone /cdn-cgi/l/email-protection#HEX
        result = STANDALONE_HREF_REGEX.replace(result) { match ->
            val hex = match.groups["hex"]?.value.orEmpty()
            decodeEmail(hex) ?: match.value
        }

        // 7. Decode standalone #HEX or inline hex token if decodable to valid email
        result = STANDALONE_HEX_REGEX.replace(result) { match ->
            val hex = match.groups["hex"]?.value.orEmpty()
            decodeEmail(hex) ?: match.value
        }

        // 8. Remove any unlinked [email protected] placeholders
        result = removeUnlinkedPlaceholders(result)

        // Normalize whitespace while preserving line breaks
        return result.replace(Regex("""[^\S\r\n]{2,}"""), " ").trim()
    }

    /**
     * Cleans an HTML document or snippet from Cloudflare obfuscation:
     * - Preserves anchor attributes (class, id, style) and custom link text
     * - Replaces placeholder link text with the decoded email address
     * - Converts protected spans into clickable mailto: links
     * - Removes Cloudflare email-decode / email-protection script tags
     * - Strips any remaining unlinked [email protected] without leaving blank gaps or breaking surrounding markup
     */
    fun cleanHtml(html: String?): String {
        if (html.isNullOrBlank()) return ""
        if (!html.contains("email-protection", ignoreCase = true) &&
            !html.contains("email-decode", ignoreCase = true) &&
            !html.contains("__cf_email__", ignoreCase = true) &&
            !html.contains("data-cfemail", ignoreCase = true) &&
            !html.contains("[email", ignoreCase = true)
        ) {
            return html
        }

        var result = html

        // 1. Remove Cloudflare script tags
        result = CF_SCRIPT_REGEX.replace(result, "")

        // 2. Replace <a ... data-cfemail="HEX" ...>inner</a>
        result = CF_A_DATA_CFEMAIL_REGEX.replace(result) { match ->
            val hex = match.groups["hex"]?.value.orEmpty()
            val email = decodeEmail(hex)
            if (email != null) {
                val pre = match.groups["pre"]?.value.orEmpty()
                val post = match.groups["post"]?.value.orEmpty()
                val inner = match.groups["inner"]?.value.orEmpty()
                val attrs = cleanAnchorAttributes(pre, post)
                val attrsStr = if (attrs.isNotBlank()) " $attrs" else ""
                val displayText = if (isPlaceholder(inner)) email else inner
                """<a$attrsStr href="mailto:$email">$displayText</a>"""
            } else {
                match.value
            }
        }

        // 3. Replace <a ... href="...email-protection#HEX" ...>inner</a>
        result = CF_A_HREF_REGEX.replace(result) { match ->
            val hex = match.groups["hex"]?.value.orEmpty()
            val email = decodeEmail(hex)
            if (email != null) {
                val pre = match.groups["pre"]?.value.orEmpty()
                val post = match.groups["post"]?.value.orEmpty()
                val inner = match.groups["inner"]?.value.orEmpty()
                val displayText = if (isPlaceholder(inner)) email else inner
                """<a${pre}href="mailto:$email"${post}>$displayText</a>"""
            } else {
                match.value
            }
        }

        // 4. Replace <span ... data-cfemail="HEX" ...>inner</span>
        result = CF_SPAN_DATA_REGEX.replace(result) { match ->
            val hex = match.groups["hex"]?.value.orEmpty()
            val email = decodeEmail(hex)
            if (email != null) {
                val inner = match.groups["inner"]?.value.orEmpty()
                val displayText = if (isPlaceholder(inner)) email else inner
                """<a href="mailto:$email">$displayText</a>"""
            } else {
                match.value
            }
        }

        // 5. Replace any remaining standalone /cdn-cgi/l/email-protection#HEX in href attributes
        result = STANDALONE_HREF_REGEX.replace(result) { match ->
            val hex = match.groups["hex"]?.value.orEmpty()
            val email = decodeEmail(hex)
            if (email != null) "mailto:$email" else match.value
        }

        // 6. Remove any remaining unlinked [email protected] placeholders
        result = removeUnlinkedPlaceholders(result)

        return result
    }

    /**
     * Converts HTML content (such as quoted email bodies) into clean, readable plain text
     * while preserving line breaks and de-obfuscating Cloudflare tokens.
     */
    fun htmlToPlainText(html: String?): String {
        if (html.isNullOrBlank()) return ""
        var text = cleanHtml(html)
        text = text.replace(Regex("""<style\b[^>]*>[\s\S]*?<\/style>""", RegexOption.IGNORE_CASE), "")
        text = text.replace(Regex("""<script\b[^>]*>[\s\S]*?<\/script>""", RegexOption.IGNORE_CASE), "")
        text = text.replace(Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE), "\n")
        text = text.replace(Regex("""</p\s*>|</div\s*>|</blockquote\s*>|</li\s*>|</tr\s*>""", RegexOption.IGNORE_CASE), "\n")
        text = text.replace(Regex("""<[^>]+>"""), "")
        text = text
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&nbsp;", " ")
            .replace("&#160;", " ")
        return cleanText(text).replace(Regex("""\n{3,}"""), "\n\n").trim()
    }

    private fun cleanAnchorAttributes(pre: String, post: String): String {
        val combined = "$pre $post"
        val withoutHref = combined.replace(Regex("""\bhref=(?:["'][^"']*["']|[^\s>]+)""", RegexOption.IGNORE_CASE), "")
        val withoutData = withoutHref.replace(Regex("""\bdata-cfemail=(?:["'][^"']*["']|[^\s>]+)""", RegexOption.IGNORE_CASE), "")
        return withoutData.replace(Regex("""\s+"""), " ").trim()
    }

    private fun removeUnlinkedPlaceholders(text: String): String {
        return CF_PLACEHOLDER_REGEX.replace(text) { match ->
            val start = match.range.first
            val end = match.range.last
            val hasLeft = start > 0 && !text[start - 1].isWhitespace() && text[start - 1] != '>'
            val hasRight = end < text.length - 1 && !text[end + 1].isWhitespace() && text[end + 1] != '<'
            if (hasLeft && hasRight) " " else ""
        }
    }

    /**
     * Intercepts URL loading. If the URL is a Cloudflare email protection link,
     * decodes the email and opens an email client via mailto: intent.
     * Returns true if handled.
     */
    fun handleUrl(context: Context, url: String): Boolean {
        if (!url.contains("email-protection", ignoreCase = true)) return false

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

    /**
     * Sanitizes all fields in MailItem before Room DB persistence.
     * Provides explicit non-null defaults for createdAt and folder to guard
     * against NPE during Kotlin's synthetic copy() when Gson deserializes null values.
     */
    @Suppress("USELESS_ELVIS")
    fun cleanMailItem(mail: MailItem, defaultFolder: String? = null): MailItem {
        return mail.copy(
            subject = cleanText(mail.subject),
            snippet = cleanText(mail.snippet),
            sender = cleanText(mail.sender),
            fromName = cleanText(mail.fromName),
            fromEmail = cleanText(mail.fromEmail),
            to = cleanText(mail.to),
            message = mail.message?.let { cleanHtml(it) },
            createdAt = (mail.createdAt as String?) ?: "",
            folder = defaultFolder ?: ((mail.folder as String?) ?: "inbox")
        )
    }

    /**
     * Sanitizes all fields in MailDetails.
     * Guards against null attachments list from Gson reflection deserialization.
     */
    @Suppress("USELESS_ELVIS", "UNCHECKED_CAST")
    fun cleanMailDetails(details: MailDetails): MailDetails {
        val rawAttachments = (details.attachments as List<com.xyecoc.mail.data.model.Attachment?>?) ?: emptyList()
        return details.copy(
            subject = details.subject?.let { cleanText(it) },
            snippet = details.snippet?.let { cleanText(it) },
            sender = details.sender?.let { cleanText(it) },
            fromName = details.fromName?.let { cleanText(it) },
            fromEmail = details.fromEmail?.let { cleanText(it) },
            to = details.to?.let { cleanText(it) },
            message = details.message?.let { cleanHtml(it) },
            attachments = rawAttachments.filterNotNull().map { att ->
                att.copy(
                    fileName = cleanText(att.fileName),
                    extension = (att.extension as String?) ?: "",
                    createdAt = (att.createdAt as String?) ?: ""
                )
            }
        )
    }

    /**
     * Sanitizes all fields in MailPreview.
     */
    @Suppress("USELESS_ELVIS")
    fun cleanMailPreview(preview: MailPreview): MailPreview {
        return preview.copy(
            subject = cleanText(preview.subject),
            snippet = cleanText(preview.snippet),
            sender = cleanText(preview.sender),
            fromName = cleanText(preview.fromName),
            fromEmail = cleanText(preview.fromEmail),
            to = cleanText(preview.to),
            createdAt = (preview.createdAt as String?) ?: "",
            folder = (preview.folder as String?) ?: "inbox"
        )
    }
}
