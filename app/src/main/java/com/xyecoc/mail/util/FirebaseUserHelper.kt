package com.xyecoc.mail.util

import android.content.Context
import android.os.Bundle
import android.util.Log
import com.google.firebase.analytics.FirebaseAnalytics
import com.google.firebase.crashlytics.FirebaseCrashlytics
import com.google.firebase.messaging.FirebaseMessaging
import com.xyecoc.mail.BuildConfig
import com.xyecoc.mail.XyecocApp
import java.security.MessageDigest

object FirebaseUserHelper {
    private const val TAG = "FirebaseUserHelper"
    const val TOPIC_ALL_USERS = "all_users"
    const val TOPIC_ALL = "all"
    private val LEGACY_TOPIC_REGEX = Regex("[^a-zA-Z0-9-_.~%]")
    private val HEX_DIGITS = "0123456789abcdef".toCharArray()

    fun sanitizeEmailForTopic(email: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(email.trim().lowercase().toByteArray(Charsets.UTF_8))
        val hex = CharArray(digest.size * 2)
        for (i in digest.indices) {
            val v = digest[i].toInt() and 0xFF
            hex[i * 2] = HEX_DIGITS[v ushr 4]
            hex[i * 2 + 1] = HEX_DIGITS[v and 0x0F]
        }
        return String(hex)
    }

    private fun legacyTopicForEmail(email: String): String = email.trim().lowercase()
        .replace("@", "_at_")
        .replace(".", "_")
        .replace(LEGACY_TOPIC_REGEX, "_")
        .take(100)

    fun syncUser(context: Context) {
        val prefs = XyecocApp.instance.securePrefs
        val email = prefs.getEmail()
        if (!email.isNullOrBlank()) {
            bindUser(context, email)
        } else {
            unbindUser(context)
        }
    }

    fun bindUser(context: Context, email: String) {
        val cleanEmail = email.trim()

        try {
            // 1. Crashlytics
            val crashlytics = FirebaseCrashlytics.getInstance()
            crashlytics.setUserId("")
            crashlytics.setCustomKey("email", "")
            crashlytics.setCustomKey("username", "")
            crashlytics.setCustomKey("domain", "")
            crashlytics.setCustomKey("app_version", BuildConfig.VERSION_NAME)
            crashlytics.setCustomKey("version_code", BuildConfig.VERSION_CODE.toLong())
            crashlytics.log("User linked")

            // 2. Firebase Analytics
            val analytics = FirebaseAnalytics.getInstance(context)
            analytics.setUserId(null)
            analytics.setUserProperty("email", null)
            analytics.setUserProperty("account_email", null)
            analytics.setUserProperty("username", null)
            analytics.setUserProperty("domain", null)

            val bundle = Bundle().apply {
                putString(FirebaseAnalytics.Param.METHOD, "xyecoc_auth")
            }
            analytics.logEvent(FirebaseAnalytics.Event.LOGIN, bundle)

            // 3. FCM Topics for targeted notifications
            val emailHash = sanitizeEmailForTopic(cleanEmail)
            val topicUser = "user_$emailHash"
            val topicAccount = "account_$emailHash"

            val messaging = FirebaseMessaging.getInstance()
            val legacyTopic = legacyTopicForEmail(cleanEmail)
            messaging.unsubscribeFromTopic("user_$legacyTopic")
            messaging.unsubscribeFromTopic("account_$legacyTopic")
            messaging.subscribeToTopic(TOPIC_ALL_USERS)
            messaging.subscribeToTopic(TOPIC_ALL)
            messaging.subscribeToTopic(topicUser)
            messaging.subscribeToTopic(topicAccount)

            // 4. Retrieve & store FCM token
            messaging.token.addOnCompleteListener { task ->
                if (task.isSuccessful && !task.result.isNullOrBlank()) {
                    val token = task.result
                    XyecocApp.instance.securePrefs.saveFcmToken(token)
                    Log.d(TAG, "FCM token saved")
                }
            }

            Log.i(TAG, "Successfully bound account to Firebase services")
        } catch (e: Exception) {
            Log.e(TAG, "Error binding user to Firebase", e)
        }
    }

    fun unbindUser(context: Context, previousEmail: String? = null) {
        try {
            val emailToUnsub = previousEmail ?: XyecocApp.instance.securePrefs.getEmail()
            if (!emailToUnsub.isNullOrBlank()) {
                val emailHash = sanitizeEmailForTopic(emailToUnsub)
                val topicUser = "user_$emailHash"
                val topicAccount = "account_$emailHash"
                val legacyTopic = legacyTopicForEmail(emailToUnsub)
                val messaging = FirebaseMessaging.getInstance()
                messaging.unsubscribeFromTopic(topicUser)
                messaging.unsubscribeFromTopic(topicAccount)
                messaging.unsubscribeFromTopic("user_$legacyTopic")
                messaging.unsubscribeFromTopic("account_$legacyTopic")
                Log.d(TAG, "Unsubscribed from user FCM topics")
            }

            // Reset Crashlytics user info
            val crashlytics = FirebaseCrashlytics.getInstance()
            crashlytics.setUserId("")
            crashlytics.setCustomKey("email", "")
            crashlytics.setCustomKey("username", "")

            // Reset Analytics user info
            val analytics = FirebaseAnalytics.getInstance(context)
            analytics.setUserId(null)
            analytics.setUserProperty("email", null)
            analytics.setUserProperty("account_email", null)
            analytics.setUserProperty("username", null)
            analytics.setUserProperty("domain", null)

            Log.i(TAG, "Unbound account from Firebase Analytics and Crashlytics")
        } catch (e: Exception) {
            Log.e(TAG, "Error unbinding user from Firebase", e)
        }
    }

    fun updateToken(token: String) {
        try {
            XyecocApp.instance.securePrefs.saveFcmToken(token)
            val email = XyecocApp.instance.securePrefs.getEmail()
            if (!email.isNullOrBlank()) {
                val emailHash = sanitizeEmailForTopic(email)
                val messaging = FirebaseMessaging.getInstance()
                messaging.subscribeToTopic("user_$emailHash")
                messaging.subscribeToTopic("account_$emailHash")
                messaging.subscribeToTopic(TOPIC_ALL_USERS)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error updating token", e)
        }
    }
}
