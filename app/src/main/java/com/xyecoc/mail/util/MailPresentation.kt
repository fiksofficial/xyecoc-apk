package com.xyecoc.mail.util

import com.xyecoc.mail.data.model.MailDetails

object MailPresentation {
    fun escapeHtml(value: String): String =
        value
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&#39;")

    fun plainTextHtml(value: String): String =
        escapeHtml(value).replace("\r\n", "\n").replace("\r", "\n").replace("\n", "<br>")

    fun replyAddress(mail: MailDetails): String {
        val raw =
            CloudflareUtils.cleanText(mail.fromEmail).ifBlank {
                CloudflareUtils.cleanText(mail.sender)
            }
        return if ('<' in raw && '>' in raw) raw.substringAfter('<').substringBefore('>').trim()
        else raw.trim()
    }

    fun replyQuote(mail: MailDetails, html: String): String = buildString {
        append("<br><br><blockquote>")
        append("<b>От:</b> ").append(escapeHtml(mail.getDisplayName()))
        append(" &lt;").append(escapeHtml(replyAddress(mail))).append("&gt;<br>")
        append("<b>Кому:</b> ")
            .append(escapeHtml(CloudflareUtils.cleanText(mail.to)))
            .append("<br>")
        append("<b>Дата:</b> ")
            .append(escapeHtml(DateUtils.formatDate(mail.createdAt)))
            .append("<br>")
        append("<b>Тема:</b> ").append(escapeHtml(mail.getDisplaySubject())).append("<br><br>")
        append(CloudflareUtils.cleanHtml(html)).append("</blockquote>")
    }
}
