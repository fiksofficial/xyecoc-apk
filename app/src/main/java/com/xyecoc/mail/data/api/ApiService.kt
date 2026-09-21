package com.xyecoc.mail.data.api

import android.util.Log
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.reflect.TypeToken
import com.xyecoc.mail.data.model.ApiResponse
import com.xyecoc.mail.data.model.RequestPayload
import com.xyecoc.mail.util.RemoteConfigManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

class ApiService(
    val baseUrl: String = "https://api.xyecoc.com",
    val cdnUrl: String = "https://cdn.xyecoc.com",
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
    private val gson: Gson = GsonBuilder().serializeNulls().create()
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    private fun getEffectiveUrl(): String {
        if (baseUrl != "https://api.xyecoc.com") {
            return if (baseUrl.endsWith("/request") || baseUrl.endsWith("/")) {
                if (baseUrl.endsWith("/request")) baseUrl else "${baseUrl}request"
            } else {
                "$baseUrl/request"
            }
        }
        val rcUrl = try { RemoteConfigManager.apiBaseUrl } catch (_: Throwable) { "" }
        return if (rcUrl.isNotBlank()) rcUrl else "$baseUrl/request"
    }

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

        while (attempt < maxRetries) {
            attempt++
            try {
                val jsonBody = gson.toJson(effectivePayload)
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
                val responseBody = response.body?.string() ?: ""

                if (response.isSuccessful && responseBody.isNotBlank()) {
                    val parsed = gson.fromJson<ApiResponse<T>>(responseBody, typeToken.type)

                    val msg = parsed.message?.lowercase() ?: ""
                    val isAuthError = (parsed.status == 0 && (msg.contains("authenticate") || msg.contains("expired") || msg.contains("invalid token") || msg.contains("token"))) ||
                        (parsed.security == "private" && parsed.mails == null && parsed.data == null && parsed.folders == null) ||
                        (parsed.status == null && responseBody.contains("\"security\":\"private\"") && !responseBody.contains("\"mails\""))

                    if (isAuthError && canRetryAuth && effectivePayload.action != "refresh-token" && effectivePayload.action != "authorization") {
                        Log.w("XyecocApi", "Token expired or auth error ($msg). Refreshing token...")
                        val newToken = tryRefreshToken(effectiveToken)
                        if (!newToken.isNullOrBlank()) {
                            Log.d("XyecocApi", "Token refreshed successfully. Retrying request...")
                            return@withContext request(effectivePayload.copy(token = newToken), typeToken, canRetryAuth = false)
                        }
                    }

                    return@withContext if (parsed.status == 0 && parsed.error.isNullOrBlank()) {
                        parsed.copy(error = parsed.message ?: "Request failed with status 0")
                    } else if (isAuthError && parsed.error.isNullOrBlank()) {
                        parsed.copy(error = "Authentication required", status = 0)
                    } else {
                        parsed
                    }
                } else {
                    lastError = "HTTP error: ${response.code}"
                    break
                }
            } catch (e: Exception) {
                Log.e("XyecocApi", "Attempt $attempt/$maxRetries failed: ${e.message}", e)
                lastError = e.localizedMessage ?: "Network error"
            }
        }
        ApiResponse(status = 0, message = lastError, error = lastError)
    }

    internal suspend fun tryRefreshToken(oldToken: String): String? = refreshMutex.withLock {
        withContext(Dispatchers.IO) {
            if (oldToken.isBlank()) return@withContext null

            val currentToken = tokenProvider() ?: ""
            if (currentToken.isNotBlank() && currentToken != oldToken) {
                Log.d("XyecocApi", "Token was refreshed by another coroutine, reusing new token")
                return@withContext currentToken
            }

            try {
                val refreshPayload = RequestPayload(
                    service = "account",
                    action = "refresh-token",
                    data = mapOf("token" to oldToken)
                )
                val jsonBody = gson.toJson(refreshPayload)
                val request = Request.Builder()
                    .url(getEffectiveUrl())
                    .post(jsonBody.toRequestBody(jsonMediaType))
                    .build()
                val response = client.newCall(request).execute()
                val body = response.body?.string() ?: ""
                if (response.isSuccessful && body.isNotBlank()) {
                    val resp = gson.fromJson<ApiResponse<Any>>(body, object : TypeToken<ApiResponse<Any>>() {}.type)
                    val newToken = resp.extractToken()
                    if (resp.isSuccess() && !newToken.isNullOrBlank()) {
                        tokenSaver(newToken)
                        return@withContext newToken
                    }
                }
            } catch (e: Exception) {
                Log.e("XyecocApi", "Token refresh request failed", e)
            }
            null
        }
    }

    companion object {
        val sharedConnectionPool = ConnectionPool(5, 5L, TimeUnit.MINUTES)
        private val refreshMutex = Mutex()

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
