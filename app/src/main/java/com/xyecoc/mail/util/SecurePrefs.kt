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

    private val _tokenFlow = MutableStateFlow(getToken())
    val tokenFlow: StateFlow<String?> = _tokenFlow.asStateFlow()

    private val _themeModeFlow = MutableStateFlow(getThemeMode())
    val themeModeFlow: StateFlow<String> = _themeModeFlow.asStateFlow()

    private val _avatarProviderFlow = MutableStateFlow(getAvatarProvider())
    val avatarProviderFlow: StateFlow<String> = _avatarProviderFlow.asStateFlow()

    fun saveToken(token: String?) {
        prefs.edit().putString("auth_token", token).apply()
        _tokenFlow.value = token
    }

    fun getToken(): String? {
        return prefs.getString("auth_token", null)
    }

    fun saveEmail(email: String?) {
        prefs.edit().putString("user_email", email).apply()
    }

    fun getEmail(): String? {
        val email = prefs.getString("user_email", null)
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

    fun getAvatarProvider(): String {
        return prefs.getString("avatar_provider", "gravatar") ?: "gravatar"
    }

    fun getThemeMode(): String {
        return prefs.getString("theme_mode", "system") ?: "system"
    }

    fun saveNotificationsEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("notifications_enabled", enabled).apply()
    }

    fun getNotificationsEnabled(): Boolean {
        return prefs.getBoolean("notifications_enabled", true)
    }

    fun savePollInterval(minutes: Long) {
        prefs.edit()
            .putLong("poll_interval_minutes", minutes)
            .putBoolean("poll_interval_customized", true)
            .apply()
    }

    fun getPollInterval(): Long {
        return if (!prefs.getBoolean("poll_interval_customized", false)) {
            1L
        } else {
            prefs.getLong("poll_interval_minutes", 1L)
        }
    }

    fun saveForegroundServiceEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("foreground_service_enabled", false).apply()
    }

    fun getForegroundServiceEnabled(): Boolean {
        return false
    }

    fun saveFcmToken(token: String?) {
        prefs.edit().putString("fcm_token", token).apply()
    }

    fun getFcmToken(): String? {
        return prefs.getString("fcm_token", null)
    }

    fun clear() {
        prefs.edit().clear().apply()
        _tokenFlow.value = null
    }
}
