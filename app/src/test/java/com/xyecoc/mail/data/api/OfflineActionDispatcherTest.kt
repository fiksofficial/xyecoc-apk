package com.xyecoc.mail.data.api

import android.content.Context
import com.xyecoc.mail.data.local.AppDatabase
import com.xyecoc.mail.data.local.MailDao
import com.xyecoc.mail.data.local.PendingActionDao
import com.xyecoc.mail.data.local.entity.ActionStatus
import com.xyecoc.mail.data.local.entity.ActionType
import com.xyecoc.mail.data.local.entity.PendingAction
import com.xyecoc.mail.data.model.ApiResponse
import com.xyecoc.mail.data.model.SendMailPayload
import com.xyecoc.mail.util.INetworkMonitor
import com.xyecoc.mail.util.NetworkTransition
import com.xyecoc.mail.util.NetworkType
import com.xyecoc.mail.util.SecurePrefs
import io.mockk.*
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class OfflineActionDispatcherTest {

    @Test
    fun sendRequestMatchesWebsiteContractForNormalDraftAndReply() {
        val attachments = listOf(mapOf("filename" to "note.txt", "content" to "YQ=="))
        val normal =
            OfflineActionDispatcher.createSendRequest(
                SendMailPayload(listOf("a@example.test"), "Subject", "Body"),
                "token",
                attachments,
            )
        assertEquals("message-new", normal.action)
        assertEquals(null, normal.draftId)
        val normalData = normal.data as Map<*, *>
        assertEquals("a@example.test", normalData["users"])
        assertEquals("Subject", normalData["subject"])

        val draft =
            OfflineActionDispatcher.createSendRequest(
                SendMailPayload(emptyList(), "Draft", "Body", isDraft = true),
                "token",
                attachments,
            )
        assertEquals(true, draft.draft)
        assertEquals(null, draft.draftId)

        val reply =
            OfflineActionDispatcher.createSendRequest(
                SendMailPayload(emptyList(), "", "Reply", replyToMailId = 42L),
                "token",
                attachments,
            )
        assertEquals("reply-confirm", reply.action)
        assertEquals(null, reply.draftId)
        val replyData = reply.data as Map<*, *>
        assertEquals(42L, replyData["mail_id"])
        assertFalse(replyData.containsKey("users"))
        assertFalse(replyData.containsKey("subject"))
    }

    @Test
    fun savingReplyAsDraftUsesMessageNewAndKeepsRecipients() {
        val request =
            OfflineActionDispatcher.createSendRequest(
                SendMailPayload(
                    listOf("alice@example.com"),
                    "Re: Subject",
                    "Draft",
                    isDraft = true,
                    replyToMailId = 42L,
                ),
                "token",
                emptyList(),
            )
        assertEquals("message-new", request.action)
        assertEquals(true, request.draft)
        val data = request.data as Map<*, *>
        assertEquals("alice@example.com", data["users"])
        assertEquals("Re: Subject", data["subject"])
        assertFalse(data.containsKey("mail_id"))
    }

    @Test
    fun sendingExistingDraftForwardsDraftId() {
        val request =
            OfflineActionDispatcher.createSendRequest(
                SendMailPayload(listOf("alice@example.com"), "Subject", "Body", draftId = 55L),
                "token",
                emptyList(),
            )
        assertEquals("message-new", request.action)
        assertEquals(55L, request.draftId)
        assertNull(request.draft)
    }

    private val context = mockk<Context>(relaxed = true)
    private val db = mockk<AppDatabase>()
    private val dao = mockk<PendingActionDao>(relaxed = true)
    private val mailDao = mockk<MailDao>(relaxed = true)
    private val api = mockk<ApiService>()
    private val prefs = mockk<SecurePrefs>()

    private val isConnectedFlow = MutableStateFlow(true)
    private val networkTypeFlow = MutableStateFlow(NetworkType.WIFI)
    private val networkTransitionsFlow =
        MutableSharedFlow<NetworkTransition>(extraBufferCapacity = 16)

    private val fakeNetworkMonitor =
        object : INetworkMonitor {
            override val isConnected: StateFlow<Boolean> = isConnectedFlow
            override val networkType: StateFlow<NetworkType> = networkTypeFlow
            override val networkTransitions: SharedFlow<NetworkTransition> = networkTransitionsFlow
        }

    @Before
    fun setUp() {
        isConnectedFlow.value = true
        every { db.pendingActionDao() } returns dao
        every { db.mailDao() } returns mailDao
        every { prefs.getToken() } returns "mock_jwt_token"
    }

    @Test
    fun testWhenNetworkDisconnectedQueueIsNotReplayed() = runTest {
        isConnectedFlow.value = false
        val dispatcher =
            OfflineActionDispatcher(
                context = context,
                db = db,
                api = api,
                prefs = prefs,
                networkMonitor = fakeNetworkMonitor,
                scope = backgroundScope,
            )

        val processed = dispatcher.dispatchPendingActions()

        assertEquals(0, processed)
        coVerify(exactly = 0) { dao.getPendingActionsFifo(any()) }
    }

    @Test
    fun testPendingActionsAreReplayedInStrictFifoOrder() = runTest {
        val action1 =
            PendingAction(
                id = 1,
                actionType = ActionType.MAIL_ACTION.name,
                payloadJson = """{"mailId":10,"action":"read"}""",
                createdAt = 100L,
            )
        val action2 =
            PendingAction(
                id = 2,
                actionType = ActionType.MAIL_ACTION.name,
                payloadJson = """{"mailId":20,"action":"delete"}""",
                createdAt = 200L,
                status = ActionStatus.PENDING.name,
            )

        coEvery { dao.getPendingActionsFifo(any()) } returns listOf(action1, action2)
        coEvery { api.request<Any>(any(), any(), any()) } returns
            ApiResponse(status = 1, message = "OK")

        val dispatcher =
            OfflineActionDispatcher(
                context = context,
                db = db,
                api = api,
                prefs = prefs,
                networkMonitor = fakeNetworkMonitor,
                scope = backgroundScope,
            )
        val processed = dispatcher.dispatchPendingActions()

        assertEquals(2, processed)
        coVerifyOrder {
            dao.updateStatus(1, ActionStatus.IN_PROGRESS.name)
            dao.deleteActionById(1)
            dao.updateStatus(2, ActionStatus.IN_PROGRESS.name)
            dao.deleteActionById(2)
        }
    }

    @Test
    fun testAmbiguousInProgressActionIsNotAutomaticallyReplayed() = runTest {
        coEvery { dao.getPendingActionsFifo(any()) } returns emptyList()
        val dispatcher =
            OfflineActionDispatcher(
                context = context,
                db = db,
                api = api,
                prefs = prefs,
                networkMonitor = fakeNetworkMonitor,
                scope = backgroundScope,
            )

        assertEquals(0, dispatcher.dispatchPendingActions())
        coVerify(exactly = 0) { api.request<Any>(any(), any(), any()) }
        coVerify(exactly = 0) { dao.updateStatus(any(), any()) }
    }

    @Test
    fun testRetryableErrorMarksActionForLaterAndHaltsFifoWhileOnline() = runTest {
        val action1 =
            PendingAction(
                id = 1L,
                actionType = ActionType.MAIL_ACTION.name,
                payloadJson = """{"mailId":10,"action":"read"}""",
            )
        val action2 =
            PendingAction(
                id = 2L,
                actionType = ActionType.MAIL_ACTION.name,
                payloadJson = """{"mailId":20,"action":"delete"}""",
            )

        coEvery { dao.getPendingActionsFifo(any()) } returns listOf(action1, action2)
        coEvery { api.request<Any>(any(), any(), any()) } answers
            {
                ApiResponse(status = 0, message = "Network timeout", error = "Network timeout")
            }

        val dispatcher =
            OfflineActionDispatcher(
                context = context,
                db = db,
                api = api,
                prefs = prefs,
                networkMonitor = fakeNetworkMonitor,
                scope = backgroundScope,
            )
        val processed = dispatcher.dispatchPendingActions()

        assertEquals(0, processed)
        coVerify(exactly = 1) {
            dao.markFailedRetryable(
                eq(1L),
                eq(ActionStatus.FAILED_RETRYABLE.name),
                match { it > System.currentTimeMillis() },
                any(),
            )
        }
        coVerify(exactly = 0) { dao.updateStatus(eq(2L), any()) }
        coVerify(exactly = 1) { api.request<Any>(any(), any(), any()) }
    }
}
