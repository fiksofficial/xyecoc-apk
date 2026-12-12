package com.xyecoc.mail.data.repository

import androidx.room.withTransaction
import com.xyecoc.mail.XyecocApp
import com.xyecoc.mail.data.api.ApiService
import com.xyecoc.mail.data.api.OfflineActionDispatcher
import com.xyecoc.mail.data.api.SocketManager
import com.xyecoc.mail.data.local.AppDatabase
import com.xyecoc.mail.data.local.OutboxAttachmentManager
import com.xyecoc.mail.data.local.entity.ActionStatus
import com.xyecoc.mail.data.local.entity.ActionType
import com.xyecoc.mail.data.local.entity.PendingAction
import com.xyecoc.mail.data.model.*
import com.xyecoc.mail.util.CloudflareUtils
import com.xyecoc.mail.util.SecurePrefs
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AuthRepository(
    private val api: ApiService = ApiService.shared,
    private val prefs: SecurePrefs? =
        try {
            XyecocApp.instance.securePrefs
        } catch (_: Throwable) {
            null
        },
    private val db: AppDatabase? =
        try {
            XyecocApp.instance.database
        } catch (_: Throwable) {
            null
        },
) {
    private suspend fun persistSession(email: String, token: String) {
        db?.clearAllTables()
        prefs?.saveToken(token)
        val canonicalEmail =
            CloudflareUtils.extractEmailFromJwt(token)
                ?: if (email.contains("@")) email else "$email@xyecoc.com"
        prefs?.saveEmail(canonicalEmail)
        SocketManager.shared.connect(token)
        db?.accountDao()?.insertAccount(UserAccount(email = canonicalEmail, token = token))
        try {
            com.xyecoc.mail.util.FirebaseUserHelper.bindUser(
                XyecocApp.instance,
                canonicalEmail,
            )
        } catch (_: Throwable) {}
    }

    suspend fun login(email: String, password: String): ApiResponse<Any> =
        withContext(Dispatchers.IO) {
            val payload =
                RequestPayload(
                    service = "account",
                    action = "authorization",
                    data = mapOf("email" to email, "password" to password),
                )
            val response = api.request(payload, ApiService.ANY_RESPONSE_TYPE)
            val token = response.extractToken()
            if (response.isSuccess() && !token.isNullOrBlank()) {
                persistSession(email, token)
            }
            response
        }

    suspend fun checkMailbox(email: String): ApiResponse<Any> =
        withContext(Dispatchers.IO) {
            val localPart = email.substringBefore("@").trim()
            val payload =
                RequestPayload(
                    service = "account",
                    action = "check-mailbox",
                    data = mapOf("email" to localPart),
                )
            api.request(payload, ApiService.ANY_RESPONSE_TYPE)
        }

    suspend fun register(
        email: String,
        password: String,
        isAdditional: Boolean = false,
    ): ApiResponse<Any> =
        withContext(Dispatchers.IO) {
            val localPart = email.substringBefore("@").trim()
            val dataMap =
                mutableMapOf<String, Any>(
                    "email" to localPart,
                    "password" to password,
                    "password_repeat" to password,
                )
            if (isAdditional) {
                dataMap["additional"] = true
            }
            val payload =
                RequestPayload(
                    service = "account",
                    action = "register",
                    data = dataMap,
                )
            api.request(payload, ApiService.ANY_RESPONSE_TYPE)
        }

    suspend fun verify2fa(email: String, password: String, code: String): ApiResponse<Any> =
        withContext(Dispatchers.IO) {
            val payload =
                RequestPayload(
                    service = "account",
                    action = "2fa-check",
                    data =
                        mapOf(
                            "email" to email,
                            "password" to password,
                            "secret" to "n/a",
                            "code" to code,
                            "remove_auth" to false,
                        ),
                )
            val response = api.request(payload, ApiService.ANY_RESPONSE_TYPE)
            val token = response.extractToken()
            if (response.isSuccess() && !token.isNullOrBlank()) {
                persistSession(email, token)
            }
            response
        }

    suspend fun forgotPassword(
        email: String,
        useReserveEmail: Boolean,
        contactSupport: Boolean,
    ): ApiResponse<Any> =
        withContext(Dispatchers.IO) {
            val payload =
                RequestPayload(
                    service = "account",
                    action = "forgot-password",
                    data =
                        ForgotPasswordData(
                            email = email,
                            reserveEmail = useReserveEmail,
                            forgotSupport = contactSupport,
                        ),
                )
            api.request(payload, ApiService.ANY_RESPONSE_TYPE)
        }

    suspend fun refreshToken(expiredToken: String): ApiResponse<Any> =
        withContext(Dispatchers.IO) {
            val payload =
                RequestPayload(
                    service = "account",
                    action = "refresh-token",
                    token = expiredToken,
                    data = mapOf("token" to expiredToken),
                )
            val resp = api.request(payload, ApiService.ANY_RESPONSE_TYPE)
            val newToken = resp.extractToken()
            if (resp.isSuccess() && !newToken.isNullOrBlank()) {
                prefs?.saveToken(newToken)
                SocketManager.shared.updateToken(newToken)
            }
            resp
        }

    fun logout() {
        SocketManager.shared.disconnect()
        val oldEmail = prefs?.getEmail()
        try {
            com.xyecoc.mail.util.FirebaseUserHelper.unbindUser(XyecocApp.instance, oldEmail)
        } catch (_: Throwable) {}
        try {
            com.xyecoc.mail.service.MailForegroundService.stop(XyecocApp.instance)
        } catch (_: Throwable) {}
        try {
            com.xyecoc.mail.util.MailAlarmScheduler.cancelAlarm(XyecocApp.instance)
        } catch (_: Throwable) {}
        try {
            com.xyecoc.mail.util.NotificationHelper.clearNotifiedHistory()
        } catch (_: Throwable) {}
        prefs?.clear()
        kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
            db?.clearAllTables()
        }
    }
}

class MailRepository(
    private val api: ApiService = ApiService.shared,
    val socketManager: SocketManager = SocketManager.shared,
    private val prefs: SecurePrefs? =
        try {
            XyecocApp.instance.securePrefs
        } catch (_: Throwable) {
            null
        },
    private val db: AppDatabase? =
        try {
            XyecocApp.instance.database
        } catch (_: Throwable) {
            null
        },
    private val dispatcher: OfflineActionDispatcher? =
        try {
            XyecocApp.instance.offlineActionDispatcher
        } catch (_: Throwable) {
            null
        },
    private val outboxManager: OutboxAttachmentManager? =
        try {
            OutboxAttachmentManager(XyecocApp.instance)
        } catch (_: Throwable) {
            null
        },
) {
    private val gson = ApiService.sharedGson

    val mailUpdates: SharedFlow<ApiResponse<Any>>
        get() = socketManager.mailUpdatesFlow

    suspend fun applySocketUpdate(update: ApiResponse<Any>) =
        withContext(Dispatchers.IO) {
            if (
                !update.isSuccess() &&
                    update.mails == null &&
                    update.folders == null &&
                    update.tags == null
            )
                return@withContext
            update.tags?.let { db?.tagDao()?.insertTags(it) }
            update.mails?.let { mails ->
                val cleaned = mails.map {
                    com.xyecoc.mail.util.CloudflareUtils.cleanMailItem(it, defaultFolder = "inbox")
                }
                if (prefs?.getNotificationsEnabled() == true) {
                    val knownIds = runCatching {
                        db?.mailDao()?.getMailIdsByFolder("inbox")?.toHashSet() ?: emptySet()
                    }
                        .getOrDefault(emptySet())
                    val maxKnownId = runCatching {
                        db?.mailDao()?.getMaxMailId("inbox") ?: 0L
                    }
                        .getOrDefault(0L)
                    val newUnread =
                        com.xyecoc.mail.util.NotificationHelper.filterNewUnreadMails(
                            mails = cleaned,
                            knownIds = knownIds,
                            maxKnownId = maxKnownId,
                        )
                    for (mail in newUnread.take(5)) {
                        runCatching {
                            com.xyecoc.mail.util.NotificationHelper.showNewMailNotification(
                                XyecocApp.instance,
                                mail,
                            )
                        }
                    }
                }
                db?.mailDao()?.insertMails(cleaned)
                fillSocketTags(cleaned)
            }
            update.folders?.let { db?.folderDao()?.insertFolders(it) }
        }

    // Push events can arrive before the server supplies the tag assignment.
    // Read the folder once for the whole batch, without replacing the visible list.
    private suspend fun fillSocketTags(mails: List<MailItem>) {
        val database = db ?: return
        if (mails.isEmpty() || prefs?.getToken().isNullOrBlank()) return
        val known = database.tagDao().tagIds().toSet()
        val missing = mails.filter {
            it.tagName.isNullOrBlank() && (it.tagId?.takeIf { id -> id > 0 }
                ?.let { id -> id !in known } ?: known.isNotEmpty())
        }.mapTo(hashSetOf()) { it.id }
        if (missing.isEmpty()) return
        val page = requestMailPage()
        if (!page.isSuccess()) return
        database.withTransaction {
            page.tags?.let { database.tagDao().insertTags(it) }
            page.mails.orEmpty().filter { it.id in missing }.forEach { mail ->
                val id = mail.tagId?.takeIf { it > 0 }
                if (id != null || !mail.tagName.isNullOrBlank()) {
                    database.mailDao().fillMissingTag(mail.id, id, mail.tagName, mail.tagColor)
                }
            }
        }
    }

    suspend fun pollFolderWithNotifications(
        folder: String,
        searchText: String? = null,
    ): ApiResponse<Any> =
        withContext(Dispatchers.IO) {
            val shouldCheckNewMails =
                folder == "inbox" &&
                    searchText.isNullOrBlank() &&
                    (prefs?.getNotificationsEnabled() == true)
            val knownIds =
                if (shouldCheckNewMails) {
                    runCatching {
                            db?.mailDao()?.getMailIdsByFolder("inbox")?.toHashSet() ?: emptySet()
                        }
                        .getOrDefault(emptySet())
                } else emptySet()
            val maxKnownId =
                if (shouldCheckNewMails) {
                    runCatching { db?.mailDao()?.getMaxMailId("inbox") ?: 0L }.getOrDefault(0L)
                } else 0L

            val response = fetchMails(folder = folder, searchText = searchText)

            if (
                shouldCheckNewMails &&
                    maxKnownId > 0L &&
                    response.error == null &&
                    response.mails != null
            ) {
                val newUnread =
                    com.xyecoc.mail.util.NotificationHelper.filterNewUnreadMails(
                        mails = response.mails,
                        knownIds = knownIds,
                        maxKnownId = maxKnownId,
                    )
                for (mail in newUnread.take(5)) {
                    runCatching {
                        com.xyecoc.mail.util.NotificationHelper.showNewMailNotification(
                            XyecocApp.instance,
                            mail,
                        )
                    }
                }
            }
            response
        }

    fun getLocalMails(folder: String): Flow<List<MailItem>> =
        db?.mailDao()?.getMailsByFolder(folder) ?: kotlinx.coroutines.flow.emptyFlow()

    /** Lightweight projection for list views — excludes the heavy message column. */
    fun getLocalMailPreviews(folder: String): Flow<List<MailPreview>> =
        db?.mailDao()?.getMailPreviewsByFolder(folder) ?: kotlinx.coroutines.flow.emptyFlow()

    /** Paginated access for large mailboxes. */
    fun getLocalMailsPaged(folder: String, limit: Int, offset: Int): Flow<List<MailItem>> =
        db?.mailDao()?.getMailsByFolderPaged(folder, limit, offset)
            ?: kotlinx.coroutines.flow.emptyFlow()

    /**
     * Delete cached mails older than [days] days (default 30). Skips drafts and outbox folders.
     * Returns the number of rows deleted.
     */
    suspend fun pruneOldCache(days: Int = 30): Int =
        withContext(Dispatchers.IO) {
            val cutoffMs = System.currentTimeMillis() - days.toLong() * 24 * 60 * 60 * 1000
            val cutoffTimestamp = CACHE_CUTOFF_FORMATTER.format(Instant.ofEpochMilli(cutoffMs))
            db?.mailDao()?.pruneOlderThan(cutoffTimestamp) ?: 0
        }

    fun getLocalFolders(): Flow<List<Folder>> =
        db?.folderDao()?.getAllFolders() ?: kotlinx.coroutines.flow.emptyFlow()

    fun getLocalTags(): Flow<List<Tag>> =
        db?.tagDao()?.getAllTags() ?: kotlinx.coroutines.flow.emptyFlow()

    suspend fun getLocalMailById(mailId: Long): MailItem? =
        withContext(Dispatchers.IO) {
            db?.mailDao()?.getMailById(mailId)
        }

    suspend fun markMailAsRead(mailId: Long) =
        withContext(Dispatchers.IO) {
            db?.mailDao()?.updateReadStatus(mailId, true)
        }

    private suspend fun requestMailPage(
        folder: String = "inbox",
        searchText: String? = null,
        page: Int = 1,
        lastMailId: Long = 0,
    ): ApiResponse<Any> =
        withContext(Dispatchers.IO) {
            val token = prefs?.getToken() ?: ""
            val resolvedParams: Map<String, String> =
                when {
                    folder in SYSTEM_FOLDERS -> mapOf("param_1" to folder)
                    folder.startsWith("tag:") -> {
                        val tagKey = folder.removePrefix("tag:").trim()
                        val tagObj = runCatching {
                            db?.tagDao()?.getTagByName(tagKey)
                                ?: tagKey.toLongOrNull()?.let { db?.tagDao()?.getTagById(it) }
                        }
                            .getOrNull()
                        mapOf("param_1" to "tags", "param_2" to (tagObj?.id?.toString() ?: tagKey))
                    }
                    else -> {
                        val folderObj = runCatching {
                            db?.folderDao()?.getFolderByName(folder)
                                ?: folder.toLongOrNull()?.let { db?.folderDao()?.getFolderById(it) }
                        }
                            .getOrNull()
                        if (folderObj != null) {
                            mapOf("param_1" to "folders", "param_2" to folderObj.id.toString())
                        } else {
                            mapOf("param_1" to folder)
                        }
                    }
                }
            val payload =
                RequestPayload(
                    service = "mail",
                    action = "default",
                    token = token,
                    params = resolvedParams,
                    searchText = searchText,
                    lastMailId = lastMailId,
                    page = page,
                )
            api.request(payload, ApiService.ANY_RESPONSE_TYPE)
        }

    // Some responses have no total. Probe only a full, ambiguous last page
    // without adding those messages to the cache before the user requests them.
    suspend fun nextPageIds(folder: String, searchText: String?, page: Int): List<Long>? {
        val response = requestMailPage(folder, searchText, page)
        return if (response.isSuccess()) response.mails.orEmpty().map { it.id } else null
    }

    suspend fun fetchMails(
        folder: String = "inbox",
        searchText: String? = null,
        page: Int = 1,
        lastMailId: Long = 0,
    ): ApiResponse<Any> =
        withContext(Dispatchers.IO) {
            val response = requestMailPage(folder, searchText, page, lastMailId)
            if (response.isSuccess() || (response.error == null && response.mails != null)) {
                val cleanedMails =
                    response.mails?.map {
                        com.xyecoc.mail.util.CloudflareUtils.cleanMailItem(
                            it,
                            defaultFolder = folder,
                        )
                    }

                val runDaoOps: suspend () -> Unit = {
                    if (cleanedMails != null) {
                        val mailDao = db?.mailDao()
                        if (mailDao != null) {
                            val tag = folder.takeIf { it.startsWith("tag:") }?.removePrefix("tag:")
                            if (tag == null) mailDao.insertMails(cleanedMails)
                            else mailDao.insertTaggedMails(
                                cleanedMails, tag, response.tags?.firstOrNull { it.name == tag }?.id,
                            )

                            if (searchText.isNullOrBlank()) {
                                if (cleanedMails.isEmpty()) {
                                    if (page == 1 && lastMailId == 0L) {
                                        mailDao.clearFolder(folder)
                                        if (tag != null)
                                            mailDao.removeMissingTags(tag, 0L, Long.MAX_VALUE, emptyList())
                                    }
                                } else {
                                    val fetchedIds = cleanedMails.map { it.id }
                                    val pageSize =
                                        try {
                                            com.xyecoc.mail.util.RemoteConfigManager.inboxPageSize
                                        } catch (_: Exception) {
                                            20
                                        }
                                    val minId =
                                        if (page == 1 && cleanedMails.size < pageSize) 0L
                                        else (fetchedIds.minOrNull() ?: 0L)
                                    val firstPage = page == 1 && lastMailId == 0L
                                    val maxId = if (firstPage) Long.MAX_VALUE else fetchedIds.maxOrNull() ?: Long.MAX_VALUE
                                    if (tag != null) mailDao.removeMissingTags(tag, minId, maxId, fetchedIds)
                                    if (firstPage) {
                                        mailDao.deleteMailsNotInList(folder, minId, fetchedIds)
                                    } else {
                                        mailDao.deleteMailsNotInListRange(
                                            folder,
                                            minId,
                                            maxId,
                                            fetchedIds,
                                        )
                                    }
                                }
                            }
                        }
                    }
                    response.folders?.let { db?.folderDao()?.insertFolders(it) }
                    response.tags?.let { db?.tagDao()?.insertTags(it) }
                }

                val database = db
                if (database != null) {
                    database.withTransaction {
                        runDaoOps()
                    }
                } else {
                    runDaoOps()
                }

                return@withContext if (cleanedMails != null) response.copy(mails = cleanedMails)
                else response
            }
            response
        }

    private suspend fun rememberAttachmentStatus(id: Long, response: ApiResponse<Any>) {
        val attachments = response.data?.takeIf { it.isJsonObject }?.asJsonObject?.get("attachments")
        val present = when {
            response.mail != null -> response.mail.getValidAttachments().isNotEmpty()
            attachments?.isJsonArray == true -> attachments.asJsonArray.any { !it.isJsonNull }
            else -> return
        }
        db?.mailDao()?.setHasAttachments(id, present)
    }

    suspend fun fetchMailDetails(mailId: Long): ApiResponse<Any> =
        withContext(Dispatchers.IO) {
            val token = prefs?.getToken() ?: ""
            val payload =
                RequestPayload(
                    service = "mail",
                    action = "view",
                    token = token,
                    params = mapOf("param_1" to mailId.toString(), "mail_id" to mailId),
                )
            api.request(payload, ApiService.ANY_RESPONSE_TYPE).also { rememberAttachmentStatus(mailId, it) }
        }

    suspend fun fetchDraftDetails(draftId: Long): ApiResponse<Any> =
        withContext(Dispatchers.IO) {
            val token = prefs?.getToken() ?: ""
            val payload =
                RequestPayload(
                    service = "mail",
                    action = "draft",
                    token = token,
                    params = mapOf("param_1" to draftId.toString(), "mail_id" to draftId),
                )
            api.request(payload, ApiService.ANY_RESPONSE_TYPE).also { rememberAttachmentStatus(draftId, it) }
        }

    suspend fun fetchReplyInfo(mailId: Long): ApiResponse<Any> =
        withContext(Dispatchers.IO) {
            val token = prefs?.getToken() ?: ""
            val payload =
                RequestPayload(
                    service = "mail",
                    action = "reply",
                    token = token,
                    params = mapOf("param_1" to mailId.toString()),
                )
            api.request(payload, ApiService.ANY_RESPONSE_TYPE)
        }

    suspend fun fetchMailBodyHtml(mailId: Long): String =
        withContext(Dispatchers.IO) {
            val token = prefs?.getToken() ?: ""
            api.fetchMailBodyHtml(mailId, explicitToken = token)
        }

    private suspend fun enqueueSendMail(
        recipients: List<String>,
        subject: String,
        messageHtml: String,
        attachments: List<Attachment>,
        isDraft: Boolean,
        draftId: Long?,
        replyToMailId: Long?,
        from: String?,
    ): Long {
        val persistedMeta = outboxManager?.persistAttachments(attachments) ?: emptyList()
        try {
            val payload =
                SendMailPayload(
                    recipients = recipients,
                    subject = subject,
                    messageHtml = messageHtml,
                    isDraft = isDraft,
                    attachments = persistedMeta,
                    draftId = draftId,
                    replyToMailId = replyToMailId,
                    from = from?.takeIf { it.isNotBlank() },
                )

            val actionId =
                db?.pendingActionDao()
                    ?.insertAction(
                        PendingAction(
                            actionType = ActionType.SEND_MAIL.name,
                            payloadJson = gson.toJson(payload),
                            status = ActionStatus.PENDING.name,
                        ),
                    ) ?: -1L

            dispatcher?.triggerDispatch()
            return actionId
        } catch (e: Throwable) {
            if (persistedMeta.isNotEmpty()) {
                runCatching { outboxManager?.cleanup(persistedMeta) }
            }
            throw e
        }
    }

    suspend fun sendMail(
        recipients: List<String>,
        subject: String,
        messageHtml: String,
        attachments: List<Attachment> = emptyList(),
        isDraft: Boolean = false,
        draftId: Long? = null,
        replyToMailId: Long? = null,
        from: String? = null,
    ): ApiResponse<Any> =
        withContext(Dispatchers.IO) {
            val actionId =
                enqueueSendMail(
                    recipients = recipients,
                    subject = subject,
                    messageHtml = messageHtml,
                    attachments = attachments,
                    isDraft = isDraft,
                    draftId = draftId,
                    replyToMailId = replyToMailId,
                    from = from,
                )
            ApiResponse(status = 1, message = "Письмо сохранено в исходящие", id = actionId)
        }

    suspend fun queueSendMail(
        recipients: List<String>,
        subject: String,
        messageHtml: String,
        attachments: List<Attachment> = emptyList(),
        isDraft: Boolean = false,
        draftId: Long? = null,
        replyToMailId: Long? = null,
        from: String? = null,
    ): Result<Long> =
        withContext(Dispatchers.IO) {
            try {
                val actionId =
                    enqueueSendMail(
                        recipients = recipients,
                        subject = subject,
                        messageHtml = messageHtml,
                        attachments = attachments,
                        isDraft = isDraft,
                        draftId = draftId,
                        replyToMailId = replyToMailId,
                        from = from,
                    )
                Result.success(actionId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    fun getOutboxCount(): Flow<Int> =
        db?.pendingActionDao()?.getOutboxCount() ?: kotlinx.coroutines.flow.flowOf(0)

    fun getOutboxActions(): Flow<List<PendingAction>> =
        db?.pendingActionDao()?.getOutboxActions() ?: kotlinx.coroutines.flow.emptyFlow()

    suspend fun performMailAction(
        mailId: Long,
        action: String,
        value: Any? = null,
        folder: String? = null,
    ): ApiResponse<Any> =
        withContext(Dispatchers.IO) {
            if (action == "move-to-tag") {
                val tagId = value.toString().toLongOrNull()?.takeIf { it > 0 }
                    ?: return@withContext ApiResponse(status = 0, message = "Тег не найден")
                val database = db ?: return@withContext ApiResponse(status = 0, message = "Нет доступа к почте")
                val assigned = database.withTransaction {
                    val mail = database.mailDao().getMailById(mailId) ?: return@withTransaction false
                    if (database.tagDao().getTagById(tagId) == null) return@withTransaction false
                    database.mailDao().setTag(mailId, tagId)
                    val payload = MailActionPayload(mailId, action, tagId, folder ?: mail.folder)
                    database.pendingActionDao().insertAction(
                        PendingAction(
                            actionType = ActionType.ASSIGN_TAG.name,
                            payloadJson = gson.toJson(payload),
                            previousStateJson = gson.toJson(mail),
                            mailId = mailId,
                        ),
                    )
                    true
                }
                if (!assigned) return@withContext ApiResponse(status = 0, message = "Письмо или тег не найдены")
                dispatcher?.triggerDispatch()
                return@withContext ApiResponse(status = 1)
            }
            val currentMail = db?.mailDao()?.getMailById(mailId)
            val snapshotJson = currentMail?.let { gson.toJson(it) }

            val effectiveValue: Any? =
                when (action) {
                    "read" -> {
                        val isRead = (value as? Boolean) ?: true
                        db?.mailDao()?.updateReadStatus(mailId, isRead)
                        isRead
                    }
                    "delete" -> {
                        db?.mailDao()?.deleteMail(mailId)
                        value
                    }
                    "important" -> {
                        val isImportant = (value as? Boolean) ?: !(currentMail?.important ?: false)
                        db?.mailDao()?.updateImportantStatus(mailId, isImportant)
                        isImportant
                    }
                    "move-to-folder" -> {
                        val targetFolderName =
                            when (value) {
                                is String ->
                                    value.toLongOrNull()?.let { id ->
                                        db?.folderDao()?.getFolderById(id)?.name
                                    } ?: value
                                is Number ->
                                    db?.folderDao()?.getFolderById(value.toLong())?.name
                                        ?: value.toLong().toString()
                                else -> null
                            }
                        if (!targetFolderName.isNullOrBlank()) {
                            db?.mailDao()?.moveToFolder(mailId, targetFolderName)
                        }
                        if (value is Number) value.toLong() else value
                    }
                    else -> value
                }

            val payload =
                MailActionPayload(
                    mailId = mailId,
                    action = action,
                    value = effectiveValue,
                    folder = folder ?: currentMail?.folder,
                )
            db?.pendingActionDao()
                ?.insertAction(
                    PendingAction(
                        actionType = ActionType.MAIL_ACTION.name,
                        payloadJson = gson.toJson(payload),
                        previousStateJson = snapshotJson,
                        mailId = mailId,
                    ),
                )

            dispatcher?.triggerDispatch()
            ApiResponse(status = 1, message = "Action queued")
        }

    suspend fun batchDeleteMails(mailIds: List<Long>, folder: String? = null): ApiResponse<Any> =
        withContext(Dispatchers.IO) {
            if (mailIds.isEmpty()) return@withContext ApiResponse(status = 1, message = "Batch delete queued")
            val mailDao = db?.mailDao()
            val currentMails = if (mailDao != null) {
                mailIds.chunked(900).flatMap { chunk -> mailDao.getMailsByIds(chunk) }
            } else {
                emptyList()
            }
            val snapshotJson = gson.toJson(currentMails)

            if (mailDao != null) {
                mailIds.chunked(900).forEach { chunk -> mailDao.deleteMails(chunk) }
            }
            val payload = BatchDeletePayload(mailIds = mailIds, folder = folder)
            db?.pendingActionDao()
                ?.insertAction(
                    PendingAction(
                        actionType = ActionType.BATCH_DELETE.name,
                        payloadJson = gson.toJson(payload),
                        previousStateJson = snapshotJson,
                    ),
                )

            dispatcher?.triggerDispatch()
            ApiResponse(status = 1, message = "Batch delete queued")
        }

    suspend fun markAllRead(folder: String = "inbox"): ApiResponse<Any> =
        withContext(Dispatchers.IO) {
            val database = db ?: return@withContext ApiResponse(status = 0, error = "Нет доступа к почте")
            database.withTransaction {
                val mailDao = database.mailDao()
                val unreadIds = mailDao.getUnreadMailIdsByFolder(folder)
                unreadIds.chunked(900).forEach { mailDao.updateReadStatusForIds(it, true) }
                database.pendingActionDao().insertAction(
                    PendingAction(
                        actionType = ActionType.MARK_ALL_READ.name,
                        payloadJson = gson.toJson(MarkAllReadPayload(folder = folder)),
                        previousStateJson = gson.toJson(unreadIds),
                    ),
                )
            }

            dispatcher?.triggerDispatch()
            ApiResponse(status = 1, message = "Mark all read queued")
        }

    suspend fun reportViolation(mailId: Long, violationType: String): ApiResponse<Any> =
        submitSenderAction(mailId, violationType)

    suspend fun blockSender(mailId: Long): ApiResponse<Any> = submitSenderAction(mailId, null)

    private suspend fun submitSenderAction(mailId: Long, violation: String?): ApiResponse<Any> =
        withContext(Dispatchers.IO) {
            val token = prefs?.getToken()?.takeIf { it.isNotBlank() }
                ?: return@withContext ApiResponse(status = 0, error = "authentication_required")
            val folder = db?.mailDao()?.getMailById(mailId)?.folder
            if (dispatcher?.isOnline != false) {
                // Acknowledge the server result in the reader. Never replay a request
                // that may have already reached the server after a timeout.
                val request = OfflineActionDispatcher.senderActionRequest(token, mailId, folder, violation)
                return@withContext api.request(request, ApiService.ANY_RESPONSE_TYPE)
            }
            val queue = db?.pendingActionDao()
                ?: return@withContext ApiResponse(status = 0, error = "Нет подключения к сети")
            val payload = if (violation == null) BlockSenderPayload(mailId, folder)
                else ReportViolationPayload(mailId, violation, folder)
            val type = if (violation == null) ActionType.BLOCK_SENDER else ActionType.REPORT_VIOLATION
            queue.insertAction(
                PendingAction(actionType = type.name, payloadJson = gson.toJson(payload), mailId = mailId),
            )
            dispatcher.triggerDispatch()
            ApiResponse(status = 1, message = QUEUED_OFFLINE)
        }

    companion object {
        internal const val QUEUED_OFFLINE = "queued_offline"
        internal val SYSTEM_FOLDERS = setOf("inbox", "sent", "important", "draft", "spam", "trash")
        private val CACHE_CUTOFF_FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.US).withZone(ZoneOffset.UTC)
    }
}

class SettingsRepository(
    private val api: ApiService = ApiService.shared,
    private val prefs: SecurePrefs? =
        try {
            XyecocApp.instance.securePrefs
        } catch (_: Throwable) {
            null
        },
    private val db: AppDatabase? =
        try {
            XyecocApp.instance.database
        } catch (_: Throwable) {
            null
        },
) {
    fun getLocalAliases(): Flow<List<AliasAddress>> =
        db?.aliasDao()?.getAllAliases() ?: kotlinx.coroutines.flow.emptyFlow()

    fun getLocalFilters(): Flow<List<FilterItem>> =
        db?.filterDao()?.getAllFilters() ?: kotlinx.coroutines.flow.emptyFlow()

    fun getLocalFolders(): Flow<List<Folder>> =
        db?.folderDao()?.getAllFolders() ?: kotlinx.coroutines.flow.emptyFlow()

    fun getLocalTags(): Flow<List<Tag>> =
        db?.tagDao()?.getAllTags() ?: kotlinx.coroutines.flow.emptyFlow()

    suspend fun getProfile(): ApiResponse<Any> =
        withContext(Dispatchers.IO) {
            val token = prefs?.getToken() ?: ""
            val payload = RequestPayload(service = "account", action = "profile", token = token)
            api.request(payload, ApiService.ANY_RESPONSE_TYPE)
        }

    suspend fun updateProfile(
        firstName: String,
        lastName: String,
        signature: String,
        replySig: Boolean,
        newSig: Boolean,
    ): ApiResponse<Any> =
        withContext(Dispatchers.IO) {
            val token = prefs?.getToken() ?: ""

            val dataMap =
                mutableMapOf<String, Any>(
                    "first_name" to firstName,
                    "signature" to signature,
                    "signature_reply" to replySig,
                    "signature_new" to newSig,
                )
            dataMap["last_name"] = if (lastName.isNotBlank()) lastName else "."

            val payload =
                RequestPayload(
                    service = "account",
                    action = "update-profile",
                    token = token,
                    data = dataMap,
                )
            api.request(payload, ApiService.ANY_RESPONSE_TYPE)
        }

    suspend fun getSecurityInfo(): ApiResponse<Any> =
        withContext(Dispatchers.IO) {
            val token = prefs?.getToken() ?: ""
            val payload = RequestPayload(service = "account", action = "security", token = token)
            api.request(payload, ApiService.ANY_RESPONSE_TYPE)
        }

    suspend fun checkPassword(password: String): ApiResponse<Any> =
        withContext(Dispatchers.IO) {
            val token = prefs?.getToken() ?: ""
            val payload =
                RequestPayload(
                    service = "account",
                    action = "password-check",
                    token = token,
                    data = mapOf("password" to password),
                )
            api.request(payload, ApiService.ANY_RESPONSE_TYPE)
        }

    suspend fun updatePassword(
        oldPass: String,
        newPass: String,
        code2fa: String?,
    ): ApiResponse<Any> =
        withContext(Dispatchers.IO) {
            val token = prefs?.getToken() ?: ""
            val payload =
                RequestPayload(
                    service = "account",
                    action = "update-password",
                    token = token,
                    data =
                        buildMap {
                            put("password", oldPass)
                            put("password_new", newPass)
                            put("password_new_repeat", newPass)
                        },
                )
            if (!code2fa.isNullOrBlank()) {
                val email = prefs?.getEmail().orEmpty()
                val verify = check2fa(email, oldPass, code2fa, removeAuth = false)
                if (!verify.isSuccess()) return@withContext verify
            }
            api.request(payload, ApiService.ANY_RESPONSE_TYPE)
        }

    suspend fun generate2faQr(password: String): ApiResponse<Any> =
        withContext(Dispatchers.IO) {
            val token = prefs?.getToken() ?: ""
            val payload =
                RequestPayload(
                    service = "account",
                    action = "2fa-qr",
                    token = token,
                    data = mapOf("password" to password),
                )
            api.request(payload, ApiService.ANY_RESPONSE_TYPE)
        }

    suspend fun verifyAndEnable2fa(
        email: String,
        password: String,
        secret: String,
        code: String,
    ): ApiResponse<Any> =
        withContext(Dispatchers.IO) {
            if (secret.isBlank()) {
                return@withContext ApiResponse(
                    status = 0,
                    message = "Не удалось получить ключ 2FA. Создайте новый QR-код и повторите.",
                )
            }
            val token = prefs?.getToken() ?: ""
            val data =
                mapOf(
                    "password" to password,
                    "secret" to secret,
                    "code" to code,
                )
            val payload =
                RequestPayload(
                    service = "account",
                    action = "2fa-update",
                    token = token,
                    data = data,
                )
            api.request(payload, ApiService.ANY_RESPONSE_TYPE)
        }

    suspend fun check2fa(
        email: String,
        password: String,
        code: String,
        removeAuth: Boolean,
    ): ApiResponse<Any> =
        withContext(Dispatchers.IO) {
            val token = prefs?.getToken() ?: ""
            val payload =
                RequestPayload(
                    service = "account",
                    action = "2fa-check",
                    token = token,
                    data =
                        mapOf(
                            "email" to email,
                            "password" to password,
                            "secret" to "n/a",
                            "code" to code,
                            "remove_auth" to removeAuth,
                        ),
                )
            api.request(payload, ApiService.ANY_RESPONSE_TYPE)
        }

    suspend fun disable2fa(password: String): ApiResponse<Any> =
        withContext(Dispatchers.IO) {
            val token = prefs?.getToken() ?: ""
            val payload =
                RequestPayload(
                    service = "account",
                    action = "2fa-delete",
                    token = token,
                    data = mapOf("password" to password),
                )
            api.request(payload, ApiService.ANY_RESPONSE_TYPE)
        }

    suspend fun setReserveEmail(password: String, reserveEmail: String): ApiResponse<Any> =
        withContext(Dispatchers.IO) {
            val passwordResponse = checkPassword(password)
            if (!passwordResponse.isSuccess()) return@withContext passwordResponse
            val token = prefs?.getToken() ?: ""
            val payload =
                RequestPayload(
                    service = "account",
                    action = "reserve-email",
                    token = token,
                    data = mapOf("password" to password, "email" to reserveEmail),
                )
            api.request(payload, ApiService.ANY_RESPONSE_TYPE)
        }

    suspend fun deleteOrCancelAccount(password: String): ApiResponse<Any> =
        withContext(Dispatchers.IO) {
            val token = prefs?.getToken() ?: ""
            val payload =
                RequestPayload(
                    service = "account",
                    action = "delete",
                    token = token,
                    data = mapOf("password" to password),
                )
            api.request(payload, ApiService.ANY_RESPONSE_TYPE)
        }

    suspend fun fetchFoldersAndTags(): ApiResponse<Any> =
        withContext(Dispatchers.IO) {
            val token = prefs?.getToken() ?: ""
            val payload =
                RequestPayload(service = "account", action = "folders_tags", token = token)
            val resp = api.request(payload, ApiService.ANY_RESPONSE_TYPE)
            if (resp.isSuccess()) {
                resp.folders?.let { folders ->
                    db?.folderDao()?.replaceAll(folders)
                }
                resp.tags?.let { tags ->
                    db?.tagDao()?.replaceAll(tags)
                }
            }
            resp
        }

    suspend fun createFolder(name: String): ApiResponse<Any> =
        withContext(Dispatchers.IO) {
            val token = prefs?.getToken() ?: ""
            val payload =
                RequestPayload(
                    service = "mail",
                    action = "folder-new",
                    token = token,
                    data = mapOf("name" to name),
                )
            val resp = api.request(payload, ApiService.ANY_RESPONSE_TYPE)
            if (resp.isSuccess()) {
                fetchFoldersAndTags()
            }
            resp
        }

    suspend fun editFolder(
        id: Long,
        name: String,
        from: String,
        contains: String,
    ): ApiResponse<Any> =
        withContext(Dispatchers.IO) {
            val token = prefs?.getToken() ?: ""
            val payload =
                RequestPayload(
                    service = "mail",
                    action = "folder-edit",
                    token = token,
                    data =
                        mapOf("id" to id, "name" to name, "from" to from, "contains" to contains),
                )
            val resp = api.request(payload, ApiService.ANY_RESPONSE_TYPE)
            if (resp.isSuccess()) {
                fetchFoldersAndTags()
            }
            resp
        }

    suspend fun deleteFolder(id: Long): ApiResponse<Any> =
        withContext(Dispatchers.IO) {
            val token = prefs?.getToken() ?: ""
            val payload =
                RequestPayload(
                    service = "mail",
                    action = "folder-delete",
                    token = token,
                    data = mapOf("id" to id),
                )
            val resp = api.request(payload, ApiService.ANY_RESPONSE_TYPE)
            if (resp.isSuccess()) {
                db?.folderDao()?.deleteFolder(id)
            }
            resp
        }

    suspend fun createTag(name: String, colorHex: String): ApiResponse<Any> =
        withContext(Dispatchers.IO) {
            val token = prefs?.getToken() ?: ""
            val cleanColor = colorHex.trim().removePrefix("#")
            val payload =
                RequestPayload(
                    service = "mail",
                    action = "tag-new",
                    token = token,
                    data = mapOf("name" to name, "color" to cleanColor),
                )
            val resp = api.request(payload, ApiService.ANY_RESPONSE_TYPE)
            if (resp.isSuccess()) {
                fetchFoldersAndTags()
            }
            resp
        }

    suspend fun editTag(
        id: Long,
        name: String,
        colorHex: String,
        from: String,
        contains: String,
    ): ApiResponse<Any> =
        withContext(Dispatchers.IO) {
            val token = prefs?.getToken() ?: ""
            val cleanColor = colorHex.trim().removePrefix("#")
            val payload =
                RequestPayload(
                    service = "mail",
                    action = "tag-edit",
                    token = token,
                    data =
                        mapOf(
                            "id" to id,
                            "name" to name,
                            "color" to cleanColor,
                            "from" to from,
                            "contains" to contains,
                        ),
                )
            val resp = api.request(payload, ApiService.ANY_RESPONSE_TYPE)
            if (resp.isSuccess()) {
                fetchFoldersAndTags()
            }
            resp
        }

    suspend fun deleteTag(id: Long): ApiResponse<Any> =
        withContext(Dispatchers.IO) {
            val token = prefs?.getToken() ?: ""
            val payload =
                RequestPayload(
                    service = "mail",
                    action = "tag-delete",
                    token = token,
                    data = mapOf("id" to id),
                )
            val resp = api.request(payload, ApiService.ANY_RESPONSE_TYPE)
            if (resp.isSuccess()) {
                db?.tagDao()?.deleteTag(id)
            }
            resp
        }

    suspend fun fetchFilters(): ApiResponse<Any> =
        withContext(Dispatchers.IO) {
            val token = prefs?.getToken() ?: ""
            val payload = RequestPayload(service = "account", action = "filters", token = token)
            val resp = api.request(payload, ApiService.ANY_RESPONSE_TYPE)
            if (resp.isSuccess()) {
                resp.filters?.let { filters ->
                    db?.filterDao()?.replaceAll(filters)
                }
            }
            resp
        }

    suspend fun createFilter(
        from: String,
        contains: String,
        folderId: Long?,
        action: String,
    ): ApiResponse<Any> =
        withContext(Dispatchers.IO) {
            val token = prefs?.getToken() ?: ""
            val payload =
                RequestPayload(
                    service = "mail",
                    action = "filter-new",
                    token = token,
                    data =
                        mapOf(
                            "from" to from,
                            "contains" to contains,
                            "folder" to (folderId ?: 0),
                            "action" to action,
                        ),
                )
            val resp = api.request(payload, ApiService.ANY_RESPONSE_TYPE)
            if (resp.isSuccess()) {
                fetchFilters()
            }
            resp
        }

    suspend fun deleteFilter(id: Long): ApiResponse<Any> =
        withContext(Dispatchers.IO) {
            val token = prefs?.getToken() ?: ""
            val payload =
                RequestPayload(
                    service = "mail",
                    action = "filter-delete",
                    token = token,
                    data = mapOf("id" to id),
                )
            val resp = api.request(payload, ApiService.ANY_RESPONSE_TYPE)
            if (resp.isSuccess()) {
                db?.filterDao()?.deleteFilter(id)
            }
            resp
        }

    suspend fun fetchAddresses(): ApiResponse<Any> =
        withContext(Dispatchers.IO) {
            val token = prefs?.getToken() ?: ""
            val payload = RequestPayload(service = "account", action = "addresses", token = token)
            val resp = api.request(payload, ApiService.ANY_RESPONSE_TYPE)
            if (resp.isSuccess()) {
                resp.addresses?.let { addresses ->
                    db?.aliasDao()?.replaceAll(addresses)
                }
            }
            resp
        }

    suspend fun createAlias(aliasEmail: String): ApiResponse<Any> =
        withContext(Dispatchers.IO) {
            val token = prefs?.getToken() ?: ""
            val localPart = aliasEmail.substringBefore("@").trim()
            val payload =
                RequestPayload(
                    service = "account",
                    action = "register",
                    token = token,
                    data =
                        mapOf(
                            "email" to localPart,
                            "password" to "n/a",
                            "password_repeat" to "n/a",
                            "additional" to true,
                        ),
                )
            val resp = api.request(payload, ApiService.ANY_RESPONSE_TYPE)
            if (resp.isSuccess()) {
                fetchAddresses()
            }
            resp
        }

    suspend fun deleteAlias(id: Long): ApiResponse<Any> =
        withContext(Dispatchers.IO) {
            val token = prefs?.getToken() ?: ""
            val payload =
                RequestPayload(
                    service = "mail",
                    action = "address-delete",
                    token = token,
                    data = mapOf("id" to id),
                )
            val resp = api.request(payload, ApiService.ANY_RESPONSE_TYPE)
            if (resp.isSuccess()) {
                db?.aliasDao()?.deleteAlias(id)
            }
            resp
        }
}

class SupportRepository(
    private val api: ApiService = ApiService.shared,
    private val prefs: SecurePrefs? =
        try {
            XyecocApp.instance.securePrefs
        } catch (_: Throwable) {
            null
        },
    private val db: AppDatabase? =
        try {
            XyecocApp.instance.database
        } catch (_: Throwable) {
            null
        },
) {
    fun getLocalFeedbacks(): Flow<List<FeedbackItem>> =
        db?.feedbackDao()?.getAllFeedbacks() ?: kotlinx.coroutines.flow.emptyFlow()

    suspend fun fetchQuestions(): ApiResponse<Any> =
        withContext(Dispatchers.IO) {
            val token = prefs?.getToken() ?: ""
            val payload = RequestPayload(service = "account", action = "questions", token = token)
            val resp = api.request(payload, ApiService.ANY_RESPONSE_TYPE)
            if (resp.isSuccess()) {
                resp.questions?.let { db?.feedbackDao()?.insertFeedbacks(it) }
            }
            resp
        }

    suspend fun fetchFeedbackAttachments(id: Long): ApiResponse<Any> =
        withContext(Dispatchers.IO) {
            val token = prefs?.getToken() ?: ""
            val payload =
                RequestPayload(
                    service = "account",
                    action = "feedback-attachments",
                    token = token,
                    data = mapOf("id" to id),
                )
            api.request(payload, ApiService.ANY_RESPONSE_TYPE)
        }

    suspend fun createTicket(
        type: String,
        subject: String,
        message: String,
        attachments: List<Any> = emptyList(),
    ): ApiResponse<Any> =
        withContext(Dispatchers.IO) {
            val token = prefs?.getToken() ?: ""
            val payload =
                RequestPayload(
                    service = "admin",
                    action = "feedback-new",
                    token = token,
                    data =
                        mapOf(
                            "type" to type,
                            "subject" to subject,
                            "message" to message,
                            "attachments" to attachments,
                        ),
                )
            val resp = api.request(payload, ApiService.ANY_RESPONSE_TYPE)
            if (resp.isSuccess()) {
                fetchQuestions()
            }
            resp
        }

    suspend fun feedbackAction(id: Long, action: String): ApiResponse<Any> =
        withContext(Dispatchers.IO) {
            val token = prefs?.getToken() ?: ""
            val payload =
                RequestPayload(
                    service = "account",
                    action = "feedback-action",
                    token = token,
                    data = mapOf("id" to id, "action" to action),
                )
            val resp = api.request(payload, ApiService.ANY_RESPONSE_TYPE)
            if (resp.isSuccess() && action == "delete") {
                db?.feedbackDao()?.deleteFeedback(id)
            }
            resp
        }
}
