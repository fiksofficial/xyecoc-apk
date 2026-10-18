package com.xyecoc.mail.util

import android.content.Context
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class GooglePasswordManagerHelperTest {

    @Test
    fun saveCredentialsReturnsFalseOnBlankEmailOrPassword() = runTest {
        val context = mockk<Context>(relaxed = true)
        assertFalse(GooglePasswordManagerHelper.saveCredentials(context, "", "password123"))
        assertFalse(GooglePasswordManagerHelper.saveCredentials(context, "user@xyecoc.com", ""))
        assertFalse(GooglePasswordManagerHelper.saveCredentials(context, "   ", "   "))
    }

    @Test
    fun getCredentialsReturnsNullWhenContextFailsOrEmpty() = runTest {
        val context = mockk<Context>(relaxed = true)
        val result = GooglePasswordManagerHelper.getCredentials(context)
        assertNull(result)
    }
}
