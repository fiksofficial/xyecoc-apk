package com.xyecoc.mail.ui.viewmodel

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.xyecoc.mail.XyecocApp
import com.xyecoc.mail.data.api.ApiService
import com.xyecoc.mail.data.local.AppDatabase
import com.xyecoc.mail.data.model.*
import com.xyecoc.mail.data.repository.*
import com.xyecoc.mail.util.MailIntentHandler
import com.xyecoc.mail.util.RemoteConfigManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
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
            try {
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
                                    ApiService.translateError(resp.message, "Ошибка входа"),
                                )
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.value = AuthUiState.Error(e.localizedMessage ?: "Ошибка входа")
            }
        }
    }

    fun register(email: String, pass: String) {
        if (_uiState.value is AuthUiState.Loading) return
        _uiState.value = AuthUiState.Loading
        val localPart = email.substringBefore("@").trim()
        val fullEmail = "$localPart@xyecoc.com"
        viewModelScope.launch {
            try {
                val checkResp = authRepo.checkMailbox(localPart)
                if (!checkResp.isSuccess()) {
                    _uiState.value =
                        AuthUiState.Error(
                            ApiService.translateError(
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
                            ApiService.translateError(
                                regResp.message ?: regResp.error,
                                "Ошибка регистрации",
                            ),
                        )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.value = AuthUiState.Error(e.localizedMessage ?: "Ошибка регистрации")
            }
        }
    }

    fun verify2fa(email: String, pass: String, code: String) {
        if (_uiState.value is AuthUiState.Loading) return
        _uiState.value = AuthUiState.Loading
        viewModelScope.launch {
            try {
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
                                ApiService.translateError(
                                    loginResponse.message,
                                    "Не удалось завершить вход",
                                ),
                            )
                        }
                } else {
                    _uiState.value =
                        AuthUiState.Error(
                            ApiService.translateError(resp.message, "Неверный код 2FA"),
                        )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.value = AuthUiState.Error(e.localizedMessage ?: "Неверный код 2FA")
            }
        }
    }

    fun forgotPassword(email: String, useReserveEmail: Boolean, contactSupport: Boolean) {
        if (_uiState.value is AuthUiState.Loading) return
        _uiState.value = AuthUiState.Loading
        viewModelScope.launch {
            try {
                val resp = authRepo.forgotPassword(email, useReserveEmail, contactSupport)
                if (resp.isSuccess()) {
                    _uiState.value = AuthUiState.MessageSent
                } else {
                    _uiState.value =
                        AuthUiState.Error(
                            ApiService.translateError(resp.message, "Ошибка отправки запроса"),
                        )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.value = AuthUiState.Error(e.localizedMessage ?: "Ошибка отправки запроса")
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
                            it.fromEmail.contains(query, ignoreCase = true) ||
                            it.to.contains(query, ignoreCase = true) ||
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
    private val receivedIds = mutableSetOf<Long>()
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
                    if (update.isSuccess() || update.mails != null || update.tags != null) {
                        try {
                            mailRepo.applySocketUpdate(update)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            // A single failed update must not stop the live subscription.
                        }
                    }
                }
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
            }
        }

        // Периодическое фоновое обновление раз в 30 секунд при открытом экране
        viewModelScope.launch {
            while (isActive) {
                delay(30000L)
                try {
                    mailRepo.pollFolderWithNotifications(
                        folder = _currentFolder.value,
                        searchText = _searchQuery.value.ifBlank { null },
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {}
            }
        }

        viewModelScope.launch {
            folders.collect { folderList ->
                val current = _currentFolder.value
                val isSystem = current in MailRepository.SYSTEM_FOLDERS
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
        receivedIds.clear()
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
                val more = canLoadMore(response, 1, folder, query)
                if (generation == refreshGeneration) _hasMore.value = more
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

    private suspend fun canLoadMore(
        response: ApiResponse<Any>, page: Int, folder: String, query: String?,
    ): Boolean {
        val batch = response.mails ?: return false
        if (!receivedIds.addAll(batch.map { it.id })) return false
        val total = runCatching {
            val value = response.total ?: return@runCatching null
            if (value.isJsonObject) value.asJsonObject.get("count")?.asLong else value.asLong
        }
            .getOrNull()
        if (total != null) {
            val cached = if (query == null) mails.value.count { it.folder == folder } else 0
            return maxOf(receivedIds.size, cached).toLong() < total
        }
        if (batch.size < com.xyecoc.mail.util.RemoteConfigManager.inboxPageSize) return false
        // Keep a manual retry available if the extra request failed.
        val nextIds = mailRepo.nextPageIds(folder, query, page + 1) ?: return true
        return nextIds.any { it !in receivedIds }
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
                    val more = canLoadMore(response, nextPage, folder, query)
                    if (generation != refreshGeneration) return@launch
                    _hasMore.value = more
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
        val folder = currentFolder.value
        viewModelScope.launch {
            mailRepo.batchDeleteMails(mailIds, folder = folder)
        }
    }

    fun setRead(mailIds: List<Long>, read: Boolean) {
        val folder = currentFolder.value
        viewModelScope.launch {
            for (id in mailIds.distinct()) {
                mailRepo.performMailAction(id, "read", read, folder = folder)
            }
        }
    }

    fun markAllRead() {
        val folder = currentFolder.value
        viewModelScope.launch {
            // Room publishes the local change. An immediate refresh can read the
            // old state while the action is still waiting in the offline queue.
            mailRepo.markAllRead(folder)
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

    fun observeTag(mailId: Long) = db?.mailDao()?.observeMailTag(mailId) ?: flowOf(null)

    private val _htmlContent = MutableStateFlow<String>("")
    val htmlContent: StateFlow<String> = _htmlContent.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()
    private val _loadError = MutableStateFlow<String?>(null)
    val loadError: StateFlow<String?> = _loadError.asStateFlow()

    val folders: StateFlow<List<Folder>> =
        (db?.folderDao()?.getAllFolders() ?: mailRepo.getLocalFolders())
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val tags: StateFlow<List<Tag>> =
        (db?.tagDao()?.getAllTags() ?: mailRepo.getLocalTags())
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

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

    private val _actionRunning = MutableStateFlow(false)
    val actionRunning = _actionRunning.asStateFlow()
    private val messages = kotlinx.coroutines.channels.Channel<String>(kotlinx.coroutines.channels.Channel.BUFFERED)
    val actionMessages = messages.receiveAsFlow()

    private fun runMailAction(
        success: String,
        failure: String,
        perform: suspend (Long) -> ApiResponse<Any>,
    ) {
        val id = _mailDetails.value?.id ?: return
        if (_actionRunning.value) return
        _actionRunning.value = true
        viewModelScope.launch {
            try {
                val response = perform(id)
                val message = when {
                    !response.isSuccess() -> ApiService.translateError(response.error ?: response.message, failure)
                    response.message == MailRepository.QUEUED_OFFLINE -> "Нет сети. Действие выполнится после подключения"
                    else -> success
                }
                if (_mailDetails.value?.id == id) messages.send(message)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                messages.send(failure)
            } finally {
                _actionRunning.value = false
            }
        }
    }

    fun moveToFolder(folderId: Long) =
        runMailAction("Письмо перемещено", "Не удалось переместить письмо") { id ->
            mailRepo.performMailAction(id, "move-to-folder", folderId)
        }

    fun moveToTag(tagId: Long) =
        runMailAction("Тег добавлен", "Не удалось добавить тег") { id ->
            // Finish the short local transaction if the reader is closed right away.
            withContext(kotlinx.coroutines.NonCancellable) {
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

    fun blockSender() =
        runMailAction("Отправитель заблокирован", "Не удалось заблокировать отправителя") { id ->
            mailRepo.blockSender(id)
        }

    fun reportViolation(violation: String) =
        runMailAction("Жалоба отправлена", "Не удалось отправить жалобу") { id ->
            mailRepo.reportViolation(id, violation)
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
    var savedDraft: ComposeDraftState? = null
        private set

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
                    savedDraft = _draft.value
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

    private val _importing = MutableStateFlow(false)
    val importing = _importing.asStateFlow()
    private val _attachmentError = MutableStateFlow<String?>(null)
    val attachmentError = _attachmentError.asStateFlow()

    fun clearAttachmentError() {
        _attachmentError.value = null
    }

    // Share intents and the file picker use the same limits. Read sequentially
    // to keep peak memory down and keep the operation alive across rotations.
    fun importAttachments(uris: List<Uri>) {
        if (uris.isEmpty() || _importing.value || _isSending.value) return
        if (!RemoteConfigManager.attachmentsEnabled) {
            _attachmentError.value = "Добавление вложений отключено"
            return
        }
        val limit = RemoteConfigManager.maxAttachmentCount
        _importing.value = true
        _attachmentError.value = null
        viewModelScope.launch {
            var failed = 0
            try {
                for (uri in uris.distinct()) {
                    if (_draft.value.attachments.size >= limit) {
                        _attachmentError.value = "Часть файлов не добавлена. Лимит вложений — $limit"
                        break
                    }
                    val file = withContext(Dispatchers.IO) {
                        MailIntentHandler.loadAttachmentFromUri(XyecocApp.instance, uri)
                    }
                    if (file == null) failed++ else addAttachment(file)
                }
                if (failed > 0 && _attachmentError.value == null) {
                    _attachmentError.value = "Не удалось добавить файлов: $failed. Проверьте доступ и размер (до ${RemoteConfigManager.maxAttachmentSizeMb} МБ)."
                }
            } finally {
                _importing.value = false
            }
        }
    }

    private val _isSending = MutableStateFlow(false)
    val isSending: StateFlow<Boolean> = _isSending.asStateFlow()

    private val _signature = MutableStateFlow("")
    val signature: StateFlow<String> = _signature.asStateFlow()

    private val _sentAccess = MutableStateFlow<Int?>(null)
    val sentAccess: StateFlow<Int?> = _sentAccess.asStateFlow()

    private val _signatureNew = MutableStateFlow(true)
    private val _signatureReply = MutableStateFlow(true)

    init {
        viewModelScope.launch {
            try {
                val prof = settingsRepo.getProfile()
                if (!prof.signature.isNullOrBlank()) _signature.value = prof.signature
                prof.sentAccess?.let { _sentAccess.value = it }
                prof.signatureNew?.let { _signatureNew.value = it }
                prof.signatureReply?.let { _signatureReply.value = it }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Composing remains available when the profile is offline.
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
        if (_isSending.value || _importing.value) return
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

    private fun runSettingsAction(
        successMessage: String,
        fallbackError: String,
        useErrorField: Boolean = true,
        onSuccess: (() -> Unit)? = null,
        block: suspend () -> ApiResponse<Any>,
    ) {
        viewModelScope.launch {
            try {
                val resp = block()
                if (resp.isSuccess()) {
                    _statusMessage.value = successMessage
                    onSuccess?.invoke()
                } else {
                    val raw = if (useErrorField) resp.message ?: resp.error else resp.message
                    _statusMessage.value = ApiService.translateError(raw, fallbackError)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _statusMessage.value = e.localizedMessage ?: fallbackError
            }
        }
    }

    fun saveProfile(firstName: String, lastName: String, signature: String) {
        runSettingsAction(
            successMessage = "Профиль и подпись успешно сохранены",
            fallbackError = "Ошибка сохранения профиля",
            useErrorField = false,
            onSuccess = ::loadAll,
        ) {
            settingsRepo.updateProfile(
                firstName,
                lastName,
                signature,
                replySig = true,
                newSig = true,
            )
        }
    }

    fun updatePassword(oldPass: String, newPass: String, code2fa: String?) {
        runSettingsAction(
            successMessage = "Пароль успешно изменён",
            fallbackError = "Ошибка смены пароля",
            useErrorField = false,
            onSuccess = ::refreshSecurity,
        ) {
            settingsRepo.updatePassword(oldPass, newPass, code2fa)
        }
    }

    fun generate2faQr(password: String) {
        viewModelScope.launch {
            try {
                val resp = settingsRepo.generate2faQr(password)
                val qr = resp.getTwoFactorQrData()
                _qrData.value = qr
                if (qr != null) {
                    _statusMessage.value = "Ключ 2FA сгенерирован"
                } else {
                    _statusMessage.value =
                        if (resp.isSuccess()) "Сервер не вернул ключ 2FA. Запросите новый QR-код."
                        else
                            ApiService.translateError(
                                resp.message,
                                "Не удалось получить ключ 2FA. Проверьте пароль и повторите.",
                            )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _statusMessage.value =
                    e.localizedMessage ?: "Не удалось получить ключ 2FA. Проверьте пароль и повторите."
            }
        }
    }

    fun update2fa(password: String, currentCode: String) {
        viewModelScope.launch {
            try {
                val email = runCatching { XyecocApp.instance.securePrefs.getEmail() }.getOrNull() ?: ""
                // Call check2fa with removeAuth=false just to verify the code
                val resp = settingsRepo.check2fa(email, password, currentCode, removeAuth = false)
                if (resp.isSuccess()) {
                    generate2faQr(password)
                } else {
                    _statusMessage.value = ApiService.translateError(resp.message, "Неверный код 2FA")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _statusMessage.value = e.localizedMessage ?: "Неверный код 2FA"
            }
        }
    }

    fun enable2fa(password: String, secret: String, code: String) {
        runSettingsAction(
            successMessage = "Двухфакторная аутентификация успешно подключена!",
            fallbackError = "Неверный код 2FA",
            useErrorField = false,
            onSuccess = {
                _qrData.value = null
                loadAll()
            },
        ) {
            val email = runCatching { XyecocApp.instance.securePrefs.getEmail() }.getOrNull() ?: ""
            settingsRepo.verifyAndEnable2fa(email, password, secret, code)
        }
    }

    fun disable2fa(password: String, code: String) {
        runSettingsAction(
            successMessage = "Двухфакторная аутентификация отключена!",
            fallbackError = "Неверный код 2FA",
            useErrorField = false,
            onSuccess = ::loadAll,
        ) {
            val email = runCatching { XyecocApp.instance.securePrefs.getEmail() }.getOrNull() ?: ""
            settingsRepo.check2fa(email, password, code, removeAuth = true)
        }
    }

    fun setReserveEmail(password: String, email: String) {
        runSettingsAction(
            successMessage = "Резервный email $email успешно сохранен",
            fallbackError = "Ошибка сохранения email",
            useErrorField = false,
            onSuccess = ::loadAll,
        ) {
            settingsRepo.setReserveEmail(password, email)
        }
    }

    fun deleteOrCancelAccount(password: String) {
        runSettingsAction(
            successMessage = "Статус аккаунта успешно обновлен",
            fallbackError = "Ошибка изменения статуса",
            useErrorField = false,
            onSuccess = ::loadAll,
        ) {
            settingsRepo.deleteOrCancelAccount(password)
        }
    }

    fun createFolder(name: String) {
        runSettingsAction(
            successMessage = "Папка \"$name\" успешно создана",
            fallbackError = "Ошибка создания папки",
        ) {
            settingsRepo.createFolder(name)
        }
    }

    fun editFolder(id: Long, name: String, from: String, contains: String) {
        runSettingsAction(
            successMessage = "Папка \"$name\" обновлена",
            fallbackError = "Ошибка обновления папки",
        ) {
            settingsRepo.editFolder(id, name, from, contains)
        }
    }

    fun deleteFolder(id: Long) {
        runSettingsAction(
            successMessage = "Папка удалена",
            fallbackError = "Ошибка удаления папки",
        ) {
            settingsRepo.deleteFolder(id)
        }
    }

    fun createTag(name: String, color: String) {
        runSettingsAction(
            successMessage = "Тег \"$name\" успешно создан",
            fallbackError = "Ошибка создания тега",
        ) {
            settingsRepo.createTag(name, color)
        }
    }

    fun editTag(id: Long, name: String, color: String, from: String, contains: String) {
        runSettingsAction(
            successMessage = "Тег \"$name\" обновлен",
            fallbackError = "Ошибка обновления тега",
        ) {
            settingsRepo.editTag(id, name, color, from, contains)
        }
    }

    fun deleteTag(id: Long) {
        runSettingsAction(
            successMessage = "Тег удален",
            fallbackError = "Ошибка удаления тега",
        ) {
            settingsRepo.deleteTag(id)
        }
    }

    fun createFilter(from: String, contains: String, folderId: Long?, action: String) {
        runSettingsAction(
            successMessage = "Правило фильтрации успешно добавлено",
            fallbackError = "Ошибка добавления правила",
        ) {
            settingsRepo.createFilter(from, contains, folderId, action)
        }
    }

    fun deleteFilter(id: Long) {
        runSettingsAction(
            successMessage = "Правило фильтрации удалено",
            fallbackError = "Ошибка удаления правила",
        ) {
            settingsRepo.deleteFilter(id)
        }
    }

    fun createAlias(email: String) {
        runSettingsAction(
            successMessage = "Алиас \"$email\" успешно добавлен",
            fallbackError = "Ошибка добавления алиаса",
        ) {
            settingsRepo.createAlias(email)
        }
    }

    fun deleteAlias(id: Long) {
        runSettingsAction(
            successMessage = "Алиас удален",
            fallbackError = "Ошибка удаления алиаса",
        ) {
            settingsRepo.deleteAlias(id)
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
