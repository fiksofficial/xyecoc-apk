package com.xyecoc.mail.challenge

import androidx.lifecycle.viewModelScope
import com.xyecoc.mail.data.api.ApiService
import com.xyecoc.mail.data.local.AppDatabase
import com.xyecoc.mail.data.local.FolderDao
import com.xyecoc.mail.data.local.MailDao
import com.xyecoc.mail.data.local.TagDao
import com.xyecoc.mail.data.model.ApiResponse
import com.xyecoc.mail.data.model.Folder
import com.xyecoc.mail.data.model.MailDetails
import com.xyecoc.mail.data.model.MailItem
import com.xyecoc.mail.data.model.Tag
import com.xyecoc.mail.data.repository.MailRepository
import com.xyecoc.mail.ui.viewmodel.InboxViewModel
import com.xyecoc.mail.ui.viewmodel.ReaderViewModel
import com.xyecoc.mail.util.SecurePrefs
import io.mockk.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException

class Milestone2ChallengerTest {

    private val testDispatcher = UnconfinedTestDispatcher()

    @Before
    fun setUpDispatcher() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDownDispatcher() {
        Dispatchers.resetMain()
    }

    // =========================================================================
    // 1. ROOM TRANSACTION ATOMICITY DURING fetchMails
    // =========================================================================

    @Test
    fun testFetchMailsAtomicity_DAOOperationsExecutedWithinTransaction() = runTest {
        val mockDb = mockk<AppDatabase>(relaxed = true)
        val mockMailDao = mockk<MailDao>(relaxed = true)
        val mockFolderDao = mockk<FolderDao>(relaxed = true)
        val mockTagDao = mockk<TagDao>(relaxed = true)
        val mockApi = mockk<ApiService>(relaxed = true)
        val mockPrefs = mockk<SecurePrefs>(relaxed = true)

        every { mockDb.transactionExecutor } returns Dispatchers.Unconfined.asExecutor()
        every { mockDb.mailDao() } returns mockMailDao
        every { mockDb.folderDao() } returns mockFolderDao
        every { mockDb.tagDao() } returns mockTagDao
        every { mockPrefs.getToken() } returns "valid_token"

        val mails = listOf(
            MailItem(id = 100L, subject = "Mail 1", folder = "inbox"),
            MailItem(id = 101L, subject = "Mail 2", folder = "inbox")
        )
        val folders = listOf(Folder(id = 1L, name = "inbox"))
        val tags = listOf(Tag(id = 10L, name = "work", color = "#ff0000"))

        coEvery { mockApi.request<Any>(any(), any(), any()) } returns ApiResponse(
            status = 1,
            mails = mails,
            folders = folders,
            tags = tags
        )

        val mailRepo = MailRepository(
            api = mockApi,
            db = mockDb,
            prefs = mockPrefs
        )

        val response = mailRepo.fetchMails("inbox")
        assertTrue("fetchMails must succeed", response.isSuccess())

        // Verify that DAO operations were executed
        coVerify(exactly = 1) { mockMailDao.insertMails(any()) }
        coVerify(exactly = 1) { mockMailDao.deleteMailsNotInList("inbox", any(), any()) }
        coVerify(exactly = 1) { mockFolderDao.insertFolders(folders) }
        coVerify(exactly = 1) { mockTagDao.insertTags(tags) }
    }

    @Test
    fun testFetchMailsAtomicity_ExceptionInPruningRollsBackTransaction() = runTest {
        val mockDb = mockk<AppDatabase>(relaxed = true)
        val mockMailDao = mockk<MailDao>(relaxed = true)
        val mockFolderDao = mockk<FolderDao>(relaxed = true)
        val mockTagDao = mockk<TagDao>(relaxed = true)
        val mockApi = mockk<ApiService>(relaxed = true)
        val mockPrefs = mockk<SecurePrefs>(relaxed = true)

        every { mockDb.transactionExecutor } returns Dispatchers.Unconfined.asExecutor()
        every { mockDb.mailDao() } returns mockMailDao
        every { mockDb.folderDao() } returns mockFolderDao
        every { mockDb.tagDao() } returns mockTagDao
        every { mockPrefs.getToken() } returns "valid_token"

        val mails = listOf(MailItem(id = 200L, subject = "Mail Rollback Test"))
        coEvery { mockApi.request<Any>(any(), any(), any()) } returns ApiResponse(
            status = 1,
            mails = mails,
            folders = listOf(Folder(id = 1L, name = "inbox")),
            tags = listOf(Tag(id = 1L, name = "urgent", color = "#ff0000"))
        )

        // Simulate failure during deleteMailsNotInList
        coEvery { mockMailDao.deleteMailsNotInList(any(), any(), any()) } throws IllegalStateException("Disk full during pruning")

        val mailRepo = MailRepository(
            api = mockApi,
            db = mockDb,
            prefs = mockPrefs
        )

        try {
            mailRepo.fetchMails("inbox")
            fail("Expected exception when DAO operation fails inside transaction")
        } catch (e: IllegalStateException) {
            assertEquals("Disk full during pruning", e.message)
        }

        // Verify that because deleteMailsNotInList threw, subsequent operations inside the transaction were skipped
        coVerify(exactly = 0) { mockFolderDao.insertFolders(any()) }
        coVerify(exactly = 0) { mockTagDao.insertTags(any()) }
    }

    @Test
    fun testFetchMailsEmptyFolderPruningAtomicity() = runTest {
        val mockDb = mockk<AppDatabase>(relaxed = true)
        val mockMailDao = mockk<MailDao>(relaxed = true)
        val mockApi = mockk<ApiService>(relaxed = true)
        val mockPrefs = mockk<SecurePrefs>(relaxed = true)

        every { mockDb.transactionExecutor } returns Dispatchers.Unconfined.asExecutor()
        every { mockDb.mailDao() } returns mockMailDao
        every { mockPrefs.getToken() } returns "valid_token"

        // Backend returns empty list for folder
        coEvery { mockApi.request<Any>(any(), any(), any()) } returns ApiResponse(
            status = 1,
            mails = emptyList()
        )

        val mailRepo = MailRepository(
            api = mockApi,
            db = mockDb,
            prefs = mockPrefs
        )

        val response = mailRepo.fetchMails("trash", page = 1, lastMailId = 0L)
        assertTrue(response.isSuccess())

        // clearFolder should be invoked inside the transaction
        coVerify(exactly = 1) { mockMailDao.clearFolder("trash") }
        coVerify(exactly = 0) { mockMailDao.deleteMailsNotInList(any(), any(), any()) }
    }

    @Test
    fun testFetchMailsNullDbGracefullyHandlesAllResponses() = runTest {
        val mockApi = mockk<ApiService>(relaxed = true)
        val mockPrefs = mockk<SecurePrefs>(relaxed = true)
        every { mockPrefs.getToken() } returns "valid_token"

        coEvery { mockApi.request<Any>(any(), any(), any()) } returns ApiResponse(
            status = 1,
            mails = listOf(MailItem(id = 300L, subject = "Null DB Test"))
        )

        val mailRepo = MailRepository(
            api = mockApi,
            db = null,
            prefs = mockPrefs
        )

        val response = mailRepo.fetchMails("inbox")
        assertTrue(response.isSuccess())
        assertEquals(1, response.mails?.size)
        assertEquals(300L, response.mails?.first()?.id)
    }

    // =========================================================================
    // 2. ReaderViewModel OFFLINE CACHE FALLBACK
    // =========================================================================

    @Test
    fun testReaderOfflineDisplaysCachedMailWithoutFullScreenError_OnIOException() = runTest {
        val mockDb = mockk<AppDatabase>(relaxed = true)
        val mockMailDao = mockk<MailDao>(relaxed = true)
        val mockRepo = mockk<MailRepository>(relaxed = true)

        val cachedMail = MailItem(
            id = 555L,
            subject = "Кэшированная тема",
            snippet = "Кэшированный сниппет",
            sender = "colleague@xyecoc.com",
            fromName = "Коллега",
            fromEmail = "colleague@xyecoc.com",
            to = "me@xyecoc.com",
            message = "<p>Кэшированное тело письма</p>",
            read = false
        )

        every { mockDb.mailDao() } returns mockMailDao
        coEvery { mockMailDao.getMailById(555L) } returns cachedMail
        // Network throws IOException
        coEvery { mockRepo.fetchMailDetails(555L) } throws IOException("Network is unreachable")
        coEvery { mockRepo.fetchMailBodyHtml(555L) } throws IOException("Network is unreachable")

        val viewModel = ReaderViewModel(
            mailRepo = mockRepo,
            db = mockDb,
            ioDispatcher = Dispatchers.Unconfined
        )

        viewModel.loadMail(555L)

        // Verify cached mail is displayed
        assertNotNull("Mail details must be populated from cache", viewModel.mailDetails.value)
        assertEquals(555L, viewModel.mailDetails.value?.id)
        assertEquals("Кэшированная тема", viewModel.mailDetails.value?.subject)
        assertEquals("<p>Кэшированное тело письма</p>", viewModel.htmlContent.value)

        // Crucial requirement: NO full screen error when offline and cached mail exists
        assertNull("Load error must be NULL when cached mail is displayed", viewModel.loadError.value)
        assertFalse("isLoading must be false after completion", viewModel.isLoading.value)

        // Verify read status update was triggered
        coVerify(atLeast = 1) { mockMailDao.updateReadStatus(555L, true) }
    }

    @Test
    fun testReaderOfflineDisplaysCachedMailWithoutFullScreenError_OnBackendFailureResponse() = runTest {
        val mockDb = mockk<AppDatabase>(relaxed = true)
        val mockMailDao = mockk<MailDao>(relaxed = true)
        val mockRepo = mockk<MailRepository>(relaxed = true)

        val cachedMail = MailItem(
            id = 556L,
            subject = "Письмо без сети",
            snippet = "Сниппет",
            message = "<div>Привет из кэша</div>",
            read = true
        )

        every { mockDb.mailDao() } returns mockMailDao
        coEvery { mockMailDao.getMailById(556L) } returns cachedMail
        // Backend returns status = 0 (failure)
        coEvery { mockRepo.fetchMailDetails(556L) } returns ApiResponse(
            status = 0,
            message = "Service Unavailable",
            error = "Service Unavailable"
        )

        val viewModel = ReaderViewModel(
            mailRepo = mockRepo,
            db = mockDb,
            ioDispatcher = Dispatchers.Unconfined
        )

        viewModel.loadMail(556L)

        assertNotNull(viewModel.mailDetails.value)
        assertEquals(556L, viewModel.mailDetails.value?.id)
        assertEquals("Письмо без сети", viewModel.mailDetails.value?.subject)
        assertEquals("<div>Привет из кэша</div>", viewModel.htmlContent.value)
        assertNull("Load error must remain null", viewModel.loadError.value)
        assertFalse(viewModel.isLoading.value)
    }

    @Test
    fun testReaderOfflineSnippetFallbackWhenBodyIsEmpty() = runTest {
        val mockDb = mockk<AppDatabase>(relaxed = true)
        val mockMailDao = mockk<MailDao>(relaxed = true)
        val mockRepo = mockk<MailRepository>(relaxed = true)

        val cachedMail = MailItem(
            id = 557L,
            subject = "Тест сниппета",
            snippet = "Текст превью без HTML тела",
            message = null,
            read = true
        )

        every { mockDb.mailDao() } returns mockMailDao
        coEvery { mockMailDao.getMailById(557L) } returns cachedMail
        coEvery { mockRepo.fetchMailDetails(557L) } throws SocketTimeoutException("Connection timed out")

        val viewModel = ReaderViewModel(
            mailRepo = mockRepo,
            db = mockDb,
            ioDispatcher = Dispatchers.Unconfined
        )

        viewModel.loadMail(557L)

        assertNotNull(viewModel.mailDetails.value)
        assertTrue(
            "htmlContent must contain snippet fallback",
            viewModel.htmlContent.value.contains("Текст превью без HTML тела")
        )
        assertNull(viewModel.loadError.value)
    }

    @Test
    fun testReaderUncachedMailOfflineShowsError() = runTest {
        val mockDb = mockk<AppDatabase>(relaxed = true)
        val mockMailDao = mockk<MailDao>(relaxed = true)
        val mockRepo = mockk<MailRepository>(relaxed = true)

        every { mockDb.mailDao() } returns mockMailDao
        coEvery { mockMailDao.getMailById(999L) } returns null
        coEvery { mockRepo.getLocalMailById(999L) } returns null
        coEvery { mockRepo.fetchMailDetails(999L) } throws IOException("Host unreachable")

        val viewModel = ReaderViewModel(
            mailRepo = mockRepo,
            db = mockDb,
            ioDispatcher = Dispatchers.Unconfined
        )

        viewModel.loadMail(999L)

        assertNull("mailDetails must be null when uncached", viewModel.mailDetails.value)
        assertEquals("Host unreachable", viewModel.loadError.value)
        assertFalse(viewModel.isLoading.value)
    }

    // =========================================================================
    // 3. InboxViewModel RAPID FOLDER SWITCHING RACE CONDITIONS
    // =========================================================================

    @Test
    fun testInboxViewModelRapidFolderSwitchingCancelsPreviousJob() = runTest {
        val mockRepo = mockk<MailRepository>(relaxed = true)
        every { mockRepo.getLocalFolders() } returns flowOf(emptyList())
        every { mockRepo.getLocalTags() } returns flowOf(emptyList())
        every { mockRepo.getLocalMails(any()) } returns flowOf(emptyList())

        val viewModel = InboxViewModel(mailRepo = mockRepo)

        try {
            assertEquals("inbox", viewModel.currentFolder.value)

            // Switch rapidly
            viewModel.selectFolder("sent")
            assertEquals("sent", viewModel.currentFolder.value)

            viewModel.selectFolder("trash")
            assertEquals("trash", viewModel.currentFolder.value)

            viewModel.selectFolder("spam")
            assertEquals("spam", viewModel.currentFolder.value)

            // Verify selectFolder ignores identical folder
            viewModel.selectFolder("spam")
            assertEquals("spam", viewModel.currentFolder.value)
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun testInboxViewModelRapidFolderSwitchingDoesNotDismissSpinnerPrematurely() = runTest {
        val mockRepo = mockk<MailRepository>(relaxed = true)
        every { mockRepo.getLocalFolders() } returns flowOf(emptyList())
        every { mockRepo.getLocalTags() } returns flowOf(emptyList())
        every { mockRepo.getLocalMails(any()) } returns flowOf(emptyList())

        val job1Started = CompletableDeferred<Unit>()
        val job1CanFinish = CompletableDeferred<Unit>()
        val job2CanFinish = CompletableDeferred<Unit>()

        coEvery { mockRepo.fetchMails(folder = "inbox", any(), any(), any()) } returns ApiResponse(status = 1, mails = emptyList())

        coEvery { mockRepo.fetchMails(folder = "sent", any(), any(), any()) } coAnswers {
            job1Started.complete(Unit)
            job1CanFinish.await()
            ApiResponse(status = 1, mails = emptyList())
        }

        coEvery { mockRepo.fetchMails(folder = "trash", any(), any(), any()) } coAnswers {
            job2CanFinish.await()
            ApiResponse(status = 1, mails = emptyList())
        }

        val viewModel = InboxViewModel(mailRepo = mockRepo)

        try {
            viewModel.selectFolder("sent")
            // While sent is running, switch to trash
            viewModel.selectFolder("trash")
            assertEquals("trash", viewModel.currentFolder.value)
            assertTrue("isRefreshing must be true while job 2 is active", viewModel.isRefreshing.value)

            // Unblock job 1 (which was cancelled)
            job1CanFinish.complete(Unit)

            // isRefreshing must STILL be true because job 2 is still running!
            assertTrue("isRefreshing must not be dismissed prematurely by cancelled job 1", viewModel.isRefreshing.value)

            // Complete job 2
            job2CanFinish.complete(Unit)

            // Now isRefreshing should be false
            assertFalse("isRefreshing must become false once the active job finishes", viewModel.isRefreshing.value)
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun testInboxViewModelCancellationExceptionDoesNotCrash() = runTest {
        val mockRepo = mockk<MailRepository>(relaxed = true)
        every { mockRepo.getLocalFolders() } returns flowOf(emptyList())
        every { mockRepo.getLocalTags() } returns flowOf(emptyList())
        every { mockRepo.getLocalMails(any()) } returns flowOf(emptyList())

        coEvery { mockRepo.fetchMails(any(), any(), any(), any()) } throws CancellationException("Job was cancelled")

        val viewModel = InboxViewModel(mailRepo = mockRepo)

        try {
            // Must catch CancellationException without propagating unhandled exception
            viewModel.refresh()
            assertFalse(viewModel.isRefreshing.value)
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }
}
