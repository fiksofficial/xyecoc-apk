package com.xyecoc.mail.data.api

import android.content.Context
import android.util.Log
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.xyecoc.mail.data.local.AppDatabase
import com.xyecoc.mail.data.local.OutboxAttachmentManager
import com.xyecoc.mail.data.local.entity.ActionStatus
import com.xyecoc.mail.data.local.entity.ActionType
import com.xyecoc.mail.data.local.entity.PendingAction
import com.xyecoc.mail.data.model.*
import com.xyecoc.mail.util.INetworkMonitor
import com.xyecoc.mail.util.SecurePrefs
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.min
import kotlin.random.Random

class OfflineActionDispatcher(
    private val context: Context,
    private val db: AppDatabase,
    private val api: ApiService,
    private val prefs: SecurePrefs,
    private val networkMonitor: INetworkMonitor,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val gson: Gson = Gson(),
    private val outboxAttachmentManager: OutboxAttachmentManager = OutboxAttachmentManager(context)
) {
    private val dispatchMutex = Mutex()

    init {
        scope.launch {
            networkMonitor.isConnected.collectLatest { isConnected ->
                if (isConnected) {
                    Log.d(TAG, "Network restored. Triggering offline queue replay.")
                    dispatchPendingActions()
                }
            }
        }
    }

    fun triggerDispatch() {
        scope.launch {
            dispatchPendingActions()
        }
    }

    suspend fun dispatchPendingActions(): Int = dispatchMutex.withLock {
        if (!networkMonitor.isConnected.value) {
            Log.d(TAG, "Network is offline. Deferring queue replay.")
            return 0
        }

        val pendingActions = db.pendingActionDao().getPendingActionsFifo()
        if (pendingActions.isEmpty()) return 0

        Log.d(TAG, "Replaying ${pendingActions.size} pending offline actions in FIFO order.")
        var processedCount = 0

        for (action in pendingActions) {
            if (!networkMonitor.isConnected.value) {
                Log.w(TAG, "Connection lost during replay. Halting queue.")
                break
            }

            db.pendingActionDao().updateStatus(action.id, ActionStatus.IN_PROGRESS.name)

            val result = executeAction(action)
            when (result) {
                is ExecutionResult.Success -> {
                    db.pendingActionDao().deleteActionById(action.id)
                    processedCount++
                    Log.d(TAG, "Action ${action.id} (${action.actionType}) completed successfully.")
                }
                is ExecutionResult.RetryableError -> {
                    val backoffMs = calculateBackoffMs(action.retryCount)
                    Log.w(TAG, "Action ${action.id} failed with retryable error: ${result.message}. Backoff: ${backoffMs}ms")
                    db.pendingActionDao().markFailedRetryable(
                        id = action.id,
                        status = ActionStatus.FAILED_RETRYABLE.name,
                        attemptAt = System.currentTimeMillis(),
                        error = result.message
                    )
                    if (!networkMonitor.isConnected.value) {
                        break
                    }
                }
                is ExecutionResult.PermanentError -> {
                    Log.e(TAG, "Action ${action.id} failed permanently: ${result.message}. Rolling back optimistic state.")
                    reconcileFailedAction(action, result.message)
                    db.pendingActionDao().updateStatus(action.id, ActionStatus.FAILED_PERMANENT.name)
                }
            }
        }
        return processedCount
    }

    private suspend fun executeAction(action: PendingAction): ExecutionResult {
        val token = prefs.getToken() ?: return ExecutionResult.PermanentError("No auth token available")

        return try {
            when (ActionType.valueOf(action.actionType)) {
                ActionType.MAIL_ACTION -> {
                    val payload = gson.fromJson(action.payloadJson, MailActionPayload::class.java)
                    val req = RequestPayload(
                        service = "mail",
                        action = "mail-action",
                        token = token,
                        pageId = payload.folder?.let { "/$it/" },
                        data = mapOf(
                            "id" to payload.mailId,
                            "action" to payload.action,
                            "value" to payload.value
                        )
                    )
                    val resp = api.request(req, object : TypeToken<ApiResponse<Any>>() {})
                    classifyResponse(resp)
                }

                ActionType.BATCH_DELETE -> {
                    val payload = gson.fromJson(action.payloadJson, BatchDeletePayload::class.java)
                    val req = RequestPayload(
                        service = "mail",
                        action = "mail-action",
                        token = token,
                        pageId = payload.folder?.let { "/$it/" },
                        data = mapOf(
                            "id" to payload.mailIds.joinToString(","),
                            "action" to "delete",
                            "value" to null
                        )
                    )
                    val resp = api.request(req, object : TypeToken<ApiResponse<Any>>() {})
                    classifyResponse(resp)
                }

                ActionType.MARK_ALL_READ -> {
                    val payload = gson.fromJson(action.payloadJson, MarkAllReadPayload::class.java)
                    val req = RequestPayload(
                        service = "mail",
                        action = "read-all",
                        token = token,
                        pageId = "/${payload.folder}/"
                    )
                    val resp = api.request(req, object : TypeToken<ApiResponse<Any>>() {})
                    classifyResponse(resp)
                }

                ActionType.SEND_MAIL -> {
                    val payload = gson.fromJson(action.payloadJson, SendMailPayload::class.java)
                    val attachesMapped = payload.attachments.map { meta ->
                        val base64 = outboxAttachmentManager.loadAttachmentAsBase64(meta)
                        mapOf("filename" to meta.fileName, "content" to base64)
                    }
                    val req = RequestPayload(
                        service = "mail",
                        action = "message-new",
                        token = token,
                        draft = if (payload.isDraft) true else null,
                        data = mapOf(
                            "users" to payload.recipients.joinToString(","),
                            "subject" to payload.subject,
                            "message" to payload.messageHtml,
                            "attaches" to attachesMapped
                        )
                    )
                    val resp = api.request(req, object : TypeToken<ApiResponse<Any>>() {})
                    val outcome = classifyResponse(resp)
                    if (outcome is ExecutionResult.Success) {
                        outboxAttachmentManager.cleanup(payload.attachments)
                    }
                    outcome
                }

                ActionType.REPORT_VIOLATION -> {
                    val payload = gson.fromJson(action.payloadJson, ReportViolationPayload::class.java)
                    val req = RequestPayload(
                        service = "mail",
                        action = "mail-action",
                        token = token,
                        data = mapOf(
                            "id" to payload.mailId,
                            "action" to "violation",
                            "value" to payload.violationType
                        )
                    )
                    val resp = api.request(req, object : TypeToken<ApiResponse<Any>>() {})
                    classifyResponse(resp)
                }

                ActionType.BLOCK_SENDER -> {
                    val payload = gson.fromJson(action.payloadJson, BlockSenderPayload::class.java)
                    val req = RequestPayload(
                        service = "mail",
                        action = "mail-action",
                        token = token,
                        data = mapOf(
                            "id" to payload.mailId,
                            "action" to "block",
                            "value" to null
                        )
                    )
                    val resp = api.request(req, object : TypeToken<ApiResponse<Any>>() {})
                    classifyResponse(resp)
                }
            }
        } catch (e: Exception) {
            ExecutionResult.RetryableError(e.localizedMessage ?: "Network exception")
        }
    }

    private fun classifyResponse(resp: ApiResponse<Any>): ExecutionResult {
        return if (resp.isSuccess()) {
            ExecutionResult.Success
        } else {
            val msg = resp.error ?: resp.message ?: "Unknown error"
            if (msg.contains("HTTP error: 4") || msg.contains("invalid") || msg.contains("denied") || msg.contains("not found")) {
                ExecutionResult.PermanentError(msg)
            } else {
                ExecutionResult.RetryableError(msg)
            }
        }
    }

    private suspend fun reconcileFailedAction(action: PendingAction, errorMessage: String) {
        val snapshot = action.previousStateJson ?: return
        try {
            when (ActionType.valueOf(action.actionType)) {
                ActionType.MAIL_ACTION -> {
                    val restoredMail = gson.fromJson(snapshot, MailItem::class.java)
                    db.mailDao().insertMail(restoredMail)
                }
                ActionType.BATCH_DELETE -> {
                    val restoredList = gson.fromJson<List<MailItem>>(
                        snapshot,
                        object : TypeToken<List<MailItem>>() {}.type
                    )
                    db.mailDao().insertMails(restoredList)
                }
                ActionType.MARK_ALL_READ -> {
                    val unreadIds = gson.fromJson<List<Long>>(
                        snapshot,
                        object : TypeToken<List<Long>>() {}.type
                    )
                    for (id in unreadIds) {
                        db.mailDao().updateReadStatus(id, false)
                    }
                }
                ActionType.SEND_MAIL -> {
                    Log.w(TAG, "Outgoing mail ${action.id} failed permanently: $errorMessage")
                }
                else -> {}
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to reconcile state for action ${action.id}", e)
        }
    }

    private fun calculateBackoffMs(retryCount: Int): Long {
        val baseDelay = 1000L
        val maxDelay = 60_000L
        val exponential = (baseDelay * (1 shl min(retryCount, 6))).coerceAtMost(maxDelay)
        val jitter = Random.nextLong(0, (exponential * 0.2).toLong().coerceAtLeast(100L))
        return exponential + jitter
    }

    sealed interface ExecutionResult {
        object Success : ExecutionResult
        data class RetryableError(val message: String) : ExecutionResult
        data class PermanentError(val message: String) : ExecutionResult
    }

    companion object {
        private const val TAG = "OfflineDispatcher"
    }
}
