package com.xyecoc.mail.data.api

import com.google.gson.JsonParser
import com.xyecoc.mail.data.model.RequestPayload
import com.xyecoc.mail.data.repository.MailRepository
import com.xyecoc.mail.data.repository.SettingsRepository
import com.xyecoc.mail.util.SecurePrefs
import io.mockk.every
import io.mockk.mockk
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class MailActionRequestTest {
    private val prefs = mockk<SecurePrefs> { every { getToken() } returns "test-token" }

    @Test
    fun destinationIdsAreStringsOnTheWire() {
        for (action in listOf("move-to-folder", "move-to-tag")) {
            val payload = RequestPayload(
                service = "mail", action = "mail-action", token = "test-token",
                data = mapOf("id" to 92L, "action" to action, "value" to 5L),
            )
            val data = JsonParser.parseString(ApiService.serializeRequest(payload))
                .asJsonObject.getAsJsonObject("data")
            assertTrue(data["value"].asJsonPrimitive.isString)
            assertEquals("5", data["value"].asString)
        }
    }

    @Test
    fun blockAndSpamPreserveRequiredValuesAndReportTheServerResult() = runTest {
        MockWebServer().use { server ->
            val api = ApiService(baseUrl = server.url("/").toString(), tokenProvider = { null })
            val repo = MailRepository(api = api, prefs = prefs, db = null, dispatcher = null)
            server.enqueue(MockResponse().setBody("""{"status":1}"""))
            server.enqueue(MockResponse().setBody("""{"status":0,"message":"Action rejected"}"""))
            assertTrue(repo.blockSender(92L).isSuccess())
            assertFalse(repo.reportViolation(92L, "spam").isSuccess())
            for (action in listOf("block", "violation")) {
                val request = requireNotNull(server.takeRequest(5, TimeUnit.SECONDS))
                val json = JsonParser.parseString(request.body.readUtf8()).asJsonObject
                assertEquals("mail", json["service"].asString)
                assertEquals("mail-action", json["action"].asString)
                assertEquals("/inbox/", json["page_id"].asString)
                val data = json.getAsJsonObject("data")
                assertEquals(action, data["action"].asString)
                assertEquals(92L, data["id"].asLong)
                if (action == "block") assertTrue(data["value"].isJsonNull)
                else assertEquals("spam", data["value"].asString)
            }
            assertEquals(2, server.requestCount)
        }
    }

    @Test
    fun shortAliasUsesAdditionalAddressRegistration() = runTest {
        MockWebServer().use { server ->
            val api = ApiService(baseUrl = server.url("/").toString(), tokenProvider = { null })
            val settings = SettingsRepository(api = api, prefs = prefs, db = null)
            server.enqueue(MockResponse().setBody("""{"status":0,"message":"Taken"}"""))
            settings.createAlias("abc@xyecoc.com")
            val request = requireNotNull(server.takeRequest(5, TimeUnit.SECONDS))
            val json = JsonParser.parseString(request.body.readUtf8()).asJsonObject
            assertEquals("register", json["action"].asString)
            val data = json.getAsJsonObject("data")
            assertTrue(data["additional"].asBoolean)
            assertEquals("abc", data["email"].asString)
        }
    }
}
