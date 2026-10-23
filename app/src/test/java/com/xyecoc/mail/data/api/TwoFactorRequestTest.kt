package com.xyecoc.mail.data.api

import com.google.gson.JsonParser
import com.xyecoc.mail.data.model.ApiResponse
import com.xyecoc.mail.data.repository.AuthRepository
import com.xyecoc.mail.data.repository.SettingsRepository
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class TwoFactorRequestTest {
    private lateinit var server: MockWebServer
    private lateinit var api: ApiService

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        api = ApiService(baseUrl = server.url("/").toString(), tokenProvider = { null })
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun rejectCode() {
        server.enqueue(MockResponse().setBody("""{"status":0,"message":"Invalid code"}"""))
    }

    @Test
    fun loginCodeRequestContainsTheNonEmptySecretRequiredByTheWebsite() = runTest {
        rejectCode()
        AuthRepository(api = api, prefs = null, db = null)
            .verify2fa("account@xyecoc.com", "TestPass8", "123456")

        val request = server.takeRequest(5, TimeUnit.SECONDS)
        assertNotNull(request)
        val json = JsonParser.parseString(request!!.body.readUtf8()).asJsonObject
        assertEquals("account", json["service"].asString)
        assertEquals("2fa-check", json["action"].asString)
        val data = json.getAsJsonObject("data")
        assertEquals("n/a", data["secret"].asString)
        assertEquals("123456", data["code"].asString)
        assertEquals("account@xyecoc.com", data["email"].asString)
        assertFalse(data["remove_auth"].asBoolean)
    }

    @Test
    fun settingsCodeChecksAlsoContainTheRequiredSecret() = runTest {
        val repo = SettingsRepository(api = api, prefs = null, db = null)
        for (remove in listOf(false, true)) {
            rejectCode()
            repo.check2fa("account@xyecoc.com", "TestPass8", "123456", remove)
            val request = server.takeRequest(5, TimeUnit.SECONDS)
            assertNotNull(request)
            val json = JsonParser.parseString(request!!.body.readUtf8()).asJsonObject
            assertEquals("2fa-check", json["action"].asString)
            val data = json.getAsJsonObject("data")
            assertEquals("n/a", data["secret"].asString)
            assertEquals(remove, data["remove_auth"].asBoolean)
        }
    }

    @Test
    fun qrResponseWithAnEmptySecretCannotStartEnrollment() {
        for (secret in listOf(null, "", "   ")) {
            val response = ApiResponse<Any>(status = 1, qr = "otpauth://totp/test", secret = secret)
            assertNull(response.getTwoFactorQrData())
        }
        val response = ApiResponse<Any>(status = 1, qr = "otpauth://totp/test", secret = "TESTSEED")
        assertEquals("TESTSEED", response.getTwoFactorQrData()?.secret)
    }

    @Test
    fun emptyEnrollmentSecretIsRejectedBeforeTheNetworkRequest() = runTest {
        val repo = SettingsRepository(api = api, prefs = null, db = null)
        for (secret in listOf("", "   ")) {
            val response =
                repo.verifyAndEnable2fa("account@xyecoc.com", "TestPass8", secret, "123456")
            assertFalse(response.isSuccess())
            assertEquals(0, server.requestCount)
        }
    }

    @Test
    fun enrollmentUsesTheGeneratedSecretInsteadOfTheLoginPlaceholder() = runTest {
        rejectCode()
        SettingsRepository(api = api, prefs = null, db = null)
            .verifyAndEnable2fa("account@xyecoc.com", "TestPass8", "TESTSEED", "123456")

        val request = server.takeRequest(5, TimeUnit.SECONDS)
        assertNotNull(request)
        val json = JsonParser.parseString(request!!.body.readUtf8()).asJsonObject
        assertEquals("2fa-update", json["action"].asString)
        assertEquals("TESTSEED", json.getAsJsonObject("data")["secret"].asString)
    }
}
