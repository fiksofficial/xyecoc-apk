package com.xyecoc.mail.challenge

import com.google.gson.reflect.TypeToken
import com.xyecoc.mail.data.api.ApiService
import com.xyecoc.mail.data.model.ApiResponse
import com.xyecoc.mail.data.model.RequestPayload
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class Milestone2ChallengerApiServiceTest {

    private lateinit var primaryServer: MockWebServer
    private lateinit var cdnServer: MockWebServer

    @Before
    fun setUp() {
        primaryServer = MockWebServer()
        primaryServer.start()
        cdnServer = MockWebServer()
        cdnServer.start()
    }

    @After
    fun tearDown() {
        try {
            primaryServer.shutdown()
        } catch (_: Exception) {}
        try {
            cdnServer.shutdown()
        } catch (_: Exception) {}
    }

    private fun testHttpClient() = ApiService.sharedClient.newBuilder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(3, TimeUnit.SECONDS)
        .writeTimeout(3, TimeUnit.SECONDS)
        .build()

    // =========================================================================
    // 1. OMITTED STATUS FIELD AND security == "private"
    // =========================================================================

    @Test
    fun testOmittedStatusWithSecurityPrivate_TriggersTokenRefreshAndRetries() = runTest {
        var token = "expired_token_1"
        // 1. Primary returns {"security": "private"} with no status field
        primaryServer.enqueue(MockResponse().setResponseCode(200).setBody("""{"security": "private"}"""))
        // 2. Token refresh call returns new token
        primaryServer.enqueue(MockResponse().setResponseCode(200).setBody("""{"status": 1, "token": "refreshed_token_1"}"""))
        // 3. Retry with refreshed token succeeds
        primaryServer.enqueue(MockResponse().setResponseCode(200).setBody("""{"status": 1, "message": "Success after refresh"}"""))

        val api = ApiService(
            baseUrl = primaryServer.url("/").toString(),
            client = testHttpClient(),
            tokenProvider = { token },
            tokenSaver = { token = it }
        )

        val response = api.request(
            RequestPayload(service = "mail", action = "default"),
            object : TypeToken<ApiResponse<Any>>() {}
        )

        assertTrue("Request must be successful after token refresh", response.isSuccess())
        assertEquals("refreshed_token_1", token)
        assertEquals(3, primaryServer.requestCount)
    }

    @Test
    fun testOmittedStatusWithSecurityPrivate_WhenRefreshFails_ReturnsAuthError() = runTest {
        var token = "unrefreshable_token"
        // 1. Primary returns {"security": "private"}
        primaryServer.enqueue(MockResponse().setResponseCode(200).setBody("""{"security": "private"}"""))
        // 2. Token refresh call fails (HTTP 401)
        primaryServer.enqueue(MockResponse().setResponseCode(401).setBody("""{"status": 0, "error": "Invalid refresh token"}"""))

        val api = ApiService(
            baseUrl = primaryServer.url("/").toString(),
            client = testHttpClient(),
            tokenProvider = { token },
            tokenSaver = { token = it }
        )

        val response = api.request(
            RequestPayload(service = "mail", action = "default"),
            object : TypeToken<ApiResponse<Any>>() {}
        )

        assertFalse("Request must fail when token refresh fails", response.isSuccess())
        assertEquals("Authentication required", response.error)
        assertEquals(0, response.status)
        assertEquals("unrefreshable_token", token)
        assertEquals(2, primaryServer.requestCount)
    }

    @Test
    fun testOmittedStatusWithSecurityPrivate_RefreshTokenActionDoesNotInfiniteLoop() = runTest {
        var token = "loop_test_token"
        // If the refresh-token action itself returns {"security": "private"}, it must not recursively refresh
        primaryServer.enqueue(MockResponse().setResponseCode(200).setBody("""{"security": "private"}"""))

        val api = ApiService(
            baseUrl = primaryServer.url("/").toString(),
            client = testHttpClient(),
            tokenProvider = { token },
            tokenSaver = { token = it }
        )

        val response = api.request(
            RequestPayload(service = "account", action = "refresh-token"),
            object : TypeToken<ApiResponse<Any>>() {}
        )

        assertFalse(response.isSuccess())
        assertEquals("Authentication required", response.error)
        assertEquals(1, primaryServer.requestCount)
    }

    @Test
    fun testOmittedStatusWithSecurityPrivateAndMessage_TriggersRefresh() = runTest {
        var token = "expired_token_msg"
        primaryServer.enqueue(MockResponse().setResponseCode(200).setBody("""{"security": "private", "message": "session expired"}"""))
        primaryServer.enqueue(MockResponse().setResponseCode(200).setBody("""{"status": 1, "token": "fresh_tok_2"}"""))
        primaryServer.enqueue(MockResponse().setResponseCode(200).setBody("""{"status": 1, "message": "OK"}"""))

        val api = ApiService(
            baseUrl = primaryServer.url("/").toString(),
            client = testHttpClient(),
            tokenProvider = { token },
            tokenSaver = { token = it }
        )

        val response = api.request(
            RequestPayload(service = "mail", action = "view"),
            object : TypeToken<ApiResponse<Any>>() {}
        )

        assertTrue(response.isSuccess())
        assertEquals("fresh_tok_2", token)
        assertEquals(3, primaryServer.requestCount)
    }

    // =========================================================================
    // 2. HTTP 401 FROM PRIMARY API AND CDN ENDPOINTS
    // =========================================================================

    @Test
    fun testPrimaryApiHttp401WithJsonBody_TriggersTokenRefreshAndRetries() = runTest {
        var token = "expired_http401_tok"
        primaryServer.enqueue(MockResponse().setResponseCode(401).setBody("""{"status": 0, "message": "Unauthorized"}"""))
        primaryServer.enqueue(MockResponse().setResponseCode(200).setBody("""{"status": 1, "token": "refreshed_from_401"}"""))
        primaryServer.enqueue(MockResponse().setResponseCode(200).setBody("""{"status": 1, "message": "OK"}"""))

        val api = ApiService(
            baseUrl = primaryServer.url("/").toString(),
            client = testHttpClient(),
            tokenProvider = { token },
            tokenSaver = { token = it }
        )

        val response = api.request(
            RequestPayload(service = "mail", action = "default"),
            object : TypeToken<ApiResponse<Any>>() {}
        )

        assertTrue(response.isSuccess())
        assertEquals("refreshed_from_401", token)
        assertEquals(3, primaryServer.requestCount)
    }

    @Test
    fun testPrimaryApiHttp401WithHtmlErrorPage_TriggersTokenRefreshAndRetries() = runTest {
        var token = "expired_html401_tok"
        // Cloudflare / Nginx 401 HTML page
        primaryServer.enqueue(MockResponse().setResponseCode(401).setBody("<html><body><h1>401 Authorization Required</h1></body></html>"))
        primaryServer.enqueue(MockResponse().setResponseCode(200).setBody("""{"status": 1, "token": "refreshed_from_html401"}"""))
        primaryServer.enqueue(MockResponse().setResponseCode(200).setBody("""{"status": 1, "message": "OK"}"""))

        val api = ApiService(
            baseUrl = primaryServer.url("/").toString(),
            client = testHttpClient(),
            tokenProvider = { token },
            tokenSaver = { token = it }
        )

        val response = api.request(
            RequestPayload(service = "mail", action = "default"),
            object : TypeToken<ApiResponse<Any>>() {}
        )

        assertTrue("Should handle HTML 401 without JSON parse crash and retry", response.isSuccess())
        assertEquals("refreshed_from_html401", token)
        assertEquals(3, primaryServer.requestCount)
    }

    @Test
    fun testPrimaryApiHttp401WhenRefreshFails_ReturnsAuthError() = runTest {
        var token = "failed_401_tok"
        primaryServer.enqueue(MockResponse().setResponseCode(401).setBody("""{"status": 0, "message": "Unauthorized"}"""))
        primaryServer.enqueue(MockResponse().setResponseCode(401).setBody("""{"status": 0, "error": "Invalid token"}"""))

        val api = ApiService(
            baseUrl = primaryServer.url("/").toString(),
            client = testHttpClient(),
            tokenProvider = { token },
            tokenSaver = { token = it }
        )

        val response = api.request(
            RequestPayload(service = "mail", action = "default"),
            object : TypeToken<ApiResponse<Any>>() {}
        )

        assertFalse(response.isSuccess())
        assertEquals("Authentication required", response.error)
        assertEquals(0, response.status)
        assertEquals(2, primaryServer.requestCount)
    }

    @Test
    fun testCdnHttp401_TriggersTokenRefreshAndRetriesWithNewToken() = runTest {
        var token = "expired_cdn_token"
        // 1. CDN call 1 -> HTTP 401
        cdnServer.enqueue(MockResponse().setResponseCode(401).setBody("Unauthorized"))
        // 2. Primary API refresh-token -> HTTP 200 with new token
        primaryServer.enqueue(MockResponse().setResponseCode(200).setBody("""{"status": 1, "token": "refreshed_cdn_jwt"}"""))
        // 3. CDN call 2 (retry with new token) -> HTTP 200 HTML
        cdnServer.enqueue(MockResponse().setResponseCode(200).setBody("<div>Adversarial CDN Body</div>"))

        val api = ApiService(
            baseUrl = primaryServer.url("/").toString(),
            cdnUrl = cdnServer.url("/").toString(),
            client = testHttpClient(),
            tokenProvider = { token },
            tokenSaver = { token = it }
        )

        val html = api.fetchMailBodyHtml(mailId = 777L)
        assertEquals("<div>Adversarial CDN Body</div>", html)
        assertEquals("refreshed_cdn_jwt", token)
        assertEquals(2, cdnServer.requestCount)
        assertEquals(1, primaryServer.requestCount)
    }

    @Test
    fun testCdnHttp401WhenRefreshFails_ReturnsEmptyString() = runTest {
        var token = "dead_cdn_token"
        cdnServer.enqueue(MockResponse().setResponseCode(401).setBody("Unauthorized"))
        primaryServer.enqueue(MockResponse().setResponseCode(401).setBody("""{"status": 0, "message": "Invalid"}"""))

        val api = ApiService(
            baseUrl = primaryServer.url("/").toString(),
            cdnUrl = cdnServer.url("/").toString(),
            client = testHttpClient(),
            tokenProvider = { token },
            tokenSaver = { token = it }
        )

        val html = api.fetchMailBodyHtml(mailId = 778L)
        assertEquals("Must return empty string instead of raw error", "", html)
        assertEquals(1, cdnServer.requestCount)
        assertEquals(1, primaryServer.requestCount)
    }

    @Test
    fun testCdnSecurityPrivate_TriggersTokenRefreshAndRetries() = runTest {
        var token = "expired_cdn_sec_token"
        // 1. CDN call 1 -> HTTP 200 with {"security": "private"}
        cdnServer.enqueue(MockResponse().setResponseCode(200).setBody("""{"security": "private"}"""))
        // 2. Primary API refresh-token
        primaryServer.enqueue(MockResponse().setResponseCode(200).setBody("""{"status": 1, "token": "fresh_cdn_sec_jwt"}"""))
        // 3. CDN call 2 -> valid HTML
        cdnServer.enqueue(MockResponse().setResponseCode(200).setBody("<p>Valid Email Content</p>"))

        val api = ApiService(
            baseUrl = primaryServer.url("/").toString(),
            cdnUrl = cdnServer.url("/").toString(),
            client = testHttpClient(),
            tokenProvider = { token },
            tokenSaver = { token = it }
        )

        val html = api.fetchMailBodyHtml(mailId = 888L)
        assertEquals("<p>Valid Email Content</p>", html)
        assertEquals("fresh_cdn_sec_jwt", token)
        assertEquals(2, cdnServer.requestCount)
        assertEquals(1, primaryServer.requestCount)
    }

    @Test
    fun testCdnSecurityPrivateWhenRefreshFails_ReturnsEmptyString() = runTest {
        var token = "unrefreshable_cdn_token"
        cdnServer.enqueue(MockResponse().setResponseCode(200).setBody("""{"security": "private"}"""))
        primaryServer.enqueue(MockResponse().setResponseCode(401).setBody("""{"status": 0, "error": "Token expired"}"""))

        val api = ApiService(
            baseUrl = primaryServer.url("/").toString(),
            cdnUrl = cdnServer.url("/").toString(),
            client = testHttpClient(),
            tokenProvider = { token },
            tokenSaver = { token = it }
        )

        val html = api.fetchMailBodyHtml(mailId = 889L)
        assertEquals("Must return empty string and never raw json", "", html)
        assertEquals(1, cdnServer.requestCount)
        assertEquals(1, primaryServer.requestCount)
    }

    // =========================================================================
    // 3. LEGITIMATE ACCOUNT PROFILE DATA WITH security: "private" NOT TREATED AS AUTH ERRORS
    // =========================================================================

    @Test
    fun testLegitimateAccountProfile_WithId_NotTreatedAsAuthError() = runTest {
        var token = "account_token"
        primaryServer.enqueue(MockResponse().setResponseCode(200).setBody(
            """{"security": "private", "id": 1001, "email": "user@xyecoc.com"}"""
        ))

        val api = ApiService(
            baseUrl = primaryServer.url("/").toString(),
            client = testHttpClient(),
            tokenProvider = { token },
            tokenSaver = { token = it }
        )

        val response = api.request(
            RequestPayload(service = "account", action = "profile"),
            object : TypeToken<ApiResponse<Any>>() {}
        )

        assertTrue("Legitimate profile with id must succeed", response.isSuccess())
        assertNull(response.error)
        assertEquals(1001L, response.id)
        assertEquals("user@xyecoc.com", response.email)
        assertEquals("Token refresh must NOT be triggered for legitimate profile data", 1, primaryServer.requestCount)
        assertEquals("account_token", token)
    }

    @Test
    fun testLegitimateAccountProfile_WithFirstName_NotTreatedAsAuthError() = runTest {
        var token = "account_token"
        primaryServer.enqueue(MockResponse().setResponseCode(200).setBody(
            """{"security": "private", "first_name": "Ivan", "last_name": "Petrov"}"""
        ))

        val api = ApiService(
            baseUrl = primaryServer.url("/").toString(),
            client = testHttpClient(),
            tokenProvider = { token },
            tokenSaver = { token = it }
        )

        val response = api.request(
            RequestPayload(service = "account", action = "profile"),
            object : TypeToken<ApiResponse<Any>>() {}
        )

        assertTrue(response.isSuccess())
        assertNull(response.error)
        assertEquals("Ivan", response.firstName)
        assertEquals(1, primaryServer.requestCount)
    }

    @Test
    fun testLegitimateAccountProfile_WithSignature_NotTreatedAsAuthError() = runTest {
        var token = "account_token"
        primaryServer.enqueue(MockResponse().setResponseCode(200).setBody(
            """{"security": "private", "signature": "Regards,\nIvan", "signature_reply": true}"""
        ))

        val api = ApiService(
            baseUrl = primaryServer.url("/").toString(),
            client = testHttpClient(),
            tokenProvider = { token },
            tokenSaver = { token = it }
        )

        val response = api.request(
            RequestPayload(service = "account", action = "profile"),
            object : TypeToken<ApiResponse<Any>>() {}
        )

        assertTrue(response.isSuccess())
        assertNull(response.error)
        assertEquals("Regards,\nIvan", response.signature)
        assertEquals(1, primaryServer.requestCount)
    }

    @Test
    fun testLegitimateSecuritySettings_WithTwoFactorBoolean_NotTreatedAsAuthError() = runTest {
        var token = "account_token"
        primaryServer.enqueue(MockResponse().setResponseCode(200).setBody(
            """{"security": "private", "two_factor": true, "reserve_email": "backup@xyecoc.com"}"""
        ))

        val api = ApiService(
            baseUrl = primaryServer.url("/").toString(),
            client = testHttpClient(),
            tokenProvider = { token },
            tokenSaver = { token = it }
        )

        val response = api.request(
            RequestPayload(service = "account", action = "security"),
            object : TypeToken<ApiResponse<Any>>() {}
        )

        assertTrue(response.isSuccess())
        assertNull(response.error)
        assertTrue(response.isTwoFactorEnabled())
        assertEquals("backup@xyecoc.com", response.reserveEmail)
        assertEquals(1, primaryServer.requestCount)
    }

    @Test
    fun testLegitimateSecuritySettings_WithTwoFactorInteger_NotTreatedAsAuthError() = runTest {
        var token = "account_token"
        primaryServer.enqueue(MockResponse().setResponseCode(200).setBody(
            """{"security": "private", "two_factor": 1}"""
        ))

        val api = ApiService(
            baseUrl = primaryServer.url("/").toString(),
            client = testHttpClient(),
            tokenProvider = { token },
            tokenSaver = { token = it }
        )

        val response = api.request(
            RequestPayload(service = "account", action = "security"),
            object : TypeToken<ApiResponse<Any>>() {}
        )

        assertTrue(response.isSuccess())
        assertNull(response.error)
        assertTrue(response.isTwoFactorEnabled())
        assertEquals(1, primaryServer.requestCount)
    }

    @Test
    fun testLegitimateSecuritySettings_WithReserveEmailOnly_NotTreatedAsAuthError() = runTest {
        var token = "account_token"
        primaryServer.enqueue(MockResponse().setResponseCode(200).setBody(
            """{"security": "private", "reserve_email": "recovery@example.com"}"""
        ))

        val api = ApiService(
            baseUrl = primaryServer.url("/").toString(),
            client = testHttpClient(),
            tokenProvider = { token },
            tokenSaver = { token = it }
        )

        val response = api.request(
            RequestPayload(service = "account", action = "security"),
            object : TypeToken<ApiResponse<Any>>() {}
        )

        assertTrue(response.isSuccess())
        assertNull(response.error)
        assertEquals("recovery@example.com", response.reserveEmail)
        assertEquals(1, primaryServer.requestCount)
    }

    // =========================================================================
    // 4. CONCURRENT REQUESTS TRIGGERING TOKEN REFRESH SIMULTANEOUSLY
    // =========================================================================

    @Test
    fun testConcurrentApiRequestsTriggering401_ExecuteExactlyOneRefreshTokenCall() = runTest {
        var token = "expired_concurrent_401"
        val refreshCount = AtomicInteger(0)
        val initialFailures = ConcurrentHashMap.newKeySet<String>()

        primaryServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val body = request.body.readUtf8()
                if (body.contains("\"action\":\"refresh-token\"") || body.contains("\"action\": \"refresh-token\"")) {
                    refreshCount.incrementAndGet()
                    // Artificial delay to keep mutex locked during concurrent entries
                    Thread.sleep(60)
                    return MockResponse().setResponseCode(200)
                        .setBody("""{"status": 1, "token": "refreshed_concurrent_jwt_401"}""")
                }

                // Check which token was passed
                val hasRefreshed = body.contains("refreshed_concurrent_jwt_401") ||
                    request.getHeader("Cookie")?.contains("refreshed_concurrent_jwt_401") == true

                if (!hasRefreshed) {
                    return MockResponse().setResponseCode(401)
                        .setBody("""{"status": 0, "message": "unauthorized"}""")
                }

                return MockResponse().setResponseCode(200)
                    .setBody("""{"status": 1, "message": "OK"}""")
            }
        }

        val api = ApiService(
            baseUrl = primaryServer.url("/").toString(),
            client = testHttpClient(),
            tokenProvider = { token },
            tokenSaver = { token = it }
        )

        // Launch 10 concurrent requests
        val count = 10
        val results = withContext(Dispatchers.IO) {
            (1..count).map { i ->
                async {
                    api.request(
                        RequestPayload(service = "mail", action = "action_$i", token = token),
                        object : TypeToken<ApiResponse<Any>>() {}
                    )
                }
            }.awaitAll()
        }

        assertEquals("refreshed_concurrent_jwt_401", token)
        assertEquals("All $count concurrent requests must succeed", count, results.count { it.isSuccess() })
        assertEquals(
            "Exactly ONE refresh-token call must be executed despite $count concurrent requests",
            1,
            refreshCount.get()
        )
    }

    @Test
    fun testConcurrentApiRequestsWithSecurityPrivate_ExecuteExactlyOneRefreshTokenCall() = runTest {
        var token = "expired_concurrent_sec"
        val refreshCount = AtomicInteger(0)

        primaryServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val body = request.body.readUtf8()
                if (body.contains("\"action\":\"refresh-token\"") || body.contains("\"action\": \"refresh-token\"")) {
                    refreshCount.incrementAndGet()
                    Thread.sleep(60)
                    return MockResponse().setResponseCode(200)
                        .setBody("""{"status": 1, "token": "refreshed_concurrent_jwt_sec"}""")
                }

                val hasRefreshed = body.contains("refreshed_concurrent_jwt_sec") ||
                    request.getHeader("Cookie")?.contains("refreshed_concurrent_jwt_sec") == true

                if (!hasRefreshed) {
                    return MockResponse().setResponseCode(200)
                        .setBody("""{"security": "private"}""")
                }

                return MockResponse().setResponseCode(200)
                    .setBody("""{"status": 1, "message": "OK"}""")
            }
        }

        val api = ApiService(
            baseUrl = primaryServer.url("/").toString(),
            client = testHttpClient(),
            tokenProvider = { token },
            tokenSaver = { token = it }
        )

        val count = 10
        val results = withContext(Dispatchers.IO) {
            (1..count).map { i ->
                async {
                    api.request(
                        RequestPayload(service = "mail", action = "inbox_$i", token = token),
                        object : TypeToken<ApiResponse<Any>>() {}
                    )
                }
            }.awaitAll()
        }

        assertEquals("refreshed_concurrent_jwt_sec", token)
        assertEquals(count, results.count { it.isSuccess() })
        assertEquals(
            "Only ONE refresh request should be made for concurrent security:private responses",
            1,
            refreshCount.get()
        )
    }

    @Test
    fun testConcurrentCdnAndApiRequests_ExecuteExactlyOneRefreshTokenCall() = runTest {
        var token = "expired_mix_token"
        val refreshCount = AtomicInteger(0)

        primaryServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val body = request.body.readUtf8()
                if (body.contains("\"action\":\"refresh-token\"") || body.contains("\"action\": \"refresh-token\"")) {
                    refreshCount.incrementAndGet()
                    Thread.sleep(60)
                    return MockResponse().setResponseCode(200)
                        .setBody("""{"status": 1, "token": "refreshed_mix_jwt"}""")
                }

                val hasRefreshed = body.contains("refreshed_mix_jwt") ||
                    request.getHeader("Cookie")?.contains("refreshed_mix_jwt") == true

                if (!hasRefreshed) {
                    return MockResponse().setResponseCode(401)
                        .setBody("""{"status": 0, "message": "unauthorized"}""")
                }

                return MockResponse().setResponseCode(200)
                    .setBody("""{"status": 1, "message": "OK"}""")
            }
        }

        cdnServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path ?: ""
                val isRefreshed = path.contains("refreshed_mix_jwt") ||
                    request.getHeader("Cookie")?.contains("refreshed_mix_jwt") == true

                if (!isRefreshed) {
                    return MockResponse().setResponseCode(401).setBody("Unauthorized")
                }

                return MockResponse().setResponseCode(200)
                    .setBody("<div>Concurrent CDN Content</div>")
            }
        }

        val api = ApiService(
            baseUrl = primaryServer.url("/").toString(),
            cdnUrl = cdnServer.url("/").toString(),
            client = testHttpClient(),
            tokenProvider = { token },
            tokenSaver = { token = it }
        )

        // 5 API requests and 5 CDN requests concurrent
        val (apiResults, cdnResults) = withContext(Dispatchers.IO) {
            val apiDeferred = (1..5).map { i ->
                async {
                    api.request(
                        RequestPayload(service = "mail", action = "fetch_$i", token = token),
                        object : TypeToken<ApiResponse<Any>>() {}
                    )
                }
            }
            val cdnDeferred = (1..5).map { i ->
                async {
                    api.fetchMailBodyHtml(mailId = 1000L + i)
                }
            }
            apiDeferred.awaitAll() to cdnDeferred.awaitAll()
        }

        assertEquals("refreshed_mix_jwt", token)
        assertEquals(5, apiResults.count { it.isSuccess() })
        assertEquals(5, cdnResults.count { it == "<div>Concurrent CDN Content</div>" })
        assertEquals("Only one refresh-token call executed across mixed CDN/API calls", 1, refreshCount.get())
    }

    @Test
    fun testConcurrentApiRequestsWhenRefreshFails_AllFailGracefullyWithoutDeadlock() = runTest {
        var token = "expired_fatal_token"

        primaryServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val body = request.body.readUtf8()
                if (body.contains("\"action\":\"refresh-token\"") || body.contains("\"action\": \"refresh-token\"")) {
                    Thread.sleep(40)
                    return MockResponse().setResponseCode(401)
                        .setBody("""{"status": 0, "error": "Invalid refresh token"}""")
                }

                return MockResponse().setResponseCode(401)
                    .setBody("""{"status": 0, "message": "unauthorized"}""")
            }
        }

        val api = ApiService(
            baseUrl = primaryServer.url("/").toString(),
            client = testHttpClient(),
            tokenProvider = { token },
            tokenSaver = { token = it }
        )

        val count = 8
        val results = withContext(Dispatchers.IO) {
            (1..count).map { i ->
                async {
                    api.request(
                        RequestPayload(service = "mail", action = "fatal_$i", token = token),
                        object : TypeToken<ApiResponse<Any>>() {}
                    )
                }
            }.awaitAll()
        }

        assertEquals(count, results.size)
        assertTrue("All requests must fail gracefully when refresh fails", results.all { !it.isSuccess() })
        assertTrue("All requests must have error set", results.all { it.error == "Authentication required" })
    }
}
