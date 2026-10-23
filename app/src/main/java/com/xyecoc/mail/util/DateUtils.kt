package com.xyecoc.mail.util

import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoField
import java.util.Locale

object DateUtils {
    // java.time formatters are immutable and safe to reuse across threads.
    private val outputFormat = DateTimeFormatter.ofPattern("dd MMM, HH:mm")

    fun formatDate(rawDate: String?): String {
        if (rawDate.isNullOrBlank()) return ""
        return try {
            val parsed = DateTimeFormatter.ISO_DATE_TIME.parse(rawDate.trim().replace(' ', 'T'))
            val date =
                if (parsed.isSupported(ChronoField.INSTANT_SECONDS)) {
                    LocalDateTime.ofInstant(Instant.from(parsed), ZoneId.systemDefault())
                } else {
                    LocalDateTime.from(parsed)
                }
            outputFormat.withLocale(Locale.getDefault()).format(date)
        } catch (_: DateTimeException) {
            rawDate.substringBefore('T')
        }
    }

    fun formatFileSize(bytes: Long): String {
        if (bytes < 1024) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024) return String.format(Locale.US, "%.1f KB", kb)
        val mb = kb / 1024.0
        return String.format(Locale.US, "%.1f MB", mb)
    }
}
