package com.xyecoc.mail.data.api

import com.google.gson.Gson
import com.xyecoc.mail.data.model.ForgotPasswordData
import org.junit.Assert.assertEquals
import org.junit.Test

class ForgotPasswordDataTest {
    @Test
    fun serializesRecoveryOptionsAsBooleans() {
        val json = Gson().toJson(ForgotPasswordData("user@xyecoc.com", true, false))

        assertEquals(
            """{"email":"user@xyecoc.com","reserve_email":true,"forgot_support":false}""",
            json
        )
    }
}
