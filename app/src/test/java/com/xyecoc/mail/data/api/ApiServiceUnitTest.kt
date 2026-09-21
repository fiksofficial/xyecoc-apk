package com.xyecoc.mail.data.api

import com.google.gson.reflect.TypeToken
import com.xyecoc.mail.data.model.ApiResponse
import com.xyecoc.mail.data.model.RequestPayload
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

class ApiServiceUnitTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        try {
            server.shutdown()
        } catch (_: Exception) {}
    }

    @Test
    fun testOkHttpClientSingletonReusedAcrossInstances() {
        val api1 = ApiService()
        val api2 = ApiService()

        assertSame("Both ApiService instances must share the same OkHttpClient instance", api1.client, api2.client)
        assertSame("Both ApiService instances must share the same ConnectionPool", api1.client.connectionPool, api2.client.connectionPool)
    }

    @Test
    fun testSuccessfulRequestParsesData() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status": 1, "message": "OK", "token": "jwt_123"}"""))

        val api = ApiService(baseUrl = server.url("/").toString(), client = shortTimeoutClient())
        val response = api.request(RequestPayload(service = "test", action = "test"), object : TypeToken<ApiResponse<Any>>() {})

        assertTrue(response.isSuccess())
        assertEquals(1, response.status)
        assertNull(response.error)
        assertEquals("jwt_123", response.token)
    }

    @Test
    fun testNetworkFailureProducesExplicitFailureAndNonNullError() = runTest {
        server.shutdown() // Force network connection failure

        val api = ApiService(baseUrl = "http://127.0.0.1:19999", client = shortTimeoutClient())
        val response = api.request(RequestPayload(service = "test", action = "test"), object : TypeToken<ApiResponse<Any>>() {})

        assertFalse("isSuccess() must be false on network error", response.isSuccess())
        assertEquals(0, response.status)
        assertNotNull("error field must not be null on failure", response.error)
        assertTrue(response.error!!.isNotBlank())
    }

    @Test
    fun testHttp500ProducesExplicitFailureAndNonNullError() = runTest {
        server.enqueue(MockResponse().setResponseCode(500))

        val api = ApiService(baseUrl = server.url("/").toString(), client = shortTimeoutClient())
        val response = api.request(RequestPayload(service = "test", action = "test"), object : TypeToken<ApiResponse<Any>>() {})

        assertFalse(response.isSuccess())
        assertEquals(0, response.status)
        assertNotNull(response.error)
        assertTrue(response.error!!.contains("500"))
    }

    @Test
    fun testConcurrent401OnlyTriggersSingleRefreshTokenRequest() = runTest {
        var token = "expired_token"
        // 1. Initial requests return 401 / expired token
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status": 0, "message": "token expired"}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status": 0, "message": "token expired"}"""))
        // 2. Token refresh response
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status": 1, "token": "refreshed_token_456"}"""))
        // 3. Retried requests with new token
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status": 1, "message": "OK_1"}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status": 1, "message": "OK_2"}"""))

        val api = ApiService(
            baseUrl = server.url("/").toString(),
            client = shortTimeoutClient(),
            tokenProvider = { token },
            tokenSaver = { token = it }
        )

        val deferred1 = async { api.request(RequestPayload(service = "mail", action = "read", token = token), object : TypeToken<ApiResponse<Any>>() {}) }
        val deferred2 = async { api.request(RequestPayload(service = "mail", action = "delete", token = token), object : TypeToken<ApiResponse<Any>>() {}) }

        val results = awaitAll(deferred1, deferred2)
        assertEquals("refreshed_token_456", token)
        assertTrue(results.all { it.isSuccess() })

        val refreshRequests = (1..server.requestCount).map { server.takeRequest() }.filter { it.body.readUtf8().contains("refresh-token") }
        assertEquals("Only one refresh-token request should be executed despite concurrent 401s", 1, refreshRequests.size)
    }

    @Test
    fun testMailListResponseWithoutStatusFieldIsSuccessful() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"mails":[{"id":42,"subject":"Hello World"}]}"""))

        val api = ApiService(baseUrl = server.url("/").toString(), client = shortTimeoutClient())
        val response = api.request(RequestPayload(service = "mail", action = "default"), object : TypeToken<ApiResponse<Any>>() {})

        assertTrue("Response with mails list must be successful even if status is null", response.isSuccess())
        assertNull("Error must remain null for successful mail responses", response.error)
        assertNotNull(response.mails)
        assertEquals(1, response.mails?.size)
        assertEquals(42L, response.mails?.first()?.id)
    }

    private fun shortTimeoutClient() = ApiService.sharedClient.newBuilder()
        .connectTimeout(500, TimeUnit.MILLISECONDS)
        .readTimeout(500, TimeUnit.MILLISECONDS)
        .writeTimeout(500, TimeUnit.MILLISECONDS)
        .build()
}
