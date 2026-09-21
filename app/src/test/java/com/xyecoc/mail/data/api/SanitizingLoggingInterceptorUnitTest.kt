package com.xyecoc.mail.data.api

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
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
}
