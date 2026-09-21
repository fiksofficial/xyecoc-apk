package com.xyecoc.mail.data.repository

import com.xyecoc.mail.data.api.ApiService
import com.xyecoc.mail.data.local.*
import com.xyecoc.mail.data.model.ApiResponse
import com.xyecoc.mail.util.SecurePrefs
import io.mockk.*
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Test

class RepositoryNetworkErrorUnitTest {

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
        coEvery { api.request<Any>(any(), any(), any()) } returns ApiResponse(
            status = 0,
            message = "Offline network failure",
            error = "Offline network failure"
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
        coEvery { api.request<Any>(any(), any(), any()) } returns ApiResponse(
            status = 0,
            message = "Offline network failure",
            error = "Offline network failure"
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
        coEvery { api.request<Any>(any(), any(), any()) } returns ApiResponse(
            status = 0,
            message = "Offline network failure",
            error = "Offline network failure"
        )

        val settingsRepo = SettingsRepository(api = api, prefs = prefs, db = db)
        val result = settingsRepo.fetchAddresses()

        assertFalse(result.isSuccess())
        coVerify(exactly = 0) { aliasDao.clearAll() }
    }
}
