package com.xyecoc.mail.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.xyecoc.mail.XyecocApp
import com.xyecoc.mail.data.local.AppDatabase
import com.xyecoc.mail.data.model.*
import com.xyecoc.mail.data.repository.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.withLock

class AuthViewModel(
    private val authRepo: AuthRepository = AuthRepository()
) : ViewModel() {

    private val _uiState = MutableStateFlow<AuthUiState>(AuthUiState.Idle)
    val uiState: StateFlow<AuthUiState> = _uiState.asStateFlow()

    fun login(email: String, pass: String) {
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
                        _uiState.value = AuthUiState.Error(
                            com.xyecoc.mail.data.api.ApiService.translateError(resp.message, "Ошибка входа")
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
                _uiState.value = AuthUiState.Error(
                    com.xyecoc.mail.data.api.ApiService.translateError(
                        checkResp.message ?: checkResp.error,
                        "Имя ящика недоступно (мин. 10 символов)"
                    )
                )
                return@launch
            }
            val regResp = authRepo.register(localPart, pass)
            if (regResp.isSuccess()) {
                login(fullEmail, pass)
            } else {
                _uiState.value = AuthUiState.Error(
                    com.xyecoc.mail.data.api.ApiService.translateError(
                        regResp.message ?: regResp.error,
                        "Ошибка регистрации"
                    )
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
                _uiState.value = if (loginResponse.isSuccess() && !loginResponse.extractToken().isNullOrBlank()) {
                    AuthUiState.Success
                } else {
                    AuthUiState.Error(
                        com.xyecoc.mail.data.api.ApiService.translateError(loginResponse.message, "Не удалось завершить вход")
                    )
                }
            } else {
                _uiState.value = AuthUiState.Error(
                    com.xyecoc.mail.data.api.ApiService.translateError(resp.message, "Неверный код 2FA")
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
                _uiState.value = AuthUiState.Error(
                    com.xyecoc.mail.data.api.ApiService.translateError(resp.message, "Ошибка отправки запроса")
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
    private val mailRepo: MailRepository = MailRepository()
) : ViewModel() {

    private val _currentFolder = MutableStateFlow("inbox")
    val currentFolder: StateFlow<String> = _currentFolder.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    val mails: StateFlow<List<MailItem>> = combine(_currentFolder, _searchQuery) { folder, query ->
        Pair(folder, query)
    }.flatMapLatest { (folder, query) ->
        mailRepo.getLocalMails(folder).map { list ->
            if (query.isBlank()) list
            else list.filter {
                it.getDisplayName().contains(query, ignoreCase = true) ||
                it.getDisplaySubject().contains(query, ignoreCase = true) ||
                (it.snippet != null && it.snippet.contains(query, ignoreCase = true))
            }
        }
    }.stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    val folders: StateFlow<List<Folder>> = mailRepo.getLocalFolders()
        .stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    val tags: StateFlow<List<Tag>> = mailRepo.getLocalTags()
        .stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    init {
        refresh()
        val token = try { XyecocApp.instance.securePrefs.getToken() } catch (_: Throwable) { null }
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
                    searchText = _searchQuery.value.ifBlank { null }
                )
            }
        }

        viewModelScope.launch {
            folders.collect { folderList ->
                val current = _currentFolder.value
                val isSystem = listOf("inbox", "sent", "important", "draft", "spam", "trash").contains(current)
                if (!isSystem && !current.startsWith("tag:") && folderList.isNotEmpty()) {
                    if (folderList.none { it.name == current }) {
                        _currentFolder.value = "inbox"
                        refresh()
                    }
                }
            }
        }
    }

    private var refreshJob: kotlinx.coroutines.Job? = null
    private var refreshGeneration: Long = 0L

    fun selectFolder(folder: String) {
        if (_currentFolder.value == folder) return
        refreshJob?.cancel()
        _currentFolder.value = folder
        refresh()
    }

    fun onSearchQueryChanged(query: String) {
        _searchQuery.value = query
        refresh()
    }

    fun refresh() {
        refreshJob?.cancel()
        val generation = ++refreshGeneration
        refreshJob = viewModelScope.launch {
            _isRefreshing.value = true
            try {
                mailRepo.fetchMails(folder = _currentFolder.value, searchText = _searchQuery.value.ifBlank { null })
            } catch (_: kotlinx.coroutines.CancellationException) {
                // Expected cancellation on rapid folder switch or search input
            } finally {
                if (refreshGeneration == generation) {
                    _isRefreshing.value = false
                }
            }
        }
    }

    fun toggleImportant(mail: MailItem) {
        viewModelScope.launch {
            mailRepo.performMailAction(mail.id, "important", !mail.important, folder = _currentFolder.value)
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
    private val db: AppDatabase? = try { XyecocApp.instance.database } catch (_: Throwable) { null },
    private val ioDispatcher: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.IO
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
            (db?.folderDao()?.getAllFolders() ?: mailRepo.getLocalFolders()).collect { _folders.value = it }
        }
        viewModelScope.launch {
            (db?.tagDao()?.getAllTags() ?: mailRepo.getLocalTags()).collect { _tags.value = it }
        }
    }

    fun loadMail(mailId: Long) {
        viewModelScope.launch {
            _isLoading.value = true
            _loadError.value = null

            // 1. Instant Room DB cache-first display
            val cachedMail = withContext(ioDispatcher) {
                db?.mailDao()?.getMailById(mailId) ?: mailRepo.getLocalMailById(mailId)
            }
            if (cachedMail != null) {
                _mailDetails.value = MailDetails(
                    id = cachedMail.id,
                    subject = cachedMail.subject,
                    snippet = cachedMail.snippet,
                    sender = cachedMail.sender,
                    fromName = cachedMail.fromName,
                    fromEmail = cachedMail.fromEmail,
                    to = cachedMail.to,
                    message = cachedMail.message,
                    createdAt = cachedMail.createdAt,
                    read = cachedMail.read,
                    important = cachedMail.important,
                    attachments = emptyList()
                )
                if (!cachedMail.message.isNullOrBlank()) {
                    _htmlContent.value = cachedMail.message
                } else if (cachedMail.snippet.isNotBlank()) {
                    _htmlContent.value = "<p style=\"font-family:sans-serif;font-size:16px;line-height:1.5;\">${cachedMail.snippet}</p>"
                }
                withContext(ioDispatcher) {
                    db?.mailDao()?.updateReadStatus(mailId, true) ?: mailRepo.markMailAsRead(mailId)
                }
            } else {
                _mailDetails.value = null
                _htmlContent.value = ""
            }

            // 2. Fetch fresh details and HTML from network
            try {
                val resp = mailRepo.fetchMailDetails(mailId)
                val details = resp.getMailDetails()
                if (details != null) {
                    _mailDetails.value = details
                    val html = mailRepo.fetchMailBodyHtml(mailId)
                    _htmlContent.value = if (html.isNotBlank()) {
                        html
                    } else if (!details.message.isNullOrBlank()) {
                        details.message
                    } else {
                        "<p style=\"font-family:sans-serif;font-size:16px;line-height:1.5;\">${details.snippet ?: ""}</p>"
                    }
                    withContext(ioDispatcher) {
                        db?.mailDao()?.updateReadStatus(mailId, true) ?: mailRepo.markMailAsRead(mailId)
                    }
                } else {
                    if (_mailDetails.value == null) {
                        _loadError.value = resp.message ?: resp.error ?: "Не удалось загрузить письмо"
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (_mailDetails.value == null) {
                    _loadError.value = e.localizedMessage ?: "Ошибка загрузки письма"
                }
            } finally {
                _isLoading.value = false
            }
        }
    }

    fun deleteCurrentMail(onDeleted: () -> Unit) {
        val id = _mailDetails.value?.id ?: return
        viewModelScope.launch {
            val mailItem = withContext(ioDispatcher) {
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

class ComposeViewModel(
    private val mailRepo: MailRepository = MailRepository(),
    private val settingsRepo: SettingsRepository = SettingsRepository()
) : ViewModel() {

    private val _isSending = MutableStateFlow(false)
    val isSending: StateFlow<Boolean> = _isSending.asStateFlow()

    private val _signature = MutableStateFlow("")
    val signature: StateFlow<String> = _signature.asStateFlow()

    private val _sentAccess = MutableStateFlow<Int?>(null)
    val sentAccess: StateFlow<Int?> = _sentAccess.asStateFlow()

    private val _signatureNew = MutableStateFlow(true)
    private val _signatureReply = MutableStateFlow(true)

    val aliases: StateFlow<List<AliasAddress>> = settingsRepo.getLocalAliases()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    init {
        viewModelScope.launch {
            val prof = settingsRepo.getProfile()
            if (!prof.signature.isNullOrBlank()) {
                _signature.value = prof.signature
            }
            prof.sentAccess?.let { _sentAccess.value = it }
            prof.signatureNew?.let { _signatureNew.value = it }
            prof.signatureReply?.let { _signatureReply.value = it }
            settingsRepo.fetchAddresses()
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
        onSuccess: () -> Unit,
        onError: (String) -> Unit
    ) {
        if (_isSending.value) return
        if (!isDraft && _sentAccess.value == 0) {
            onError("sent_denied")
            return
        }
        val users = recipients.split(",").map { it.trim() }.filter { it.isNotBlank() }
        if (users.isEmpty()) {
            onError("Укажите получателя")
            return
        }
        val shouldAppendSignature = if (replyToMailId != null) _signatureReply.value else _signatureNew.value
        val fullBody = if (!isDraft && shouldAppendSignature && _signature.value.isNotBlank() && !body.contains(_signature.value)) {
            "$body<br><br>${_signature.value}"
        } else {
            body
        }

        _isSending.value = true
        viewModelScope.launch {
            try {
                val resp = mailRepo.sendMail(
                    recipients = users,
                    subject = subject,
                    messageHtml = fullBody,
                    attachments = attachments,
                    isDraft = isDraft,
                    replyToMailId = replyToMailId,
                    from = from?.takeIf { it.isNotBlank() }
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
    private val authRepo: AuthRepository = AuthRepository()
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

    val aliases: StateFlow<List<AliasAddress>> = settingsRepo.getLocalAliases()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val filters: StateFlow<List<FilterItem>> = settingsRepo.getLocalFilters()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val folders: StateFlow<List<Folder>> = settingsRepo.getLocalFolders()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val tags: StateFlow<List<Tag>> = settingsRepo.getLocalTags()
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
                    val results = kotlinx.coroutines.coroutineScope {
                        val profile = async { fetchSettingsSection { settingsRepo.getProfile() } }
                        val security = async { fetchSettingsSection { settingsRepo.getSecurityInfo() } }
                        val foldersTags = async { fetchSettingsSection { settingsRepo.fetchFoldersAndTags() } }
                        val filters = async { fetchSettingsSection { settingsRepo.fetchFilters() } }
                        val addresses = async { fetchSettingsSection { settingsRepo.fetchAddresses() } }
                        listOf(profile.await(), security.await(), foldersTags.await(), filters.await(), addresses.await())
                    }
                    val profile = results[0] as? ApiResponse<*>
                    if (profile?.isSuccess() == true && (!profile.email.isNullOrBlank() || profile.firstName != null)) {
                        val first = profile.firstName?.takeIf { it != "null" }.orEmpty()
                        val last = profile.lastName?.takeIf { it != "null" && it != "." }.orEmpty()
                        _profileName.value = "$first $last".trim()
                        _signature.value = profile.signature.orEmpty()
                    }
                    val security = results[1] as? ApiResponse<*>
                    if (security?.isSuccess() == true) {
                        _securityInfo.value = SecurityInfo(
                            twoFactor = security.isTwoFactorEnabled(),
                            reserveEmail = security.reserveEmail,
                            deletedAt = security.deletedAt
                        )
                    }
                    if (results.none { (it as? ApiResponse<*>)?.isSuccess() == true } && _statusMessage.value == null) {
                        _statusMessage.value = "Не удалось загрузить настройки. Проверьте соединение и повторите попытку."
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
                    _securityInfo.value = SecurityInfo(
                        twoFactor = response.isTwoFactorEnabled(),
                        reserveEmail = response.reserveEmail,
                        deletedAt = response.deletedAt
                    )
                } else {
                    _statusMessage.value = com.xyecoc.mail.data.api.ApiService.translateError(response.message, "Не удалось обновить данные безопасности")
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _statusMessage.value = e.localizedMessage ?: "Не удалось обновить данные безопасности"
            } finally {
                _isLoading.value = false
            }
        }
    }

    private suspend fun fetchSettingsSection(request: suspend () -> ApiResponse<*>): ApiResponse<*>? = try {
        request()
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    fun saveProfile(firstName: String, lastName: String, signature: String) {
        viewModelScope.launch {
            val resp = settingsRepo.updateProfile(firstName, lastName, signature, replySig = true, newSig = true)
            if (resp.isSuccess()) {
                _statusMessage.value = "Профиль и подпись успешно сохранены"
                loadAll()
            } else {
                _statusMessage.value = com.xyecoc.mail.data.api.ApiService.translateError(resp.message, "Ошибка сохранения профиля")
            }
        }
    }

    fun updatePassword(oldPass: String, newPass: String, code2fa: String?) {
        viewModelScope.launch {
            val resp = settingsRepo.updatePassword(oldPass, newPass, code2fa)
            _statusMessage.value = if (resp.isSuccess()) "Пароль успешно изменён" else com.xyecoc.mail.data.api.ApiService.translateError(resp.message, "Ошибка смены пароля")
            if (resp.isSuccess()) refreshSecurity()
        }
    }

    fun generate2faQr(password: String) {
        viewModelScope.launch {
            val resp = settingsRepo.generate2faQr(password)
            val qr = resp.getTwoFactorQrData()
            if (qr != null) {
                _qrData.value = qr
                _statusMessage.value = "Ключ 2FA сгенерирован"
            } else {
                _statusMessage.value = com.xyecoc.mail.data.api.ApiService.translateError(resp.message, "Неверный пароль для 2FA")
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
                _statusMessage.value = com.xyecoc.mail.data.api.ApiService.translateError(resp.message, "Неверный код 2FA")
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
                _statusMessage.value = com.xyecoc.mail.data.api.ApiService.translateError(resp.message, "Неверный код 2FA")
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
                _statusMessage.value = com.xyecoc.mail.data.api.ApiService.translateError(resp.message, "Неверный код 2FA")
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
                _statusMessage.value = com.xyecoc.mail.data.api.ApiService.translateError(resp.message, "Ошибка сохранения email")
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
                _statusMessage.value = com.xyecoc.mail.data.api.ApiService.translateError(resp.message, "Ошибка изменения статуса")
            }
        }
    }

    fun createFolder(name: String) {
        viewModelScope.launch {
            val resp = settingsRepo.createFolder(name)
            _statusMessage.value = if (resp.isSuccess()) {
                "Папка \"$name\" успешно создана"
            } else {
                com.xyecoc.mail.data.api.ApiService.translateError(resp.message ?: resp.error, "Ошибка создания папки")
            }
        }
    }

    fun editFolder(id: Long, name: String, from: String, contains: String) {
        viewModelScope.launch {
            val resp = settingsRepo.editFolder(id, name, from, contains)
            _statusMessage.value = if (resp.isSuccess()) {
                "Папка \"$name\" обновлена"
            } else {
                com.xyecoc.mail.data.api.ApiService.translateError(resp.message ?: resp.error, "Ошибка обновления папки")
            }
        }
    }

    fun deleteFolder(id: Long) {
        viewModelScope.launch {
            val resp = settingsRepo.deleteFolder(id)
            _statusMessage.value = if (resp.isSuccess()) {
                "Папка удалена"
            } else {
                com.xyecoc.mail.data.api.ApiService.translateError(resp.message ?: resp.error, "Ошибка удаления папки")
            }
        }
    }

    fun createTag(name: String, color: String) {
        viewModelScope.launch {
            val resp = settingsRepo.createTag(name, color)
            _statusMessage.value = if (resp.isSuccess()) {
                "Тег \"$name\" успешно создан"
            } else {
                com.xyecoc.mail.data.api.ApiService.translateError(resp.message ?: resp.error, "Ошибка создания тега")
            }
        }
    }

    fun editTag(id: Long, name: String, color: String, from: String, contains: String) {
        viewModelScope.launch {
            val resp = settingsRepo.editTag(id, name, color, from, contains)
            _statusMessage.value = if (resp.isSuccess()) {
                "Тег \"$name\" обновлен"
            } else {
                com.xyecoc.mail.data.api.ApiService.translateError(resp.message ?: resp.error, "Ошибка обновления тега")
            }
        }
    }

    fun deleteTag(id: Long) {
        viewModelScope.launch {
            val resp = settingsRepo.deleteTag(id)
            _statusMessage.value = if (resp.isSuccess()) {
                "Тег удален"
            } else {
                com.xyecoc.mail.data.api.ApiService.translateError(resp.message ?: resp.error, "Ошибка удаления тега")
            }
        }
    }

    fun createFilter(from: String, contains: String, folderId: Long?, action: String) {
        viewModelScope.launch {
            val resp = settingsRepo.createFilter(from, contains, folderId, action)
            _statusMessage.value = if (resp.isSuccess()) {
                "Правило фильтрации успешно добавлено"
            } else {
                com.xyecoc.mail.data.api.ApiService.translateError(resp.message ?: resp.error, "Ошибка добавления правила")
            }
        }
    }

    fun deleteFilter(id: Long) {
        viewModelScope.launch {
            val resp = settingsRepo.deleteFilter(id)
            _statusMessage.value = if (resp.isSuccess()) {
                "Правило фильтрации удалено"
            } else {
                com.xyecoc.mail.data.api.ApiService.translateError(resp.message ?: resp.error, "Ошибка удаления правила")
            }
        }
    }

    fun createAlias(email: String) {
        viewModelScope.launch {
            val resp = settingsRepo.createAlias(email)
            _statusMessage.value = if (resp.isSuccess()) {
                "Алиас \"$email\" успешно добавлен"
            } else {
                com.xyecoc.mail.data.api.ApiService.translateError(resp.message ?: resp.error, "Ошибка добавления алиаса")
            }
        }
    }

    fun deleteAlias(id: Long) {
        viewModelScope.launch {
            val resp = settingsRepo.deleteAlias(id)
            _statusMessage.value = if (resp.isSuccess()) {
                "Алиас удален"
            } else {
                com.xyecoc.mail.data.api.ApiService.translateError(resp.message ?: resp.error, "Ошибка удаления алиаса")
            }
        }
    }

    fun logout(onLoggedOut: () -> Unit) {
        authRepo.logout()
        onLoggedOut()
    }
}

class SupportViewModel(
    private val supportRepo: SupportRepository = SupportRepository()
) : ViewModel() {

    val feedbacks: StateFlow<List<FeedbackItem>> = supportRepo.getLocalFeedbacks()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _isSending = MutableStateFlow(false)
    val isSending: StateFlow<Boolean> = _isSending.asStateFlow()

    init {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            supportRepo.fetchQuestions()
        }
    }

    fun createTicket(type: String, subject: String, message: String, onSuccess: () -> Unit, onError: (String) -> Unit) {
        viewModelScope.launch {
            _isSending.value = true
            val resp = supportRepo.createTicket(type, subject, message)
            _isSending.value = false
            if (resp.isSuccess()) {
                onSuccess()
            } else {
                onError(resp.message ?: "Ошибка создания тикета")
            }
        }
    }

    fun deleteTicket(id: Long) {
        viewModelScope.launch {
            supportRepo.feedbackAction(id, "delete")
        }
    }
}
