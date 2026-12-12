package com.xyecoc.mail.data.api

import com.google.gson.reflect.TypeToken
import com.xyecoc.mail.data.model.ApiResponse
import com.xyecoc.mail.data.model.RequestPayload
import com.xyecoc.mail.data.model.MailItem
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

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
    fun testRequestUrlUsesApiEndpoint() {
        val api = ApiService(baseUrl = "https://api.xyecoc.com")
        assertEquals("https://api.xyecoc.com/request", api.effectiveRequestUrl())
    }

    @Test
    fun testRequestUrlNormalizesRemoteConfigEndpoint() {
        val api = ApiService(baseUrl = "https://example.test/api/request")
        assertEquals("https://example.test/api/request", api.effectiveRequestUrl())
    }

    @Test
    fun testRequestUrlTrimsTrailingSlashAfterRequestPath() {
        val api = ApiService(baseUrl = "https://example.test/api/request/")
        assertEquals("https://example.test/api/request", api.effectiveRequestUrl())
    }

    @Test
    fun retryDelayHonorsRetryAfterAndCapsLongWaits() {
        assertEquals(3_000L, ApiService.retryDelayMs(attempt = 2, retryAfterSeconds = 3L))
        assertEquals(30_000L, ApiService.retryDelayMs(attempt = 2, retryAfterSeconds = 120L))
        assertEquals(1_000L, ApiService.retryDelayMs(attempt = 2, retryAfterSeconds = null))
    }

    @Test
    fun parsesRetryAfterDeltaAndHttpDate() {
        assertEquals(4L, ApiService.parseRetryAfterSeconds("4"))
        assertEquals(0L, ApiService.parseRetryAfterSeconds("-4"))
        val futureHttpDate = ZonedDateTime.now(java.time.ZoneOffset.UTC).plusSeconds(90)
            .format(DateTimeFormatter.RFC_1123_DATE_TIME)
        val parsedHttpDate = ApiService.parseRetryAfterSeconds(futureHttpDate)
        assertNotNull(parsedHttpDate)
        assertTrue("Expected relative delta around 90s, got $parsedHttpDate", parsedHttpDate!! in 60L..120L)
        val pastHttpDate = ZonedDateTime.now(java.time.ZoneOffset.UTC).minusSeconds(60)
            .format(DateTimeFormatter.RFC_1123_DATE_TIME)
        assertEquals(0L, ApiService.parseRetryAfterSeconds(pastHttpDate))
        assertNull(ApiService.parseRetryAfterSeconds("invalid"))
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
        server.enqueue(MockResponse().setResponseCode(500))
        server.enqueue(MockResponse().setResponseCode(500))

        val api = ApiService(baseUrl = server.url("/").toString(), client = shortTimeoutClient())
        val response = api.request(RequestPayload(service = "mail", action = "default"), object : TypeToken<ApiResponse<Any>>() {})

        assertFalse(response.isSuccess())
        assertEquals(0, response.status)
        assertNotNull(response.error)
        assertTrue(response.error!!.contains("500"))
        assertEquals(3, server.requestCount)
        assertEquals(500, response.httpStatusCode)
    }

    @Test
    fun testHttp400IsNotRetried() = runTest {
        server.enqueue(MockResponse().setResponseCode(400).setBody("bad request"))
        val api = ApiService(baseUrl = server.url("/").toString(), client = shortTimeoutClient())

        val response = api.request(
            RequestPayload(service = "mail", action = "message-new"),
            object : TypeToken<ApiResponse<Any>>() {}
        )

        assertEquals(400, response.httpStatusCode)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun testHttp401RefreshesAndRetriesWithNewToken() = runTest {
        var token = "expired.token.value"
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"status":0,"message":"expired"}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":1,"data":{"token":"fresh.token.value"}}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":1,"message":"OK"}"""))

        val api = ApiService(
            baseUrl = server.url("/").toString(),
            client = shortTimeoutClient(),
            tokenProvider = { token },
            tokenSaver = { token = it }
        )
        val response = api.request(
            RequestPayload(service = "mail", action = "default"),
            object : TypeToken<ApiResponse<Any>>() {}
        )

        assertTrue(response.isSuccess())
        assertEquals("fresh.token.value", token)
        val requests = (1..server.requestCount).map { server.takeRequest() }
        assertTrue(requests[1].body.readUtf8().contains("refresh-token"))
        assertEquals("authorization=expired.token.value", requests[1].getHeader("Cookie"))
        assertTrue(requests[2].body.readUtf8().contains("fresh.token.value"))
    }

    @Test
    fun testMalformedJsonDoesNotRetryMutation() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("not-json"))
        val api = ApiService(baseUrl = server.url("/").toString(), client = shortTimeoutClient())

        val response = api.request(
            RequestPayload(service = "mail", action = "message-new"),
            object : TypeToken<ApiResponse<Any>>() {}
        )

        assertFalse(response.isSuccess())
        assertEquals("Malformed response must not resubmit a mutation", 1, server.requestCount)
    }

    @Test
    fun testNetworkFailureDoesNotRetryMutation() = runTest {
        server.shutdown()
        val api = ApiService(baseUrl = "http://127.0.0.1:19998", client = shortTimeoutClient())

        val response = api.request(
            RequestPayload(service = "mail", action = "message-new"),
            object : TypeToken<ApiResponse<Any>>() {}
        )

        assertFalse(response.isSuccess())
    }

    @Test
    fun testSuccessfulPrivateResponseDoesNotAttemptAuthRefresh() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":1,"security":"private","tags":[]}"""))
        val api = ApiService(
            baseUrl = server.url("/").toString(),
            client = shortTimeoutClient(),
            tokenProvider = { "valid-token" }
        )

        val response = api.request(
            RequestPayload(service = "mail", action = "tags"),
            object : TypeToken<ApiResponse<Any>>() {}
        )

        assertTrue(response.isSuccess())
        assertEquals(1, server.requestCount)
    }

    @Test
    fun securityPrivateAccountResponseWithoutStatusIsSuccessfulAndDoesNotRefresh() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody(
            """{"id":39140,"email":"user@example.test","two_factor":"SEED","reserve_email":"backup@example.test","security":"private","service":"account","action":"security"}"""
        ))
        val api = ApiService(
            baseUrl = server.url("/").toString(),
            client = shortTimeoutClient(),
            tokenProvider = { "valid-token" }
        )

        val response = api.request(
            RequestPayload(service = "account", action = "security"),
            object : TypeToken<ApiResponse<Any>>() {}
        )

        assertTrue(response.isSuccess())
        assertTrue(response.isTwoFactorEnabled())
        assertEquals("backup@example.test", response.reserveEmail)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun requestSerializerOmitsAbsentTopLevelFieldsButPreservesPayloadData() {
        val json = ApiService.serializeRequest(
            RequestPayload(service = "account", action = "security", token = "t")
        )
        assertTrue(json.contains("\"token\":\"t\""))
        assertFalse(json.contains("\"draft\""))
        assertFalse(json.contains("\"draft_id\""))
        assertFalse(json.contains("\"page\""))
        assertFalse(json.contains("\"search_text\""))
        assertTrue(json.contains("\"data\":null"))
    }

    @Test
    fun testConcurrent401OnlyTriggersSingleRefreshTokenRequest() = runTest {
        var token = "expired_token"
        val initialFailures = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        val refreshCount = java.util.concurrent.atomic.AtomicInteger()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val body = request.body.readUtf8()
                if (body.contains("refresh-token") || body.contains("\"action\": \"refresh-token\"")) {
                    refreshCount.incrementAndGet()
                    return MockResponse().setResponseCode(200)
                        .setBody("""{"status":1,"token":"refreshed_token_456"}""")
                }
                val action = if (body.contains("\"action\":\"read\"")) "read" else "delete"
                val requestToken = if (body.contains("refreshed_token_456")) "fresh" else "expired"
                if (requestToken == "expired" && initialFailures.add(action)) {
                    return MockResponse().setResponseCode(401)
                        .setBody("""{"status":0,"message":"token expired"}""")
                }
                return MockResponse().setResponseCode(200).setBody("""{"status":1,"message":"OK"}""")
            }
        }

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

        assertEquals("Only one refresh-token request should be executed despite concurrent 401s", 1, refreshCount.get())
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

    @Test
    fun testSecurityPrivateWithoutStatusTriggersTokenRefreshAndRetries() = runTest {
        var token = "expired_token_123"
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"security": "private"}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status": 1, "token": "fresh_token_789"}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status": 1, "message": "OK"}"""))

        val api = ApiService(
            baseUrl = server.url("/").toString(),
            client = shortTimeoutClient(),
            tokenProvider = { token },
            tokenSaver = { token = it }
        )

        val response = api.request(
            RequestPayload(service = "mail", action = "default"),
            object : TypeToken<ApiResponse<Any>>() {}
        )

        assertTrue(response.isSuccess())
        assertEquals("fresh_token_789", token)
        assertEquals(3, server.requestCount)
    }

    @Test
    fun testAuthErrorWithoutStatusFieldTriggersTokenRefresh() = runTest {
        var token = "expired_token_val"
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"message":"token expired","error":"token expired"}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":1,"token":"new_valid_token"}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":1,"message":"OK"}"""))

        val api = ApiService(
            baseUrl = server.url("/").toString(),
            client = shortTimeoutClient(),
            tokenProvider = { token },
            tokenSaver = { token = it }
        )

        val response = api.request(
            RequestPayload(service = "mail", action = "default"),
            object : TypeToken<ApiResponse<Any>>() {}
        )

        assertTrue("Request must succeed after token refresh", response.isSuccess())
        assertEquals("new_valid_token", token)
        assertEquals(3, server.requestCount)
    }

    @Test
    fun testCdnHttp401TriggersTokenRefreshAndRetries() = runTest {
        var token = "expired_cdn_token"
        val cdnServer = MockWebServer()
        cdnServer.start()
        try {
            // CDN call 1 -> 401
            cdnServer.enqueue(MockResponse().setResponseCode(401).setBody("Unauthorized"))
            // API refresh call -> 200 with new token
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status": 1, "token": "refreshed_cdn_jwt"}"""))
            // CDN call 2 (retry) -> 200 with HTML
            cdnServer.enqueue(MockResponse().setResponseCode(200).setBody("<div>Test Email Body</div>"))

            val api = ApiService(
                baseUrl = server.url("/").toString(),
                cdnUrl = cdnServer.url("/").toString(),
                client = shortTimeoutClient(),
                tokenProvider = { token },
                tokenSaver = { token = it }
            )

            val html = api.fetchMailBodyHtml(mailId = 100L)
            assertEquals("<div>Test Email Body</div>", html)
            assertEquals("refreshed_cdn_jwt", token)
            assertEquals(2, cdnServer.requestCount)
            assertEquals(1, server.requestCount)
        } finally {
            cdnServer.shutdown()
        }
    }

    @Test
    fun testCdnSecurityPrivateTriggersTokenRefreshAndRetries() = runTest {
        var token = "expired_cdn_token_2"
        val cdnServer = MockWebServer()
        cdnServer.start()
        try {
            // CDN call 1 -> 200 with {"security": "private"}
            cdnServer.enqueue(MockResponse().setResponseCode(200).setBody("""{"security": "private"}"""))
            // API refresh call -> 200 with new token
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status": 1, "token": "fresh_cdn_jwt"}"""))
            // CDN call 2 (retry) -> 200 with HTML
            cdnServer.enqueue(MockResponse().setResponseCode(200).setBody("<p>Valid Message</p>"))

            val api = ApiService(
                baseUrl = server.url("/").toString(),
                cdnUrl = cdnServer.url("/").toString(),
                client = shortTimeoutClient(),
                tokenProvider = { token },
                tokenSaver = { token = it }
            )

            val html = api.fetchMailBodyHtml(mailId = 200L)
            assertEquals("<p>Valid Message</p>", html)
            assertEquals("fresh_cdn_jwt", token)
            assertEquals(2, cdnServer.requestCount)
            assertEquals(1, server.requestCount)
        } finally {
            cdnServer.shutdown()
        }
    }

    @Test
    fun testCdnSecurityPrivateWhenRefreshFailsDoesNotReturnJson() = runTest {
        var token = "dead_token"
        val cdnServer = MockWebServer()
        cdnServer.start()
        try {
            cdnServer.enqueue(MockResponse().setResponseCode(200).setBody("""{"security": "private"}"""))
            // Refresh call fails
            server.enqueue(MockResponse().setResponseCode(401).setBody("""{"status": 0, "message": "unauthorized"}"""))

            val api = ApiService(
                baseUrl = server.url("/").toString(),
                cdnUrl = cdnServer.url("/").toString(),
                client = shortTimeoutClient(),
                tokenProvider = { token },
                tokenSaver = { token = it }
            )

            val html = api.fetchMailBodyHtml(mailId = 300L)
            assertEquals("Should return empty string instead of raw JSON error", "", html)
        } finally {
            cdnServer.shutdown()
        }
    }

    @Test
    fun testFolderAndTagResponseOmittingStatusFieldIsSuccessful() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody(
            """{"folders":[{"id":10,"name":"Work"}],"tags":[{"id":20,"name":"Urgent","color":"#FF0000"}]}"""
        ))

        val api = ApiService(
            baseUrl = server.url("/").toString(),
            client = shortTimeoutClient(),
            tokenProvider = { "valid_token" }
        )

        val response = api.request(
            RequestPayload(service = "mail", action = "folders_tags"),
            object : TypeToken<ApiResponse<Any>>() {}
        )

        assertTrue("Response with folders and tags must be successful even when status is omitted", response.isSuccess())
        assertNull(response.error)
        assertEquals(1, response.folders?.size)
        assertEquals("Work", response.folders?.first()?.name)
        assertEquals(1, response.tags?.size)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun testRealBackendMailDefaultWithSecurityPrivateDoesNotTriggerAuthError() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody(
            """{"mails":[{"id":105,"subject":"Real Inbox Mail","from_email":"sender@xyecoc.com"}],"folders":[{"id":10,"name":"Work"}],"tags":[{"id":20,"name":"Urgent","color":"#FF0000"}],"total":{"inbox":1},"service":"mail","action":"default","security":"private"}"""
        ))

        val api = ApiService(
            baseUrl = server.url("/").toString(),
            client = shortTimeoutClient(),
            tokenProvider = { "valid_jwt_token" }
        )

        val response = api.request(
            RequestPayload(service = "mail", action = "default"),
            object : TypeToken<ApiResponse<Any>>() {}
        )

        assertTrue("mail/default with security:private and mails payload must succeed", response.isSuccess())
        assertNull("error must be null for valid mail/default response", response.error)
        assertEquals(1, response.mails?.size)
        assertEquals(105L, response.mails?.first()?.id)
        assertEquals("Must not trigger refresh-token on valid mail/default response", 1, server.requestCount)
    }

    @Test
    fun testRealBackendAccountSecurityAndProfileWithUserRowStatusZeroSucceeds() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody(
            """{"id":39140,"email":"fiks@xyecoc.com","first_name":"Фикс","last_name":".","status":0,"storage_used":932.77,"storage_total":1050000,"signature":null,"signature_reply":false,"signature_new":false,"two_factor":"JLGUW2MB3XYMHA2RHYUEF3ASFOPT4MMF","reserve_email":"fiksyt@proton.me","service":"account","action":"security","security":"private"}"""
        ))

        val api = ApiService(
            baseUrl = server.url("/").toString(),
            client = shortTimeoutClient(),
            tokenProvider = { "valid_jwt_token" }
        )

        val response = api.request(
            RequestPayload(service = "account", action = "security"),
            object : TypeToken<ApiResponse<Any>>() {}
        )

        assertTrue("account/security with user row status:0 must be treated as successful", response.isSuccess())
        assertNull("error must be null when status:0 comes from user profile row", response.error)
        assertTrue(response.isTwoFactorEnabled())
        assertEquals("fiksyt@proton.me", response.reserveEmail)
        assertEquals("Must not trigger refresh-token on valid account/security response", 1, server.requestCount)
    }

    @Test
    fun testRealBackendPrivateEndpointsWithSecurityPrivateDoNotTriggerAuthError() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody(
            """{"data":{"id":500,"subject":"View Mail","from_email":"a@b.com"},"service":"mail","action":"view","security":"private"}"""
        ))
        server.enqueue(MockResponse().setResponseCode(200).setBody(
            """{"filters":[{"id":1,"from":"spam@example.com","contains":"","folder":0,"action":"delete"}],"service":"account","action":"filters","security":"private"}"""
        ))
        server.enqueue(MockResponse().setResponseCode(200).setBody(
            """{"addresses":[{"id":2,"email":"alias@xyecoc.com"}],"service":"account","action":"addresses","security":"private"}"""
        ))

        val api = ApiService(
            baseUrl = server.url("/").toString(),
            client = shortTimeoutClient(),
            tokenProvider = { "valid_jwt_token" }
        )

        val viewResp = api.request(RequestPayload(service = "mail", action = "view"), object : TypeToken<ApiResponse<Any>>() {})
        val filtersResp = api.request(RequestPayload(service = "account", action = "filters"), object : TypeToken<ApiResponse<Any>>() {})
        val addressesResp = api.request(RequestPayload(service = "account", action = "addresses"), object : TypeToken<ApiResponse<Any>>() {})

        assertTrue(viewResp.isSuccess())
        assertNull(viewResp.error)
        assertTrue(filtersResp.isSuccess())
        assertNull(filtersResp.error)
        assertTrue(addressesResp.isSuccess())
        assertNull(addressesResp.error)
        assertEquals(3, server.requestCount)
    }

    @Test
    fun testPrivateEndpointBusinessErrorsDoNotTriggerRefreshAndPreserveMessage() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody(
            """{"status":0,"message":"sent_denied","service":"mail","action":"message-new","security":"private"}"""
        ))
        server.enqueue(MockResponse().setResponseCode(200).setBody(
            """{"status":0,"message":"passwords not match","service":"account","action":"password-check","security":"private"}"""
        ))
        server.enqueue(MockResponse().setResponseCode(200).setBody(
            """{"status":0,"message":"code not match","service":"account","action":"2fa-update","security":"private"}"""
        ))
        server.enqueue(MockResponse().setResponseCode(200).setBody(
            """{"status":0,"message":"max users","service":"account","action":"register","security":"private"}"""
        ))
        server.enqueue(MockResponse().setResponseCode(200).setBody(
            """{"status":0,"message":"invalid data","service":"mail","action":"folder-new","security":"private"}"""
        ))

        val api = ApiService(
            baseUrl = server.url("/").toString(),
            client = shortTimeoutClient(),
            tokenProvider = { "valid_jwt_token" }
        )

        val sentResp = api.request(RequestPayload(service = "mail", action = "message-new"), object : TypeToken<ApiResponse<Any>>() {})
        val passResp = api.request(RequestPayload(service = "account", action = "password-check"), object : TypeToken<ApiResponse<Any>>() {})
        val codeResp = api.request(RequestPayload(service = "account", action = "2fa-update"), object : TypeToken<ApiResponse<Any>>() {})
        val maxUsersResp = api.request(RequestPayload(service = "account", action = "register"), object : TypeToken<ApiResponse<Any>>() {})
        val invalidDataResp = api.request(RequestPayload(service = "mail", action = "folder-new"), object : TypeToken<ApiResponse<Any>>() {})

        assertFalse(sentResp.isSuccess())
        assertEquals("sent_denied", sentResp.message)
        assertEquals("sent_denied", sentResp.error)

        assertFalse(passResp.isSuccess())
        assertEquals("passwords not match", passResp.message)
        assertEquals("passwords not match", passResp.error)

        assertFalse(codeResp.isSuccess())
        assertEquals("code not match", codeResp.message)

        assertFalse(maxUsersResp.isSuccess())
        assertEquals("max users", maxUsersResp.message)

        assertFalse(invalidDataResp.isSuccess())
        assertEquals("invalid data", invalidDataResp.message)

        assertEquals("Must not trigger refresh-token on business errors", 5, server.requestCount)
    }

    @Test
    fun testAuthenticationRequiredErrorTriggersTokenRefresh() = runTest {
        var token = "expired.jwt"
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"error":"authentication_required"}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":1,"token":"refreshed.jwt"}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":1,"mails":[],"security":"private"}"""))

        val api = ApiService(
            baseUrl = server.url("/").toString(),
            client = shortTimeoutClient(),
            tokenProvider = { token },
            tokenSaver = { token = it }
        )

        val resp = api.request(RequestPayload(service = "mail", action = "default"), object : TypeToken<ApiResponse<Any>>() {})
        assertTrue(resp.isSuccess())
        assertEquals("refreshed.jwt", token)
        assertEquals(3, server.requestCount)
    }

    @Test
    fun testTranslateErrorMapsBackendCodesToRussianMessages() {
        assertEquals("Этот почтовый адрес уже занят", ApiService.translateError("email exists", "fallback"))
        assertEquals("Некорректные данные (проверьте длину и формат полей)", ApiService.translateError("invalid data", "fallback"))
        assertEquals("Неверный логин или пароль", ApiService.translateError("authenticate error", "fallback"))
        assertEquals("Неверный пароль или пароли не совпадают", ApiService.translateError("passwords not match", "fallback"))
        assertEquals("Неверный код двухфакторной аутентификации (2FA)", ApiService.translateError("code not match", "fallback"))
        assertEquals("Достигнут лимит дополнительных адресов (максимум 2)", ApiService.translateError("max users", "fallback"))
        assertEquals("sent_denied", ApiService.translateError("sent_denied", "fallback"))
    }

    private fun shortTimeoutClient() = ApiService.sharedClient.newBuilder()
        .connectTimeout(500, TimeUnit.MILLISECONDS)
        .readTimeout(500, TimeUnit.MILLISECONDS)
        .writeTimeout(500, TimeUnit.MILLISECONDS)
        .build()
}
