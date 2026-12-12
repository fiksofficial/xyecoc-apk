package com.xyecoc.mail.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.xyecoc.mail.data.model.*
import com.xyecoc.mail.data.repository.*
import io.mockk.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.*
import org.junit.*
import org.junit.Assert.*

@OptIn(ExperimentalCoroutinesApi::class)
class ComposeAndSupportTest {
    private val dispatcher = StandardTestDispatcher()
    private val models = mutableListOf<ViewModel>()
    private lateinit var repo: MailRepository
    private lateinit var settings: SettingsRepository

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        repo = mockk(relaxed = true)
        settings = mockk(relaxed = true)
        every { settings.getLocalAliases() } returns flowOf(emptyList())
        coEvery { settings.getProfile() } returns ApiResponse(status = 1, sentAccess = 1)
        coEvery { repo.sendMail(any(), any(), any(), any(), any(), any(), any(), any()) } returns
            ApiResponse(status = 1)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun vm() = ComposeViewModel(repo, settings).also { models += it }

    private fun modelTest(block: suspend TestScope.() -> Unit) =
        runTest(dispatcher) {
            try {
                block()
            } finally {
                models.forEach { it.viewModelScope.cancel() }
            }
        }

    @Test
    fun savesDraftWithoutRecipientAndDoesNotAppendSignature() = modelTest {
        coEvery { settings.getProfile() } returns
            ApiResponse(status = 1, signature = "<b>Signature</b>", sentAccess = 1)
        val vm = vm()
        runCurrent()
        var saved = false
        vm.send(
            "",
            "Draft",
            "Body",
            isDraft = true,
            bodyIsHtml = false,
            onSuccess = { saved = true },
            onError = { fail(it) },
        )
        runCurrent()
        assertTrue(saved)
        coVerify {
            repo.sendMail(
                recipients = emptyList(),
                subject = "Draft",
                messageHtml = "Body",
                attachments = emptyList(),
                isDraft = true,
                draftId = null,
                replyToMailId = null,
                from = null,
            )
        }
    }

    @Test
    fun editorSendsEscapedTextWithLineBreaksAndSemicolonRecipients() = modelTest {
        val vm = vm()
        runCurrent()
        vm.send(
            "alice@example.com; bob@example.com",
            "Subject",
            "a < b\nnext",
            bodyIsHtml = false,
            onSuccess = {},
            onError = { fail(it) },
        )
        runCurrent()
        coVerify {
            repo.sendMail(
                recipients = listOf("alice@example.com", "bob@example.com"),
                subject = "Subject",
                messageHtml = "a &lt; b<br>next",
                attachments = emptyList(),
                isDraft = false,
                draftId = null,
                replyToMailId = null,
                from = null,
            )
        }
    }

    @Test
    fun recompositionInitializationDoesNotEraseEditedTextOrAttachments() = modelTest {
        val vm = vm()
        runCurrent()
        vm.initializeDraft("a@example.com", "Original", "Initial", "me@example.com")
        vm.editDraft(body = "Edited")
        vm.addAttachment(Attachment(fileName = "file.txt", content = "ZmlsZQ=="))
        vm.initializeDraft("", "", "", "")
        assertEquals("Edited", vm.draft.value.body)
        assertEquals("a@example.com", vm.draft.value.recipients)
        assertEquals(1, vm.draft.value.attachments.size)
    }

    @Test
    fun offlineProfileDoesNotPreventComposing() = modelTest {
        coEvery { settings.getProfile() } throws java.io.IOException("Offline")
        val vm = vm()
        runCurrent()
        vm.send("a@example.com", "S", "B", onSuccess = {}, onError = { fail(it) })
        runCurrent()
        assertFalse(vm.isSending.value)
        coVerify(exactly = 1) {
            repo.sendMail(any(), any(), any(), any(), any(), any(), any(), any())
        }
    }

    @Test
    fun supportFailureResetsSendingAndAllowsRetry() = modelTest {
        val support = mockk<SupportRepository>(relaxed = true)
        every { support.getLocalFeedbacks() } returns flowOf(emptyList())
        coEvery { support.fetchQuestions() } returns ApiResponse(status = 1)
        coEvery { support.createTicket(any(), any(), any(), any()) } throws
            java.io.IOException("Offline")
        val vm = SupportViewModel(support).also { models += it }
        runCurrent()
        var error: String? = null
        vm.createTicket("bug", "S", "M", {}, { error = it })
        runCurrent()
        assertEquals("Offline", error)
        assertFalse(vm.isSending.value)
        coEvery { support.createTicket(any(), any(), any(), any()) } returns ApiResponse(status = 1)
        var success = false
        vm.createTicket("bug", "S", "M", { success = true }, { fail(it) })
        runCurrent()
        assertTrue(success)
        assertFalse(vm.isSending.value)
    }

    @Test
    fun registrationStillLogsInAfterSuccessfulAccountCreation() = modelTest {
        val auth = mockk<AuthRepository>(relaxed = true)
        coEvery { auth.checkMailbox(any()) } returns ApiResponse(status = 1)
        coEvery { auth.register(any(), any()) } returns ApiResponse(status = 1)
        coEvery { auth.login(any(), any()) } returns ApiResponse(status = 1)
        val vm = AuthViewModel(auth).also { models += it }
        vm.register("newaccount12", "password123")
        runCurrent()
        assertTrue(vm.uiState.value is AuthUiState.Success)
        coVerify(exactly = 1) { auth.login("newaccount12@xyecoc.com", "password123") }
    }

    @Test
    fun existingDraftLoadsBodyAndFilesAndIsNotReloadedOverEdits() = modelTest {
        val file = Attachment(id = 5, fileName = "note.txt", content = "YQ==")
        coEvery { repo.fetchDraftDetails(55) } returns
            ApiResponse(
                status = 1,
                mail =
                    MailDetails(
                        id = 55,
                        to = "alice@example.com",
                        subject = "Draft",
                        message = "<p>Hello</p>",
                        attachments = listOf(file),
                    ),
            )
        val vm = vm()
        runCurrent()
        vm.loadExistingDraft(55, "me@example.com")
        runCurrent()
        assertFalse(vm.isLoadingDraft.value)
        assertNull(vm.draftLoadError.value)
        assertEquals(55L, vm.draft.value.draftId)
        assertEquals("Hello", vm.draft.value.body)
        assertEquals(file, vm.draft.value.attachments.single())
        assertEquals(vm.draft.value, vm.savedDraft)
        vm.editDraft(body = "Edited")
        assertNotEquals(vm.draft.value, vm.savedDraft)
        vm.loadExistingDraft(55, "me@example.com")
        runCurrent()
        assertEquals("Edited", vm.draft.value.body)
        coVerify(exactly = 1) { repo.fetchDraftDetails(55) }
        vm.send(
            vm.draft.value.recipients,
            "Draft",
            "Edited",
            draftId = vm.draft.value.draftId,
            onSuccess = {},
            onError = { fail(it) },
        )
        runCurrent()
        coVerify {
            repo.sendMail(
                recipients = listOf("alice@example.com"),
                subject = "Draft",
                messageHtml = "Edited",
                attachments = emptyList(),
                isDraft = false,
                draftId = 55,
                replyToMailId = null,
                from = null,
            )
        }
    }

    @Test
    fun failedDraftLoadExposesRetryAndEndsSpinner() = modelTest {
        coEvery { repo.fetchDraftDetails(55) } throws java.io.IOException("Offline")
        val vm = vm()
        runCurrent()
        vm.loadExistingDraft(55, "me@example.com")
        runCurrent()
        assertFalse(vm.isLoadingDraft.value)
        assertEquals("Offline", vm.draftLoadError.value)
        coEvery { repo.fetchDraftDetails(55) } returns
            ApiResponse(status = 1, mail = MailDetails(id = 55, message = "Recovered"))
        vm.loadExistingDraft(55, "me@example.com")
        runCurrent()
        assertNull(vm.draftLoadError.value)
        assertEquals("Recovered", vm.draft.value.body)
    }
}
