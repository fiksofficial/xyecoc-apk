package com.xyecoc.mail.data.api

import android.util.Log
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import okhttp3.HttpUrl.Companion.toHttpUrl
import okio.Buffer

class SanitizingLoggingInterceptor(
    private val isDebug: Boolean = try { com.xyecoc.mail.BuildConfig.DEBUG } catch (_: Exception) { true },
    private val logger: (String) -> Unit = { Log.d("XyecocApi", it) }
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (isDebug) {
            val safeUrl = request.url.newBuilder().removeAllQueryParameters("token").build()
            logger("${request.method} $safeUrl")
        }
        val response = chain.proceed(request)
        if (isDebug) logger("${response.code} ${request.url.host}${request.url.encodedPath}")
        return response
    }

    internal fun isSensitiveRequest(request: Request): Boolean {
        val urlStr = request.url.toString().lowercase()
        if (urlStr.contains("token=") || urlStr.contains("secret=") || urlStr.contains("password=")) {
            return true
        }

        val requestBody = request.body ?: return false
        try {
            val buffer = Buffer()
            requestBody.writeTo(buffer)
            val peek = ApiLogSanitizer.sanitize(buffer.readUtf8(minOf(buffer.size, 2048L))).lowercase()
            for (action in SENSITIVE_ACTIONS) {
                if (peek.contains("\"action\":\"$action\"") || peek.contains("\"action\": \"$action\"")) {
                    return true
                }
            }
        } catch (_: Exception) {
            return true
        }
        return false
    }

    companion object {
        val SENSITIVE_ACTIONS = setOf(
            "authorization",
            "register",
            "2fa-check",
            "2fa-generate",
            "forgot-password",
            "password-change",
            "refresh-token"
        )
    }
}

object ApiLogSanitizer {
    private val PATTERNS = listOf(
        Regex("""(?i)("password(?:_old|_new|_repeat)?"\s*:\s*)"(?:[^"\\]|\\.)*"""") to """$1"[REDACTED]"""",
        Regex("""(?i)("secret"\s*:\s*)"(?:[^"\\]|\\.)*"""") to """$1"[REDACTED]"""",
        Regex("""(?i)("code"\s*:\s*)"(?:[^"\\]|\\.)*"""") to """$1"[REDACTED]"""",
        Regex("""(?i)("token"\s*:\s*)"(?:[^"\\]|\\.)*"""") to """$1"[REDACTED]"""",
        Regex("""(?i)(Bearer\s+)[A-Za-z0-9_\-\.]+""") to """$1[REDACTED]""",
        Regex("""(?i)(token=)[^;&\s]+""") to """$1[REDACTED]""",
        Regex("""(?i)(authorization=)[^;&\s]+""") to """$1[REDACTED]""",
        Regex("""(?i)(/mail/)[^/?#]+(/\d+(?:[/?#]|$))""") to "${'$'}1[REDACTED]${'$'}2"
    )

    fun sanitize(message: String): String {
        var result = message
        for ((pattern, replacement) in PATTERNS) {
            result = pattern.replace(result, replacement)
        }
        return result
    }
}
