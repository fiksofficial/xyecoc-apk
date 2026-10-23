package com.xyecoc.mail.ui.viewmodel

import androidx.lifecycle.viewModelScope
import com.xyecoc.mail.data.model.*
import com.xyecoc.mail.data.repository.MailRepository
import io.mockk.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.*
import org.junit.*
import org.junit.Assert.*

@OptIn(ExperimentalCoroutinesApi::class)
class ReaderRaceTest {
    private val dispatcher = StandardTestDispatcher()
    private lateinit var repo: MailRepository
    private val models = mutableListOf<ReaderViewModel>()
    private val gates = mutableListOf<CompletableDeferred<Unit>>()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        repo = mockk(relaxed = true)
        every { repo.getLocalFolders() } returns flowOf(emptyList())
        every { repo.getLocalTags() } returns flowOf(emptyList())
        coEvery { repo.getLocalMailById(any()) } returns null
        coEvery { repo.fetchMailDetails(any()) } answers
            {
                ApiResponse(status = 1, mail = MailDetails(id = firstArg(), subject = "New"))
            }
        coEvery { repo.fetchMailBodyHtml(any()) } returns "<p>New body</p>"
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun gate() = CompletableDeferred<Unit>().also { gates += it }

    private fun model() =
        ReaderViewModel(repo, db = null, ioDispatcher = dispatcher).also { models += it }

    private fun readerTest(block: suspend TestScope.() -> Unit) =
        runTest(dispatcher) {
            try {
                block()
            } finally {
                gates.forEach { it.complete(Unit) }
                models.forEach { it.viewModelScope.cancel() }
            }
        }

    @Test
    fun lateDetailsCannotReplaceNewlyOpenedMail() = readerTest {
        val old = gate()
        coEvery { repo.fetchMailDetails(1) } coAnswers
            {
                withContext(NonCancellable) {
                    old.await()
                    ApiResponse(status = 1, mail = MailDetails(id = 1, subject = "Old"))
                }
            }
        val vm = model()
        vm.loadMail(1)
        runCurrent()
        vm.loadMail(2)
        runCurrent()
        assertEquals(2L, vm.mailDetails.value?.id)
        old.complete(Unit)
        runCurrent()
        assertEquals(2L, vm.mailDetails.value?.id)
        assertEquals("<p>New body</p>", vm.htmlContent.value)
        coVerify(exactly = 0) { repo.fetchMailBodyHtml(1) }
    }

    @Test
    fun lateBodyCannotReplaceNewMailOrDismissItsSpinner() = readerTest {
        val old = gate()
        val current = gate()
        coEvery { repo.fetchMailBodyHtml(1) } coAnswers
            {
                withContext(NonCancellable) {
                    old.await()
                    "Old body"
                }
            }
        coEvery { repo.fetchMailBodyHtml(2) } coAnswers
            {
                current.await()
                "Current body"
            }
        val vm = model()
        vm.loadMail(1)
        runCurrent()
        vm.loadMail(2)
        runCurrent()
        old.complete(Unit)
        runCurrent()
        assertTrue(vm.isLoading.value)
        assertEquals(2L, vm.mailDetails.value?.id)
        assertNotEquals("Old body", vm.htmlContent.value)
        current.complete(Unit)
        runCurrent()
        assertEquals("Current body", vm.htmlContent.value)
        assertFalse(vm.isLoading.value)
    }

    @Test
    fun cachedPreviewReplacesPreviousBodyAndEscapesLiteralMarkup() = readerTest {
        val network = gate()
        coEvery { repo.getLocalMailById(2) } returns MailItem(id = 2, snippet = "2 < 3 & 4\nNext")
        coEvery { repo.fetchMailDetails(2) } coAnswers
            {
                network.await()
                ApiResponse(status = 0, error = "Offline")
            }
        val vm = model()
        vm.loadMail(1)
        runCurrent()
        vm.loadMail(2)
        runCurrent()
        assertEquals("2 &lt; 3 &amp; 4<br>Next", vm.htmlContent.value)
        network.complete(Unit)
        runCurrent()
        assertEquals(2L, vm.mailDetails.value?.id)
        assertNull(vm.loadError.value)
    }

    @Test
    fun cacheFailureStillAllowsNetworkLoad() = readerTest {
        coEvery { repo.getLocalMailById(3) } throws java.io.IOException("Cache unavailable")
        val vm = model()
        vm.loadMail(3)
        runCurrent()
        assertEquals(3L, vm.mailDetails.value?.id)
        assertFalse(vm.isLoading.value)
        assertNull(vm.loadError.value)
    }
}
