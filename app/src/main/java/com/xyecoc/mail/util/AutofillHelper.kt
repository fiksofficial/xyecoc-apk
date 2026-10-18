package com.xyecoc.mail.util

import android.content.Context
import android.os.Build
import android.view.autofill.AutofillManager
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.semantics

/**
 * Семантический модификатор для привязки полей ввода к системному автозаполнению Android
 * и Google Менеджеру паролей (Compose 1.8+).
 */
fun Modifier.autofillContentType(contentType: ContentType): Modifier =
    this.semantics {
        this.contentType = contentType
    }

object AutofillUtils {
    fun commit(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                val autofillManager = context.getSystemService(AutofillManager::class.java)
                autofillManager?.commit()
            } catch (_: Exception) {}
        }
    }

    fun cancel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                val autofillManager = context.getSystemService(AutofillManager::class.java)
                autofillManager?.cancel()
            } catch (_: Exception) {}
        }
    }
}
