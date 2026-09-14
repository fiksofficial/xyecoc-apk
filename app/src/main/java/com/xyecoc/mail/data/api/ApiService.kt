package com.xyecoc.mail.data.api

import android.util.Log
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.reflect.TypeToken
import com.xyecoc.mail.data.model.ApiResponse
import com.xyecoc.mail.data.model.RequestPayload
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.logging.HttpLoggingInterceptor
import java.util.concurrent.TimeUnit
import com.xyecoc.mail.util.RemoteConfigManager

class ApiService(
    val baseUrl: String = "https://api.xyecoc.com",
    val cdnUrl: String = "https://cdn.xyecoc.com"
) {
    private val gson = GsonBuilder().serializeNulls().create()
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    private fun getEffectiveUrl(): String {
        val rcUrl = RemoteConfigManager.apiBaseUrl
        return if (rcUrl.isNotBlank()) rcUrl else "$baseUrl/request"
    }

    val client: OkHttpClient
        get() {
            val timeout = RemoteConfigManager.apiTimeoutSeconds.coerceIn(5L, 120L)
            return OkHttpClient.Builder()
                .connectTimeout(timeout, TimeUnit.SECONDS)
                .readTimeout(timeout, TimeUnit.SECONDS)
                .writeTimeout(timeout, TimeUnit.SECONDS)
                .addInterceptor(HttpLoggingInterceptor { message ->
                    Log.d("XyecocApi", message)
                }.apply {
                    level = HttpLoggingInterceptor.Level.BODY
                })
                .build()
        }

    suspend fun <T> request(
        payload: RequestPayload,
        typeToken: TypeToken<ApiResponse<T>>,
        canRetryAuth: Boolean = true
    ): ApiResponse<T> =
        withContext(Dispatchers.IO) {
            val maxRetries = RemoteConfigManager.apiRetryCount.toInt().coerceIn(1, 5)
            var attempt = 0
            var lastError = "Network error"

            // Автоматически подставляем актуальный токен, если он пуст
            val effectiveToken = if (payload.token.isNotBlank()) {
                payload.token
            } else {
                com.xyecoc.mail.XyecocApp.instance.securePrefs.getToken() ?: ""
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
                        .post(jsonBody.toRequestBody(jsonMediaType))
                        .build()

                    val response = client.newCall(request).execute()
                    val responseBody = response.body?.string() ?: ""

                    if (response.isSuccessful && responseBody.isNotBlank()) {
                        val parsed = gson.fromJson<ApiResponse<T>>(responseBody, typeToken.type)
                        
                        // Проверяем ошибку авторизации или истечения токена (Разделы 4.2 и 4.3 API Reference)
                        val msg = parsed.message?.lowercase() ?: ""
                        val isAuthError = parsed.status == 0 && (msg.contains("authenticate") || msg.contains("expired"))
                        if (isAuthError && canRetryAuth && effectivePayload.action != "refresh-token" && effectivePayload.action != "authorization") {
                            Log.w("XyecocApi", "Token expired or auth error ($msg). Refreshing token...")
                            val newToken = tryRefreshToken(effectiveToken)
                            if (!newToken.isNullOrBlank()) {
                                Log.d("XyecocApi", "Token refreshed successfully. Retrying request...")
                                return@withContext request(effectivePayload.copy(token = newToken), typeToken, canRetryAuth = false)
                            }
                        }
                        return@withContext parsed
                    } else {
                        lastError = "HTTP error: ${response.code}"
                    }
                } catch (e: Exception) {
                    Log.e("XyecocApi", "Attempt $attempt/$maxRetries failed: ${e.message}", e)
                    lastError = e.localizedMessage ?: "Network error"
                }
            }
            ApiResponse(status = 0, message = lastError)
        }

    private suspend fun tryRefreshToken(oldToken: String): String? = withContext(Dispatchers.IO) {
        if (oldToken.isBlank()) return@withContext null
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
                    com.xyecoc.mail.XyecocApp.instance.securePrefs.saveToken(newToken)
                    return@withContext newToken
                }
            }
        } catch (e: Exception) {
            Log.e("XyecocApi", "Token refresh request failed", e)
        }
        null
    }
}
