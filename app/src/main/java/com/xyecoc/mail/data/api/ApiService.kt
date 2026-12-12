package com.xyecoc.mail.data.api

import android.util.Log
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonNull
import com.google.gson.reflect.TypeToken
import com.xyecoc.mail.data.model.ApiResponse
import com.xyecoc.mail.data.model.RequestPayload
import com.xyecoc.mail.util.RemoteConfigManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.TimeUnit

class ApiService(
    val baseUrl: String = DEFAULT_BASE_URL,
    val cdnUrl: String = DEFAULT_CDN_URL,
    val client: OkHttpClient = sharedClient,
    private val tokenProvider: () -> String? = {
        runCatching { com.xyecoc.mail.XyecocApp.instance.securePrefs.getToken() }.getOrNull()
    },
    private val tokenSaver: (String) -> Unit = { token ->
        runCatching {
            com.xyecoc.mail.XyecocApp.instance.securePrefs.saveToken(token)
            SocketManager.shared.updateToken(token)
        }
    }
) {
    private val gson: Gson = sharedGson
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    private fun getEffectiveUrl(): String {
        if (baseUrl != DEFAULT_BASE_URL) {
            return normalizeRequestUrl(baseUrl)
        }
        val rcUrl = try { RemoteConfigManager.apiBaseUrl } catch (_: Throwable) { "" }
        return if (rcUrl.isNotBlank()) normalizeRequestUrl(rcUrl) else "$baseUrl/request"
    }

    private fun normalizeRequestUrl(url: String): String {
        val normalized = url.trimEnd('/')
        return if (normalized.endsWith("/request")) normalized else "$normalized/request"
    }

    internal fun effectiveRequestUrl(): String = getEffectiveUrl()

    suspend fun <T> request(
        payload: RequestPayload,
        typeToken: TypeToken<ApiResponse<T>>,
        canRetryAuth: Boolean = true
    ): ApiResponse<T> = withContext(Dispatchers.IO) {
        val maxRetries = try {
            RemoteConfigManager.apiRetryCount.toInt().coerceIn(1, 5)
        } catch (_: Throwable) {
            3
        }
        var attempt = 0
        var lastError = "Network error"
        var lastHttpStatusCode: Int? = null

        val effectiveToken = if (payload.token.isNotBlank()) {
            payload.token
        } else {
            tokenProvider() ?: ""
        }
        val effectivePayload = if (payload.token != effectiveToken && effectiveToken.isNotBlank()) {
            payload.copy(token = effectiveToken)
        } else {
            payload
        }
        val retryLimit = if (effectivePayload.action in RETRYABLE_ACTIONS) maxRetries else 1

        while (attempt < retryLimit) {
            attempt++
            try {
                val jsonBody = serializeRequest(effectivePayload)
                val request = Request.Builder()
                    .url(getEffectiveUrl())
                    .header("Cache-Control", "no-transform")
                    .apply {
                        if (effectiveToken.isNotBlank()) {
                            header("Cookie", "authorization=$effectiveToken")
                        }
                    }
                    .post(jsonBody.toRequestBody(jsonMediaType))
                    .build()

                val response = client.newCall(request).execute()
                val responseCode = response.code
                val isHttpAuthError = responseCode == 401
                val retryAfterSeconds = parseRetryAfterSeconds(response.header("Retry-After"))
                val responseBody = response.use { it.body?.string().orEmpty() }
                if (isHttpAuthError || (responseCode in 200..299 && responseBody.isNotBlank())) {
                    val parsed = if (isHttpAuthError && responseBody.isBlank()) {
                        ApiResponse(status = 0, message = "HTTP 401")
                    } else try {
                        gson.fromJson<ApiResponse<T>>(responseBody, typeToken.type)
                    } catch (e: Exception) {
                        if (isHttpAuthError) {
                            ApiResponse(status = 0, message = "HTTP 401")
                        } else {
                            return@withContext ApiResponse(
                                status = 0,
                                message = "Invalid API response",
                                error = "Invalid API response"
                            )
                        }
                    } ?: return@withContext ApiResponse(
                        status = 0,
                        message = if (isHttpAuthError) "HTTP 401" else "Empty API response",
                        error = if (isHttpAuthError) null else "Empty API response"
                    )

                    val msg = parsed.message?.lowercase() ?: ""
                    val err = parsed.error?.lowercase() ?: ""
                    val isAuthMessage = (parsed.status == 0 || parsed.status == null) &&
                        (msg.contains("authenticate") || msg.contains("expired") || msg.contains("invalid token") || msg.contains("token") ||
                            err.contains("authentication_required") || err.contains("unauthorized") || err.contains("authenticate"))
                    val isSecurityPrivateAuthError = parsed.status != 1 &&
                        parsed.security == "private" &&
                        !parsed.hasValidPayload &&
                        (parsed.status == null || msg.isBlank() || isAuthMessage)

                    val isAuthError = isHttpAuthError || isAuthMessage || isSecurityPrivateAuthError

                    if (isAuthError && canRetryAuth && effectivePayload.action != "refresh-token" && effectivePayload.action != "authorization") {
                        Log.w("XyecocApi", "Token expired or auth error ($msg) on ${effectivePayload.service}/${effectivePayload.action}. Refreshing token...")
                        val newToken = tryRefreshToken(effectiveToken)
                        if (!newToken.isNullOrBlank()) {
                            Log.i("XyecocApi", "Token refreshed successfully. Retrying ${effectivePayload.service}/${effectivePayload.action}...")
                            return@withContext request(effectivePayload.copy(token = newToken), typeToken, canRetryAuth = false)
                        }
                    }

                    val finalResponse = if (isAuthError && (parsed.error.isNullOrBlank() || parsed.error == "authentication_required")) {
                        parsed.copy(error = "Authentication required", status = 0)
                    } else if (parsed.status == 0 && !(parsed.hasPrivateAccountPayload && parsed.message == null) && parsed.error.isNullOrBlank()) {
                        parsed.copy(error = parsed.message ?: "Request failed with status 0")
                    } else {
                        parsed
                    }
                    Log.i("XyecocApi", "<- ${effectivePayload.service}/${effectivePayload.action} http=$responseCode ok=${finalResponse.isSuccess()}")
                    return@withContext finalResponse
                } else {
                    lastError = "HTTP error: $responseCode"
                    lastHttpStatusCode = responseCode
                    if (responseCode in 500..599 || responseCode == 429) {
                        if (attempt < retryLimit) delay(retryDelayMs(attempt, retryAfterSeconds))
                        continue
                    }
                    return@withContext ApiResponse(
                        status = 0,
                        message = lastError,
                        error = lastError,
                        httpStatusCode = responseCode
                    )
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.e("XyecocApi", "Attempt $attempt/$retryLimit failed: ${e.message}", e)
                lastError = e.localizedMessage ?: "Network error"
                if (attempt < retryLimit) delay(retryDelayMs(attempt, null))
            }
        }
        ApiResponse(status = 0, message = lastError, error = lastError, httpStatusCode = lastHttpStatusCode)
    }

    internal suspend fun tryRefreshToken(oldToken: String): String? = refreshMutex.withLock {
        withContext(Dispatchers.IO) {
            if (oldToken.isBlank()) return@withContext null

            val currentToken = tokenProvider().orEmpty()
            if (currentToken != oldToken) {
                return@withContext currentToken.takeIf {
                    it.isNotBlank() && refreshedTokensBySource.get()[oldToken] == it
                }
            }

            try {
                val refreshPayload = RequestPayload(
                    service = "account",
                    action = "refresh-token",
                    token = oldToken,
                    data = mapOf("token" to oldToken)
                )
                val jsonBody = serializeRequest(refreshPayload)
                val request = Request.Builder()
                    .url(getEffectiveUrl())
                    .header("Cache-Control", "no-transform")
                    .apply {
                        if (oldToken.isNotBlank()) {
                            header("Cookie", "authorization=$oldToken")
                        }
                    }
                    .post(jsonBody.toRequestBody(jsonMediaType))
                    .build()
                val refreshedToken = client.newCall(request).execute().use { response ->
                    val body = response.body?.string().orEmpty()
                    if (!response.isSuccessful || body.isBlank()) return@use null
                    val resp = gson.fromJson<ApiResponse<Any>>(body, ANY_RESPONSE_TYPE.type)
                    val newToken = resp.extractToken()
                    if (resp.isSuccess()) newToken?.takeIf { it.isNotBlank() } else null
                }
                if (!refreshedToken.isNullOrBlank()) {
                    if (tokenProvider() == oldToken) {
                        synchronized(refreshStateLock) {
                            if (tokenProvider() == oldToken) {
                                tokenSaver(refreshedToken)
                                rememberRefresh(oldToken, refreshedToken)
                                return@withContext refreshedToken
                            }
                        }
                    }
                    return@withContext tokenProvider()?.takeIf {
                        it == refreshedTokensBySource.get()[oldToken]
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.e("XyecocApi", "Token refresh request failed", e)
            }
            null
        }
    }

    suspend fun fetchMailBodyHtml(
        mailId: Long,
        explicitToken: String? = null,
        canRetryAuth: Boolean = true
    ): String = withContext(Dispatchers.IO) {
        val currentToken = if (!explicitToken.isNullOrBlank()) {
            explicitToken
        } else {
            tokenProvider().orEmpty()
        }

        try {
            val url = cdnUrl.trimEnd('/').toHttpUrl().newBuilder()
                .addPathSegment("mail")
                .addPathSegment(currentToken)
                .addPathSegment(mailId.toString())
                .build()

            val request = Request.Builder()
                .url(url)
                .header("User-Agent", "XyecocMail/1.0.3 (Android)")
                .apply {
                    if (currentToken.isNotBlank()) {
                        header("Cookie", "authorization=$currentToken")
                    }
                }
                .build()

            val (code, body) = client.newCall(request).execute().use { response ->
                response.code to response.body?.string().orEmpty()
            }

            val isPrivateBody = code in 200..299 && isSecurityPrivateResponse(body)
            val isCdnAuthError = code == 401 || isPrivateBody

            if (isCdnAuthError && canRetryAuth && currentToken.isNotBlank()) {
                Log.w("XyecocApi", "CDN auth error (HTTP $code). Refreshing token for mailId=$mailId...")
                val newToken = tryRefreshToken(currentToken)
                if (!newToken.isNullOrBlank()) {
                    Log.d("XyecocApi", "Token refreshed for CDN. Retrying fetchMailBodyHtml...")
                    return@withContext fetchMailBodyHtml(mailId, explicitToken = newToken, canRetryAuth = false)
                }
            }

            if (code in 200..299 && body.isNotBlank() && body.trim() != "404" && !isPrivateBody) {
                return@withContext com.xyecoc.mail.util.CloudflareUtils.cleanHtml(body)
            }

            if (currentToken.isNotBlank()) return@withContext ""

            // Fallback: legacy endpoint согласно разделу 2.3 API Reference
            val fallbackUrl = cdnUrl.trimEnd('/') + "/mail/legacy/$mailId"
            val fallbackRequest = Request.Builder()
                .url(fallbackUrl)
                .header("User-Agent", "XyecocMail/1.0.3 (Android)")
                .build()
            val fallbackBody = client.newCall(fallbackRequest).execute().use { response ->
                if (response.isSuccessful) response.body?.string().orEmpty() else ""
            }
            if (fallbackBody.isNotBlank() && fallbackBody.trim() != "404" && !isSecurityPrivateResponse(fallbackBody)) {
                com.xyecoc.mail.util.CloudflareUtils.cleanHtml(fallbackBody)
            } else {
                ""
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.e("XyecocApi", "fetchMailBodyHtml failed for mailId=$mailId: ${e.message}", e)
            ""
        }
    }

    private fun isSecurityPrivateResponse(body: String): Boolean {
        val trimmed = body.trim()
        if (trimmed.startsWith("{") && trimmed.contains("\"security\"") && trimmed.contains("\"private\"")) {
            return try {
                val parsed = gson.fromJson<ApiResponse<Any>>(trimmed, ANY_RESPONSE_TYPE.type)
                parsed != null && parsed.security == "private" && !parsed.hasValidPayload
            } catch (_: Exception) {
                false
            }
        }
        return false
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://api.xyecoc.com"
        const val DEFAULT_CDN_URL = "https://cdn.xyecoc.com"
        val sharedGson: Gson = Gson()
        val ANY_RESPONSE_TYPE: TypeToken<ApiResponse<Any>> = object : TypeToken<ApiResponse<Any>>() {}
        val shared: ApiService by lazy { ApiService() }

        private val nullSerializingGson = GsonBuilder().serializeNulls().create()

        internal fun serializeRequest(payload: RequestPayload): String {
            val json = sharedGson.toJsonTree(payload).asJsonObject
            if (payload.data == null) {
                json.add("data", JsonNull.INSTANCE)
            }
            if (payload.service == "mail" && payload.action == "mail-action" && payload.data is Map<*, *>) {
                val data = json.getAsJsonObject("data")
                val value = payload.data["value"]
                // Keep numeric IDs in the offline queue. The API accepts strings for
                // destinations and requires a literal null for blocking a sender.
                when {
                    payload.data.containsKey("value") && value == null -> data.add("value", JsonNull.INSTANCE)
                    payload.data["action"] == "move-to-folder" || payload.data["action"] == "move-to-tag" ->
                        data.addProperty("value", value?.toString())
                }
            }
            if (payload.service == "mail" && payload.action == "message-new" && payload.draft != true && payload.draftId == null) {
                json.add("draft_id", JsonNull.INSTANCE)
            }
            return nullSerializingGson.toJson(json)
        }

        internal fun parseRetryAfterSeconds(value: String?): Long? {
            if (value.isNullOrBlank()) return null
            value.trim().toLongOrNull()?.let { return it.coerceAtLeast(0L) }
            return runCatching {
                val targetEpoch = ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME)
                    .toInstant()
                    .epochSecond
                (targetEpoch - java.time.Instant.now().epochSecond).coerceAtLeast(0L)
            }.getOrNull()
        }

        internal fun retryDelayMs(attempt: Int, retryAfterSeconds: Long?): Long =
            (retryAfterSeconds?.times(1000L) ?: (500L shl (attempt - 1).coerceIn(0, 5)))
                .coerceIn(0L, 30_000L)

        private val RETRYABLE_ACTIONS = setOf(
            "default", "view", "draft", "reply", "profile", "security", "questions",
            "feedback-attachments", "folders_tags", "filters", "addresses", "check-mailbox"
        )

        fun translateError(rawMessage: String?, fallback: String): String {
            if (rawMessage.isNullOrBlank()) return fallback
            return when (rawMessage.trim().lowercase()) {
                "email exists" -> "Этот почтовый адрес уже занят"
                "invalid data" -> "Некорректные данные (проверьте длину и формат полей)"
                "authenticate error" -> "Неверный логин или пароль"
                "passwords not match" -> "Неверный пароль или пароли не совпадают"
                "code not match" -> "Неверный код двухфакторной аутентификации (2FA)"
                "max users" -> "Достигнут лимит дополнительных адресов (максимум 2)"
                "sent_denied" -> "sent_denied"
                "mail not found" -> "Письмо не найдено"
                "authentication_required", "authentication required" -> "Требуется повторная авторизация"
                else -> rawMessage
            }
        }
        val sharedConnectionPool = ConnectionPool(5, 5L, TimeUnit.MINUTES)
        private val refreshMutex = Mutex()
        private val refreshStateLock = Any()
        private const val MAX_REFRESHED_TOKEN_HISTORY = 32
        private val refreshedTokensBySource = AtomicReference<Map<String, String>>(emptyMap())

        private fun rememberRefresh(source: String, result: String) {
            while (true) {
                val previous = refreshedTokensBySource.get()
                val base = if (previous.size >= MAX_REFRESHED_TOKEN_HISTORY && !previous.containsKey(source)) {
                    previous.entries.drop(previous.size - MAX_REFRESHED_TOKEN_HISTORY + 1).associate { it.key to it.value }
                } else {
                    previous
                }
                if (refreshedTokensBySource.compareAndSet(previous, base + (source to result))) return
            }
        }

        val sharedClient: OkHttpClient by lazy {
            buildDefaultClient()
        }

        fun buildDefaultClient(): OkHttpClient {
            val timeout = try {
                RemoteConfigManager.apiTimeoutSeconds.coerceIn(5L, 120L)
            } catch (_: Throwable) {
                30L
            }
            return OkHttpClient.Builder()
                .connectionPool(sharedConnectionPool)
                .connectTimeout(timeout, TimeUnit.SECONDS)
                .readTimeout(timeout, TimeUnit.SECONDS)
                .writeTimeout(timeout, TimeUnit.SECONDS)
                .addInterceptor(SanitizingLoggingInterceptor())
                .build()
        }
    }
}
