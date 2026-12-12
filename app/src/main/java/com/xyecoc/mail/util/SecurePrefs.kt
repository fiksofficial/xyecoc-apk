package com.xyecoc.mail.util

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class SecurePrefs(context: Context) {

    private val prefs: SharedPreferences = try {
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            context,
            "xyecoc_secure_prefs",
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    } catch (e: Exception) {
        context.getSharedPreferences("xyecoc_fallback_prefs", Context.MODE_PRIVATE)
    }

    // In-memory caches avoid repeating AES-256 decryption on hot read paths (UI, Compose, polling).
    private val _tokenFlow = MutableStateFlow(prefs.getString("auth_token", null))
    val tokenFlow: StateFlow<String?> = _tokenFlow.asStateFlow()

    private val _themeModeFlow = MutableStateFlow(prefs.getString("theme_mode", "system") ?: "system")
    val themeModeFlow: StateFlow<String> = _themeModeFlow.asStateFlow()

    private val _avatarProviderFlow = MutableStateFlow(prefs.getString("avatar_provider", "gravatar") ?: "gravatar")
    val avatarProviderFlow: StateFlow<String> = _avatarProviderFlow.asStateFlow()

    @Volatile
    private var cachedEmail: String? = prefs.getString("user_email", null)

    @Volatile
    private var cachedNotificationsEnabled: Boolean? =
        if (prefs.contains("notifications_enabled")) prefs.getBoolean("notifications_enabled", true) else null

    @Volatile
    private var cachedPollInterval: Long? =
        if (!prefs.getBoolean("poll_interval_customized", false)) null
        else prefs.getLong("poll_interval_minutes", 1L)

    @Volatile
    private var cachedFcmToken: String? = prefs.getString("fcm_token", null)

    fun saveToken(token: String?) {
        prefs.edit().putString("auth_token", token).apply()
        _tokenFlow.value = token
    }

    fun getToken(): String? = _tokenFlow.value

    fun saveEmail(email: String?) {
        cachedEmail = email
        prefs.edit().putString("user_email", email).apply()
    }

    fun getEmail(): String? {
        val email = cachedEmail
        if (email.isNullOrBlank() || email.contains('*') || !email.contains('@')) {
            val token = getToken()
            val jwtEmail = CloudflareUtils.extractEmailFromJwt(token)
            if (!jwtEmail.isNullOrBlank()) {
                saveEmail(jwtEmail)
                return jwtEmail
            }
            if (!email.isNullOrBlank() && !email.contains('@') && !email.contains('*')) {
                val normalized = "$email@xyecoc.com"
                saveEmail(normalized)
                return normalized
            }
        }
        return email
    }

    fun saveThemeMode(mode: String) {
        prefs.edit().putString("theme_mode", mode).apply()
        _themeModeFlow.value = mode
    }

    fun saveAvatarProvider(provider: String) {
        prefs.edit().putString("avatar_provider", provider).apply()
        _avatarProviderFlow.value = provider
    }

    fun getAvatarProvider(): String = _avatarProviderFlow.value

    fun getThemeMode(): String = _themeModeFlow.value

    fun saveNotificationsEnabled(enabled: Boolean) {
        cachedNotificationsEnabled = enabled
        prefs.edit().putBoolean("notifications_enabled", enabled).apply()
    }

    fun getNotificationsEnabled(): Boolean = cachedNotificationsEnabled ?: RemoteConfigManager.notificationsDefaultOn

    fun savePollInterval(minutes: Long) {
        cachedPollInterval = minutes
        prefs.edit()
            .putLong("poll_interval_minutes", minutes)
            .putBoolean("poll_interval_customized", true)
            .apply()
    }

    fun getPollInterval(): Long = cachedPollInterval ?: RemoteConfigManager.pollIntervalMinutes

    fun saveForegroundServiceEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("foreground_service_enabled", false).apply()
    }

    fun getForegroundServiceEnabled(): Boolean = false

    fun saveFcmToken(token: String?) {
        cachedFcmToken = token
        prefs.edit().putString("fcm_token", token).apply()
    }

    fun getFcmToken(): String? = cachedFcmToken

    fun clear() {
        prefs.edit().clear().apply()
        cachedEmail = null
        cachedFcmToken = null
        cachedNotificationsEnabled = null
        cachedPollInterval = null
        _tokenFlow.value = null
        _themeModeFlow.value = "system"
        _avatarProviderFlow.value = "gravatar"
    }
}
