package com.xyecoc.mail.ui.screens.reader

import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.xyecoc.mail.XyecocApp
import com.xyecoc.mail.ui.components.*
import com.xyecoc.mail.ui.viewmodel.ReaderViewModel
import com.xyecoc.mail.util.*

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
    val mail = details?.takeIf { it.id == mailId }
    var menu by remember { mutableStateOf(false) }
    var moveDialog by remember { mutableStateOf(false) }
    var tagDialog by remember { mutableStateOf(false) }
    var deleteDialog by remember { mutableStateOf(false) }
    var expandedSubject by rememberSaveable(mailId) { mutableStateOf(false) }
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
        topBar = {
            AppBackBar("Письмо", onNavigateBack) {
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
                IconButton({ menu = true }, enabled = mail != null) {
                    Icon(Icons.Default.MoreHoriz, "Действия с письмом")
                }
                DropdownMenu(menu, { menu = false }) {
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
                        text = { Text("Заблокировать отправителя") },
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
            if (mail != null)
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
                            Text("Ответить на письмо")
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
                    Modifier.fillMaxSize().padding(padding),
                )
            else
                Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.dp)
                }
        } else {
            Column(Modifier.fillMaxSize().padding(padding)) {
                Column(
                    Modifier.fillMaxWidth()
                        .heightIn(max = LocalConfiguration.current.screenHeightDp.dp * 0.36f)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 24.dp)
                        .padding(top = 8.dp, bottom = 24.dp),
                ) {
                    SectionLabel("Переписка")
                    Spacer(Modifier.height(12.dp))
                    Text(
                        mail.getDisplaySubject(),
                        Modifier.clickable { expandedSubject = !expandedSubject },
                        style = MaterialTheme.typography.headlineLarge,
                        maxLines = if (expandedSubject) Int.MAX_VALUE else 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(20.dp))
                    Row(verticalAlignment = Alignment.Top) {
                        MailAvatar(mail.getDisplayName(), CloudflareUtils.cleanText(mail.fromEmail))
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                mail.getDisplayName(),
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                CloudflareUtils.cleanText(mail.fromEmail),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                "Кому: ${CloudflareUtils.cleanText(mail.to)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                DateUtils.formatDate(mail.createdAt),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(top = 6.dp),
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
                        MailBody(html, Modifier.weight(1f).fillMaxWidth())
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
                                            com.xyecoc.mail.data.api
                                                .ApiService()
                                                .cdnUrl
                                                .trimEnd('/') +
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
    if (moveDialog)
        AlertDialog(
            onDismissRequest = { moveDialog = false },
            title = { Text("Выберите папку") },
            text = {
                Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                    if (folders.isEmpty()) Text("Сначала создайте папку в настройках.")
                    folders.forEach { folder ->
                        TextButton(
                            {
                                viewModel.moveToFolder(folder.id)
                                moveDialog = false
                            },
                            Modifier.fillMaxWidth(),
                        ) {
                            Text(folder.name)
                        }
                    }
                }
            },
            confirmButton = { TextButton({ moveDialog = false }) { Text("Закрыть") } },
        )
    if (tagDialog)
        AlertDialog(
            onDismissRequest = { tagDialog = false },
            title = { Text("Выберите тег") },
            text = {
                Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                    if (tags.isEmpty()) Text("Сначала создайте тег в настройках.")
                    tags.forEach { tag ->
                        TextButton(
                            {
                                viewModel.moveToTag(tag.id)
                                tagDialog = false
                            },
                            Modifier.fillMaxWidth(),
                        ) {
                            Text(tag.name)
                        }
                    }
                }
            },
            confirmButton = { TextButton({ tagDialog = false }) { Text("Закрыть") } },
        )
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
            """<!doctype html><html><head><meta name="viewport" content="width=device-width, initial-scale=1"><style>body{font-family:sans-serif;font-size:16px;line-height:1.7;margin:22px;color:${css(foreground)};background:${css(background)};overflow-wrap:anywhere}img,video{max-width:100%!important;height:auto!important}table{max-width:100%!important}a{color:${css(link)}}blockquote{margin:16px 0;padding-left:16px;border-left:3px solid ${css(link)}}</style></head><body>${CloudflareUtils.cleanHtml(html)}</body></html>"""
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
