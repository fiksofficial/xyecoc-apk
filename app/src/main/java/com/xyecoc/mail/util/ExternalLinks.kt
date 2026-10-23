package com.xyecoc.mail.util

import android.content.Context
import android.content.Intent
import android.net.Uri

object ExternalLinks {
    fun open(context: Context, url: String): Boolean = runCatching {
        val uri = Uri.parse(url)
        if (uri.scheme?.lowercase() !in setOf("https", "http", "mailto", "tel")) return false
        context.startActivity(Intent(Intent.ACTION_VIEW, uri))
        true
    }
        .getOrDefault(false)
}
