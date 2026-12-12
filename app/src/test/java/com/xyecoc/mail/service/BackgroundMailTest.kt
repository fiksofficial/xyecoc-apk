package com.xyecoc.mail.service

import android.content.Context
import androidx.work.ListenableWorker
import com.xyecoc.mail.data.model.ApiResponse
import com.xyecoc.mail.data.model.MailItem
import com.xyecoc.mail.data.repository.MailRepository
import com.xyecoc.mail.util.SecurePrefs
import com.xyecoc.mail.worker.MailSyncWorker
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class BackgroundMailTest {
    @Test
    fun dataOnlyWakeupIsNotDisplayedAsAnEmptyNotification() {
        assertTrue(XyecocFirebaseMessagingService.isMailSync(mapOf("action" to "sync"), false))
        assertTrue(XyecocFirebaseMessagingService.isMailSync(mapOf("action" to "new_mail"), false))
        assertTrue(XyecocFirebaseMessagingService.isMailSync(mapOf("mail_id" to "123"), false))
        assertFalse(XyecocFirebaseMessagingService.isMailSync(mapOf("mail_id" to "123", "title" to "Почта"), false))
        assertFalse(XyecocFirebaseMessagingService.isMailSync(mapOf("mailId" to "123"), true))
    }

    @Test
    fun temporaryErrorsAreRetriedWithALimit() = runTest {
        val context = mockk<Context>(relaxed = true)
        val prefs = mockk<SecurePrefs>()
        every { prefs.getToken() } returns "local-test"
        every { prefs.getNotificationsEnabled() } returns true
        val repo = mockk<MailRepository>()
        coEvery { repo.fetchMails(any(), any(), any(), any()) } returns
            ApiResponse(status = 0, error = "Unavailable", httpStatusCode = 503)
        suspend fun sync(attempt: Int) = MailSyncWorker.performSync(
            context, prefs, null, { repo }, pushPollEnabled = true, attempt = attempt,
            notifyAction = { _, _ -> fail("No new mail") },
        )
        assertEquals(ListenableWorker.Result.retry(), sync(0))
        assertEquals(ListenableWorker.Result.failure(), sync(2))
    }

    @Test
    fun logoutDuringAFetchSuppressesTheNotification() = runTest {
        val prefs = mockk<SecurePrefs>()
        every { prefs.getToken() } returnsMany listOf("local-test", null)
        every { prefs.getNotificationsEnabled() } returns true
        val repo = mockk<MailRepository>()
        coEvery { repo.fetchMails(any(), any(), any(), any()) } returns
            ApiResponse(status = 1, mails = listOf(MailItem(id = 123)))
        val result = MailSyncWorker.performSync(
            mockk(relaxed = true), prefs, null, { repo }, pushPollEnabled = true,
            notifyAction = { _, _ -> fail("Account signed out") },
        )
        assertEquals(ListenableWorker.Result.success(), result)
    }
}
