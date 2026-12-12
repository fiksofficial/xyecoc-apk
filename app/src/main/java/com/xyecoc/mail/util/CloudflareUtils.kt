package com.xyecoc.mail.util

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.xyecoc.mail.data.model.MailDetails
import com.xyecoc.mail.data.model.MailItem
import com.xyecoc.mail.data.model.MailPreview
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import okio.ByteString.Companion.decodeBase64

object CloudflareUtils {

    private val CF_SCRIPT_REGEX = Regex(
        """<script\b[^>]*(?:email-decode|email-protection)[^>]*>[\s\S]*?<\/script>""",
        RegexOption.IGNORE_CASE
    )

    // Kotlin's named match groups need Android 8. In anchors the groups are
    // before, quote, hex, after, content. Other elements also capture the tag first.
    private val CF_A_DATA_CFEMAIL_REGEX = Regex(
        """<a\b([^>]*)data-cfemail=(["']?)([0-9a-fA-F]+)\2([^>]*)>([\s\S]*?)<\/a>""",
        RegexOption.IGNORE_CASE
    )

    private val CF_A_HREF_REGEX = Regex(
        """<a\b([^>]*)href=(["']?)(?:[^"'\s>]*?)email-protection[^"'#\s>]*#([0-9a-fA-F]+)[^"'#\s>]*\2([^>]*)>([\s\S]*?)<\/a>""",
        RegexOption.IGNORE_CASE
    )

    private val CF_ANY_TAG_DATA_CFEMAIL_REGEX = Regex(
        """<(?!a\b)([a-zA-Z0-9]+)\b([^>]*)data-cfemail=(["']?)([0-9a-fA-F]+)\3([^>]*)>([\s\S]*?)<\/\1>""",
        RegexOption.IGNORE_CASE
    )

    private val STANDALONE_HREF_REGEX = Regex(
        """(?:https?://[^"'\s<>]+)?(?:/cdn-cgi/l/email-protection|email-protection)[^"'#\s<>]*#([0-9a-fA-F]+)""",
        RegexOption.IGNORE_CASE
    )

    private val STANDALONE_HEX_REGEX = Regex(
        """(?<=[\s,:;<]|^)#?([0-9a-fA-F]{10,})(?=[^\w]|$)"""
    )

    private val CF_PLACEHOLDER_REGEX = Regex(
        """[ \t]*\[email(?:&#160;|&nbsp;|&#xA0;|&#xa0;|\u00a0|\s)?protected\][ \t]*""",
        RegexOption.IGNORE_CASE
    )

    private val PLACEHOLDER_EXACT_REGEX = Regex(
        """^\[email(?:&#160;|&nbsp;|&#xA0;|&#xa0;|\u00a0|\s)?protected\]$""",
        RegexOption.IGNORE_CASE
    )

    private val HTML_TAG_REGEX = Regex("<[^>]*>")
    private val ANY_HTML_TAG_REGEX = Regex("<[^>]+>")
    private val MASKED_EMAIL_REGEX = Regex("""\b([a-zA-Z0-9._%+-]*\*[a-zA-Z0-9._%*+-]*)@([a-zA-Z0-9.-]+\.[a-zA-Z]{2,})\b""")
    private val JWT_EMAIL_REGEX = Regex(""""(?:email|sub|username|user)"\s*:\s*"([^"]+)"""", RegexOption.IGNORE_CASE)
    private val JWT_USERNAME_REGEX = Regex(""""(?:username|user|email|sub)"\s*:\s*"([a-zA-Z0-9._-]+)"""", RegexOption.IGNORE_CASE)
    private val MULTI_SPACE_REGEX = Regex("""[^\S\r\n]{2,}""")
    private val STYLE_TAG_REGEX = Regex("""<style\b[^>]*>[\s\S]*?<\/style>""", RegexOption.IGNORE_CASE)
    private val SCRIPT_TAG_REGEX = Regex("""<script\b[^>]*>[\s\S]*?<\/script>""", RegexOption.IGNORE_CASE)
    private val BR_TAG_REGEX = Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE)
    private val BLOCK_END_TAG_REGEX = Regex("""</p\s*>|</div\s*>|</blockquote\s*>|</li\s*>|</tr\s*>""", RegexOption.IGNORE_CASE)
    private val MULTI_NEWLINE_REGEX = Regex("""\n{3,}""")
    private val ATTR_HREF_REGEX = Regex("""\bhref=(?:["'][^"']*["']|[^\s>]+)""", RegexOption.IGNORE_CASE)
    private val ATTR_CFEMAIL_REGEX = Regex("""\bdata-cfemail=(?:["'][^"']*["']|[^\s>]+)""", RegexOption.IGNORE_CASE)
    private val WHITESPACE_REGEX = Regex("""\s+""")

    private fun hexNibble(ch: Char): Int = when (ch) {
        in '0'..'9' -> ch.code - '0'.code
        in 'a'..'f' -> ch.code - 'a'.code + 10
        in 'A'..'F' -> ch.code - 'A'.code + 10
        else -> -1
    }

    private fun hasLongHexRun(text: String): Boolean {
        var run = 0
        for (ch in text) {
            if (hexNibble(ch) >= 0) {
                if (++run >= 10) return true
            } else {
                run = 0
            }
        }
        return false
    }

    private fun hasMultipleInlineSpaces(text: String): Boolean {
        var prevInlineSpace = false
        for (ch in text) {
            val isInlineSpace = ch.isWhitespace() && ch != '\r' && ch != '\n'
            if (isInlineSpace && prevInlineSpace) return true
            prevInlineSpace = isInlineSpace
        }
        return false
    }

    /**
     * Decodes a Cloudflare 1-byte XOR hex string into a UTF-8 email address.
     * Uses ByteArray and Charsets.UTF_8 so Cyrillic and internationalized email addresses
     * are never corrupted.
     * Returns null if hex is invalid, odd-length, malformed, or does not decode to a valid email address.
     */
    fun decodeEmail(hex: String?): String? {
        if (hex.isNullOrBlank()) return null
        val cleanHex = hex.trim().removePrefix("#").trim()
        val len = cleanHex.length
        if (len < 4 || (len and 1) != 0) return null

        val keyHi = hexNibble(cleanHex[0])
        val keyLo = hexNibble(cleanHex[1])
        if (keyHi < 0 || keyLo < 0) return null
        val key = (keyHi shl 4) or keyLo

        val bytes = ByteArray((len - 2) ushr 1)
        var byteIdx = 0
        var i = 2
        while (i < len) {
            val hi = hexNibble(cleanHex[i])
            val lo = hexNibble(cleanHex[i + 1])
            if (hi < 0 || lo < 0) return null
            bytes[byteIdx++] = (((hi shl 4) or lo) xor key).toByte()
            i += 2
        }

        val decoded = try {
            val decoder = Charsets.UTF_8.newDecoder()
            decoder.onMalformedInput(CodingErrorAction.REPORT)
            decoder.onUnmappableCharacter(CodingErrorAction.REPORT)
            decoder.decode(ByteBuffer.wrap(bytes)).toString().trim()
        } catch (_: Exception) {
            return null
        }

        val atIdx = decoded.indexOf('@')
        if (atIdx <= 0) return null
        if (decoded.indexOf('@', atIdx + 1) != -1) return null
        val lastDotIdx = decoded.lastIndexOf('.')
        if (lastDotIdx <= atIdx + 1 || lastDotIdx >= decoded.length - 1) return null
        for (ch in decoded) {
            if (ch.code <= 32 || ch.code == 127) return null
        }
        return decoded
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
            val hex = match.groupValues[1]
            val decoded = decodeEmail(hex)
            if (decoded != null) return decoded
        }
        return null
    }

    /**
     * Checks if inner content represents an obfuscated placeholder string or masked email.
     * Preserves images or custom non-placeholder text (e.g. "Support Team", "Click here").
     */
    fun isPlaceholder(content: String, decodedEmail: String? = null): Boolean {
        val trimmed = content.trim()
        if (trimmed.isEmpty()) return true
        if (trimmed.contains("<img", ignoreCase = true) || trimmed.contains("<svg", ignoreCase = true)) {
            return false
        }
        val textOnly = if (trimmed.indexOf('<') >= 0) HTML_TAG_REGEX.replace(trimmed, "").trim() else trimmed
        if (textOnly.isEmpty()) return true

        // 1. Cloudflare standard placeholder tokens
        if (textOnly.contains("[email", ignoreCase = true) ||
            textOnly.contains("email-protection", ignoreCase = true) ||
            textOnly.contains("protected]", ignoreCase = true) ||
            textOnly.contains("__cf_email__", ignoreCase = true)
        ) {
            return true
        }

        // 2. Any string containing asterisks is a masked placeholder (e.g. f**s@xyecoc.com, ***, f*s)
        if (textOnly.contains('*')) {
            return true
        }

        // 3. If decodedEmail is supplied, check if textOnly is an email representation
        if (decodedEmail != null) {
            val cleanDecoded = decodedEmail.trim()
            if (textOnly.equals(cleanDecoded, ignoreCase = true)) return true

            // If text contains '@', it is an email display token that should be replaced with the unmasked email
            if (textOnly.contains('@')) {
                return true
            }

            if (matchesMasked(masked = textOnly, target = cleanDecoded)) {
                return true
            }
        } else {
            // Without decodedEmail, if text contains @ and no spaces, it is an email token
            if (textOnly.contains('@') && !textOnly.contains(' ')) {
                return true
            }
        }

        return PLACEHOLDER_EXACT_REGEX.matches(textOnly)
    }

    /**
     * Checks if a masked string (e.g. "f**s@xyecoc.com" or "f**s") matches a candidate target.
     */
    fun matchesMasked(masked: String?, target: String?): Boolean {
        if (masked.isNullOrBlank() || target.isNullOrBlank()) return false
        val m = masked.trim().lowercase()
        val t = target.trim().lowercase()
        if (m == t) return true
        if (!m.contains('*')) return false

        val mAt = m.indexOf('@')
        val tAt = t.indexOf('@')

        if (mAt > 0 && tAt > 0) {
            val mDomain = m.substring(mAt + 1)
            val tDomain = t.substring(tAt + 1)
            if (mDomain != tDomain) return false

            val mLocal = m.substring(0, mAt)
            val tLocal = t.substring(0, tAt)
            return matchesMaskedPattern(mLocal, tLocal)
        }

        if (mAt < 0 && tAt < 0) {
            return matchesMaskedPattern(m, t)
        }

        return false
    }

    private fun matchesMaskedPattern(masked: String, target: String): Boolean {
        var mIdx = 0
        var tIdx = 0
        var starIdx = -1
        var matchIdx = 0
        val mLen = masked.length
        val tLen = target.length
        while (tIdx < tLen) {
            when {
                mIdx < mLen && masked[mIdx] == '*' -> {
                    starIdx = mIdx++
                    matchIdx = tIdx
                }
                mIdx < mLen && masked[mIdx] == target[tIdx] -> {
                    mIdx++
                    tIdx++
                }
                starIdx != -1 -> {
                    mIdx = starIdx + 1
                    tIdx = ++matchIdx
                }
                else -> return false
            }
        }
        while (mIdx < mLen && masked[mIdx] == '*') {
            mIdx++
        }
        return mIdx == mLen
    }

    /**
     * Replaces masked email patterns (like f**s@xyecoc.com) with known real email addresses.
     */
    fun unmaskText(text: String?, knownEmails: Collection<String>? = null): String {
        if (text.isNullOrBlank()) return ""
        if (!text.contains('*')) return text

        val candidates = mutableSetOf<String>()
        if (knownEmails != null) {
            for (e in knownEmails) {
                val clean = e.trim()
                if (clean.isNotBlank() && !clean.contains('*')) {
                    candidates.add(clean)
                }
            }
        }
        try {
            val userEmail = com.xyecoc.mail.XyecocApp.instance.securePrefs.getEmail()
            if (!userEmail.isNullOrBlank() && !userEmail.contains('*')) {
                candidates.add(userEmail.trim())
            }
        } catch (_: Throwable) {}

        if (candidates.isEmpty()) return text

        var result = if (text.contains('@')) {
            MASKED_EMAIL_REGEX.replace(text) { match ->
                val masked = match.value
                candidates.firstOrNull { matchesMasked(masked, it) } ?: masked
            }
        } else {
            text
        }

        for (c in candidates) {
            val local = c.substringBefore('@')
            if (matchesMasked(result, local)) {
                result = local
                break
            }
        }

        return result
    }

    /**
     * Decodes email from a JWT token payload.
     */
    fun extractEmailFromJwt(token: String?): String? {
        if (token.isNullOrBlank()) return null
        val firstDot = token.indexOf('.')
        if (firstDot == -1) return null
        val secondDot = token.indexOf('.', firstDot + 1)
        val payload = if (secondDot == -1) token.substring(firstDot + 1) else token.substring(firstDot + 1, secondDot)
        if (payload.isBlank()) return null
        return try {
            val jsonStr = payload.decodeBase64()?.utf8() ?: return null
            for (m in JWT_EMAIL_REGEX.findAll(jsonStr)) {
                val candidate = m.groupValues[1]
                if (candidate.contains('@') && !candidate.contains('*')) {
                    return candidate.trim()
                }
            }
            val userMatch = JWT_USERNAME_REGEX.find(jsonStr)
            if (userMatch != null) {
                val user = userMatch.groupValues[1]
                if (!user.contains('@') && !user.contains('*')) {
                    return "$user@xyecoc.com"
                }
            }
            null
        } catch (_: Throwable) {
            null
        }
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

        if (result.indexOf('<') >= 0) {
            // 2. Remove script tags if present
            if (result.contains("<script", ignoreCase = true)) {
                result = CF_SCRIPT_REGEX.replace(result, "")
            }

            // 3. Decode <a ... data-cfemail="HEX" ...>inner</a>
            val hasDataCfEmail = result.contains("data-cfemail", ignoreCase = true)
            val hasAnchor = result.contains("<a", ignoreCase = true)
            if (hasDataCfEmail && hasAnchor) {
                result = CF_A_DATA_CFEMAIL_REGEX.replace(result) { match ->
                    val hex = match.groupValues[3]
                    val email = decodeEmail(hex)
                    if (email != null) {
                        val inner = match.groupValues[5]
                        if (isPlaceholder(inner, email)) email else inner
                    } else {
                        match.value
                    }
                }
            }

            // 4. Decode <a ... href="...email-protection#HEX" ...>inner</a>
            if (hasAnchor && result.contains("email-protection", ignoreCase = true)) {
                result = CF_A_HREF_REGEX.replace(result) { match ->
                    val hex = match.groupValues[3]
                    val email = decodeEmail(hex)
                    if (email != null) {
                        val inner = match.groupValues[5]
                        if (isPlaceholder(inner, email)) email else inner
                    } else {
                        match.value
                    }
                }
            }

            // 5. Decode any other tag with data-cfemail (span, div, font, etc.)
            if (hasDataCfEmail) {
                result = CF_ANY_TAG_DATA_CFEMAIL_REGEX.replace(result) { match ->
                    val hex = match.groupValues[4]
                    val email = decodeEmail(hex)
                    if (email != null) {
                        val inner = match.groupValues[6]
                        if (isPlaceholder(inner, email)) email else inner
                    } else {
                        match.value
                    }
                }
            }
        }

        // 6. Decode standalone /cdn-cgi/l/email-protection#HEX
        if (result.contains("email-protection", ignoreCase = true)) {
            result = STANDALONE_HREF_REGEX.replace(result) { match ->
                val hex = match.groupValues[1]
                decodeEmail(hex) ?: match.value
            }
        }

        // 7. Decode standalone #HEX or inline hex token if decodable to valid email
        if (hasLongHexRun(result)) {
            result = STANDALONE_HEX_REGEX.replace(result) { match ->
                val hex = match.groupValues[1]
                decodeEmail(hex) ?: match.value
            }
        }

        // 8. Remove any unlinked [email protected] placeholders
        if (result.contains("[email", ignoreCase = true)) {
            result = removeUnlinkedPlaceholders(result)
        }

        // Normalize whitespace while preserving line breaks
        if (hasMultipleInlineSpaces(result)) {
            result = MULTI_SPACE_REGEX.replace(result, " ")
        }
        if (result.isNotEmpty() && (result.first().isWhitespace() || result.last().isWhitespace())) {
            result = result.trim()
        }

        // 9. Unmask any remaining masked emails using known email
        if (result.contains('*')) {
            result = unmaskText(result)
        }

        return result
    }

    /**
     * Cleans an HTML document or snippet from Cloudflare obfuscation:
     * - Preserves anchor attributes (class, id, style) and custom link text
     * - Replaces placeholder link text with the decoded email address
     * - Converts protected tags into clickable mailto: links
     * - Removes Cloudflare email-decode / email-protection script tags
     * - Strips any remaining unlinked [email protected] without leaving blank gaps or breaking surrounding markup
     */
    fun cleanHtml(html: String?): String {
        if (html.isNullOrBlank()) return ""
        val hasEmailProtection = html.contains("email-protection", ignoreCase = true)
        val hasEmailDecode = html.contains("email-decode", ignoreCase = true)
        val hasCfEmail = html.contains("__cf_email__", ignoreCase = true)
        val hasDataCfEmail = html.contains("data-cfemail", ignoreCase = true)
        val hasPlaceholder = html.contains("[email", ignoreCase = true)
        val hasAsterisk = html.contains('*')
        if (!hasEmailProtection &&
            !hasEmailDecode &&
            !hasCfEmail &&
            !hasDataCfEmail &&
            !hasPlaceholder &&
            !hasAsterisk
        ) {
            return html
        }

        var result = html

        // 1. Remove Cloudflare script tags
        if ((hasEmailDecode || hasEmailProtection) && result.contains("<script", ignoreCase = true)) {
            result = CF_SCRIPT_REGEX.replace(result, "")
        }

        val hasAnchor = result.contains("<a", ignoreCase = true)

        // 2. Replace <a ... data-cfemail="HEX" ...>inner</a>
        if (hasDataCfEmail && hasAnchor) {
            result = CF_A_DATA_CFEMAIL_REGEX.replace(result) { match ->
                val hex = match.groupValues[3]
                val email = decodeEmail(hex)
                if (email != null) {
                    val pre = match.groupValues[1]
                    val post = match.groupValues[4]
                    val inner = match.groupValues[5]
                    val attrs = cleanAnchorAttributes(pre, post)
                    val attrsStr = if (attrs.isNotBlank()) " $attrs" else ""
                    val displayText = if (isPlaceholder(inner, email)) email else inner
                    """<a$attrsStr href="mailto:$email">$displayText</a>"""
                } else {
                    match.value
                }
            }
        }

        // 3. Replace <a ... href="...email-protection#HEX" ...>inner</a>
        if (hasEmailProtection && hasAnchor) {
            result = CF_A_HREF_REGEX.replace(result) { match ->
                val hex = match.groupValues[3]
                val email = decodeEmail(hex)
                if (email != null) {
                    val pre = match.groupValues[1]
                    val post = match.groupValues[4]
                    val inner = match.groupValues[5]
                    val displayText = if (isPlaceholder(inner, email)) email else inner
                    """<a${pre}href="mailto:$email"${post}>$displayText</a>"""
                } else {
                    match.value
                }
            }
        }

        // 4. Replace any other tag (span, div, font, b, etc.) with data-cfemail
        if (hasDataCfEmail) {
            result = CF_ANY_TAG_DATA_CFEMAIL_REGEX.replace(result) { match ->
                val hex = match.groupValues[4]
                val email = decodeEmail(hex)
                if (email != null) {
                    val inner = match.groupValues[6]
                    val displayText = if (isPlaceholder(inner, email)) email else inner
                    """<a href="mailto:$email">$displayText</a>"""
                } else {
                    match.value
                }
            }
        }

        // 5. Replace any remaining standalone /cdn-cgi/l/email-protection#HEX in href attributes
        if (hasEmailProtection && result.contains("email-protection", ignoreCase = true)) {
            result = STANDALONE_HREF_REGEX.replace(result) { match ->
                val hex = match.groupValues[1]
                val email = decodeEmail(hex)
                if (email != null) "mailto:$email" else match.value
            }
        }

        // 6. Remove any remaining unlinked [email protected] placeholders
        if (result.contains("[email", ignoreCase = true)) {
            result = removeUnlinkedPlaceholders(result)
        }

        // 7. Unmask any plain masked emails in the HTML if known email matches
        if (hasAsterisk && result.contains('*')) {
            result = unmaskText(result)
        }

        return result
    }

    /**
     * Converts HTML content (such as quoted email bodies) into clean, readable plain text
     * while preserving line breaks and de-obfuscating Cloudflare tokens.
     */
    fun htmlToPlainText(html: String?): String {
        if (html.isNullOrBlank()) return ""
        var text = cleanHtml(html)
        if (text.indexOf('<') >= 0) {
            if (text.contains("<style", ignoreCase = true)) {
                text = STYLE_TAG_REGEX.replace(text, "")
            }
            if (text.contains("<script", ignoreCase = true)) {
                text = SCRIPT_TAG_REGEX.replace(text, "")
            }
            text = BR_TAG_REGEX.replace(text, "\n")
            text = BLOCK_END_TAG_REGEX.replace(text, "\n")
            text = ANY_HTML_TAG_REGEX.replace(text, "")
        }
        if (text.indexOf('&') >= 0) {
            text = text
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&amp;", "&")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&nbsp;", " ")
                .replace("&#160;", " ")
        }
        val cleaned = cleanText(text)
        return MULTI_NEWLINE_REGEX.replace(cleaned, "\n\n").trim()
    }

    private fun cleanAnchorAttributes(pre: String, post: String): String {
        val combined = "$pre $post"
        val withoutHref = ATTR_HREF_REGEX.replace(combined, "")
        val withoutData = ATTR_CFEMAIL_REGEX.replace(withoutHref, "")
        return WHITESPACE_REGEX.replace(withoutData, " ").trim()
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

    private data class CleanedHeaders(
        val fromName: String?,
        val fromEmail: String?,
        val sender: String?,
        val to: String?,
        val contextEmails: List<String>
    )

    private fun cleanHeaders(
        fromName: String?,
        fromEmail: String?,
        sender: String?,
        to: String?,
        preserveNulls: Boolean
    ): CleanedHeaders {
        val cleanedFromEmail = if (preserveNulls) fromEmail?.let(::cleanText) else cleanText(fromEmail)
        val cleanedSender = if (preserveNulls) sender?.let(::cleanText) else cleanText(sender)
        val cleanedTo = if (preserveNulls) to?.let(::cleanText) else cleanText(to)

        val contextEmails = buildList(3) {
            if (!cleanedFromEmail.isNullOrBlank() && !cleanedFromEmail.contains('*')) add(cleanedFromEmail)
            if (!cleanedSender.isNullOrBlank() && !cleanedSender.contains('*')) add(cleanedSender)
            if (!cleanedTo.isNullOrBlank() && !cleanedTo.contains('*')) add(cleanedTo)
        }

        var fromNameClean = if (preserveNulls) fromName?.let(::cleanText) else cleanText(fromName)
        if (fromNameClean != null && fromNameClean.contains('*')) {
            val unmasked = unmaskText(fromNameClean, contextEmails)
            fromNameClean = if (!unmasked.contains('*')) unmasked else {
                if (!cleanedFromEmail.isNullOrBlank() && !cleanedFromEmail.contains('*')) cleanedFromEmail
                else if (!cleanedSender.isNullOrBlank() && !cleanedSender.contains('*')) cleanedSender
                else unmasked
            }
        }

        val finalFromEmail = cleanedFromEmail?.let { if (it.contains('*')) unmaskText(it, contextEmails) else it }
        val finalSender = cleanedSender?.let { if (it.contains('*')) unmaskText(it, contextEmails) else it }
        val finalTo = cleanedTo?.let { if (it.contains('*')) unmaskText(it, contextEmails) else it }

        return CleanedHeaders(
            fromName = fromNameClean,
            fromEmail = finalFromEmail,
            sender = finalSender,
            to = finalTo,
            contextEmails = contextEmails
        )
    }

    /**
     * Sanitizes all fields in MailItem before Room DB persistence.
     * Provides explicit non-null defaults for createdAt and folder to guard
     * against NPE during Kotlin's synthetic copy() when Gson deserializes null values.
     */
    @Suppress("USELESS_ELVIS")
    fun cleanMailItem(mail: MailItem, defaultFolder: String? = null): MailItem {
        val headers = cleanHeaders(mail.fromName, mail.fromEmail, mail.sender, mail.to, preserveNulls = false)
        return mail.copy(
            subject = unmaskText(cleanText(mail.subject), headers.contextEmails),
            snippet = unmaskText(cleanText(mail.snippet), headers.contextEmails),
            sender = headers.sender.orEmpty(),
            fromName = headers.fromName.orEmpty(),
            fromEmail = headers.fromEmail.orEmpty(),
            to = headers.to.orEmpty(),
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
        val headers = cleanHeaders(details.fromName, details.fromEmail, details.sender, details.to, preserveNulls = true)
        return details.copy(
            subject = details.subject?.let { unmaskText(cleanText(it), headers.contextEmails) },
            snippet = details.snippet?.let { unmaskText(cleanText(it), headers.contextEmails) },
            sender = headers.sender,
            fromName = headers.fromName,
            fromEmail = headers.fromEmail,
            to = headers.to,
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
        val headers = cleanHeaders(preview.fromName, preview.fromEmail, preview.sender, preview.to, preserveNulls = false)
        return preview.copy(
            subject = unmaskText(cleanText(preview.subject), headers.contextEmails),
            snippet = unmaskText(cleanText(preview.snippet), headers.contextEmails),
            sender = headers.sender.orEmpty(),
            fromName = headers.fromName.orEmpty(),
            fromEmail = headers.fromEmail.orEmpty(),
            to = headers.to.orEmpty(),
            createdAt = (preview.createdAt as String?) ?: "",
            folder = (preview.folder as String?) ?: "inbox"
        )
    }
}
