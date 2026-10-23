package com.xyecoc.mail.ui.screens.compose

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.xyecoc.mail.XyecocApp
import com.xyecoc.mail.ui.components.*
import com.xyecoc.mail.ui.viewmodel.ComposeViewModel
import com.xyecoc.mail.util.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun ComposeScreen(
    initialTo: String = "",
    initialSubject: String = "",
    initialBody: String = "",
    replyToMailId: Long? = null,
    draftId: Long? = null,
    onNavigateBack: () -> Unit,
    viewModel: ComposeViewModel = viewModel(),
) {
    val draft by viewModel.draft.collectAsStateWithLifecycle()
    val sending by viewModel.isSending.collectAsStateWithLifecycle()
    val loadingDraft by viewModel.isLoadingDraft.collectAsStateWithLifecycle()
    val draftError by viewModel.draftLoadError.collectAsStateWithLifecycle()
    val signature by viewModel.signature.collectAsStateWithLifecycle()
    val aliases by viewModel.aliases.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val primaryEmail = remember { XyecocApp.instance.securePrefs.getEmail().orEmpty() }
    val pending = remember { MailIntentHandler.consumePending() }
    var loadingAttachment by remember { mutableStateOf(false) }
    var senderMenu by remember { mutableStateOf(false) }
    var closeDialog by remember { mutableStateOf(false) }
    var deniedDialog by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val rc = RemoteConfigManager
    val tick by rc.configUpdates.collectAsStateWithLifecycle()
    val dirty =
        draft.recipients.isNotBlank() ||
            draft.subject.isNotBlank() ||
            draft.body.isNotBlank() ||
            draft.attachments.isNotEmpty()
    val close = { if (dirty && !sending) closeDialog = true else if (!sending) onNavigateBack() }
    BackHandler { close() }
    LaunchedEffect(Unit) {
        if (draftId != null) {
            viewModel.loadExistingDraft(draftId, primaryEmail)
            return@LaunchedEffect
        }
        val rawBody = pending?.body?.ifBlank { initialBody } ?: initialBody
        val body =
            if (pending == null && replyToMailId != null) CloudflareUtils.htmlToPlainText(rawBody)
            else CloudflareUtils.cleanText(rawBody)
        viewModel.initializeDraft(
            CloudflareUtils.cleanText(pending?.to?.ifBlank { initialTo } ?: initialTo),
            CloudflareUtils.cleanText(
                pending?.subject?.ifBlank { initialSubject } ?: initialSubject,
            ),
            body,
            primaryEmail,
        )
        if (pending != null) {
            loadingAttachment = true
            try {
                for (uri in pending.attachmentUris) {
                    if (viewModel.draft.value.attachments.size >= rc.maxAttachmentCount) break
                    val attachment =
                        withContext(Dispatchers.IO) {
                            MailIntentHandler.loadAttachmentFromUri(context.applicationContext, uri)
                        }
                    if (attachment != null) viewModel.addAttachment(attachment)
                }
            } finally {
                loadingAttachment = false
            }
        }
    }
    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            if (uri != null)
                scope.launch {
                    if (draft.attachments.size >= rc.maxAttachmentCount) {
                        error = "Можно добавить не более ${rc.maxAttachmentCount} файлов"
                        return@launch
                    }
                    loadingAttachment = true
                    try {
                        val attachment =
                            withContext(Dispatchers.IO) {
                                MailIntentHandler.loadAttachmentFromUri(
                                    context.applicationContext,
                                    uri,
                                )
                            }
                        if (attachment == null)
                            error =
                                "Не удалось прочитать файл. Максимальный размер — ${rc.maxAttachmentSizeMb} МБ"
                        else viewModel.addAttachment(attachment)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        error = "Не удалось прочитать файл"
                    } finally {
                        loadingAttachment = false
                    }
                }
        }
    fun send(isDraft: Boolean) {
        if (loadingDraft || draftError != null) return
        error = null
        val count = draft.recipients.split(',', ';').count { it.isNotBlank() }
        if (!isDraft && count == 0) {
            error = "Укажите адрес получателя"
            return
        }
        if (count > rc.maxRecipientsCount) {
            error = "Максимум получателей: ${rc.maxRecipientsCount}"
            return
        }
        viewModel.send(
            recipients = draft.recipients,
            subject = draft.subject,
            body = draft.body,
            attachments = draft.attachments,
            isDraft = isDraft,
            replyToMailId = replyToMailId,
            from = draft.sender.ifBlank { primaryEmail },
            bodyIsHtml = false,
            draftId = draft.draftId,
            onSuccess = {
                Toast.makeText(
                        context,
                        if (isDraft) "Черновик сохранён" else "Письмо добавлено в очередь отправки",
                        Toast.LENGTH_SHORT,
                    )
                    .show()
                onNavigateBack()
            },
            onError = { if (it.contains("sent_denied", true)) deniedDialog = true else error = it },
        )
    }
    Scaffold(
        modifier = Modifier.imePadding(),
        topBar = {
            AppBackBar(if (replyToMailId != null) "Ваш ответ" else "Новое письмо", close) {
                if (rc.draftsEnabled)
                    TextButton(
                        { send(true) },
                        enabled =
                            dirty &&
                                !sending &&
                                !loadingAttachment &&
                                !loadingDraft &&
                                draftError == null,
                    ) {
                        Text("В черновики")
                    }
            }
        },
        bottomBar = {
            Surface(color = MaterialTheme.colorScheme.background) {
                Row(
                    Modifier.fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 24.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (rc.attachmentsEnabled)
                        FilledTonalIconButton(
                            { picker.launch("*/*") },
                            enabled = !sending && !loadingAttachment,
                            modifier = Modifier.size(56.dp),
                            shape = RoundedCornerShape(18.dp),
                        ) {
                            Icon(Icons.Default.AttachFile, "Прикрепить файл")
                        }
                    Button(
                        { send(false) },
                        Modifier.weight(1f).heightIn(min = 56.dp),
                        enabled =
                            !sending &&
                                !loadingAttachment &&
                                !loadingDraft &&
                                draftError == null &&
                                draft.recipients.isNotBlank(),
                        shape = RoundedCornerShape(18.dp),
                    ) {
                        if (sending)
                            CircularProgressIndicator(
                                Modifier.size(22.dp),
                                color = MaterialTheme.colorScheme.onPrimary,
                                strokeWidth = 2.dp,
                            )
                        else {
                            Text("Отправить письмо")
                            Spacer(Modifier.width(12.dp))
                            Icon(Icons.AutoMirrored.Filled.Send, null, Modifier.size(18.dp))
                        }
                    }
                }
            }
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            SectionLabel(if (replyToMailId != null) "Продолжите разговор" else "Начните разговор")
            if (loadingDraft) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (draftError != null) {
                MessageStrip(draftError.orEmpty(), true)
                TextButton(
                    {
                        if (draftId != null) viewModel.loadExistingDraft(draftId, primaryEmail)
                    },
                ) {
                    Text("Повторить загрузку черновика")
                }
            }
            if (error != null) MessageStrip(error.orEmpty(), true)
            Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surface) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Box {
                        TextButton(
                            { senderMenu = true },
                            enabled =
                                aliases.isNotEmpty() &&
                                    !sending &&
                                    !loadingDraft &&
                                    draftError == null,
                        ) {
                            Text(
                                "От: ${draft.sender.ifBlank { primaryEmail }}",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (aliases.isNotEmpty())
                                Icon(Icons.Default.ExpandMore, null, Modifier.size(18.dp))
                        }
                        DropdownMenu(senderMenu, { senderMenu = false }) {
                            (listOf(primaryEmail) + aliases.map { it.email }).distinct().forEach {
                                email ->
                                DropdownMenuItem(
                                    text = { Text(email) },
                                    onClick = {
                                        viewModel.editDraft(sender = email)
                                        senderMenu = false
                                    },
                                )
                            }
                        }
                    }
                    TextField(
                        draft.recipients,
                        { viewModel.editDraft(recipients = it) },
                        label = { Text("Кому") },
                        placeholder = { Text("email@example.com") },
                        singleLine = true,
                        enabled = !sending && !loadingDraft && draftError == null,
                        keyboardOptions =
                            KeyboardOptions(
                                keyboardType = KeyboardType.Email,
                                imeAction = ImeAction.Next,
                            ),
                        colors = editorColors(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surface) {
                Column(Modifier.padding(horizontal = 8.dp, vertical = 12.dp)) {
                    TextField(
                        draft.subject,
                        { viewModel.editDraft(subject = it) },
                        placeholder = {
                            Text("Тема письма", style = MaterialTheme.typography.headlineMedium)
                        },
                        textStyle = MaterialTheme.typography.headlineMedium,
                        enabled = !sending && !loadingDraft && draftError == null,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                        colors = editorColors(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    HorizontalDivider(
                        Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                    )
                    TextField(
                        draft.body,
                        { viewModel.editDraft(body = it) },
                        placeholder = { Text("Что хотите рассказать?") },
                        textStyle = MaterialTheme.typography.bodyLarge,
                        enabled = !sending && !loadingDraft && draftError == null,
                        minLines = 10,
                        colors = editorColors(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            if (loadingAttachment) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (draft.attachments.isNotEmpty()) {
                SectionLabel("Вложения · ${draft.attachments.size}")
                draft.attachments.forEachIndexed { index, file ->
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        shape = RoundedCornerShape(16.dp),
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                Icons.Default.InsertDriveFile,
                                null,
                                Modifier.size(20.dp),
                                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    file.fileName,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    remember(file) { AttachmentUtils.formatSize(file) },
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                            IconButton({ viewModel.removeAttachment(index) }, enabled = !sending) {
                                Icon(Icons.Default.Close, "Убрать ${file.fileName}")
                            }
                        }
                    }
                }
            }
            if (signature.isNotBlank()) {
                SectionLabel("Подпись")
                Text(
                    remember(signature) { CloudflareUtils.htmlToPlainText(signature) },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(16.dp))
        }
    }
    if (closeDialog)
        AlertDialog(
            onDismissRequest = { closeDialog = false },
            title = { Text("Закончить позже?") },
            text = { Text("Сохраните письмо в черновиках, чтобы вернуться к нему.") },
            confirmButton = {
                if (rc.draftsEnabled)
                    TextButton(
                        {
                            closeDialog = false
                            send(true)
                        },
                        enabled = !loadingAttachment,
                    ) {
                        Text("Сохранить")
                    }
                else TextButton(onNavigateBack) { Text("Не сохранять") }
            },
            dismissButton = {
                Row {
                    TextButton({ closeDialog = false }) { Text("Продолжить") }
                    if (rc.draftsEnabled) TextButton(onNavigateBack) { Text("Не сохранять") }
                }
            },
        )
    if (deniedDialog)
        AlertDialog(
            onDismissRequest = { deniedDialog = false },
            title = { Text("Нужен доступ к отправке") },
            text = {
                Text(
                    "Для этого аккаунта отправка пока отключена. Поддержка поможет получить доступ.",
                )
            },
            confirmButton = {
                TextButton(
                    {
                        ExternalLinks.open(context, "https://t.me/m/0asmI6p2OWU0")
                        deniedDialog = false
                    },
                ) {
                    Text("Написать в поддержку")
                }
            },
            dismissButton = { TextButton({ deniedDialog = false }) { Text("Закрыть") } },
        )
}

@Composable
private fun editorColors() =
    TextFieldDefaults.colors(
        focusedContainerColor = Color.Transparent,
        unfocusedContainerColor = Color.Transparent,
        disabledContainerColor = Color.Transparent,
        focusedIndicatorColor = Color.Transparent,
        unfocusedIndicatorColor = Color.Transparent,
        disabledIndicatorColor = Color.Transparent,
        disabledTextColor = MaterialTheme.colorScheme.onSurface,
    )
