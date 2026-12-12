package com.xyecoc.mail.util

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast

object ExternalLinks {
    const val TELEGRAM_SUPPORT = "https://t.me/m/cvuQusUtYzZk"

    fun openSupport(context: Context) {
        val telegram = Intent(Intent.ACTION_VIEW, Uri.parse(TELEGRAM_SUPPORT))
            .setPackage("org.telegram.messenger")
        if (runCatching { context.startActivity(telegram) }.isFailure && !open(context, TELEGRAM_SUPPORT)) {
            Toast.makeText(context, "Не удалось открыть Telegram или браузер", Toast.LENGTH_SHORT).show()
        }
    }

    private val ALLOWED_SCHEMES = setOf("https", "http", "mailto", "tel")

    fun open(context: Context, url: String): Boolean = runCatching {
        val uri = Uri.parse(url)
        if (uri.scheme?.lowercase() !in ALLOWED_SCHEMES) return false
        context.startActivity(Intent(Intent.ACTION_VIEW, uri))
        true
    }
        .getOrDefault(false)
}
