package com.xyecoc.mail.util

import android.util.Log
import com.google.firebase.remoteconfig.ConfigUpdate
import com.google.firebase.remoteconfig.ConfigUpdateListener
import com.google.firebase.remoteconfig.FirebaseRemoteConfig
import com.google.firebase.remoteconfig.FirebaseRemoteConfigException
import com.google.firebase.remoteconfig.FirebaseRemoteConfigSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Менеджер Remote Config — все параметры управляются из Firebase Console
 * без обновления APK.
 */
object RemoteConfigManager {

    private val _configUpdates = MutableStateFlow(0L)
    val configUpdates: StateFlow<Long> = _configUpdates.asStateFlow()

    private val config: FirebaseRemoteConfig? by lazy {
        try {
            FirebaseRemoteConfig.getInstance()
        } catch (_: Throwable) {
            null
        }
    }

    // ─── Значения по умолчанию ────────────────────────────────────────────────
    private val defaults = mapOf(
        // Информация о приложении
        "app_author_name"              to "Xyecoc Team",
        "app_author_url"               to "https://xyecoc.com",
        "app_support_email"            to "support@xyecoc.com",
        "app_support_url"              to "https://xyecoc.com/support",
        "app_privacy_policy_url"       to "https://xyecoc.com/privacy",
        "app_terms_url"                to "https://xyecoc.com/terms",
        "app_changelog_url"            to "https://github.com/fiksofficial/xyecoc-apk/releases",
        "app_website_url"              to "https://xyecoc.com",

        // Сообщение от разработчиков (показывается в шапке или на экране О приложении)
        "app_motd"                     to "",          // Message of the Day (пусто = не показывать)
        "app_motd_title"               to "Сообщение от команды",

        // Техническое обслуживание
        "maintenance_mode"             to "false",
        "maintenance_message"          to "Сервер временно недоступен. Попробуйте позже.",
        "maintenance_end_time"         to "",          // ISO-8601 или пусто

        // Фичи — включить/выключить без обновления
        "feature_attachments_enabled"  to "true",
        "feature_drafts_enabled"       to "true",
        "feature_aliases_enabled"      to "true",
        "feature_folders_enabled"      to "true",
        "feature_2fa_enabled"          to "true",
        "feature_avatars_enabled"      to "true",
        "feature_push_poll_enabled"    to "true",

        // Ограничения
        "max_attachment_size_mb"       to "25",
        "max_attachment_count"         to "10",
        "max_recipients_count"         to "50",
        "inbox_page_size"              to "20",

        // Опрос новых писем (WorkManager / AlarmManager)
        "notification_poll_interval_minutes" to "1",
        "notification_enabled_by_default"    to "true",

        // Внешний вид — можно форсировать тему для всех пользователей
        "force_theme"                  to "",          // "" | "light" | "dark"
        "accent_color"                 to "",          // hex, например "#6750A4"

        // Баннер / промо внутри приложения
        "promo_banner_enabled"         to "false",
        "promo_banner_text"            to "",
        "promo_banner_url"             to "",
        "promo_banner_color"           to "#6750A4",
        "promo_banner_media_url"       to "",          // Ссылка на MP4, GIF, JPG, PNG
        "promo_banner_sound_enabled"   to "false",     // Включен ли звук по умолчанию для MP4

        // Минимальная поддерживаемая версия
        "min_app_version_code"         to "1",         // versionCode ниже — показать диалог обновления
        "update_required_message"      to "Пожалуйста, обновите приложение до последней версии.",
        "update_url"                   to "https://github.com/fiksofficial/xyecoc-apk/releases",

        // API
        "api_base_url"                 to "https://api.xyecoc.com/request",
        "api_timeout_seconds"          to "30",
        "api_retry_count"              to "3",

        // Лимиты кэша
        "avatar_cache_size_mb"         to "25",
        "avatar_cache_ttl_hours"       to "24",
    )

    fun initialize() {
        val cfg = config ?: return
        try {
            cfg.setDefaultsAsync(defaults.mapValues { it.value as Any })

            val settings = FirebaseRemoteConfigSettings.Builder()
                .setMinimumFetchIntervalInSeconds(0)
                .build()
            cfg.setConfigSettingsAsync(settings)

            cfg.addOnConfigUpdateListener(object : ConfigUpdateListener {
                override fun onUpdate(configUpdate: ConfigUpdate) {
                    Log.d("RemoteConfig", "Realtime update received for keys: ${configUpdate.updatedKeys}")
                    cfg.activate().addOnCompleteListener { task ->
                        if (task.isSuccessful) {
                            Log.d("RemoteConfig", "Realtime update activated")
                            _configUpdates.value = System.currentTimeMillis()
                        }
                    }
                }

                override fun onError(error: FirebaseRemoteConfigException) {
                    Log.e("RemoteConfig", "Realtime config error: ${error.message}", error)
                }
            })

            cfg.fetchAndActivate().addOnCompleteListener { task ->
                if (task.isSuccessful) {
                    Log.d("RemoteConfig", "Fetch & activate success, updated=${task.result}")
                    _configUpdates.value = System.currentTimeMillis()
                } else {
                    Log.e("RemoteConfig", "Fetch & activate failed: ${task.exception?.message}", task.exception)
                }
            }
        } catch (e: Exception) {
            Log.e("RemoteConfig", "Initialize failed: ${e.message}", e)
        }
    }

    fun refresh(onComplete: ((Boolean) -> Unit)? = null) {
        val cfg = config ?: run {
            onComplete?.invoke(false)
            return
        }
        cfg.fetchAndActivate().addOnCompleteListener { task ->
            val success = task.isSuccessful
            if (success) {
                _configUpdates.value = System.currentTimeMillis()
                Log.d("RemoteConfig", "Manual refresh success: updated=${task.result}")
            } else {
                Log.e("RemoteConfig", "Manual refresh failed: ${task.exception?.message}", task.exception)
            }
            onComplete?.invoke(success)
        }
    }

    // ─── Геттеры ──────────────────────────────────────────────────────────────

    // Приложение
    val appAuthorName: String      get() = config?.getString("app_author_name") ?: defaults["app_author_name"] ?: ""
    val appAuthorUrl: String       get() = config?.getString("app_author_url") ?: defaults["app_author_url"] ?: ""
    val appSupportEmail: String    get() = config?.getString("app_support_email") ?: defaults["app_support_email"] ?: ""
    val appSupportUrl: String      get() = config?.getString("app_support_url") ?: defaults["app_support_url"] ?: ""
    val appPrivacyPolicyUrl: String get() = config?.getString("app_privacy_policy_url") ?: defaults["app_privacy_policy_url"] ?: ""
    val appTermsUrl: String        get() = config?.getString("app_terms_url") ?: defaults["app_terms_url"] ?: ""
    val appChangelogUrl: String    get() = config?.getString("app_changelog_url") ?: defaults["app_changelog_url"] ?: ""
    val appWebsiteUrl: String      get() = config?.getString("app_website_url") ?: defaults["app_website_url"] ?: ""

    // MOTD
    val motd: String               get() = config?.getString("app_motd") ?: defaults["app_motd"] ?: ""
    val motdTitle: String          get() = config?.getString("app_motd_title") ?: defaults["app_motd_title"] ?: ""
    val hasMOTD: Boolean           get() = motd.isNotBlank()

    // Обслуживание
    val maintenanceMode: Boolean   get() = config?.getBoolean("maintenance_mode") ?: (defaults["maintenance_mode"] == "true")
    val maintenanceMessage: String get() = config?.getString("maintenance_message") ?: defaults["maintenance_message"] ?: ""
    val maintenanceEndTime: String get() = config?.getString("maintenance_end_time") ?: defaults["maintenance_end_time"] ?: ""

    // Фичи
    val attachmentsEnabled: Boolean  get() = config?.getBoolean("feature_attachments_enabled") ?: (defaults["feature_attachments_enabled"] == "true")
    val draftsEnabled: Boolean       get() = config?.getBoolean("feature_drafts_enabled") ?: (defaults["feature_drafts_enabled"] == "true")
    val aliasesEnabled: Boolean      get() = config?.getBoolean("feature_aliases_enabled") ?: (defaults["feature_aliases_enabled"] == "true")
    val foldersEnabled: Boolean      get() = config?.getBoolean("feature_folders_enabled") ?: (defaults["feature_folders_enabled"] == "true")
    val twoFaEnabled: Boolean        get() = config?.getBoolean("feature_2fa_enabled") ?: (defaults["feature_2fa_enabled"] == "true")
    val avatarsEnabled: Boolean      get() = config?.getBoolean("feature_avatars_enabled") ?: (defaults["feature_avatars_enabled"] == "true")
    // On first process start setDefaultsAsync may not have finished yet.
    val pushPollEnabled: Boolean get() = config?.getString("feature_push_poll_enabled")
        ?.toBooleanStrictOrNull() ?: true

    // Ограничения
    val maxAttachmentSizeMb: Long    get() = config?.getLong("max_attachment_size_mb") ?: defaults["max_attachment_size_mb"]?.toLongOrNull() ?: 25L
    val maxAttachmentCount: Long     get() = config?.getLong("max_attachment_count") ?: defaults["max_attachment_count"]?.toLongOrNull() ?: 10L
    val maxRecipientsCount: Long     get() = config?.getLong("max_recipients_count") ?: defaults["max_recipients_count"]?.toLongOrNull() ?: 50L
    val inboxPageSize: Long          get() = config?.getLong("inbox_page_size") ?: defaults["inbox_page_size"]?.toLongOrNull() ?: 20L

    // Уведомления
    val pollIntervalMinutes: Long get() = config?.getLong("notification_poll_interval_minutes")
        ?.takeIf { it in 1L..60L } ?: 1L
    val notificationsDefaultOn: Boolean get() = config?.getString("notification_enabled_by_default")
        ?.toBooleanStrictOrNull() ?: true

    // Внешний вид
    val forceTheme: String           get() = config?.getString("force_theme") ?: defaults["force_theme"] ?: ""
    val accentColor: String          get() = config?.getString("accent_color") ?: defaults["accent_color"] ?: ""

    private val TRUTHY_STRINGS = setOf("true", "1", "yes", "on")
    private val FALSY_STRINGS = setOf("false", "0", "no", "off")

    // Промо баннер
    val promoBannerEnabled: Boolean get() {
        val boolVal = config?.getBoolean("promo_banner_enabled") ?: (defaults["promo_banner_enabled"] == "true")
        val strVal = (config?.getString("promo_banner_enabled") ?: defaults["promo_banner_enabled"] ?: "").trim().lowercase()
        val isExplicitTrue = boolVal || strVal in TRUTHY_STRINGS
        val isExplicitFalse = strVal in FALSY_STRINGS
        if (isExplicitFalse) return false
        return isExplicitTrue || promoBannerMediaUrl.isNotBlank() || promoBannerText.isNotBlank()
    }

    val promoBannerText: String get() {
        val v = (config?.getString("promo_banner_text") ?: defaults["promo_banner_text"] ?: "").trim()
        if (v.isNotBlank()) return v
        return (config?.getString("promoBannerText") ?: "").trim()
    }

    val promoBannerUrl: String get() {
        val v = (config?.getString("promo_banner_url") ?: defaults["promo_banner_url"] ?: "").trim()
        if (v.isNotBlank()) return v
        return (config?.getString("promoBannerUrl") ?: "").trim()
    }

    val promoBannerColor: String get() {
        val v = (config?.getString("promo_banner_color") ?: defaults["promo_banner_color"] ?: "").trim()
        if (v.isNotBlank()) return v
        return (config?.getString("promoBannerColor") ?: "").trim()
    }

    val promoBannerMediaUrl: String get() {
        val raw = (config?.getString("promo_banner_media_url") ?: defaults["promo_banner_media_url"] ?: "").trim()
            .ifBlank { (config?.getString("promoBannerMediaUrl") ?: "").trim() }
            .ifBlank { (config?.getString("promo_media_url") ?: "").trim() }

        if (raw.contains("github.com/") && raw.contains("/raw/")) {
            return raw.replace("github.com/", "raw.githubusercontent.com/").replace("/raw/", "/")
        }
        return raw
    }

    val promoBannerSoundDefault: Boolean get() =
        (config?.getBoolean("promo_banner_sound_enabled") ?: (defaults["promo_banner_sound_enabled"] == "true")) ||
        (config?.getString("promo_banner_sound_enabled") ?: defaults["promo_banner_sound_enabled"] ?: "").trim().lowercase() in TRUTHY_STRINGS

    // Минимальная версия
    val minAppVersionCode: Long      get() = config?.getLong("min_app_version_code") ?: defaults["min_app_version_code"]?.toLongOrNull() ?: 1L
    val updateRequiredMessage: String get() = config?.getString("update_required_message") ?: defaults["update_required_message"] ?: ""
    val updateUrl: String            get() = config?.getString("update_url") ?: defaults["update_url"] ?: ""

    // API
    val apiBaseUrl: String           get() = config?.getString("api_base_url") ?: defaults["api_base_url"] ?: "https://api.xyecoc.com/request"
    val apiTimeoutSeconds: Long      get() = config?.getLong("api_timeout_seconds") ?: defaults["api_timeout_seconds"]?.toLongOrNull() ?: 30L
    val apiRetryCount: Long          get() = config?.getLong("api_retry_count") ?: defaults["api_retry_count"]?.toLongOrNull() ?: 3L

    // Кэш
    val avatarCacheSizeMb: Long      get() = config?.getLong("avatar_cache_size_mb") ?: defaults["avatar_cache_size_mb"]?.toLongOrNull() ?: 25L
    val avatarCacheTtlHours: Long    get() = config?.getLong("avatar_cache_ttl_hours") ?: defaults["avatar_cache_ttl_hours"]?.toLongOrNull() ?: 24L

    // ─── Проверка обновления ──────────────────────────────────────────────────
    fun isUpdateRequired(currentVersionCode: Int): Boolean {
        return currentVersionCode < minAppVersionCode
    }
}
