package com.xyecoc.mail.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.xyecoc.mail.XyecocApp
import com.xyecoc.mail.data.local.AppDatabase
import com.xyecoc.mail.data.model.*
import com.xyecoc.mail.data.repository.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class AuthViewModel(
    private val authRepo: AuthRepository = AuthRepository(),
) : ViewModel() {

    private val _uiState = MutableStateFlow<AuthUiState>(AuthUiState.Idle)
    val uiState: StateFlow<AuthUiState> = _uiState.asStateFlow()

    fun resetState() {
        _uiState.value = AuthUiState.Idle
    }

    fun login(email: String, pass: String) {
        if (_uiState.value is AuthUiState.Loading) return
        _uiState.value = AuthUiState.Loading
        val fullEmail = if (!email.contains("@")) "$email@xyecoc.com" else email
        viewModelScope.launch {
            _uiState.value = AuthUiState.Loading
            val resp = authRepo.login(fullEmail, pass)
            when (resp.status) {
                1 -> _uiState.value = AuthUiState.Success
                2 -> _uiState.value = AuthUiState.Requires2FA(fullEmail, pass)
                else -> {
                    if (resp.isSuccess() && !resp.extractToken().isNullOrBlank()) {
                        _uiState.value = AuthUiState.Success
                    } else {
                        _uiState.value =
                            AuthUiState.Error(
                                com.xyecoc.mail.data.api.ApiService.translateError(
                                    resp.message,
                                    "Ошибка входа",
                                ),
                            )
                    }
                }
            }
        }
    }

    fun register(email: String, pass: String) {
        val localPart = email.substringBefore("@").trim()
        val fullEmail = "$localPart@xyecoc.com"
        viewModelScope.launch {
            _uiState.value = AuthUiState.Loading
            val checkResp = authRepo.checkMailbox(localPart)
            if (!checkResp.isSuccess()) {
                _uiState.value =
                    AuthUiState.Error(
                        com.xyecoc.mail.data.api.ApiService.translateError(
                            checkResp.message ?: checkResp.error,
                            "Имя ящика недоступно (мин. 10 символов)",
                        ),
                    )
                return@launch
            }
            val regResp = authRepo.register(localPart, pass)
            if (regResp.isSuccess()) {
                _uiState.value = AuthUiState.Idle
                login(fullEmail, pass)
            } else {
                _uiState.value =
                    AuthUiState.Error(
                        com.xyecoc.mail.data.api.ApiService.translateError(
                            regResp.message ?: regResp.error,
                            "Ошибка регистрации",
                        ),
                    )
            }
        }
    }

    fun verify2fa(email: String, pass: String, code: String) {
        viewModelScope.launch {
            _uiState.value = AuthUiState.Loading
            val resp = authRepo.verify2fa(email, pass, code)
            if (resp.isSuccess()) {
                val loginResponse = authRepo.login(email, pass)
                _uiState.value =
                    if (
                        loginResponse.isSuccess() && !loginResponse.extractToken().isNullOrBlank()
                    ) {
                        AuthUiState.Success
                    } else {
                        AuthUiState.Error(
                            com.xyecoc.mail.data.api.ApiService.translateError(
                                loginResponse.message,
                                "Не удалось завершить вход",
                            ),
                        )
                    }
            } else {
                _uiState.value =
                    AuthUiState.Error(
                        com.xyecoc.mail.data.api.ApiService.translateError(
                            resp.message,
                            "Неверный код 2FA",
                        ),
                    )
            }
        }
    }

    fun forgotPassword(email: String, useReserveEmail: Boolean, contactSupport: Boolean) {
        viewModelScope.launch {
            _uiState.value = AuthUiState.Loading
            val resp = authRepo.forgotPassword(email, useReserveEmail, contactSupport)
            if (resp.isSuccess()) {
                _uiState.value = AuthUiState.MessageSent
            } else {
                _uiState.value =
                    AuthUiState.Error(
                        com.xyecoc.mail.data.api.ApiService.translateError(
                            resp.message,
                            "Ошибка отправки запроса",
                        ),
                    )
            }
        }
    }
}

sealed class AuthUiState {
    object Idle : AuthUiState()

    object Loading : AuthUiState()

    object Success : AuthUiState()

    object MessageSent : AuthUiState()

    data class Requires2FA(val email: String, val pass: String) : AuthUiState()

    data class Error(val message: String) : AuthUiState()
}

class InboxViewModel(
    private val mailRepo: MailRepository = MailRepository(),
    private val filterDispatcher: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {

    private val _currentFolder = MutableStateFlow("inbox")
    val currentFolder: StateFlow<String> = _currentFolder.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    // Observe the folder once; typing only filters its lightweight previews.
    val mails: StateFlow<List<MailPreview>> =
        _currentFolder
            .flatMapLatest { mailRepo.getLocalMailPreviews(it) }
            .combine(_searchQuery) { list, rawQuery ->
                val query = rawQuery.trim()
                if (query.isEmpty()) list
                else
                    list.filter {
                        it.getDisplayName().contains(query, ignoreCase = true) ||
                            it.getDisplaySubject().contains(query, ignoreCase = true) ||
                            it.snippet.contains(query, ignoreCase = true)
                    }
            }
            .flowOn(filterDispatcher)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val folders: StateFlow<List<Folder>> =
        mailRepo
            .getLocalFolders()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val tags: StateFlow<List<Tag>> =
        mailRepo
            .getLocalTags()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _loadError = MutableStateFlow<String?>(null)
    val loadError = _loadError.asStateFlow()
    private val _isLoadingMore = MutableStateFlow(false)
    val isLoadingMore = _isLoadingMore.asStateFlow()
    private val _hasMore = MutableStateFlow(false)
    val hasMore = _hasMore.asStateFlow()
    private var nextPage = 2
    private var pageJob: kotlinx.coroutines.Job? = null

    private var refreshJob: kotlinx.coroutines.Job? = null
    private var searchJob: kotlinx.coroutines.Job? = null
    private var refreshGeneration: Long = 0L

    init {
        refresh()
        val token =
            try {
                XyecocApp.instance.securePrefs.getToken()
            } catch (_: Throwable) {
                null
            }
        if (!token.isNullOrBlank()) {
            mailRepo.socketManager.ensureConnected(token)
        }

        // Слушаем живые обновления из WebSocket
        viewModelScope.launch {
            try {
                mailRepo.mailUpdates.collect { update ->
                    if (update.isSuccess() || update.mails != null) {
                        mailRepo.applySocketUpdate(update)
                    }
                }
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
            }
        }

        // Периодическое фоновое обновление раз в 30 секунд при открытом экране
        viewModelScope.launch {
            while (isActive) {
                kotlinx.coroutines.delay(30000L)
                mailRepo.pollFolderWithNotifications(
                    folder = _currentFolder.value,
                    searchText = _searchQuery.value.ifBlank { null },
                )
            }
        }

        viewModelScope.launch {
            folders.collect { folderList ->
                val current = _currentFolder.value
                val isSystem =
                    listOf("inbox", "sent", "important", "draft", "spam", "trash").contains(current)
                if (!isSystem && !current.startsWith("tag:") && folderList.isNotEmpty()) {
                    if (folderList.none { it.name == current }) {
                        _currentFolder.value = "inbox"
                        refresh()
                    }
                }
            }
        }
    }

    fun selectFolder(folder: String) {
        if (_currentFolder.value == folder) return
        refreshJob?.cancel()
        _currentFolder.value = folder
        refresh()
    }

    fun onSearchQueryChanged(query: String) {
        val previousQuery = _searchQuery.value.trim()
        _searchQuery.value = query
        if (previousQuery == query.trim()) return
        searchJob?.cancel()
        pageJob?.cancel()
        _isLoadingMore.value = false
        refreshJob?.cancel()
        ++refreshGeneration
        // The debounce is part of loading; avoid flashing an empty result before the request.
        _isRefreshing.value = true
        if (query.isBlank()) {
            refresh()
        } else {
            searchJob = viewModelScope.launch {
                delay(350)
                // Clear before refresh so this coroutine does not cancel itself.
                searchJob = null
                refresh()
            }
        }
    }

    fun refresh() {
        pageJob?.cancel()
        _isLoadingMore.value = false
        nextPage = 2
        _hasMore.value = false
        searchJob?.cancel()
        searchJob = null
        refreshJob?.cancel()
        val generation = ++refreshGeneration
        val folder = _currentFolder.value
        val query = _searchQuery.value.trim().ifBlank { null }
        refreshJob = viewModelScope.launch {
            _isRefreshing.value = true
            _loadError.value = null
            try {
                val response = mailRepo.fetchMails(folder = folder, searchText = query)
                if (generation != refreshGeneration) return@launch
                if (!response.isSuccess() && response.mails == null) {
                    _loadError.value =
                        response.message ?: response.error ?: "Не удалось обновить почту"
                }
                _hasMore.value = canLoadMore(response, 1)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (refreshGeneration == generation)
                    _loadError.value = e.localizedMessage ?: "Нет связи с сервером"
            } finally {
                if (refreshGeneration == generation) {
                    _isRefreshing.value = false
                }
            }
        }
    }

    private fun canLoadMore(response: ApiResponse<Any>, page: Int): Boolean {
        val size = response.mails?.size ?: return false
        if (size == 0) return false
        val total = runCatching {
            val value = response.total ?: return@runCatching null
            if (value.isJsonObject) value.asJsonObject.get("count")?.asLong else value.asLong
        }
            .getOrNull()
        // The website/API paginates in fixed batches of 20; there is no request limit field.
        return if (total != null) page * 20L < total else size >= 20
    }

    fun loadMore() {
        if (_isLoadingMore.value || _isRefreshing.value || !_hasMore.value) return
        val generation = refreshGeneration
        val folder = _currentFolder.value
        val query = _searchQuery.value.trim().ifBlank { null }
        _isLoadingMore.value = true
        pageJob = viewModelScope.launch {
            try {
                val response =
                    mailRepo.fetchMails(folder = folder, searchText = query, page = nextPage)
                if (generation != refreshGeneration) return@launch
                if (response.isSuccess() || response.mails != null) {
                    _hasMore.value = canLoadMore(response, nextPage)
                    nextPage++
                    _loadError.value = null
                } else
                    _loadError.value =
                        response.message ?: response.error ?: "Не удалось загрузить письма"
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation == refreshGeneration)
                    _loadError.value = e.localizedMessage ?: "Нет связи с сервером"
            } finally {
                if (generation == refreshGeneration) _isLoadingMore.value = false
            }
        }
    }

    fun toggleImportant(mail: MailItem) = toggleImportant(mail.id, mail.important)

    fun toggleImportant(mailId: Long, important: Boolean) {
        viewModelScope.launch {
            mailRepo.performMailAction(
                mailId,
                "important",
                !important,
                folder = _currentFolder.value,
            )
        }
    }

    fun deleteMail(mailId: Long) {
        viewModelScope.launch {
            mailRepo.performMailAction(mailId, "delete", folder = _currentFolder.value)
        }
    }

    fun batchDelete(mailIds: List<Long>) {
        viewModelScope.launch {
            mailRepo.batchDeleteMails(mailIds, folder = currentFolder.value)
        }
    }

    fun markAllRead() {
        viewModelScope.launch {
            mailRepo.markAllRead()
            refresh()
        }
    }
}

class ReaderViewModel(
    private val mailRepo: MailRepository = MailRepository(),
    private val db: AppDatabase? =
        try {
            XyecocApp.instance.database
        } catch (_: Throwable) {
            null
        },
    private val ioDispatcher: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {

    private val _mailDetails = MutableStateFlow<MailDetails?>(null)
    val mailDetails: StateFlow<MailDetails?> = _mailDetails.asStateFlow()

    private val _htmlContent = MutableStateFlow<String>("")
    val htmlContent: StateFlow<String> = _htmlContent.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()
    private val _loadError = MutableStateFlow<String?>(null)
    val loadError: StateFlow<String?> = _loadError.asStateFlow()

    private val _folders = MutableStateFlow<List<com.xyecoc.mail.data.model.Folder>>(emptyList())
    val folders: StateFlow<List<com.xyecoc.mail.data.model.Folder>> = _folders.asStateFlow()

    private val _tags = MutableStateFlow<List<com.xyecoc.mail.data.model.Tag>>(emptyList())
    val tags: StateFlow<List<com.xyecoc.mail.data.model.Tag>> = _tags.asStateFlow()

    init {
        viewModelScope.launch {
            (db?.folderDao()?.getAllFolders() ?: mailRepo.getLocalFolders()).collect {
                _folders.value = it
            }
        }
        viewModelScope.launch {
            (db?.tagDao()?.getAllTags() ?: mailRepo.getLocalTags()).collect { _tags.value = it }
        }
    }

    private var loadJob: kotlinx.coroutines.Job? = null
    private var loadGeneration = 0L

    fun loadMail(mailId: Long) {
        val generation = ++loadGeneration
        loadJob?.cancel()
        _isLoading.value = true
        _loadError.value = null
        if (_mailDetails.value?.id != mailId) {
            _mailDetails.value = null
            _htmlContent.value = ""
        }
        loadJob = viewModelScope.launch {
            try {
                val cachedMail =
                    try {
                        withContext(ioDispatcher) {
                            db?.mailDao()?.getMailById(mailId) ?: mailRepo.getLocalMailById(mailId)
                        }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                if (generation != loadGeneration) return@launch
                if (cachedMail != null) {
                    _mailDetails.value =
                        MailDetails(
                            id = cachedMail.id,
                            subject = cachedMail.subject,
                            snippet = cachedMail.snippet,
                            sender = cachedMail.sender,
                            fromName = cachedMail.fromName,
                            fromEmail = cachedMail.fromEmail,
                            to = cachedMail.to,
                            message = cachedMail.message,
                            createdAt = cachedMail.createdAt,
                            read = true,
                            important = cachedMail.important,
                        )
                    _htmlContent.value =
                        cachedMail.message?.takeIf { it.isNotBlank() }
                            ?: com.xyecoc.mail.util.MailPresentation.plainTextHtml(
                                cachedMail.snippet,
                            )
                    withContext(ioDispatcher) {
                        db?.mailDao()?.updateReadStatus(mailId, true)
                            ?: mailRepo.markMailAsRead(mailId)
                    }
                }
                val response = mailRepo.fetchMailDetails(mailId)
                if (generation != loadGeneration) return@launch
                val details = response.getMailDetails()
                if (details != null) {
                    _mailDetails.value = details.copy(id = mailId, read = true)
                    val html = mailRepo.fetchMailBodyHtml(mailId)
                    if (generation != loadGeneration) return@launch
                    _htmlContent.value =
                        html.takeIf { it.isNotBlank() }
                            ?: details.message?.takeIf { it.isNotBlank() }
                            ?: com.xyecoc.mail.util.MailPresentation.plainTextHtml(
                                details.snippet.orEmpty(),
                            )
                    withContext(ioDispatcher) {
                        db?.mailDao()?.updateReadStatus(mailId, true)
                            ?: mailRepo.markMailAsRead(mailId)
                    }
                } else if (_mailDetails.value == null) {
                    _loadError.value =
                        response.message ?: response.error ?: "Не удалось загрузить письмо"
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation == loadGeneration && _mailDetails.value == null)
                    _loadError.value = e.localizedMessage ?: "Ошибка загрузки письма"
            } finally {
                if (generation == loadGeneration) _isLoading.value = false
            }
        }
    }

    fun deleteCurrentMail(onDeleted: () -> Unit) {
        val id = _mailDetails.value?.id ?: return
        viewModelScope.launch {
            val mailItem =
                withContext(ioDispatcher) {
                    db?.mailDao()?.getMailById(id) ?: mailRepo.getLocalMailById(id)
                }
            mailRepo.performMailAction(id, "delete", folder = mailItem?.folder)
            onDeleted()
        }
    }

    fun moveToFolder(folderId: Long) {
        val id = _mailDetails.value?.id ?: return
        viewModelScope.launch {
            mailRepo.performMailAction(id, "move-to-folder", folderId)
        }
    }

    fun moveToTag(tagId: Long) {
        val id = _mailDetails.value?.id ?: return
        viewModelScope.launch {
            mailRepo.performMailAction(id, "move-to-tag", tagId)
        }
    }

    fun markImportant() {
        val current = _mailDetails.value ?: return
        val newImportant = !current.important
        _mailDetails.value = current.copy(important = newImportant)
        viewModelScope.launch {
            mailRepo.performMailAction(current.id, "important", newImportant)
        }
    }

    fun blockSender() {
        val id = _mailDetails.value?.id ?: return
        viewModelScope.launch {
            mailRepo.blockSender(id)
        }
    }

    fun reportViolation(violation: String) {
        val id = _mailDetails.value?.id ?: return
        viewModelScope.launch {
            mailRepo.reportViolation(id, violation)
        }
    }
}

data class ComposeDraftState(
    val recipients: String = "",
    val subject: String = "",
    val body: String = "",
    val sender: String = "",
    val attachments: List<Attachment> = emptyList(),
    val draftId: Long? = null,
)

class ComposeViewModel(
    private val mailRepo: MailRepository = MailRepository(),
    private val settingsRepo: SettingsRepository = SettingsRepository(),
) : ViewModel() {

    private val _draft = MutableStateFlow(ComposeDraftState())
    val draft = _draft.asStateFlow()
    private var draftInitialized = false

    fun initializeDraft(recipients: String, subject: String, body: String, sender: String) {
        if (draftInitialized) return
        draftInitialized = true
        _draft.value = ComposeDraftState(recipients, subject, body, sender)
    }

    private val _isLoadingDraft = MutableStateFlow(false)
    val isLoadingDraft = _isLoadingDraft.asStateFlow()
    private val _draftLoadError = MutableStateFlow<String?>(null)
    val draftLoadError = _draftLoadError.asStateFlow()

    fun loadExistingDraft(id: Long, sender: String) {
        if (_isLoadingDraft.value || (draftInitialized && _draft.value.draftId == id)) return
        _isLoadingDraft.value = true
        _draftLoadError.value = null
        viewModelScope.launch {
            try {
                val response = mailRepo.fetchDraftDetails(id)
                val details = response.getMailDetails()
                if (details == null) {
                    _draftLoadError.value =
                        response.message ?: response.error ?: "Не удалось открыть черновик"
                } else {
                    _draft.value =
                        ComposeDraftState(
                            recipients = com.xyecoc.mail.util.CloudflareUtils.cleanText(details.to),
                            subject = details.subject.orEmpty(),
                            body =
                                com.xyecoc.mail.util.CloudflareUtils.htmlToPlainText(
                                    details.message ?: details.snippet,
                                ),
                            sender = sender,
                            attachments = details.getValidAttachments(),
                            draftId = id,
                        )
                    draftInitialized = true
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _draftLoadError.value = e.localizedMessage ?: "Нет связи с сервером"
            } finally {
                _isLoadingDraft.value = false
            }
        }
    }

    fun editDraft(
        recipients: String? = null,
        subject: String? = null,
        body: String? = null,
        sender: String? = null,
    ) {
        _draft.update {
            it.copy(
                recipients = recipients ?: it.recipients,
                subject = subject ?: it.subject,
                body = body ?: it.body,
                sender = sender ?: it.sender,
            )
        }
    }

    fun addAttachment(attachment: Attachment) {
        _draft.update { current ->
            if (
                current.attachments.any {
                    it.fileName == attachment.fileName && it.content == attachment.content
                }
            )
                current
            else current.copy(attachments = current.attachments + attachment)
        }
    }

    fun removeAttachment(index: Int) {
        _draft.update { it.copy(attachments = it.attachments.filterIndexed { i, _ -> i != index }) }
    }

    private val _isSending = MutableStateFlow(false)
    val isSending: StateFlow<Boolean> = _isSending.asStateFlow()

    private val _signature = MutableStateFlow("")
    val signature: StateFlow<String> = _signature.asStateFlow()

    private val _sentAccess = MutableStateFlow<Int?>(null)
    val sentAccess: StateFlow<Int?> = _sentAccess.asStateFlow()

    private val _signatureNew = MutableStateFlow(true)
    private val _signatureReply = MutableStateFlow(true)

    val aliases: StateFlow<List<AliasAddress>> =
        settingsRepo
            .getLocalAliases()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    init {
        viewModelScope.launch {
            try {
                val prof = settingsRepo.getProfile()
                if (!prof.signature.isNullOrBlank()) {
                    _signature.value = prof.signature
                }
                prof.sentAccess?.let { _sentAccess.value = it }
                prof.signatureNew?.let { _signatureNew.value = it }
                prof.signatureReply?.let { _signatureReply.value = it }
                settingsRepo.fetchAddresses()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                // Composing remains available when profile refresh is offline.
            }
        }
    }

    fun send(
        recipients: String,
        subject: String,
        body: String,
        attachments: List<Attachment> = emptyList(),
        isDraft: Boolean = false,
        replyToMailId: Long? = null,
        from: String? = null,
        bodyIsHtml: Boolean = true,
        draftId: Long? = null,
        onSuccess: () -> Unit,
        onError: (String) -> Unit,
    ) {
        if (_isSending.value) return
        if (!isDraft && _sentAccess.value == 0) {
            onError("sent_denied")
            return
        }
        val users = recipients.split(',', ';').map { it.trim() }.filter { it.isNotBlank() }
        if (!isDraft && users.isEmpty()) {
            onError("Укажите получателя")
            return
        }
        val shouldAppendSignature =
            if (replyToMailId != null) _signatureReply.value else _signatureNew.value
        val message =
            if (bodyIsHtml) body else com.xyecoc.mail.util.MailPresentation.plainTextHtml(body)
        val fullBody =
            if (
                !isDraft &&
                    shouldAppendSignature &&
                    _signature.value.isNotBlank() &&
                    !message.contains(_signature.value)
            ) {
                "$message<br><br>${_signature.value}"
            } else {
                message
            }

        _isSending.value = true
        viewModelScope.launch {
            try {
                val resp =
                    mailRepo.sendMail(
                        recipients = users,
                        subject = subject,
                        messageHtml = fullBody,
                        attachments = attachments,
                        isDraft = isDraft,
                        draftId = draftId,
                        replyToMailId = replyToMailId,
                        from = from?.takeIf { it.isNotBlank() },
                    )
                if (resp.isSuccess()) {
                    onSuccess()
                } else {
                    onError(resp.message ?: "Ошибка при отправке письма")
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                onError(e.localizedMessage ?: "Ошибка при отправке письма")
            } finally {
                _isSending.value = false
            }
        }
    }
}

class SettingsViewModel(
    private val settingsRepo: SettingsRepository = SettingsRepository(),
    private val authRepo: AuthRepository = AuthRepository(),
) : ViewModel() {

    private val _profileName = MutableStateFlow("")
    val profileName: StateFlow<String> = _profileName.asStateFlow()

    private val _signature = MutableStateFlow("")
    val signature: StateFlow<String> = _signature.asStateFlow()

    private val _securityInfo = MutableStateFlow(SecurityInfo())
    val securityInfo: StateFlow<SecurityInfo> = _securityInfo.asStateFlow()
    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()
    private val settingsLoadMutex = kotlinx.coroutines.sync.Mutex()

    val aliases: StateFlow<List<AliasAddress>> =
        settingsRepo
            .getLocalAliases()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val filters: StateFlow<List<FilterItem>> =
        settingsRepo
            .getLocalFilters()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val folders: StateFlow<List<Folder>> =
        settingsRepo
            .getLocalFolders()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val tags: StateFlow<List<Tag>> =
        settingsRepo
            .getLocalTags()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    private val _qrData = MutableStateFlow<TwoFactorQrData?>(null)
    val qrData: StateFlow<TwoFactorQrData?> = _qrData.asStateFlow()

    init {
        loadAll()
    }

    fun clearStatusMessage() {
        _statusMessage.value = null
    }

    fun showFeedback(msg: String) {
        _statusMessage.value = msg
    }

    fun loadAll() {
        viewModelScope.launch {
            settingsLoadMutex.withLock {
                _isLoading.value = true
                try {
                    val results =
                        kotlinx.coroutines.coroutineScope {
                            val profile = async {
                                fetchSettingsSection { settingsRepo.getProfile() }
                            }
                            val security = async {
                                fetchSettingsSection { settingsRepo.getSecurityInfo() }
                            }
                            val foldersTags = async {
                                fetchSettingsSection { settingsRepo.fetchFoldersAndTags() }
                            }
                            val filters = async {
                                fetchSettingsSection { settingsRepo.fetchFilters() }
                            }
                            val addresses = async {
                                fetchSettingsSection { settingsRepo.fetchAddresses() }
                            }
                            listOf(
                                profile.await(),
                                security.await(),
                                foldersTags.await(),
                                filters.await(),
                                addresses.await(),
                            )
                        }
                    val profile = results[0] as? ApiResponse<*>
                    if (
                        profile?.isSuccess() == true &&
                            (!profile.email.isNullOrBlank() || profile.firstName != null)
                    ) {
                        val first = profile.firstName?.takeIf { it != "null" }.orEmpty()
                        val last = profile.lastName?.takeIf { it != "null" && it != "." }.orEmpty()
                        _profileName.value = "$first $last".trim()
                        _signature.value = profile.signature.orEmpty()
                    }
                    val security = results[1] as? ApiResponse<*>
                    if (security?.isSuccess() == true) {
                        _securityInfo.value =
                            SecurityInfo(
                                twoFactor = security.isTwoFactorEnabled(),
                                reserveEmail = security.reserveEmail,
                                deletedAt = security.deletedAt,
                            )
                    }
                    if (
                        results.none { (it as? ApiResponse<*>)?.isSuccess() == true } &&
                            _statusMessage.value == null
                    ) {
                        _statusMessage.value =
                            "Не удалось загрузить настройки. Проверьте соединение и повторите попытку."
                    }
                } finally {
                    _isLoading.value = false
                }
            }
        }
    }

    fun refreshSecurity() {
        viewModelScope.launch {
            _isLoading.value = true
            try {
                val response = settingsRepo.getSecurityInfo()
                if (response.isSuccess()) {
                    _securityInfo.value =
                        SecurityInfo(
                            twoFactor = response.isTwoFactorEnabled(),
                            reserveEmail = response.reserveEmail,
                            deletedAt = response.deletedAt,
                        )
                } else {
                    _statusMessage.value =
                        com.xyecoc.mail.data.api.ApiService.translateError(
                            response.message,
                            "Не удалось обновить данные безопасности",
                        )
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _statusMessage.value =
                    e.localizedMessage ?: "Не удалось обновить данные безопасности"
            } finally {
                _isLoading.value = false
            }
        }
    }

    private suspend fun fetchSettingsSection(
        request: suspend () -> ApiResponse<*>,
    ): ApiResponse<*>? =
        try {
            request()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }

    fun saveProfile(firstName: String, lastName: String, signature: String) {
        viewModelScope.launch {
            val resp =
                settingsRepo.updateProfile(
                    firstName,
                    lastName,
                    signature,
                    replySig = true,
                    newSig = true,
                )
            if (resp.isSuccess()) {
                _statusMessage.value = "Профиль и подпись успешно сохранены"
                loadAll()
            } else {
                _statusMessage.value =
                    com.xyecoc.mail.data.api.ApiService.translateError(
                        resp.message,
                        "Ошибка сохранения профиля",
                    )
            }
        }
    }

    fun updatePassword(oldPass: String, newPass: String, code2fa: String?) {
        viewModelScope.launch {
            val resp = settingsRepo.updatePassword(oldPass, newPass, code2fa)
            _statusMessage.value =
                if (resp.isSuccess()) "Пароль успешно изменён"
                else
                    com.xyecoc.mail.data.api.ApiService.translateError(
                        resp.message,
                        "Ошибка смены пароля",
                    )
            if (resp.isSuccess()) refreshSecurity()
        }
    }

    fun generate2faQr(password: String) {
        viewModelScope.launch {
            val resp = settingsRepo.generate2faQr(password)
            val qr = resp.getTwoFactorQrData()
            _qrData.value = qr
            if (qr != null) {
                _statusMessage.value = "Ключ 2FA сгенерирован"
            } else {
                _statusMessage.value =
                    if (resp.isSuccess()) "Сервер не вернул ключ 2FA. Запросите новый QR-код."
                    else
                        com.xyecoc.mail.data.api.ApiService.translateError(
                            resp.message,
                            "Не удалось получить ключ 2FA. Проверьте пароль и повторите.",
                        )
            }
        }
    }

    fun update2fa(password: String, currentCode: String) {
        viewModelScope.launch {
            val email = runCatching { XyecocApp.instance.securePrefs.getEmail() }.getOrNull() ?: ""
            // Call check2fa with removeAuth=false just to verify the code
            val resp = settingsRepo.check2fa(email, password, currentCode, removeAuth = false)
            if (resp.isSuccess()) {
                generate2faQr(password)
            } else {
                _statusMessage.value =
                    com.xyecoc.mail.data.api.ApiService.translateError(
                        resp.message,
                        "Неверный код 2FA",
                    )
            }
        }
    }

    fun enable2fa(password: String, secret: String, code: String) {
        viewModelScope.launch {
            val email = runCatching { XyecocApp.instance.securePrefs.getEmail() }.getOrNull() ?: ""
            val resp = settingsRepo.verifyAndEnable2fa(email, password, secret, code)
            if (resp.isSuccess()) {
                _statusMessage.value = "Двухфакторная аутентификация успешно подключена!"
                _qrData.value = null
                loadAll()
            } else {
                _statusMessage.value =
                    com.xyecoc.mail.data.api.ApiService.translateError(
                        resp.message,
                        "Неверный код 2FA",
                    )
            }
        }
    }

    fun disable2fa(password: String, code: String) {
        viewModelScope.launch {
            val email = runCatching { XyecocApp.instance.securePrefs.getEmail() }.getOrNull() ?: ""
            val resp = settingsRepo.check2fa(email, password, code, removeAuth = true)
            if (resp.isSuccess()) {
                _statusMessage.value = "Двухфакторная аутентификация отключена!"
                loadAll()
            } else {
                _statusMessage.value =
                    com.xyecoc.mail.data.api.ApiService.translateError(
                        resp.message,
                        "Неверный код 2FA",
                    )
            }
        }
    }

    fun setReserveEmail(password: String, email: String) {
        viewModelScope.launch {
            val resp = settingsRepo.setReserveEmail(password, email)
            if (resp.isSuccess()) {
                _statusMessage.value = "Резервный email $email успешно сохранен"
                loadAll()
            } else {
                _statusMessage.value =
                    com.xyecoc.mail.data.api.ApiService.translateError(
                        resp.message,
                        "Ошибка сохранения email",
                    )
            }
        }
    }

    fun deleteOrCancelAccount(password: String) {
        viewModelScope.launch {
            val resp = settingsRepo.deleteOrCancelAccount(password)
            if (resp.isSuccess()) {
                _statusMessage.value = "Статус аккаунта успешно обновлен"
                loadAll()
            } else {
                _statusMessage.value =
                    com.xyecoc.mail.data.api.ApiService.translateError(
                        resp.message,
                        "Ошибка изменения статуса",
                    )
            }
        }
    }

    fun createFolder(name: String) {
        viewModelScope.launch {
            val resp = settingsRepo.createFolder(name)
            _statusMessage.value =
                if (resp.isSuccess()) {
                    "Папка \"$name\" успешно создана"
                } else {
                    com.xyecoc.mail.data.api.ApiService.translateError(
                        resp.message ?: resp.error,
                        "Ошибка создания папки",
                    )
                }
        }
    }

    fun editFolder(id: Long, name: String, from: String, contains: String) {
        viewModelScope.launch {
            val resp = settingsRepo.editFolder(id, name, from, contains)
            _statusMessage.value =
                if (resp.isSuccess()) {
                    "Папка \"$name\" обновлена"
                } else {
                    com.xyecoc.mail.data.api.ApiService.translateError(
                        resp.message ?: resp.error,
                        "Ошибка обновления папки",
                    )
                }
        }
    }

    fun deleteFolder(id: Long) {
        viewModelScope.launch {
            val resp = settingsRepo.deleteFolder(id)
            _statusMessage.value =
                if (resp.isSuccess()) {
                    "Папка удалена"
                } else {
                    com.xyecoc.mail.data.api.ApiService.translateError(
                        resp.message ?: resp.error,
                        "Ошибка удаления папки",
                    )
                }
        }
    }

    fun createTag(name: String, color: String) {
        viewModelScope.launch {
            val resp = settingsRepo.createTag(name, color)
            _statusMessage.value =
                if (resp.isSuccess()) {
                    "Тег \"$name\" успешно создан"
                } else {
                    com.xyecoc.mail.data.api.ApiService.translateError(
                        resp.message ?: resp.error,
                        "Ошибка создания тега",
                    )
                }
        }
    }

    fun editTag(id: Long, name: String, color: String, from: String, contains: String) {
        viewModelScope.launch {
            val resp = settingsRepo.editTag(id, name, color, from, contains)
            _statusMessage.value =
                if (resp.isSuccess()) {
                    "Тег \"$name\" обновлен"
                } else {
                    com.xyecoc.mail.data.api.ApiService.translateError(
                        resp.message ?: resp.error,
                        "Ошибка обновления тега",
                    )
                }
        }
    }

    fun deleteTag(id: Long) {
        viewModelScope.launch {
            val resp = settingsRepo.deleteTag(id)
            _statusMessage.value =
                if (resp.isSuccess()) {
                    "Тег удален"
                } else {
                    com.xyecoc.mail.data.api.ApiService.translateError(
                        resp.message ?: resp.error,
                        "Ошибка удаления тега",
                    )
                }
        }
    }

    fun createFilter(from: String, contains: String, folderId: Long?, action: String) {
        viewModelScope.launch {
            val resp = settingsRepo.createFilter(from, contains, folderId, action)
            _statusMessage.value =
                if (resp.isSuccess()) {
                    "Правило фильтрации успешно добавлено"
                } else {
                    com.xyecoc.mail.data.api.ApiService.translateError(
                        resp.message ?: resp.error,
                        "Ошибка добавления правила",
                    )
                }
        }
    }

    fun deleteFilter(id: Long) {
        viewModelScope.launch {
            val resp = settingsRepo.deleteFilter(id)
            _statusMessage.value =
                if (resp.isSuccess()) {
                    "Правило фильтрации удалено"
                } else {
                    com.xyecoc.mail.data.api.ApiService.translateError(
                        resp.message ?: resp.error,
                        "Ошибка удаления правила",
                    )
                }
        }
    }

    fun createAlias(email: String) {
        viewModelScope.launch {
            val resp = settingsRepo.createAlias(email)
            _statusMessage.value =
                if (resp.isSuccess()) {
                    "Алиас \"$email\" успешно добавлен"
                } else {
                    com.xyecoc.mail.data.api.ApiService.translateError(
                        resp.message ?: resp.error,
                        "Ошибка добавления алиаса",
                    )
                }
        }
    }

    fun deleteAlias(id: Long) {
        viewModelScope.launch {
            val resp = settingsRepo.deleteAlias(id)
            _statusMessage.value =
                if (resp.isSuccess()) {
                    "Алиас удален"
                } else {
                    com.xyecoc.mail.data.api.ApiService.translateError(
                        resp.message ?: resp.error,
                        "Ошибка удаления алиаса",
                    )
                }
        }
    }

    fun logout(onLoggedOut: () -> Unit) {
        viewModelScope.launch {
            authRepo.logout()
            onLoggedOut()
        }
    }
}

class SupportViewModel(private val supportRepo: SupportRepository = SupportRepository()) :
    ViewModel() {
    val feedbacks =
        supportRepo
            .getLocalFeedbacks()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    private val _isSending = MutableStateFlow(false)
    val isSending = _isSending.asStateFlow()
    private val _isLoading = MutableStateFlow(false)
    val isLoading = _isLoading.asStateFlow()
    private val _loadError = MutableStateFlow<String?>(null)
    val loadError = _loadError.asStateFlow()
    private var refreshJob: kotlinx.coroutines.Job? = null

    init {
        refresh()
    }

    fun refresh() {
        if (refreshJob?.isActive == true) return
        refreshJob = viewModelScope.launch {
            _isLoading.value = true
            _loadError.value = null
            try {
                val response = supportRepo.fetchQuestions()
                if (!response.isSuccess())
                    _loadError.value =
                        response.message ?: response.error ?: "Не удалось загрузить обращения"
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _loadError.value = e.localizedMessage ?: "Нет связи с сервером"
            } finally {
                _isLoading.value = false
            }
        }
    }

    fun createTicket(
        type: String,
        subject: String,
        message: String,
        onSuccess: () -> Unit,
        onError: (String) -> Unit,
    ) {
        if (_isSending.value) return
        _isSending.value = true
        viewModelScope.launch {
            try {
                val response = supportRepo.createTicket(type, subject, message)
                if (response.isSuccess()) onSuccess()
                else onError(response.message ?: response.error ?: "Не удалось отправить обращение")
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                onError(e.localizedMessage ?: "Нет связи с сервером")
            } finally {
                _isSending.value = false
            }
        }
    }

    fun deleteTicket(id: Long) {
        viewModelScope.launch { supportRepo.feedbackAction(id, "delete") }
    }
}
