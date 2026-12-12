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
import androidx.compose.runtime.saveable.rememberSaveable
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
    val context = LocalContext.current
    val primaryEmail = remember { XyecocApp.instance.securePrefs.getEmail().orEmpty() }
    val pending = remember { MailIntentHandler.consumePending() }
    val loadingAttachment by viewModel.importing.collectAsStateWithLifecycle()
    val attachmentError by viewModel.attachmentError.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var noSubjectDialog by rememberSaveable { mutableStateOf(false) }
    var closeDialog by rememberSaveable { mutableStateOf(false) }
    var deniedDialog by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val rc = RemoteConfigManager
    val tick by rc.configUpdates.collectAsStateWithLifecycle()
    val draftsEnabled = remember(tick) { rc.draftsEnabled }
    val attachmentsEnabled = remember(tick) { rc.attachmentsEnabled }
    val hasContent = draft.recipients.isNotBlank() || draft.subject.isNotBlank() ||
        draft.body.isNotBlank() || draft.attachments.isNotEmpty()
    val dirty = if (draftId != null) viewModel.savedDraft != null && draft != viewModel.savedDraft else hasContent
    val canEdit = !sending && !loadingDraft && draftError == null
    val canSubmit = canEdit && !loadingAttachment
    val close = {
        if (!sending) {
            if (dirty || loadingAttachment) closeDialog = true else onNavigateBack()
        }
    }
    LaunchedEffect(error, attachmentError) {
        val message = error ?: attachmentError ?: return@LaunchedEffect
        snackbar.showSnackbar(message, withDismissAction = true, duration = SnackbarDuration.Long)
        if (error != null) error = null else viewModel.clearAttachmentError()
    }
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
        pending?.let { viewModel.importAttachments(it.attachmentUris) }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) {
        viewModel.importAttachments(it)
    }
    fun send(isDraft: Boolean, confirmed: Boolean = false) {
        if (!canSubmit) return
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
        if (!isDraft && draft.subject.isBlank() && !confirmed) {
            noSubjectDialog = true
            return
        }
        viewModel.send(
            recipients = draft.recipients,
            subject = draft.subject,
            body = draft.body,
            attachments = draft.attachments,
            isDraft = isDraft,
            replyToMailId = replyToMailId,
            from = primaryEmail,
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
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            AppBackBar(
                when {
                    draftId != null -> "Черновик"
                    replyToMailId != null -> "Ваш ответ"
                    else -> "Новое письмо"
                },
                close,
            ) {
                if (draftsEnabled)
                    IconButton({ send(true) }, enabled = dirty && canSubmit) {
                        Icon(Icons.Default.Save, "Сохранить черновик")
                    }
            }
        },
        bottomBar = {
            Surface(color = MaterialTheme.colorScheme.background) {
                Row(
                    Modifier.fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (attachmentsEnabled)
                        FilledTonalIconButton(
                            { picker.launch("*/*") },
                            enabled = canSubmit,
                            modifier = Modifier.size(52.dp),
                            shape = RoundedCornerShape(16.dp),
                        ) {
                            BadgedBox(badge = {
                                if (draft.attachments.isNotEmpty()) Badge { Text(draft.attachments.size.toString()) }
                            }) { Icon(Icons.Default.AttachFile, "Прикрепить файлы") }
                        }
                    Button(
                        { send(false) },
                        Modifier.weight(1f).heightIn(min = 56.dp),
                        enabled = canSubmit && draft.recipients.isNotBlank(),
                        shape = RoundedCornerShape(18.dp),
                    ) {
                        if (sending)
                            CircularProgressIndicator(
                                Modifier.size(22.dp),
                                color = MaterialTheme.colorScheme.onPrimary,
                                strokeWidth = 2.dp,
                            )
                        else {
                            Text("Отправить", maxLines = 1, overflow = TextOverflow.Ellipsis)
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
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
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
            Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surface) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    if (primaryEmail.isNotBlank()) Text(
                        "От: $primaryEmail",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    )
                    TextField(
                        draft.recipients,
                        { viewModel.editDraft(recipients = it) },
                        label = { Text("Кому") },
                        placeholder = { Text("email@example.com") },
                        maxLines = 3,
                        enabled = canEdit,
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
                        placeholder = { Text("Тема письма") },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.titleLarge,
                        enabled = canEdit,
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
                        enabled = canEdit,
                        minLines = 6,
                        colors = editorColors(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            if (loadingAttachment) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (draft.attachments.isNotEmpty()) {
                val totalBytes = draft.attachments.sumOf { it.fileSize }
                SectionLabel("Вложения · ${draft.attachments.size} · ${DateUtils.formatFileSize(totalBytes)}")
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
    if (noSubjectDialog) {
        AlertDialog(
            onDismissRequest = { noSubjectDialog = false },
            title = { Text("Отправить без темы?") },
            confirmButton = {
                TextButton({
                    noSubjectDialog = false
                    send(false, confirmed = true)
                }) { Text("Отправить") }
            },
            dismissButton = { TextButton({ noSubjectDialog = false }) { Text("Вернуться") } },
        )
    }
    if (closeDialog)
        AlertDialog(
            onDismissRequest = { closeDialog = false },
            title = { Text(if (draftsEnabled) "Сохранить изменения?" else "Закрыть письмо?") },
            text = {
                Text(
                    if (draftsEnabled) "К письму можно будет вернуться в черновиках."
                    else "Несохранённые изменения будут потеряны.",
                )
            },
            confirmButton = {
                if (draftsEnabled)
                    TextButton({
                        closeDialog = false
                        send(true)
                    }, enabled = canSubmit && dirty) { Text("Сохранить") }
                else TextButton({ closeDialog = false }) { Text("Продолжить") }
            },
            dismissButton = {
                Column(horizontalAlignment = Alignment.End) {
                    if (draftsEnabled) TextButton({ closeDialog = false }) { Text("Продолжить") }
                    TextButton({
                        closeDialog = false
                        onNavigateBack()
                    }) { Text("Не сохранять", color = MaterialTheme.colorScheme.error) }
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
