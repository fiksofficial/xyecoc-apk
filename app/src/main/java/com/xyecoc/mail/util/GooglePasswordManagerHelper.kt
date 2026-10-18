package com.xyecoc.mail.util

import android.content.Context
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

    /**
     * Предлагает пользователю сохранить или обновить логин и пароль в Google Менеджере паролей.
     * Показывает официальное системное окно Android "Сохранить пароль в Google?".
     */
    suspend fun saveCredentials(context: Context, email: String, pass: String): Boolean {
        if (email.isBlank() || pass.isBlank()) return false
        val fullEmail = if (!email.contains("@")) "$email@xyecoc.com" else email
        return try {
            withTimeoutOrNull(10000L) {
                val credentialManager = CredentialManager.create(context)
                val request = CreatePasswordRequest(id = fullEmail, password = pass)
                credentialManager.createCredential(context, request)
                Log.i(TAG, "Save password prompt handled for $fullEmail")
                true
            } ?: false
        } catch (e: CreateCredentialCancellationException) {
            Log.d(TAG, "User declined saving password")
            false
        } catch (e: CreateCredentialException) {
            Log.w(TAG, "Create credential failed: ${e.message}")
            false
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
    suspend fun getCredentials(context: Context): Pair<String, String>? {
        return try {
            val credentialManager = CredentialManager.create(context)
            val getPasswordOption = GetPasswordOption()
            val request = GetCredentialRequest.Builder()
                .addCredentialOption(getPasswordOption)
                .build()

            val result = credentialManager.getCredential(context, request)
            val cred = result.credential
            if (cred is PasswordCredential) {
                Log.i(TAG, "Credentials successfully retrieved for ${cred.id}")
                Pair(cred.id, cred.password)
            } else {
                null
            }
        } catch (e: GetCredentialCancellationException) {
            Log.d(TAG, "User cancelled credential retrieval")
            null
        } catch (e: NoCredentialException) {
            Log.d(TAG, "No credentials found in Google Password Manager")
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
