package com.xyecoc.mail.data.api

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

class SanitizingLoggingInterceptorUnitTest {

    @Test
    fun testPasswordsAndSecretsRedacted() {
        val input = """{"password": "secret_pass_123", "password_new": "new_pass", "secret": "ABCDEF2FA", "code": "654321"}"""
        val sanitized = ApiLogSanitizer.sanitize(input)

        assertFalse("Plaintext password leaked", sanitized.contains("secret_pass_123"))
        assertFalse("Plaintext new password leaked", sanitized.contains("new_pass"))
        assertFalse("Plaintext 2FA secret leaked", sanitized.contains("ABCDEF2FA"))
        assertFalse("Plaintext 2FA code leaked", sanitized.contains("654321"))
        assertTrue(sanitized.contains(""""password": "[REDACTED]""""))
    }

    @Test
    fun testBearerTokensRedacted() {
        val input = "Authorization: Bearer eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.e30.t-ID"
        val sanitized = ApiLogSanitizer.sanitize(input)

        assertFalse(sanitized.contains("eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.e30.t-ID"))
        assertTrue(sanitized.contains("Bearer [REDACTED]"))
    }

    @Test
    fun testMailBodyPathTokenRedacted() {
        val sanitized = ApiLogSanitizer.sanitize(
            "https://cdn.xyecoc.com/mail/sensitive-token/12345"
        )

        assertFalse(sanitized.contains("sensitive-token"))
        assertTrue(sanitized.contains("/mail/[REDACTED]/12345"))
    }

    @Test
    fun testSensitiveActionsDetected() {
        val interceptor = SanitizingLoggingInterceptor()
        val sensitiveReq = Request.Builder()
            .url("https://api.xyecoc.com/request")
            .post("""{"service": "account", "action": "authorization"}""".toRequestBody("application/json".toMediaType()))
            .build()

        assertTrue(interceptor.isSensitiveRequest(sensitiveReq))

        val nonSensitiveReq = Request.Builder()
            .url("https://api.xyecoc.com/request")
            .post("""{"service": "mail", "action": "default"}""".toRequestBody("application/json".toMediaType()))
            .build()

        assertFalse(interceptor.isSensitiveRequest(nonSensitiveReq))
    }

    @Test
    fun interceptorNeverLogsRequestOrResponseBodies() {
        val lines = mutableListOf<String>()
        val client = OkHttpClient.Builder()
            .addInterceptor(SanitizingLoggingInterceptor(isDebug = true, logger = lines::add))
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("""{"email":"private@example.test","two_factor":"secret-seed","refresh_token":"secret-refresh"}""".toResponseBody())
                    .build()
            }
            .build()

        client.newCall(
            Request.Builder()
                .url("https://api.xyecoc.com/request")
                .post("""{"action":"security","password":"secret-password"}""".toRequestBody("application/json".toMediaType()))
                .build()
        ).execute().use { }

        assertFalse(lines.joinToString().contains("private@example.test"))
        assertFalse(lines.joinToString().contains("secret-seed"))
        assertFalse(lines.joinToString().contains("secret-refresh"))
        assertFalse(lines.joinToString().contains("secret-password"))
    }

    @Test
    fun interceptorRedactsCdnPathTokensFromRequestAndResponseLogs() {
        val lines = mutableListOf<String>()
        val client = OkHttpClient.Builder()
            .addInterceptor(SanitizingLoggingInterceptor(isDebug = true, logger = lines::add))
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("<div>ok</div>".toResponseBody())
                    .build()
            }
            .build()

        client.newCall(
            Request.Builder()
                .url("https://cdn.xyecoc.com/mail/secret-jwt-token/98765")
                .get()
                .build()
        ).execute().use { }

        val logged = lines.joinToString("\n")
        assertFalse("CDN JWT token must not leak in debug logs", logged.contains("secret-jwt-token"))
        assertTrue("CDN URL path must be redacted in debug logs", logged.contains("/mail/[REDACTED]/98765"))
    }
}
