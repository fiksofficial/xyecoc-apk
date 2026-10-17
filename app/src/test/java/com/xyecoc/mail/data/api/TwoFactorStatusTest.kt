package com.xyecoc.mail.data.api

import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.xyecoc.mail.data.model.ApiResponse
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TwoFactorStatusTest {
    private val gson = Gson()
    private val type = object : TypeToken<ApiResponse<Any>>() {}.type

    @Test
    fun parsesTwoFactorStatusWithoutTreatingFalseAsEnabled() {
        val enabledValues = listOf("true", "1", "\"1\"", "\"enabled\"")
        val disabledValues = listOf("false", "0", "\"0\"", "null")

        enabledValues.forEach { value ->
            val response = gson.fromJson<ApiResponse<Any>>("""{"status":1,"two_factor":$value}""", type)
            assertTrue("Expected enabled for $value", response.isTwoFactorEnabled())
        }
        disabledValues.forEach { value ->
            val response = gson.fromJson<ApiResponse<Any>>("""{"status":1,"two_factor":$value}""", type)
            assertFalse("Expected disabled for $value", response.isTwoFactorEnabled())
        }
    }
}
