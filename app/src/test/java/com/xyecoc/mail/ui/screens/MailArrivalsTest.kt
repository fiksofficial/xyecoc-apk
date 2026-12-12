package com.xyecoc.mail.ui.screens

import com.xyecoc.mail.data.model.MailPreview
import com.xyecoc.mail.ui.screens.inbox.ArrivalMotion
import com.xyecoc.mail.ui.screens.inbox.arrivalMotion
import org.junit.Assert.assertEquals
import org.junit.Test

class MailArrivalsTest {
    @Test
    fun motionDependsOnVisibilityBeforeReplacingTheList() {
        for (folder in listOf("inbox", "sent", "Счета")) {
            val previous = MailPreview(id = 30, folder = folder)
            val recent = previous.copy(id = 32)
            assertEquals(ArrivalMotion.REVEAL, arrivalMotion(previous, recent, folder, true))
            assertEquals(ArrivalMotion.SCROLL, arrivalMotion(previous, recent, folder, false))
            assertEquals(ArrivalMotion.NONE, arrivalMotion(null, recent, folder, true))
            assertEquals(ArrivalMotion.NONE, arrivalMotion(recent, previous, folder, false))
            assertEquals(ArrivalMotion.NONE, arrivalMotion(previous, previous.copy(tagName = "Тег"), folder, true))
            assertEquals(ArrivalMotion.NONE, arrivalMotion(previous, recent.copy(folder = "spam"), folder, false))
        }
    }
}
