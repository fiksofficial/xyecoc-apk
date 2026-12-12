package com.xyecoc.mail.ui.viewmodel

import androidx.lifecycle.viewModelScope
import com.xyecoc.mail.data.model.ApiResponse
import com.xyecoc.mail.data.model.MailPreview
import com.xyecoc.mail.data.repository.MailRepository
import io.mockk.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class InboxViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val models = mutableListOf<InboxViewModel>()
    private lateinit var repo: MailRepository

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        repo = mockk(relaxed = true)
        every { repo.getLocalFolders() } returns flowOf(emptyList())
        every { repo.getLocalTags() } returns flowOf(emptyList())
        every { repo.getLocalMailPreviews(any()) } returns flowOf(emptyList())
        every { repo.mailUpdates } returns MutableSharedFlow()
        coEvery { repo.fetchMails(any(), any(), any(), any()) } returns ApiResponse(status = 1)
    }

    @After
    fun tearDown() {
        models.forEach { it.viewModelScope.cancel() }
        Dispatchers.resetMain()
    }

    private fun model() = InboxViewModel(repo, dispatcher).also { models += it }

    @Test
    fun searchesRecipientAndSenderAddressesEvenWhenNamesArePresent() = modelTest {
        every { repo.getLocalMailPreviews("inbox") } returns flowOf(
            listOf(
                MailPreview(id = 1, fromName = "Анна", fromEmail = "anna@example.org"),
                MailPreview(id = 2, to = "alex@example.org"),
            ),
        )
        val vm = model()
        val collection = backgroundScope.launch { vm.mails.collect() }
        vm.onSearchQueryChanged("ANNA@")
        runCurrent()
        assertEquals(1L, vm.mails.value.single().id)
        vm.onSearchQueryChanged("alex@")
        runCurrent()
        assertEquals(2L, vm.mails.value.single().id)
        collection.cancel()
    }

    @Test
    fun selectedMailActionsKeepOriginalFolderWhenUserImmediatelyNavigates() = modelTest {
        val vm = model()
        vm.setRead(listOf(5L, 6L, 5L), false)
        vm.batchDelete(listOf(7L, 8L))
        vm.selectFolder("spam")
        runCurrent()
        coVerify(exactly = 1) { repo.performMailAction(5L, "read", false, "inbox") }
        coVerify(exactly = 1) { repo.performMailAction(6L, "read", false, "inbox") }
        coVerify(exactly = 1) { repo.batchDeleteMails(listOf(7L, 8L), "inbox") }
    }

    private fun modelTest(block: suspend TestScope.() -> Unit) =
        runTest(dispatcher) {
            try {
                block()
            } finally {
                // Stop periodic polling before runTest drains the virtual-time scheduler.
                models.forEach { it.viewModelScope.cancel() }
            }
        }

    @Test
    fun rapidTypingSendsOnlyFinalQueryAfterPause() = modelTest {
        val vm = model()
        runCurrent()
        clearMocks(repo, answers = false)
        vm.onSearchQueryChanged("п")
        advanceTimeBy(100)
        vm.onSearchQueryChanged("поч")
        advanceTimeBy(100)
        vm.onSearchQueryChanged("почта")
        advanceTimeBy(349)
        runCurrent()
        assertTrue(vm.isRefreshing.value)
        coVerify(exactly = 0) { repo.fetchMails(any(), any(), any(), any()) }
        advanceTimeBy(1)
        runCurrent()
        coVerify(exactly = 1) {
            repo.fetchMails(folder = "inbox", searchText = "почта", page = 1, lastMailId = 0)
        }
        assertFalse(vm.isRefreshing.value)
    }

    @Test
    fun clearingSearchRefreshesImmediatelyAndCancelsPendingQuery() = modelTest {
        val vm = model()
        runCurrent()
        clearMocks(repo, answers = false)
        vm.onSearchQueryChanged("old")
        advanceTimeBy(100)
        vm.onSearchQueryChanged("")
        runCurrent()
        coVerify(exactly = 1) {
            repo.fetchMails(folder = "inbox", searchText = null, page = 1, lastMailId = 0)
        }
        advanceTimeBy(500)
        runCurrent()
        coVerify(exactly = 1) { repo.fetchMails(any(), any(), any(), any()) }
    }

    @Test
    fun folderSwitchCancelsPendingSearchAndFetchesNewFolder() = modelTest {
        val vm = model()
        runCurrent()
        clearMocks(repo, answers = false)
        vm.onSearchQueryChanged("invoice")
        advanceTimeBy(100)
        vm.selectFolder("sent")
        runCurrent()
        coVerify(exactly = 1) {
            repo.fetchMails(folder = "sent", searchText = "invoice", page = 1, lastMailId = 0)
        }
        advanceTimeBy(500)
        runCurrent()
        coVerify(exactly = 1) { repo.fetchMails(any(), any(), any(), any()) }
    }

    @Test
    fun explicitRefreshFlushesPendingQueryOnce() = modelTest {
        val vm = model()
        runCurrent()
        clearMocks(repo, answers = false)
        vm.onSearchQueryChanged("invoice")
        vm.refresh()
        runCurrent()
        coVerify(exactly = 1) {
            repo.fetchMails(folder = "inbox", searchText = "invoice", page = 1, lastMailId = 0)
        }
        advanceTimeBy(500)
        runCurrent()
        coVerify(exactly = 1) { repo.fetchMails(any(), any(), any(), any()) }
    }

    @Test
    fun whitespaceChangesDoNotSendDuplicateRequests() = modelTest {
        val vm = model()
        runCurrent()
        clearMocks(repo, answers = false)
        vm.onSearchQueryChanged(" hello ")
        advanceTimeBy(350)
        runCurrent()
        vm.onSearchQueryChanged("  hello  ")
        advanceTimeBy(500)
        runCurrent()
        coVerify(exactly = 1) {
            repo.fetchMails(folder = "inbox", searchText = "hello", page = 1, lastMailId = 0)
        }
    }

    @Test
    fun folderSwitchBeforeInitialRefreshStartsCancelsInboxRequest() = modelTest {
        val vm = model()
        vm.selectFolder("sent")
        runCurrent()
        coVerify(exactly = 0) { repo.fetchMails("inbox", any(), any(), any()) }
        coVerify(exactly = 1) {
            repo.fetchMails(folder = "sent", searchText = null, page = 1, lastMailId = 0)
        }
        assertFalse(vm.isRefreshing.value)
    }

    @Test
    fun newQueryCancelsInflightRequestAndKeepsNewSpinnerAccurate() = modelTest {
        val vm = model()
        runCurrent()
        var oldCancelled = false
        val newResult = CompletableDeferred<ApiResponse<Any>>()
        coEvery {
            repo.fetchMails(folder = "inbox", searchText = "old", page = 1, lastMailId = 0)
        } coAnswers
            {
                try {
                    delay(10_000)
                    ApiResponse(status = 1)
                } finally {
                    oldCancelled = !currentCoroutineContext().isActive
                }
            }
        coEvery {
            repo.fetchMails(folder = "inbox", searchText = "new", page = 1, lastMailId = 0)
        } coAnswers { newResult.await() }
        vm.onSearchQueryChanged("old")
        advanceTimeBy(350)
        runCurrent()
        assertTrue(vm.isRefreshing.value)
        vm.onSearchQueryChanged("new")
        runCurrent()
        assertTrue(oldCancelled)
        advanceTimeBy(350)
        runCurrent()
        assertTrue(vm.isRefreshing.value)
        newResult.complete(ApiResponse(status = 1))
        runCurrent()
        assertFalse(vm.isRefreshing.value)
    }

    @Test
    fun cachedPreviewsFilterImmediatelyWithoutReopeningDatabaseFlow() = modelTest {
        val previews =
            listOf(
                MailPreview(id = 1, subject = "Важное обновление"),
                MailPreview(id = 2, fromName = "Важное имя"),
                MailPreview(id = 3, subject = "Новости", snippet = "Самое важное здесь"),
                MailPreview(id = 4, subject = "Другое"),
            )
        every { repo.getLocalMailPreviews("inbox") } returns MutableStateFlow(previews)
        val vm = model()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.mails.collect() }
        runCurrent()
        assertEquals(4, vm.mails.value.size)
        vm.onSearchQueryChanged(" ВАЖНОЕ ")
        runCurrent()
        assertEquals(listOf(1L, 2L, 3L), vm.mails.value.map { it.id })
        verify(exactly = 1) { repo.getLocalMailPreviews("inbox") }
        verify(exactly = 0) { repo.getLocalMails(any()) }
    }

    @Test
    fun databaseObservationStopsWhenScreenHasNoSubscribers() = modelTest {
        var activeCollectors = 0
        every { repo.getLocalMailPreviews("inbox") } returns
            MutableStateFlow(emptyList<MailPreview>())
                .onStart { activeCollectors++ }
                .onCompletion { activeCollectors-- }
        val vm = model()
        val collector =
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.mails.collect() }
        runCurrent()
        assertEquals(1, activeCollectors)
        collector.cancel()
        advanceTimeBy(5_001)
        runCurrent()
        assertEquals(0, activeCollectors)
    }

    @Test
    fun paginationStopsOnFullLastPageWithoutTotal() = modelTest {
        val fullPage =
            (1..com.xyecoc.mail.util.RemoteConfigManager.inboxPageSize).map {
                com.xyecoc.mail.data.model.MailItem(id = it.toLong())
            }
        coEvery {
            repo.fetchMails(folder = "inbox", searchText = null, page = 1, lastMailId = 0)
        } returns ApiResponse(status = 1, mails = fullPage)
        coEvery {
            repo.fetchMails(folder = "inbox", searchText = null, page = 2, lastMailId = 0)
        } returns ApiResponse(status = 1, mails = fullPage.map { it.copy(id = it.id + fullPage.size) })
        coEvery { repo.nextPageIds("inbox", null, 2) } returns listOf(fullPage.size + 1L)
        coEvery { repo.nextPageIds("inbox", null, 3) } returns emptyList()
        val vm = model()
        runCurrent()
        assertTrue(vm.hasMore.value)
        vm.loadMore()
        runCurrent()
        vm.loadMore()
        runCurrent()
        vm.loadMore()
        runCurrent()
        assertFalse(vm.hasMore.value)
        coVerify(exactly = 1) {
            repo.fetchMails(folder = "inbox", searchText = null, page = 2, lastMailId = 0)
        }
        coVerify(exactly = 1) { repo.nextPageIds("inbox", null, 3) }
        coVerify(exactly = 0) {
            repo.fetchMails(folder = "inbox", searchText = null, page = 3, lastMailId = 0)
        }
        coVerify(exactly = 0) {
            repo.fetchMails(folder = "inbox", searchText = null, page = 4, lastMailId = 0)
        }
    }

    @Test
    fun repeatedLoadMoreDoesNotDuplicateInflightPage() = modelTest {
        val page =
            (1..com.xyecoc.mail.util.RemoteConfigManager.inboxPageSize).map {
                com.xyecoc.mail.data.model.MailItem(id = it.toLong())
            }
        coEvery {
            repo.fetchMails(folder = "inbox", searchText = null, page = 1, lastMailId = 0)
        } returns ApiResponse(status = 1, mails = page, total = com.google.gson.JsonPrimitive(page.size * 2))
        val result = CompletableDeferred<ApiResponse<Any>>()
        coEvery {
            repo.fetchMails(folder = "inbox", searchText = null, page = 2, lastMailId = 0)
        } coAnswers { result.await() }
        val vm = model()
        runCurrent()
        vm.loadMore()
        vm.loadMore()
        runCurrent()
        assertTrue(vm.isLoadingMore.value)
        coVerify(exactly = 1) {
            repo.fetchMails(folder = "inbox", searchText = null, page = 2, lastMailId = 0)
        }
        vm.selectFolder("sent")
        runCurrent()
        assertFalse(vm.isLoadingMore.value)
        result.complete(ApiResponse(status = 1, mails = page))
        runCurrent()
        assertFalse(vm.hasMore.value)
    }

    @Test
    fun networkExceptionEndsLoadingAndKeepsCachedPreviews() = modelTest {
        every { repo.getLocalMailPreviews("inbox") } returns
            flowOf(listOf(MailPreview(id = 7, subject = "Cached")))
        coEvery { repo.fetchMails(any(), any(), any(), any()) } throws
            java.io.IOException("Offline")
        val vm = model()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.mails.collect() }
        runCurrent()
        assertFalse(vm.isRefreshing.value)
        assertEquals("Offline", vm.loadError.value)
        assertEquals(7L, vm.mails.value.single().id)
    }

    @Test
    fun exactFullLastPageUsesWebsiteTotalCountInsteadOfOfferingEmptyPage() = modelTest {
        val page = (1..20).map { com.xyecoc.mail.data.model.MailItem(id = it.toLong()) }
        coEvery { repo.fetchMails(any(), any(), any(), any()) } returns
            ApiResponse(
                status = 1,
                mails = page,
                total = com.google.gson.JsonParser.parseString("{\"count\":20}"),
            )
        val vm = model()
        runCurrent()
        assertFalse(vm.hasMore.value)
        vm.loadMore()
        runCurrent()
        coVerify(exactly = 1) { repo.fetchMails(any(), any(), any(), any()) }
    }
}
