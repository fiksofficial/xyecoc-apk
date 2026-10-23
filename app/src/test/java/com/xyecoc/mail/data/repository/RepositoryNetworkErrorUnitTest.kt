package com.xyecoc.mail.data.repository

import com.xyecoc.mail.data.api.ApiService
import com.xyecoc.mail.data.local.*
import com.xyecoc.mail.data.model.ApiResponse
import com.xyecoc.mail.data.model.Folder
import com.xyecoc.mail.data.model.MailItem
import com.xyecoc.mail.data.model.Tag
import com.xyecoc.mail.ui.viewmodel.ReaderViewModel
import com.xyecoc.mail.util.SecurePrefs
import io.mockk.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class RepositoryNetworkErrorUnitTest {

    private val testDispatcher = UnconfinedTestDispatcher()

    @Before
    fun setUpDispatcher() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDownDispatcher() {
        Dispatchers.resetMain()
    }

    @Test
    fun testFetchFoldersAndTagsOfflineNeverClearsTables() = runTest {
        val api = mockk<ApiService>()
        val db = mockk<AppDatabase>()
        val prefs = mockk<SecurePrefs>()
        val folderDao = mockk<FolderDao>(relaxed = true)
        val tagDao = mockk<TagDao>(relaxed = true)

        every { prefs.getToken() } returns "test_token"
        every { db.folderDao() } returns folderDao
        every { db.tagDao() } returns tagDao
        coEvery { api.request<Any>(any(), any(), any()) } returns
            ApiResponse(
                status = 0,
                message = "Offline network failure",
                error = "Offline network failure",
            )

        val settingsRepo = SettingsRepository(api = api, prefs = prefs, db = db)
        val result = settingsRepo.fetchFoldersAndTags()

        assertFalse("Offline response must not be successful", result.isSuccess())
        coVerify(exactly = 0) { folderDao.clearAll() }
        coVerify(exactly = 0) { tagDao.clearAll() }
    }

    @Test
    fun testFetchFiltersOfflineNeverClearsTable() = runTest {
        val api = mockk<ApiService>()
        val db = mockk<AppDatabase>()
        val prefs = mockk<SecurePrefs>()
        val filterDao = mockk<FilterDao>(relaxed = true)

        every { prefs.getToken() } returns "test_token"
        every { db.filterDao() } returns filterDao
        coEvery { api.request<Any>(any(), any(), any()) } returns
            ApiResponse(
                status = 0,
                message = "Offline network failure",
                error = "Offline network failure",
            )

        val settingsRepo = SettingsRepository(api = api, prefs = prefs, db = db)
        val result = settingsRepo.fetchFilters()

        assertFalse(result.isSuccess())
        coVerify(exactly = 0) { filterDao.clearAll() }
    }

    @Test
    fun testFetchAddressesOfflineNeverClearsTable() = runTest {
        val api = mockk<ApiService>()
        val db = mockk<AppDatabase>()
        val prefs = mockk<SecurePrefs>()
        val aliasDao = mockk<AliasDao>(relaxed = true)

        every { prefs.getToken() } returns "test_token"
        every { db.aliasDao() } returns aliasDao
        coEvery { api.request<Any>(any(), any(), any()) } returns
            ApiResponse(
                status = 0,
                message = "Offline network failure",
                error = "Offline network failure",
            )

        val settingsRepo = SettingsRepository(api = api, prefs = prefs, db = db)
        val result = settingsRepo.fetchAddresses()

        assertFalse(result.isSuccess())
        coVerify(exactly = 0) { aliasDao.clearAll() }
    }

    @Test
    fun testReaderViewModelLoadsFromRoomCacheImmediatelyWhenOffline() = runTest {
        val mockDb = mockk<AppDatabase>(relaxed = true)
        val mockMailDao = mockk<MailDao>(relaxed = true)
        val mockRepo = mockk<MailRepository>(relaxed = true)

        val cachedMail =
            MailItem(
                id = 777L,
                subject = "Важное письмо",
                snippet = "Текст превью",
                sender = "boss@company.com",
                fromName = "Начальник",
                fromEmail = "boss@company.com",
                to = "me@xyecoc.com",
                message = "<p>Полный кэшированный текст письма</p>",
                read = true,
            )

        every { mockDb.mailDao() } returns mockMailDao
        coEvery { mockMailDao.getMailById(777L) } returns cachedMail
        coEvery { mockRepo.fetchMailDetails(777L) } returns
            ApiResponse(
                status = 0,
                message = "Offline network failure",
                error = "Offline network failure",
            )
        coEvery { mockRepo.fetchMailBodyHtml(777L) } returns ""

        val viewModel =
            ReaderViewModel(
                mailRepo = mockRepo,
                db = mockDb,
                ioDispatcher = Dispatchers.Unconfined,
            )
        viewModel.loadMail(777L)

        assertNotNull("Cached mail details must be populated", viewModel.mailDetails.value)
        assertEquals("Важное письмо", viewModel.mailDetails.value?.subject)
        assertEquals("<p>Полный кэшированный текст письма</p>", viewModel.htmlContent.value)
        assertNull(
            "Load error must NOT be shown when cached email is present",
            viewModel.loadError.value,
        )
        assertFalse(viewModel.isLoading.value)
    }

    @Test
    fun testFetchMailsWrapsMultiStepDaoInTransaction() = runTest {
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

        coEvery { mockApi.request<Any>(any(), any(), any()) } returns
            ApiResponse(
                status = 1,
                mails = listOf(MailItem(id = 1L, subject = "Тест")),
                folders = listOf(Folder(id = 1L, name = "inbox")),
                tags = listOf(Tag(id = 1L, name = "work", color = "#00FF00")),
            )

        val mailRepo =
            MailRepository(
                api = mockApi,
                db = mockDb,
                prefs = mockPrefs,
            )

        val response = mailRepo.fetchMails("inbox")

        assertTrue(response.isSuccess())
        coVerify(atLeast = 1) { mockMailDao.insertMails(any()) }
        coVerify(atLeast = 1) { mockFolderDao.insertFolders(any()) }
        coVerify(atLeast = 1) { mockTagDao.insertTags(any()) }
    }

    @Test
    fun testFetchMailsWithNullDbGracefullyReturnsCleanedMails() = runTest {
        val mockApi = mockk<ApiService>(relaxed = true)
        val mockPrefs = mockk<SecurePrefs>(relaxed = true)

        every { mockPrefs.getToken() } returns "valid_token"
        coEvery { mockApi.request<Any>(any(), any(), any()) } returns
            ApiResponse(
                status = 1,
                mails =
                    listOf(
                        MailItem(
                            id = 42L,
                            subject = "Тестовое письмо",
                            fromEmail = "sender@xyecoc.com",
                        ),
                    ),
            )

        val mailRepo =
            MailRepository(
                api = mockApi,
                db = null,
                prefs = mockPrefs,
            )

        val response = mailRepo.fetchMails("inbox")

        assertTrue(response.isSuccess())
        assertNotNull(response.mails)
        assertEquals(1, response.mails?.size)
        assertEquals(42L, response.mails?.first()?.id)
    }

    @Test
    fun testFetchMailBodyHtmlDelegatesToApiService() = runTest {
        val mockApi = mockk<ApiService>(relaxed = true)
        val mockPrefs = mockk<SecurePrefs>(relaxed = true)

        every { mockPrefs.getToken() } returns "current_token"
        coEvery { mockApi.fetchMailBodyHtml(999L, explicitToken = "current_token") } returns
            "<p>Email Body</p>"

        val mailRepo =
            MailRepository(
                api = mockApi,
                prefs = mockPrefs,
            )

        val result = mailRepo.fetchMailBodyHtml(999L)
        assertEquals("<p>Email Body</p>", result)
        coVerify(exactly = 1) { mockApi.fetchMailBodyHtml(999L, explicitToken = "current_token") }
    }

    @Test
    fun fetchDraftUsesMailIdParameterFromWebsiteContract() = runTest {
        val api = mockk<ApiService>()
        val prefs = mockk<SecurePrefs>()
        val request = slot<com.xyecoc.mail.data.model.RequestPayload>()
        every { prefs.getToken() } returns "token"
        coEvery { api.request<Any>(capture(request), any(), any()) } returns
            ApiResponse(status = 1, mail = com.xyecoc.mail.data.model.MailDetails(id = 55))
        MailRepository(api = api, prefs = prefs, db = null).fetchDraftDetails(55)
        assertEquals("mail", request.captured.service)
        assertEquals("draft", request.captured.action)
        val params = request.captured.params as Map<*, *>
        assertEquals(55L, params["mail_id"])
        assertEquals("55", params["param_1"])
    }
}
