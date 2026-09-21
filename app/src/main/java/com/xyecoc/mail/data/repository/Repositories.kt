package com.xyecoc.mail.data.repository

import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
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
import com.xyecoc.mail.util.SecurePrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request

class AuthRepository(
    private val api: ApiService = ApiService(),
    private val prefs: SecurePrefs = try { XyecocApp.instance.securePrefs } catch (_: Exception) { null as Any as SecurePrefs },
    private val db: AppDatabase = try { XyecocApp.instance.database } catch (_: Exception) { null as Any as AppDatabase }
) {
    suspend fun login(email: String, password: String): ApiResponse<Any> = withContext(Dispatchers.IO) {
        val payload = RequestPayload(
            service = "account",
            action = "authorization",
            data = mapOf("email" to email, "password" to password)
        )
        val response = api.request(payload, object : TypeToken<ApiResponse<Any>>() {})
        val token = response.extractToken()
        if (response.isSuccess() && !token.isNullOrBlank()) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                db.clearAllTables()
            }
            prefs.saveToken(token)
            prefs.saveEmail(email)
            SocketManager.shared.connect(token)
            db.accountDao().insertAccount(UserAccount(email = email, token = token))
            com.xyecoc.mail.util.FirebaseUserHelper.bindUser(XyecocApp.instance, email)
        }
        response
    }

    suspend fun checkMailbox(email: String): ApiResponse<Any> = withContext(Dispatchers.IO) {
        val payload = RequestPayload(
            service = "account",
            action = "check-mailbox",
            data = mapOf("email" to email)
        )
        api.request(payload, object : TypeToken<ApiResponse<Any>>() {})
    }

    suspend fun register(email: String, password: String, isAdditional: Boolean = false): ApiResponse<Any> = withContext(Dispatchers.IO) {
        val dataMap = mutableMapOf<String, Any>(
            "email" to email,
            "password" to password,
            "password_repeat" to password
        )
        if (isAdditional) {
            dataMap["additional"] = true
        }
        val payload = RequestPayload(
            service = "account",
            action = "register",
            data = dataMap
        )
        api.request(payload, object : TypeToken<ApiResponse<Any>>() {})
    }

    suspend fun verify2fa(email: String, password: String, secret: String, code: String): ApiResponse<Any> = withContext(Dispatchers.IO) {
        val payload = RequestPayload(
            service = "account",
            action = "2fa-check",
            data = mapOf(
                "email" to email,
                "password" to password,
                "secret" to secret,
                "code" to code,
                "remove_auth" to false
            )
        )
        val response = api.request(payload, object : TypeToken<ApiResponse<Any>>() {})
        val token = response.extractToken()
        if (response.isSuccess() && !token.isNullOrBlank()) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                db.clearAllTables()
            }
            prefs.saveToken(token)
            prefs.saveEmail(email)
            SocketManager.shared.connect(token)
            db.accountDao().insertAccount(UserAccount(email = email, token = token))
            com.xyecoc.mail.util.FirebaseUserHelper.bindUser(XyecocApp.instance, email)
        }
        response
    }

    suspend fun forgotPassword(email: String, reserveEmail: String?, supportMessage: String?): ApiResponse<Any> = withContext(Dispatchers.IO) {
        val payload = RequestPayload(
            service = "account",
            action = "forgot-password",
            data = mapOf(
                "email" to email,
                "reserve_email" to (reserveEmail ?: ""),
                "forgot_support" to (supportMessage ?: "")
            )
        )
        api.request(payload, object : TypeToken<ApiResponse<Any>>() {})
    }

    suspend fun refreshToken(expiredToken: String): ApiResponse<Any> = withContext(Dispatchers.IO) {
        val payload = RequestPayload(
            service = "account",
            action = "refresh-token",
            data = mapOf("token" to expiredToken)
        )
        val resp = api.request(payload, object : TypeToken<ApiResponse<Any>>() {})
        val newToken = resp.extractToken()
        if (resp.isSuccess() && !newToken.isNullOrBlank()) {
            prefs.saveToken(newToken)
            SocketManager.shared.updateToken(newToken)
        }
        resp
    }

    fun logout() {
        SocketManager.shared.disconnect()
        val oldEmail = prefs.getEmail()
        com.xyecoc.mail.util.FirebaseUserHelper.unbindUser(XyecocApp.instance, oldEmail)
        com.xyecoc.mail.service.MailForegroundService.stop(XyecocApp.instance)
        com.xyecoc.mail.util.MailAlarmScheduler.cancelAlarm(XyecocApp.instance)
        prefs.clear()
        kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
            db.clearAllTables()
        }
    }
}

class MailRepository(
    private val api: ApiService = ApiService(),
    val socketManager: SocketManager = SocketManager.shared,
    private val prefs: SecurePrefs = try { XyecocApp.instance.securePrefs } catch (_: Exception) { null as Any as SecurePrefs },
    private val db: AppDatabase = try { XyecocApp.instance.database } catch (_: Exception) { null as Any as AppDatabase },
    private val dispatcher: OfflineActionDispatcher? = try { XyecocApp.instance.offlineActionDispatcher } catch (_: Exception) { null },
    private val outboxManager: OutboxAttachmentManager? = try { OutboxAttachmentManager(XyecocApp.instance) } catch (_: Exception) { null }
) {
    private val gson = Gson()

    val mailUpdates: SharedFlow<ApiResponse<Any>> get() = socketManager.mailUpdatesFlow

    suspend fun applySocketUpdate(update: ApiResponse<Any>) = withContext(Dispatchers.IO) {
        if (!update.isSuccess() && update.mails == null && update.folders == null && update.tags == null) return@withContext
        update.mails?.let { mails ->
            db.mailDao().insertMails(mails.map { it.copy(folder = "inbox") })
        }
        update.folders?.let { db.folderDao().insertFolders(it) }
        update.tags?.let { db.tagDao().insertTags(it) }
    }

    fun getLocalMails(folder: String): Flow<List<MailItem>> =
        db.mailDao().getMailsByFolder(folder)

    /** Lightweight projection for list views — excludes the heavy message column. */
    fun getLocalMailPreviews(folder: String): Flow<List<MailPreview>> =
        db.mailDao().getMailPreviewsByFolder(folder)

    /** Paginated access for large mailboxes. */
    fun getLocalMailsPaged(folder: String, limit: Int, offset: Int): Flow<List<MailItem>> =
        db.mailDao().getMailsByFolderPaged(folder, limit, offset)

    /**
     * Delete cached mails older than [days] days (default 30).
     * Skips drafts and outbox folders. Returns the number of rows deleted.
     */
    suspend fun pruneOldCache(days: Int = 30): Int = withContext(Dispatchers.IO) {
        val cutoffMs = System.currentTimeMillis() - days.toLong() * 24 * 60 * 60 * 1000
        val cutoffTimestamp = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US)
            .apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
            .format(java.util.Date(cutoffMs))
        db.mailDao().pruneOlderThan(cutoffTimestamp)
    }

    fun getLocalFolders(): Flow<List<Folder>> =
        db.folderDao().getAllFolders()

    fun getLocalTags(): Flow<List<Tag>> =
        db.tagDao().getAllTags()

    suspend fun fetchMails(folder: String = "inbox", searchText: String? = null, page: Int = 1, lastMailId: Long = 0): ApiResponse<Any> = withContext(Dispatchers.IO) {
        val token = prefs.getToken() ?: ""
        val payload = RequestPayload(
            service = "mail",
            action = "default",
            token = token,
            params = mapOf("param_1" to folder),
            searchText = searchText,
            lastMailId = lastMailId,
            page = page
        )
        val response = api.request(payload, object : TypeToken<ApiResponse<Any>>() {})
        if (response.isSuccess() || (response.error == null && response.mails != null)) {
            response.mails?.let { mails ->
                db.mailDao().insertMails(mails.map { it.copy(folder = folder) })
                
                if (searchText.isNullOrBlank()) {
                    if (mails.isEmpty()) {
                        if (page == 1 && lastMailId == 0L) {
                            db.mailDao().clearFolder(folder)
                        }
                    } else {
                        val fetchedIds = mails.map { it.id }
                        val pageSize = try { com.xyecoc.mail.util.RemoteConfigManager.inboxPageSize } catch (_: Exception) { 20 }
                        val minId = if (page == 1 && mails.size < pageSize) 0L else (fetchedIds.minOrNull() ?: 0L)
                        if (page == 1 && lastMailId == 0L) {
                            db.mailDao().deleteMailsNotInList(folder, minId, fetchedIds)
                        } else {
                            val maxId = fetchedIds.maxOrNull() ?: Long.MAX_VALUE
                            db.mailDao().deleteMailsNotInListRange(folder, minId, maxId, fetchedIds)
                        }
                    }
                }
            }
            response.folders?.let { db.folderDao().insertFolders(it) }
            response.tags?.let { db.tagDao().insertTags(it) }
        }
        response
    }

    suspend fun fetchMailDetails(mailId: Long): ApiResponse<Any> = withContext(Dispatchers.IO) {
        val token = prefs.getToken() ?: ""
        val payload = RequestPayload(
            service = "mail",
            action = "view",
            token = token,
            params = mapOf("param_1" to mailId.toString(), "mail_id" to mailId)
        )
        api.request(payload, object : TypeToken<ApiResponse<Any>>() {})
    }

    suspend fun fetchMailBodyHtml(mailId: Long): String = withContext(Dispatchers.IO) {
        try {
            val token = prefs.getToken() ?: ""
            val url = "https://cdn.xyecoc.com/mail/$token/$mailId?token=$token"
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", "XyecocMail/1.0.3 (Android)")
                .header("Cookie", "authorization=$token")
                .build()
            val response = api.client.newCall(request).execute()
            if (response.isSuccessful) {
                val body = response.body?.string() ?: ""
                if (body.trim() != "404" && body.isNotBlank()) {
                    return@withContext com.xyecoc.mail.util.CloudflareUtils.cleanHtml(body)
                }
            }

            // Fallback: legacy endpoint согласно разделу 2.3 API Reference
            val fallbackUrl = "https://cdn.xyecoc.com/mail/legacy/$mailId"
            val fallbackRequest = Request.Builder()
                .url(fallbackUrl)
                .header("User-Agent", "XyecocMail/1.0.3 (Android)")
                .build()
            val fallbackResp = api.client.newCall(fallbackRequest).execute()
            if (fallbackResp.isSuccessful) {
                val fallbackBody = fallbackResp.body?.string() ?: ""
                if (fallbackBody.trim() != "404" && fallbackBody.isNotBlank()) {
                    return@withContext com.xyecoc.mail.util.CloudflareUtils.cleanHtml(fallbackBody)
                }
            }
            ""
        } catch (e: Exception) {
            ""
        }
    }

    suspend fun sendMail(
        recipients: List<String>,
        subject: String,
        messageHtml: String,
        attachments: List<Attachment> = emptyList(),
        isDraft: Boolean = false
    ): ApiResponse<Any> = withContext(Dispatchers.IO) {
        val persistedMeta = outboxManager?.persistAttachments(attachments) ?: emptyList()
        val payload = SendMailPayload(
            recipients = recipients,
            subject = subject,
            messageHtml = messageHtml,
            isDraft = isDraft,
            attachments = persistedMeta
        )

        val actionId = db.pendingActionDao().insertAction(
            PendingAction(
                actionType = ActionType.SEND_MAIL.name,
                payloadJson = gson.toJson(payload),
                status = ActionStatus.PENDING.name
            )
        )

        dispatcher?.triggerDispatch()
        ApiResponse(status = 1, message = "Письмо сохранено в исходящие", id = actionId)
    }

    suspend fun queueSendMail(
        recipients: List<String>,
        subject: String,
        messageHtml: String,
        attachments: List<Attachment> = emptyList(),
        isDraft: Boolean = false
    ): Result<Long> = withContext(Dispatchers.IO) {
        try {
            val persistedMeta = outboxManager?.persistAttachments(attachments) ?: emptyList()
            val payload = SendMailPayload(
                recipients = recipients,
                subject = subject,
                messageHtml = messageHtml,
                isDraft = isDraft,
                attachments = persistedMeta
            )

            val actionId = db.pendingActionDao().insertAction(
                PendingAction(
                    actionType = ActionType.SEND_MAIL.name,
                    payloadJson = gson.toJson(payload),
                    status = ActionStatus.PENDING.name
                )
            )

            dispatcher?.triggerDispatch()
            Result.success(actionId)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun getOutboxCount(): Flow<Int> = db.pendingActionDao().getOutboxCount()
    fun getOutboxActions(): Flow<List<PendingAction>> = db.pendingActionDao().getOutboxActions()

    suspend fun performMailAction(mailId: Long, action: String, value: Any? = null, folder: String? = null): ApiResponse<Any> = withContext(Dispatchers.IO) {
        val currentMail = db.mailDao().getMailById(mailId)
        val snapshotJson = currentMail?.let { gson.toJson(it) }

        when (action) {
            "read" -> db.mailDao().updateReadStatus(mailId, (value as? Boolean) ?: true)
            "delete" -> db.mailDao().deleteMail(mailId)
            "important" -> db.mailDao().updateImportantStatus(mailId, (value as? Boolean) ?: true)
            "move-to-folder" -> (value as? String)?.let { db.mailDao().moveToFolder(mailId, it) }
        }

        val payload = MailActionPayload(mailId = mailId, action = action, value = value, folder = folder)
        db.pendingActionDao().insertAction(
            PendingAction(
                actionType = ActionType.MAIL_ACTION.name,
                payloadJson = gson.toJson(payload),
                previousStateJson = snapshotJson,
                mailId = mailId
            )
        )

        dispatcher?.triggerDispatch()
        ApiResponse(status = 1, message = "Action queued")
    }

    suspend fun batchDeleteMails(mailIds: List<Long>, folder: String? = null): ApiResponse<Any> = withContext(Dispatchers.IO) {
        val currentMails = mailIds.mapNotNull { db.mailDao().getMailById(it) }
        val snapshotJson = gson.toJson(currentMails)

        db.mailDao().deleteMails(mailIds)
        val payload = BatchDeletePayload(mailIds = mailIds, folder = folder)
        db.pendingActionDao().insertAction(
            PendingAction(
                actionType = ActionType.BATCH_DELETE.name,
                payloadJson = gson.toJson(payload),
                previousStateJson = snapshotJson
            )
        )

        dispatcher?.triggerDispatch()
        ApiResponse(status = 1, message = "Batch delete queued")
    }

    suspend fun markAllRead(folder: String = "inbox"): ApiResponse<Any> = withContext(Dispatchers.IO) {
        val unreadIds = db.mailDao().getUnreadMailIdsByFolder(folder)
        val snapshotJson = gson.toJson(unreadIds)

        db.mailDao().markFolderAsRead(folder)
        val payload = MarkAllReadPayload(folder = folder)
        db.pendingActionDao().insertAction(
            PendingAction(
                actionType = ActionType.MARK_ALL_READ.name,
                payloadJson = gson.toJson(payload),
                previousStateJson = snapshotJson
            )
        )

        dispatcher?.triggerDispatch()
        ApiResponse(status = 1, message = "Mark all read queued")
    }

    suspend fun reportViolation(mailId: Long, violationType: String): ApiResponse<Any> = withContext(Dispatchers.IO) {
        val payload = ReportViolationPayload(mailId = mailId, violationType = violationType)
        db.pendingActionDao().insertAction(
            PendingAction(
                actionType = ActionType.REPORT_VIOLATION.name,
                payloadJson = gson.toJson(payload),
                mailId = mailId
            )
        )
        dispatcher?.triggerDispatch()
        ApiResponse(status = 1, message = "Report violation queued")
    }

    suspend fun blockSender(mailId: Long): ApiResponse<Any> = withContext(Dispatchers.IO) {
        val payload = BlockSenderPayload(mailId = mailId)
        db.pendingActionDao().insertAction(
            PendingAction(
                actionType = ActionType.BLOCK_SENDER.name,
                payloadJson = gson.toJson(payload),
                mailId = mailId
            )
        )
        dispatcher?.triggerDispatch()
        ApiResponse(status = 1, message = "Block sender queued")
    }
}

class SettingsRepository(
    private val api: ApiService = ApiService(),
    private val prefs: SecurePrefs = XyecocApp.instance.securePrefs,
    private val db: AppDatabase = XyecocApp.instance.database
) {
    fun getLocalAliases(): Flow<List<AliasAddress>> = db.aliasDao().getAllAliases()
    fun getLocalFilters(): Flow<List<FilterItem>> = db.filterDao().getAllFilters()
    fun getLocalFolders(): Flow<List<Folder>> = db.folderDao().getAllFolders()
    fun getLocalTags(): Flow<List<Tag>> = db.tagDao().getAllTags()

    suspend fun getProfile(): ApiResponse<Any> = withContext(Dispatchers.IO) {
        val token = prefs.getToken() ?: ""
        val payload = RequestPayload(service = "account", action = "profile", token = token)
        api.request(payload, object : TypeToken<ApiResponse<Any>>() {})
    }

    suspend fun updateProfile(firstName: String, lastName: String, signature: String, replySig: Boolean, newSig: Boolean): ApiResponse<Any> = withContext(Dispatchers.IO) {
        val token = prefs.getToken() ?: ""
        
        val dataMap = mutableMapOf<String, Any>(
            "first_name" to firstName,
            "signature" to signature,
            "signature_reply" to replySig,
            "signature_new" to newSig
        )
        dataMap["last_name"] = if (lastName.isNotBlank()) lastName else "." 
        
        val payload = RequestPayload(
            service = "account",
            action = "update-profile",
            token = token,
            data = dataMap
        )
        api.request(payload, object : TypeToken<ApiResponse<Any>>() {})
    }

    suspend fun getSecurityInfo(): ApiResponse<Any> = withContext(Dispatchers.IO) {
        val token = prefs.getToken() ?: ""
        val payload = RequestPayload(service = "account", action = "security", token = token)
        api.request(payload, object : TypeToken<ApiResponse<Any>>() {})
    }

    suspend fun checkPassword(password: String): ApiResponse<Any> = withContext(Dispatchers.IO) {
        val token = prefs.getToken() ?: ""
        val payload = RequestPayload(
            service = "account",
            action = "password-check",
            token = token,
            data = mapOf("password" to password)
        )
        api.request(payload, object : TypeToken<ApiResponse<Any>>() {})
    }

    suspend fun updatePassword(oldPass: String, newPass: String, code2fa: String?): ApiResponse<Any> = withContext(Dispatchers.IO) {
        val token = prefs.getToken() ?: ""
        val payload = RequestPayload(
            service = "account",
            action = "update-password",
            token = token,
            data = buildMap {
                put("password", oldPass)
                put("password_new", newPass)
                put("password_new_repeat", newPass)
                if (!code2fa.isNullOrBlank()) {
                    put("2fa_code", code2fa)
                }
            }
        )
        api.request(payload, object : TypeToken<ApiResponse<Any>>() {})
    }

    suspend fun generate2faQr(password: String): ApiResponse<Any> = withContext(Dispatchers.IO) {
        val token = prefs.getToken() ?: ""
        val payload = RequestPayload(
            service = "account",
            action = "2fa-qr",
            token = token,
            data = mapOf("password" to password)
        )
        api.request(payload, object : TypeToken<ApiResponse<Any>>() {})
    }

    suspend fun verifyAndEnable2fa(email: String, password: String, secret: String, code: String): ApiResponse<Any> = withContext(Dispatchers.IO) {
        val token = prefs.getToken() ?: ""
        val data = mapOf(
            "password" to password,
            "secret" to secret,
            "code" to code
        )
        val payload = RequestPayload(
            service = "account",
            action = "2fa-update",
            token = token,
            data = data
        )
        api.request(payload, object : TypeToken<ApiResponse<Any>>() {})
    }

    suspend fun check2fa(email: String, password: String, code: String, removeAuth: Boolean): ApiResponse<Any> = withContext(Dispatchers.IO) {
        val token = prefs.getToken() ?: ""
        val payload = RequestPayload(
            service = "account",
            action = "2fa-check",
            token = token,
            data = mapOf(
                "email" to email,
                "password" to password,
                "secret" to "n/a",
                "code" to code,
                "remove_auth" to removeAuth
            )
        )
        api.request(payload, object : TypeToken<ApiResponse<Any>>() {})
    }

    suspend fun disable2fa(password: String): ApiResponse<Any> = withContext(Dispatchers.IO) {
        val token = prefs.getToken() ?: ""
        val payload = RequestPayload(
            service = "account",
            action = "2fa-delete",
            token = token,
            data = mapOf("password" to password)
        )
        api.request(payload, object : TypeToken<ApiResponse<Any>>() {})
    }

    suspend fun setReserveEmail(password: String, reserveEmail: String): ApiResponse<Any> = withContext(Dispatchers.IO) {
        val token = prefs.getToken() ?: ""
        val payload = RequestPayload(
            service = "account",
            action = "reserve-email",
            token = token,
            data = mapOf("password" to password, "email" to reserveEmail)
        )
        api.request(payload, object : TypeToken<ApiResponse<Any>>() {})
    }

    suspend fun deleteOrCancelAccount(password: String): ApiResponse<Any> = withContext(Dispatchers.IO) {
        val token = prefs.getToken() ?: ""
        val payload = RequestPayload(
            service = "account",
            action = "delete",
            token = token,
            data = mapOf("password" to password)
        )
        api.request(payload, object : TypeToken<ApiResponse<Any>>() {})
    }

    suspend fun fetchFoldersAndTags(): ApiResponse<Any> = withContext(Dispatchers.IO) {
        val token = prefs.getToken() ?: ""
        val payload = RequestPayload(service = "account", action = "folders_tags", token = token)
        val resp = api.request(payload, object : TypeToken<ApiResponse<Any>>() {})
        if (resp.isSuccess()) {
            resp.folders?.let { folders ->
                db.folderDao().replaceAll(folders)
            }
            resp.tags?.let { tags ->
                db.tagDao().replaceAll(tags)
            }
        }
        resp
    }

    suspend fun createFolder(name: String): ApiResponse<Any> = withContext(Dispatchers.IO) {
        val token = prefs.getToken() ?: ""
        val payload = RequestPayload(
            service = "mail",
            action = "folder-new",
            token = token,
            data = mapOf("name" to name)
        )
        val resp = api.request(payload, object : TypeToken<ApiResponse<Any>>() {})
        fetchFoldersAndTags()
        resp
    }

    suspend fun editFolder(id: Long, name: String, from: String, contains: String): ApiResponse<Any> = withContext(Dispatchers.IO) {
        val token = prefs.getToken() ?: ""
        val payload = RequestPayload(
            service = "mail",
            action = "folder-edit",
            token = token,
            data = mapOf("id" to id, "name" to name, "from" to from, "contains" to contains)
        )
        val resp = api.request(payload, object : TypeToken<ApiResponse<Any>>() {})
        fetchFoldersAndTags()
        resp
    }

    suspend fun deleteFolder(id: Long): ApiResponse<Any> = withContext(Dispatchers.IO) {
        val token = prefs.getToken() ?: ""
        val payload = RequestPayload(
            service = "mail",
            action = "folder-delete",
            token = token,
            data = mapOf("id" to id)
        )
        val resp = api.request(payload, object : TypeToken<ApiResponse<Any>>() {})
        db.folderDao().deleteFolder(id)
        resp
    }

    suspend fun createTag(name: String, colorHex: String): ApiResponse<Any> = withContext(Dispatchers.IO) {
        val token = prefs.getToken() ?: ""
        val payload = RequestPayload(
            service = "mail",
            action = "tag-new",
            token = token,
            data = mapOf("name" to name, "color" to colorHex)
        )
        val resp = api.request(payload, object : TypeToken<ApiResponse<Any>>() {})
        fetchFoldersAndTags()
        resp
    }

    suspend fun editTag(id: Long, name: String, colorHex: String, from: String, contains: String): ApiResponse<Any> = withContext(Dispatchers.IO) {
        val token = prefs.getToken() ?: ""
        val payload = RequestPayload(
            service = "mail",
            action = "tag-edit",
            token = token,
            data = mapOf("id" to id, "name" to name, "color" to colorHex, "from" to from, "contains" to contains)
        )
        val resp = api.request(payload, object : TypeToken<ApiResponse<Any>>() {})
        fetchFoldersAndTags()
        resp
    }

    suspend fun deleteTag(id: Long): ApiResponse<Any> = withContext(Dispatchers.IO) {
        val token = prefs.getToken() ?: ""
        val payload = RequestPayload(
            service = "mail",
            action = "tag-delete",
            token = token,
            data = mapOf("id" to id)
        )
        val resp = api.request(payload, object : TypeToken<ApiResponse<Any>>() {})
        db.tagDao().deleteTag(id)
        resp
    }

    suspend fun fetchFilters(): ApiResponse<Any> = withContext(Dispatchers.IO) {
        val token = prefs.getToken() ?: ""
        val payload = RequestPayload(service = "account", action = "filters", token = token)
        val resp = api.request(payload, object : TypeToken<ApiResponse<Any>>() {})
        if (resp.isSuccess()) {
            resp.filters?.let { filters ->
                db.filterDao().replaceAll(filters)
            }
        }
        resp
    }

    suspend fun createFilter(from: String, contains: String, folderId: Long?, action: String): ApiResponse<Any> = withContext(Dispatchers.IO) {
        val token = prefs.getToken() ?: ""
        val payload = RequestPayload(
            service = "mail",
            action = "filter-new",
            token = token,
            data = mapOf(
                "from" to from,
                "contains" to contains,
                "folder" to (folderId ?: 0),
                "action" to action
            )
        )
        val resp = api.request(payload, object : TypeToken<ApiResponse<Any>>() {})
        fetchFilters()
        resp
    }

    suspend fun deleteFilter(id: Long): ApiResponse<Any> = withContext(Dispatchers.IO) {
        val token = prefs.getToken() ?: ""
        val payload = RequestPayload(
            service = "mail",
            action = "filter-delete",
            token = token,
            data = mapOf("id" to id)
        )
        val resp = api.request(payload, object : TypeToken<ApiResponse<Any>>() {})
        db.filterDao().deleteFilter(id)
        resp
    }

    suspend fun fetchAddresses(): ApiResponse<Any> = withContext(Dispatchers.IO) {
        val token = prefs.getToken() ?: ""
        val payload = RequestPayload(service = "account", action = "addresses", token = token)
        val resp = api.request(payload, object : TypeToken<ApiResponse<Any>>() {})
        if (resp.isSuccess()) {
            resp.addresses?.let { addresses ->
                db.aliasDao().replaceAll(addresses)
            }
        }
        resp
    }

    suspend fun createAlias(aliasEmail: String): ApiResponse<Any> = withContext(Dispatchers.IO) {
        val token = prefs.getToken() ?: ""
        val payload = RequestPayload(
            service = "account",
            action = "register",
            token = token,
            data = mapOf(
                "email" to aliasEmail,
                "password" to "n/a",
                "password_repeat" to "n/a",
                "additional" to true
            )
        )
        val resp = api.request(payload, object : TypeToken<ApiResponse<Any>>() {})
        fetchAddresses()
        resp
    }

    suspend fun deleteAlias(id: Long): ApiResponse<Any> = withContext(Dispatchers.IO) {
        val token = prefs.getToken() ?: ""
        val payload = RequestPayload(
            service = "mail",
            action = "address-delete",
            token = token,
            data = mapOf("id" to id)
        )
        val resp = api.request(payload, object : TypeToken<ApiResponse<Any>>() {})
        db.aliasDao().deleteAlias(id)
        resp
    }
}

class SupportRepository(
    private val api: ApiService = ApiService(),
    private val prefs: SecurePrefs = XyecocApp.instance.securePrefs,
    private val db: AppDatabase = XyecocApp.instance.database
) {
    fun getLocalFeedbacks(): Flow<List<FeedbackItem>> = db.feedbackDao().getAllFeedbacks()

    suspend fun fetchQuestions(): ApiResponse<Any> = withContext(Dispatchers.IO) {
        val token = prefs.getToken() ?: ""
        val payload = RequestPayload(service = "account", action = "questions", token = token)
        val resp = api.request(payload, object : TypeToken<ApiResponse<Any>>() {})
        if (resp.isSuccess()) {
            resp.questions?.let { db.feedbackDao().insertFeedbacks(it) }
        }
        resp
    }

    suspend fun createTicket(type: String, subject: String, message: String, attachments: List<Any> = emptyList()): ApiResponse<Any> = withContext(Dispatchers.IO) {
        val token = prefs.getToken() ?: ""
        val payload = RequestPayload(
            service = "admin",
            action = "feedback-new",
            token = token,
            data = mapOf(
                "type" to type,
                "subject" to subject,
                "message" to message,
                "attachments" to attachments
            )
        )
        val resp = api.request(payload, object : TypeToken<ApiResponse<Any>>() {})
        fetchQuestions()
        resp
    }

    suspend fun feedbackAction(id: Long, action: String): ApiResponse<Any> = withContext(Dispatchers.IO) {
        val token = prefs.getToken() ?: ""
        val payload = RequestPayload(
            service = "account",
            action = "feedback-action",
            token = token,
            data = mapOf("id" to id, "action" to action)
        )
        val resp = api.request(payload, object : TypeToken<ApiResponse<Any>>() {})
        if (action == "delete") {
            db.feedbackDao().deleteFeedback(id)
        }
        resp
    }
}
