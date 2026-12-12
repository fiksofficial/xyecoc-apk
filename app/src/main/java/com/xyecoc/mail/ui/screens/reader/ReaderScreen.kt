package com.xyecoc.mail.ui.screens.reader

import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.xyecoc.mail.XyecocApp
import com.xyecoc.mail.data.api.ApiService
import com.xyecoc.mail.ui.components.*
import com.xyecoc.mail.ui.viewmodel.ReaderViewModel
import com.xyecoc.mail.util.*
import kotlinx.coroutines.flow.collectLatest

@Composable
fun ReaderScreen(
    mailId: Long,
    onNavigateBack: () -> Unit,
    onReplyClick: (String, String, String) -> Unit,
    viewModel: ReaderViewModel = viewModel(),
) {
    val details by viewModel.mailDetails.collectAsStateWithLifecycle()
    val html by viewModel.htmlContent.collectAsStateWithLifecycle()
    val loading by viewModel.isLoading.collectAsStateWithLifecycle()
    val error by viewModel.loadError.collectAsStateWithLifecycle()
    val folders by viewModel.folders.collectAsStateWithLifecycle()
    val tags by viewModel.tags.collectAsStateWithLifecycle()
    val mailTag by remember(viewModel, mailId) { viewModel.observeTag(mailId) }
        .collectAsStateWithLifecycle(initialValue = null)
    val actionRunning by viewModel.actionRunning.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(viewModel) {
        viewModel.actionMessages.collectLatest { snackbar.showSnackbar(it) }
    }
    val mail = details?.takeIf { it.id == mailId }
    var menu by remember { mutableStateOf(false) }
    var moveDialog by remember { mutableStateOf(false) }
    var tagDialog by remember { mutableStateOf(false) }
    var deleteDialog by remember { mutableStateOf(false) }
    var expandedSubject by rememberSaveable(mailId) { mutableStateOf(false) }
    var plainText by rememberSaveable(mailId) { mutableStateOf(false) }
    val windowHeight = currentWindowSize().height
    val compact = windowHeight < 480.dp
    val clipboard = LocalClipboardManager.current
    val senderAddress = remember(mail) { mail?.let(MailPresentation::replyAddress).orEmpty() }
    val context = LocalContext.current
    LaunchedEffect(mailId) { viewModel.loadMail(mailId) }
    val reply = {
        if (mail != null) {
            val address = MailPresentation.replyAddress(mail)
            if (address.isBlank())
                Toast.makeText(context, "В письме не указан адрес для ответа", Toast.LENGTH_SHORT)
                    .show()
            else {
                val subject =
                    mail.getDisplaySubject().let {
                        if (it.startsWith("Re:", true)) it else "Re: $it"
                    }
                onReplyClick(address, subject, MailPresentation.replyQuote(mail, html))
            }
        }
    }
    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            AppBackBar("Письмо", onNavigateBack) {
                if (compact) IconButton(reply, enabled = mail != null) {
                    Icon(Icons.AutoMirrored.Filled.Reply, "Ответить")
                }
                IconButton({ viewModel.markImportant() }, enabled = mail != null) {
                    Icon(
                        if (mail?.important == true) Icons.Default.Star
                        else Icons.Default.StarBorder,
                        if (mail?.important == true) "Убрать из важных" else "В важные",
                        tint =
                            if (mail?.important == true) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (actionRunning) Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                } else IconButton({ menu = true }, enabled = mail != null) {
                    Icon(Icons.Default.MoreHoriz, "Действия с письмом")
                }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem(
                        text = { Text(if (plainText) "Показать оформление" else "Только текст") },
                        onClick = {
                            menu = false
                            plainText = !plainText
                        },
                        leadingIcon = { Icon(Icons.Default.Article, null) },
                    )
                    if (senderAddress.isNotBlank()) DropdownMenuItem(
                        text = { Text("Скопировать адрес отправителя") },
                        onClick = {
                            menu = false
                            clipboard.setText(AnnotatedString(senderAddress))
                            if (android.os.Build.VERSION.SDK_INT < 33)
                                Toast.makeText(context, "Адрес скопирован", Toast.LENGTH_SHORT).show()
                        },
                        leadingIcon = { Icon(Icons.Default.ContentCopy, null) },
                    )
                    DropdownMenuItem(
                        text = { Text("В другую папку") },
                        onClick = {
                            menu = false
                            moveDialog = true
                        },
                        leadingIcon = { Icon(Icons.Default.FolderOpen, null) },
                    )
                    DropdownMenuItem(
                        text = { Text("Добавить тег") },
                        onClick = {
                            menu = false
                            tagDialog = true
                        },
                        leadingIcon = { Icon(Icons.Default.Label, null) },
                    )
                    DropdownMenuItem(
                        text = { Text("Заблокировать нарушителя") },
                        onClick = {
                            menu = false
                            viewModel.blockSender()
                        },
                        leadingIcon = { Icon(Icons.Default.Block, null) },
                    )
                    DropdownMenuItem(
                        text = { Text("Пожаловаться на спам") },
                        onClick = {
                            menu = false
                            viewModel.reportViolation("spam")
                        },
                        leadingIcon = { Icon(Icons.Default.Report, null) },
                    )
                    DropdownMenuItem(
                        text = { Text("В корзину", color = MaterialTheme.colorScheme.error) },
                        onClick = {
                            menu = false
                            deleteDialog = true
                        },
                        leadingIcon = { Icon(Icons.Default.DeleteOutline, null) },
                    )
                }
            }
        },
        bottomBar = {
            if (mail != null && !compact)
                Surface(color = MaterialTheme.colorScheme.background) {
                    Row(
                        Modifier.fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 24.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        FilledTonalIconButton(
                            { deleteDialog = true },
                            modifier = Modifier.size(56.dp),
                            shape = RoundedCornerShape(18.dp),
                        ) {
                            Icon(Icons.Default.DeleteOutline, "В корзину")
                        }
                        Button(
                            reply,
                            Modifier.weight(1f).heightIn(min = 56.dp),
                            shape = RoundedCornerShape(18.dp),
                        ) {
                            Icon(Icons.AutoMirrored.Filled.Reply, null)
                            Spacer(Modifier.width(10.dp))
                            Text("Ответить")
                        }
                    }
                }
        },
    ) { padding ->
        if (mail == null) {
            if (error != null && !loading)
                EmptyState(
                    Icons.Default.CloudOff,
                    "Письмо не загрузилось",
                    error.orEmpty(),
                    "Попробовать снова",
                    { viewModel.loadMail(mailId) },
                    Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()),
                )
            else
                Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.dp)
                }
        } else {
            val displaySubject = remember(mail) { mail.getDisplaySubject() }
            val displayName = remember(mail) { mail.getDisplayName() }
            val cleanTo = remember(mail.to) { CloudflareUtils.cleanText(mail.to) }
            val formattedDate = remember(mail.createdAt) { DateUtils.formatDate(mail.createdAt) }
            Column(Modifier.fillMaxSize().padding(padding)) {
                Column(
                    Modifier.fillMaxWidth()
                        .heightIn(max = windowHeight * 0.36f)
                        .verticalScroll(rememberScrollState())
                        .clickable(
                            onClickLabel = if (expandedSubject) "Свернуть сведения" else "Показать сведения",
                        ) { expandedSubject = !expandedSubject }
                        .padding(horizontal = 20.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            displaySubject,
                            Modifier.weight(1f),
                            style = MaterialTheme.typography.titleLarge,
                            maxLines = if (expandedSubject) Int.MAX_VALUE else if (compact) 1 else 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Icon(
                            if (expandedSubject) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    mailTag?.let { MailTagBadge(it.name, it.color) }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (!compact) {
                            MailAvatar(displayName, senderAddress, 36.dp)
                            Spacer(Modifier.width(10.dp))
                        }
                        Column(Modifier.weight(1f)) {
                            Text(
                                displayName,
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = if (expandedSubject) Int.MAX_VALUE else 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (expandedSubject || !compact) Text(
                                formattedDate,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (plainText) TextButton({ plainText = false }) { Text("Оригинал") }
                    }
                    if (expandedSubject) {
                        SelectionContainer {
                            Text(
                                listOfNotNull(
                                    senderAddress.takeIf { it.isNotBlank() }?.let { "От: $it" },
                                    cleanTo.takeIf { it.isNotBlank() }?.let { "Кому: $it" },
                                ).joinToString("\n"),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                Surface(
                    Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp),
                    shape = RoundedCornerShape(24.dp),
                    color = MaterialTheme.colorScheme.surface,
                ) {
                    Column {
                        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                        if (plainText) {
                            val text = remember(html) { CloudflareUtils.htmlToPlainText(html) }
                            SelectionContainer(Modifier.weight(1f).fillMaxWidth()) {
                                Text(
                                    text.ifBlank { if (loading) "" else "В письме нет текста" },
                                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(18.dp),
                                    style = MaterialTheme.typography.bodyLarge,
                                )
                            }
                        } else MailBody(html, Modifier.weight(1f).fillMaxWidth())
                    }
                }
                val attachments = remember(mail.attachments) { mail.getValidAttachments() }
                if (attachments.isNotEmpty())
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        itemsIndexed(attachments, key = { index, item -> "${item.id}:$index" }) {
                            _,
                            attachment ->
                            InputChip(
                                modifier = Modifier.widthIn(max = 280.dp),
                                selected = false,
                                onClick = {
                                    val token = XyecocApp.instance.securePrefs.getToken().orEmpty()
                                    if (token.isNotBlank()) {
                                        val date =
                                            attachment.createdAt
                                                .orEmpty()
                                                .substringBefore('T')
                                                .substringBefore(' ')
                                        val url =
                                            ApiService.DEFAULT_CDN_URL +
                                                "/data/attachments/mails/${Uri.encode(date)}/${Uri.encode("${attachment.id}.${attachment.extension}")}?token=${Uri.encode(token)}"
                                        if (!ExternalLinks.open(context, url))
                                            Toast.makeText(
                                                    context,
                                                    "Нет приложения для открытия вложения",
                                                    Toast.LENGTH_SHORT,
                                                )
                                                .show()
                                    } else
                                        Toast.makeText(
                                                context,
                                                "Войдите в аккаунт, чтобы открыть вложение",
                                                Toast.LENGTH_SHORT,
                                            )
                                            .show()
                                },
                                label = {
                                    Text(
                                        attachment.fileName +
                                            " · " +
                                            remember(attachment) {
                                                AttachmentUtils.formatSize(attachment)
                                            },
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                                leadingIcon = {
                                    Icon(Icons.Default.AttachFile, null, Modifier.size(16.dp))
                                },
                            )
                        }
                    }
            }
        }
    }
    if (deleteDialog)
        AlertDialog(
            onDismissRequest = { deleteDialog = false },
            icon = { Icon(Icons.Default.DeleteOutline, null) },
            title = { Text("Переместить в корзину?") },
            text = { Text("Письмо исчезнет из текущей папки.") },
            confirmButton = {
                TextButton(
                    {
                        deleteDialog = false
                        viewModel.deleteCurrentMail(onNavigateBack)
                    },
                ) {
                    Text("В корзину")
                }
            },
            dismissButton = { TextButton({ deleteDialog = false }) { Text("Оставить") } },
        )
    if (moveDialog) DestinationSheet(
        title = "В другую папку",
        emptyText = "Создайте папку в настройках, чтобы переместить сюда письмо.",
        entries = folders.map { Destination(it.id, it.name) },
        onDismiss = { moveDialog = false },
        onSelect = viewModel::moveToFolder,
    )
    if (tagDialog) DestinationSheet(
        title = "Добавить тег",
        emptyText = "Создайте тег в разделе «Папки и теги» в настройках.",
        entries = tags.map { Destination(it.id, it.name, it.color) },
        onDismiss = { tagDialog = false },
        onSelect = viewModel::moveToTag,
    )
}

private data class Destination(val id: Long, val name: String, val tagColor: String? = null)

@Composable
private fun DestinationSheet(
    title: String,
    emptyText: String,
    entries: List<Destination>,
    onDismiss: () -> Unit,
    onSelect: (Long) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.surface,
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
                IconButton(onDismiss) { Icon(Icons.Default.Close, "Закрыть") }
            }
            if (entries.isEmpty()) MessageStrip(emptyText)
            else LazyColumn(
                Modifier.heightIn(max = currentWindowSize().height * 0.60f),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(entries, key = { it.id }) { item ->
                    val accent = tagTint(item.tagColor, colors.primary)
                    Surface(
                        onClick = {
                            onDismiss()
                            onSelect(item.id)
                        },
                        shape = RoundedCornerShape(16.dp),
                        color = colors.surfaceContainerLow,
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Box(
                                Modifier.size(40.dp).background(accent.copy(alpha = 0.12f), RoundedCornerShape(12.dp)),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (item.tagColor == null) Icon(Icons.Default.Folder, null, tint = accent)
                                else TagMarker(item.tagColor, 20.dp)
                            }
                            Text(
                                item.name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                                maxLines = 2, overflow = TextOverflow.Ellipsis,
                            )
                            Icon(Icons.Default.ChevronRight, null, tint = colors.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MailBody(html: String, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val foreground = colors.onSurface.toArgb()
    val background = colors.surface.toArgb()
    val link = colors.primary.toArgb()
    val document =
        remember(html, foreground, background, link) {
            fun css(color: Int) = "#%06X".format(color and 0xFFFFFF)
            """<!doctype html><html><head><meta name="viewport" content="width=device-width, initial-scale=1"><style>body{font-family:sans-serif;font-size:16px;line-height:1.7;margin:16px;color:${css(foreground)};background:${css(background)};word-wrap:break-word;overflow-wrap:anywhere}img,video{max-width:100%!important;height:auto!important}table{max-width:100%!important}a{color:${css(link)}}blockquote{margin:16px 0;padding-left:16px;border-left:3px solid ${css(link)}}</style></head><body>${CloudflareUtils.cleanHtml(html)}</body></html>"""
        }
    val context = LocalContext.current
    AndroidView(
        factory = { ctx ->
            WebView(ctx).apply {
                settings.apply {
                    javaScriptEnabled = false
                    allowFileAccess = false
                    allowContentAccess = false
                    mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    builtInZoomControls = true
                    displayZoomControls = false
                    loadWithOverviewMode = true
                    useWideViewPort = true
                    defaultTextEncodingName = "utf-8"
                }
                webViewClient =
                    object : WebViewClient() {
                        private fun open(url: String): Boolean {
                            if (
                                !CloudflareUtils.handleUrl(context, url) &&
                                    !ExternalLinks.open(context, url)
                            )
                                Toast.makeText(
                                        context,
                                        "Не удалось открыть ссылку",
                                        Toast.LENGTH_SHORT,
                                    )
                                    .show()
                            return true
                        }

                        override fun shouldOverrideUrlLoading(
                            view: WebView?,
                            request: WebResourceRequest?,
                        ): Boolean = request?.url?.let { open(it.toString()) } ?: false

                        @Deprecated("Legacy WebView callback")
                        override fun shouldOverrideUrlLoading(
                            view: WebView?,
                            url: String?,
                        ): Boolean = url?.let(::open) ?: false
                    }
            }
        },
        update = { webView ->
            webView.setBackgroundColor(background)
            if (webView.tag != document) {
                webView.loadDataWithBaseURL(
                    "https://cdn.xyecoc.com",
                    document,
                    "text/html",
                    "utf-8",
                    null,
                )
                webView.tag = document
            }
        },
        onRelease = {
            it.stopLoading()
            it.destroy()
        },
        modifier = modifier.clip(RoundedCornerShape(24.dp)),
    )
}
