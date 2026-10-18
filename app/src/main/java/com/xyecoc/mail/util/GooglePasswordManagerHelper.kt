package com.xyecoc.mail.util

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.util.Log
import androidx.credentials.CreatePasswordRequest
import androidx.credentials.CredentialManager
import androidx.credentials.GetCredentialRequest
import androidx.credentials.GetPasswordOption
import androidx.credentials.PasswordCredential
import androidx.credentials.exceptions.CreateCredentialCancellationException
import androidx.credentials.exceptions.CreateCredentialException
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import kotlinx.coroutines.withTimeoutOrNull

object GooglePasswordManagerHelper {
    private const val TAG = "GooglePasswordManager"

    fun findActivity(context: Context): Activity? {
        var current = context
        while (current is ContextWrapper) {
            if (current is Activity) return current
            current = current.baseContext
        }
        return null
    }

    /**
     * Предлагает пользователю сохранить или обновить логин и пароль в Google Менеджере паролей.
     * Показывает официальное системное окно Android "Сохранить пароль в Google?".
     * Если система Android Autofill берет сохранение на себя (код 16 [28431]), запрос считается успешно делегированным ОС.
     */
    suspend fun saveCredentials(context: Context, email: String, pass: String): Boolean {
        if (email.isBlank() || pass.isBlank()) return false
        val fullEmail = if (!email.contains("@")) "$email@xyecoc.com" else email
        val activity = findActivity(context) ?: context
        return try {
            withTimeoutOrNull(10000L) {
                val credentialManager = CredentialManager.create(context)
                val request = CreatePasswordRequest(id = fullEmail, password = pass)
                credentialManager.createCredential(activity, request)
                Log.i(TAG, "Save password prompt handled for $fullEmail")
                true
            } ?: false
        } catch (e: CreateCredentialCancellationException) {
            Log.i(TAG, "User declined saving password")
            false
        } catch (e: CreateCredentialException) {
            if (e.message?.contains("Skipping password saving") == true || e.message?.contains("28431") == true) {
                Log.i(TAG, "Password saving is handled natively by Android Autofill: ${e.message}")
                true
            } else {
                Log.w(TAG, "Create credential failed: ${e.message}")
                false
            }
        } catch (e: Throwable) {
            Log.e(TAG, "Unexpected error in saveCredentials: ${e.message}", e)
            false
        }
    }

    /**
     * Запрашивает сохраненные учетные данные из Google Менеджера паролей (автоввод).
     * Показывает системный селектор учетных записей Google.
     * Возвращает Pair(логин, пароль) или null, если пароль не выбран или отсутствует.
     */
    suspend fun getCredentials(context: Context, autoSelect: Boolean = false): Pair<String, String>? {
        val activity = findActivity(context) ?: context
        return try {
            val credentialManager = CredentialManager.create(context)
            val getPasswordOption = GetPasswordOption(isAutoSelectAllowed = autoSelect)
            val request = GetCredentialRequest.Builder()
                .addCredentialOption(getPasswordOption)
                .build()

            val result = credentialManager.getCredential(activity, request)
            val cred = result.credential
            if (cred is PasswordCredential) {
                Log.i(TAG, "Credentials successfully retrieved for ${cred.id}")
                Pair(cred.id, cred.password)
            } else {
                null
            }
        } catch (e: GetCredentialCancellationException) {
            Log.i(TAG, "User cancelled credential retrieval")
            null
        } catch (e: NoCredentialException) {
            Log.i(TAG, "No credentials found in Google Password Manager")
            null
        } catch (e: GetCredentialException) {
            Log.w(TAG, "GetCredential failed: ${e.message}")
            null
        } catch (e: Throwable) {
            Log.e(TAG, "Unexpected error in getCredentials: ${e.message}", e)
            null
        }
    }
}
