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

    private val CF_ANY_TAG_DATA_CFEMAIL_REGEX = Regex(
        """<(?!a\b)(?<tag>[a-zA-Z0-9]+)\b(?<pre>[^>]*)data-cfemail=(?<quote>["']?)(?<hex>[0-9a-fA-F]+)\k<quote>(?<post>[^>]*)>(?<inner>[\s\S]*?)<\/\k<tag>>""",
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
     * Checks if inner content represents an obfuscated placeholder string or masked email.
     * Preserves images or custom non-placeholder text (e.g. "Support Team", "Click here").
     */
    fun isPlaceholder(content: String, decodedEmail: String? = null): Boolean {
        val trimmed = content.trim()
        if (trimmed.isEmpty()) return true
        if (trimmed.contains("<img", ignoreCase = true) || trimmed.contains("<svg", ignoreCase = true)) {
            return false
        }
        val textOnly = trimmed.replace(Regex("<[^>]*>"), "").trim()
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

        val placeholderPattern = Regex(
            """^\[email(?:&#160;|&nbsp;|&#xA0;|&#xa0;|\u00a0|\s)?protected\]$""",
            RegexOption.IGNORE_CASE
        )
        return placeholderPattern.matches(textOnly)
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
        val pattern = buildString {
            append("^")
            var inWildcard = false
            for (ch in masked) {
                if (ch == '*') {
                    if (!inWildcard) {
                        append(".*")
                        inWildcard = true
                    }
                } else {
                    inWildcard = false
                    append(Regex.escape(ch.toString()))
                }
            }
            append("$")
        }
        return Regex(pattern).matches(target)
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

        val maskedEmailRegex = Regex("""\b([a-zA-Z0-9._%+-]*\*[a-zA-Z0-9._%*+-]*)@([a-zA-Z0-9.-]+\.[a-zA-Z]{2,})\b""")
        var result = maskedEmailRegex.replace(text) { match ->
            val masked = match.value
            val matchFound = candidates.firstOrNull { matchesMasked(masked, it) }
            matchFound ?: masked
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
        val parts = token.split('.')
        if (parts.size < 2) return null
        return try {
            val payload = parts[1]
            val decodedBytes = try {
                java.util.Base64.getUrlDecoder().decode(payload)
            } catch (_: Throwable) {
                val cleanPayload = payload.replace('-', '+').replace('_', '/')
                val padded = when (cleanPayload.length % 4) {
                    2 -> "$cleanPayload=="
                    3 -> "$cleanPayload="
                    else -> cleanPayload
                }
                try {
                    java.util.Base64.getDecoder().decode(padded)
                } catch (_: Throwable) {
                    android.util.Base64.decode(padded, android.util.Base64.DEFAULT)
                }
            }
            val jsonStr = String(decodedBytes, Charsets.UTF_8)
            val emailRegex = Regex(""""(?:email|sub|username|user)"\s*:\s*"([^"]+)"""", RegexOption.IGNORE_CASE)
            val matches = emailRegex.findAll(jsonStr)
            for (m in matches) {
                val candidate = m.groupValues[1]
                if (candidate.contains('@') && !candidate.contains('*')) {
                    return candidate.trim()
                }
            }
            val usernameRegex = Regex(""""(?:username|user|email|sub)"\s*:\s*"([a-zA-Z0-9._-]+)"""", RegexOption.IGNORE_CASE)
            val userMatch = usernameRegex.find(jsonStr)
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

        // 2. Remove script tags if present
        result = CF_SCRIPT_REGEX.replace(result, "")

        // 3. Decode <a ... data-cfemail="HEX" ...>inner</a>
        result = CF_A_DATA_CFEMAIL_REGEX.replace(result) { match ->
            val hex = match.groups["hex"]?.value.orEmpty()
            val email = decodeEmail(hex)
            if (email != null) {
                val inner = match.groups["inner"]?.value.orEmpty()
                if (isPlaceholder(inner, email)) email else inner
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
                if (isPlaceholder(inner, email)) email else inner
            } else {
                match.value
            }
        }

        // 5. Decode any other tag with data-cfemail (span, div, font, etc.)
        result = CF_ANY_TAG_DATA_CFEMAIL_REGEX.replace(result) { match ->
            val hex = match.groups["hex"]?.value.orEmpty()
            val email = decodeEmail(hex)
            if (email != null) {
                val inner = match.groups["inner"]?.value.orEmpty()
                if (isPlaceholder(inner, email)) email else inner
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
        result = result.replace(Regex("""[^\S\r\n]{2,}"""), " ").trim()

        // 9. Unmask any remaining masked emails using known email
        result = unmaskText(result)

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
        if (!html.contains("email-protection", ignoreCase = true) &&
            !html.contains("email-decode", ignoreCase = true) &&
            !html.contains("__cf_email__", ignoreCase = true) &&
            !html.contains("data-cfemail", ignoreCase = true) &&
            !html.contains("[email", ignoreCase = true) &&
            !html.contains('*')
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
                val displayText = if (isPlaceholder(inner, email)) email else inner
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
                val displayText = if (isPlaceholder(inner, email)) email else inner
                """<a${pre}href="mailto:$email"${post}>$displayText</a>"""
            } else {
                match.value
            }
        }

        // 4. Replace any other tag (span, div, font, b, etc.) with data-cfemail
        result = CF_ANY_TAG_DATA_CFEMAIL_REGEX.replace(result) { match ->
            val hex = match.groups["hex"]?.value.orEmpty()
            val email = decodeEmail(hex)
            if (email != null) {
                val inner = match.groups["inner"]?.value.orEmpty()
                val displayText = if (isPlaceholder(inner, email)) email else inner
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

        // 7. Unmask any plain masked emails in the HTML if known email matches
        result = unmaskText(result)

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
        val cleanedFromEmail = cleanText(mail.fromEmail)
        val cleanedSender = cleanText(mail.sender)
        val cleanedTo = cleanText(mail.to)

        val contextEmails = listOf(cleanedFromEmail, cleanedSender, cleanedTo).filter { it.isNotBlank() && !it.contains('*') }

        var fromNameClean = cleanText(mail.fromName)
        if (fromNameClean.contains('*')) {
            val unmasked = unmaskText(fromNameClean, contextEmails)
            fromNameClean = if (!unmasked.contains('*')) unmasked else {
                if (cleanedFromEmail.isNotBlank() && !cleanedFromEmail.contains('*')) cleanedFromEmail
                else if (cleanedSender.isNotBlank() && !cleanedSender.contains('*')) cleanedSender
                else unmasked
            }
        }

        val finalFromEmail = if (cleanedFromEmail.contains('*')) unmaskText(cleanedFromEmail, contextEmails) else cleanedFromEmail
        val finalSender = if (cleanedSender.contains('*')) unmaskText(cleanedSender, contextEmails) else cleanedSender
        val finalTo = if (cleanedTo.contains('*')) unmaskText(cleanedTo, contextEmails) else cleanedTo

        return mail.copy(
            subject = unmaskText(cleanText(mail.subject), contextEmails),
            snippet = unmaskText(cleanText(mail.snippet), contextEmails),
            sender = finalSender,
            fromName = fromNameClean,
            fromEmail = finalFromEmail,
            to = finalTo,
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
        val cleanedFromEmail = details.fromEmail?.let { cleanText(it) }
        val cleanedSender = details.sender?.let { cleanText(it) }
        val cleanedTo = details.to?.let { cleanText(it) }

        val contextEmails = listOfNotNull(cleanedFromEmail, cleanedSender, cleanedTo).filter { it.isNotBlank() && !it.contains('*') }

        var fromNameClean = details.fromName?.let { cleanText(it) }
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

        return details.copy(
            subject = details.subject?.let { unmaskText(cleanText(it), contextEmails) },
            snippet = details.snippet?.let { unmaskText(cleanText(it), contextEmails) },
            sender = finalSender,
            fromName = fromNameClean,
            fromEmail = finalFromEmail,
            to = finalTo,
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
        val cleanedFromEmail = cleanText(preview.fromEmail)
        val cleanedSender = cleanText(preview.sender)
        val cleanedTo = cleanText(preview.to)

        val contextEmails = listOf(cleanedFromEmail, cleanedSender, cleanedTo).filter { it.isNotBlank() && !it.contains('*') }

        var fromNameClean = cleanText(preview.fromName)
        if (fromNameClean.contains('*')) {
            val unmasked = unmaskText(fromNameClean, contextEmails)
            fromNameClean = if (!unmasked.contains('*')) unmasked else {
                if (cleanedFromEmail.isNotBlank() && !cleanedFromEmail.contains('*')) cleanedFromEmail
                else if (cleanedSender.isNotBlank() && !cleanedSender.contains('*')) cleanedSender
                else unmasked
            }
        }

        val finalFromEmail = if (cleanedFromEmail.contains('*')) unmaskText(cleanedFromEmail, contextEmails) else cleanedFromEmail
        val finalSender = if (cleanedSender.contains('*')) unmaskText(cleanedSender, contextEmails) else cleanedSender
        val finalTo = if (cleanedTo.contains('*')) unmaskText(cleanedTo, contextEmails) else cleanedTo

        return preview.copy(
            subject = unmaskText(cleanText(preview.subject), contextEmails),
            snippet = unmaskText(cleanText(preview.snippet), contextEmails),
            sender = finalSender,
            fromName = fromNameClean,
            fromEmail = finalFromEmail,
            to = finalTo,
            createdAt = (preview.createdAt as String?) ?: "",
            folder = (preview.folder as String?) ?: "inbox"
        )
    }
}
