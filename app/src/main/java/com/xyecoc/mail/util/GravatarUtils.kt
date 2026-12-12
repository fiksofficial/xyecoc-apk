package com.xyecoc.mail.util

import com.xyecoc.mail.XyecocApp
import java.net.URLEncoder
import java.security.MessageDigest

object GravatarUtils {

    private const val MAX_CACHE_ENTRIES = 500
    private val cacheLock = Any()
    private val cache = object : LinkedHashMap<String, String>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean {
            return size > MAX_CACHE_ENTRIES
        }
    }

    fun clearCache() = synchronized(cacheLock) {
        cache.clear()
    }

    fun getUrl(rawEmail: String?): String = getUrl(rawEmail,
        runCatching { XyecocApp.instance.securePrefs.getAvatarProvider() }.getOrDefault("gravatar"),
    )

    internal fun getUrl(rawEmail: String?, provider: String): String {
        if (!RemoteConfigManager.avatarsEnabled) return ""
        if (rawEmail.isNullOrBlank()) return ""

        // Extract email if it's in the format "Name <email@domain.com>"
        val email = if (rawEmail.contains('<') && rawEmail.contains('>')) {
            rawEmail.substringAfter('<').substringBefore('>')
        } else {
            rawEmail
        }

        val trimmedEmail = email.trim()
        val safeEmail = trimmedEmail.lowercase()
        if (safeEmail.isBlank()) return ""

        if (provider == "local") return ""
        val cacheKey = "$provider:$safeEmail"

        synchronized(cacheLock) {
            cache[cacheKey]?.let { return it }
        }

        val url = if (provider == "ui_avatars") {
            "https://ui-avatars.com/api/?name=${URLEncoder.encode(trimmedEmail, "UTF-8")}&background=random"
        } else {
            val hash = md5Hex(safeEmail)
            when (provider) {
                "identicon" -> "https://www.gravatar.com/avatar/$hash?d=identicon"
                "monsterid" -> "https://www.gravatar.com/avatar/$hash?d=monsterid"
                "robohash" -> "https://robohash.org/$hash?set=set1"
                "robohash2" -> "https://robohash.org/$hash?set=set2" // Monsters
                "robohash3" -> "https://robohash.org/$hash?set=set3" // Disembodied heads
                "robohash4" -> "https://robohash.org/$hash?set=set4" // Kittens
                "robohash5" -> "https://robohash.org/$hash?set=set5" // Humans
                "dicebear_bottts" -> "https://api.dicebear.com/7.x/bottts/png?seed=$hash"
                "dicebear_adventurer" -> "https://api.dicebear.com/7.x/adventurer/png?seed=$hash"
                "dicebear_fun-emoji" -> "https://api.dicebear.com/7.x/fun-emoji/png?seed=$hash"
                else -> "https://www.gravatar.com/avatar/$hash?d=404"
            }
        }

        synchronized(cacheLock) {
            cache[cacheKey] = url
        }
        return url
    }

    private fun md5Hex(input: String): String {
        val bytes = MessageDigest.getInstance("MD5").digest(input.toByteArray(Charsets.UTF_8))
        val hexChars = CharArray(bytes.size * 2)
        val digits = HEX_DIGITS
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            hexChars[i * 2] = digits[v ushr 4]
            hexChars[i * 2 + 1] = digits[v and 0x0F]
        }
        return String(hexChars)
    }

    private val HEX_DIGITS = "0123456789abcdef".toCharArray()
}
