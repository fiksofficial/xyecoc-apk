package com.xyecoc.mail.util

import android.content.Context
import android.os.Bundle
import android.util.Log
import com.google.firebase.analytics.FirebaseAnalytics
import com.google.firebase.crashlytics.FirebaseCrashlytics
import com.google.firebase.messaging.FirebaseMessaging
import com.xyecoc.mail.BuildConfig
import com.xyecoc.mail.XyecocApp

object FirebaseUserHelper {
    private const val TAG = "FirebaseUserHelper"
    const val TOPIC_ALL_USERS = "all_users"
    const val TOPIC_ALL = "all"

    fun sanitizeEmailForTopic(email: String): String {
        return email.lowercase().trim()
            .replace("@", "_at_")
            .replace(".", "_")
            .replace(Regex("[^a-zA-Z0-9-_.~%]"), "_")
            .take(100)
    }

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
        val username = cleanEmail.substringBefore("@")
        val domain = cleanEmail.substringAfter("@", "")

        try {
            // 1. Crashlytics
            val crashlytics = FirebaseCrashlytics.getInstance()
            crashlytics.setUserId(cleanEmail)
            crashlytics.setCustomKey("email", cleanEmail)
            crashlytics.setCustomKey("username", username)
            crashlytics.setCustomKey("domain", domain)
            crashlytics.setCustomKey("app_version", BuildConfig.VERSION_NAME)
            crashlytics.setCustomKey("version_code", BuildConfig.VERSION_CODE.toLong())
            crashlytics.log("User linked: $cleanEmail")

            // 2. Firebase Analytics
            val analytics = FirebaseAnalytics.getInstance(context)
            analytics.setUserId(cleanEmail)
            analytics.setUserProperty("email", cleanEmail)
            analytics.setUserProperty("account_email", cleanEmail)
            analytics.setUserProperty("username", username)
            analytics.setUserProperty("domain", domain)

            val bundle = Bundle().apply {
                putString(FirebaseAnalytics.Param.METHOD, "xyecoc_auth")
                putString("email", cleanEmail)
            }
            analytics.logEvent(FirebaseAnalytics.Event.LOGIN, bundle)

            // 3. FCM Topics for targeted notifications
            val topicUser = "user_" + sanitizeEmailForTopic(cleanEmail)
            val topicAccount = "account_" + sanitizeEmailForTopic(cleanEmail)

            val messaging = FirebaseMessaging.getInstance()
            messaging.subscribeToTopic(TOPIC_ALL_USERS)
            messaging.subscribeToTopic(TOPIC_ALL)
            messaging.subscribeToTopic(topicUser)
            messaging.subscribeToTopic(topicAccount)

            // 4. Retrieve & store FCM token
            messaging.token.addOnCompleteListener { task ->
                if (task.isSuccessful && !task.result.isNullOrBlank()) {
                    val token = task.result
                    XyecocApp.instance.securePrefs.saveFcmToken(token)
                    crashlytics.setCustomKey("fcm_token", token)
                    Log.d(TAG, "FCM token bound to user: $token")
                }
            }

            Log.i(TAG, "Successfully bound account $cleanEmail to Analytics, Crashlytics, and FCM topics: $topicUser, $topicAccount, $TOPIC_ALL_USERS")
        } catch (e: Exception) {
            Log.e(TAG, "Error binding user to Firebase", e)
        }
    }

    fun unbindUser(context: Context, previousEmail: String? = null) {
        try {
            val emailToUnsub = previousEmail ?: XyecocApp.instance.securePrefs.getEmail()
            if (!emailToUnsub.isNullOrBlank()) {
                val topicUser = "user_" + sanitizeEmailForTopic(emailToUnsub)
                val topicAccount = "account_" + sanitizeEmailForTopic(emailToUnsub)
                val messaging = FirebaseMessaging.getInstance()
                messaging.unsubscribeFromTopic(topicUser)
                messaging.unsubscribeFromTopic(topicAccount)
                Log.d(TAG, "Unsubscribed from FCM topics: $topicUser, $topicAccount")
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
            FirebaseCrashlytics.getInstance().setCustomKey("fcm_token", token)
            val email = XyecocApp.instance.securePrefs.getEmail()
            if (!email.isNullOrBlank()) {
                val messaging = FirebaseMessaging.getInstance()
                messaging.subscribeToTopic("user_" + sanitizeEmailForTopic(email))
                messaging.subscribeToTopic("account_" + sanitizeEmailForTopic(email))
                messaging.subscribeToTopic(TOPIC_ALL_USERS)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error updating token", e)
        }
    }
}
