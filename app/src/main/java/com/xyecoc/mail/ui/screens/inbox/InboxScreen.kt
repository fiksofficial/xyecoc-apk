package com.xyecoc.mail.ui.screens.inbox

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.xyecoc.mail.XyecocApp
import com.xyecoc.mail.ui.components.*
import com.xyecoc.mail.ui.viewmodel.InboxViewModel
import com.xyecoc.mail.util.RemoteConfigManager

@Composable
fun InboxScreen(
    onMailClick: (Long) -> Unit,
    onComposeClick: () -> Unit,
    onSettingsClick: () -> Unit,
    onSupportClick: () -> Unit,
    viewModel: InboxViewModel = viewModel(),
) {
    val mails by viewModel.mails.collectAsStateWithLifecycle()
    val folders by viewModel.folders.collectAsStateWithLifecycle()
    val tags by viewModel.tags.collectAsStateWithLifecycle()
    val folder by viewModel.currentFolder.collectAsStateWithLifecycle()
    val refreshing by viewModel.isRefreshing.collectAsStateWithLifecycle()
    val query by viewModel.searchQuery.collectAsStateWithLifecycle()
    val error by viewModel.loadError.collectAsStateWithLifecycle()
    val loadingMore by viewModel.isLoadingMore.collectAsStateWithLifecycle()
    val hasMore by viewModel.hasMore.collectAsStateWithLifecycle()
    val configTick by RemoteConfigManager.configUpdates.collectAsStateWithLifecycle()
    var unreadOnly by rememberSaveable { mutableStateOf(false) }
    var showFolders by rememberSaveable { mutableStateOf(false) }
    val email = remember { XyecocApp.instance.securePrefs.getEmail().orEmpty() }
    val visible =
        remember(mails, unreadOnly) { if (unreadOnly) mails.filter { !it.read } else mails }
    val unread = remember(mails) { mails.count { !it.read } }
    val focus = LocalFocusManager.current
    val listState = rememberLazyListState()
    val title =
        when (folder) {
            "inbox" -> "Входящие"
            "sent" -> "Отправленные"
            "important" -> "Важное"
            "draft" -> "Черновики"
            "spam" -> "Спам"
            "trash" -> "Корзина"
            else -> folder.removePrefix("tag:")
        }
    LaunchedEffect(folder, unreadOnly, query.isBlank()) { listState.scrollToItem(0) }
    val expandedFab by remember { derivedStateOf { !listState.canScrollBackward } }

    Scaffold(
        topBar = {
            Column(Modifier.statusBarsPadding().padding(horizontal = 24.dp)) {
                Row(
                    Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 24.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.weight(1f)) { BrandMark() }
                    IconButton(onClick = onSupportClick) {
                        Icon(
                            Icons.Outlined.HelpOutline,
                            "Поддержка",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            if (query.isBlank()) title else "Поиск",
                            style = MaterialTheme.typography.displaySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            if (query.isNotBlank()) "Результатов: ${visible.size}"
                            else if (unread > 0) "Непрочитанных: $unread"
                            else "Всё важное под рукой",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                    FilledTonalIconButton(
                        onClick = { showFolders = true },
                        modifier = Modifier.size(48.dp),
                        shape = RoundedCornerShape(16.dp),
                    ) {
                        Icon(Icons.Outlined.FolderOpen, "Выбрать папку")
                    }
                }
                Spacer(Modifier.height(20.dp))
                TextField(
                    value = query,
                    onValueChange = viewModel::onSearchQueryChanged,
                    placeholder = { Text("Имя, тема или текст письма") },
                    leadingIcon = { Icon(Icons.Default.Search, null) },
                    trailingIcon = {
                        if (query.isNotEmpty())
                            IconButton({ viewModel.onSearchQueryChanged("") }) {
                                Icon(Icons.Default.Close, "Очистить поиск")
                            }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(18.dp),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions =
                        KeyboardActions(
                            onSearch = {
                                focus.clearFocus()
                                viewModel.refresh()
                            },
                        ),
                    colors =
                        TextFieldDefaults.colors(
                            focusedContainerColor = MaterialTheme.colorScheme.surface,
                            unfocusedContainerColor = MaterialTheme.colorScheme.surface,
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent,
                        ),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FilterChip(
                        !unreadOnly,
                        { unreadOnly = false },
                        label = { Text("Все") },
                        border = null,
                    )
                    Spacer(Modifier.width(8.dp))
                    FilterChip(
                        unreadOnly,
                        { unreadOnly = true },
                        label = { Text("Не прочитано") },
                        border = null,
                    )
                    Spacer(Modifier.weight(1f))
                    IconButton(viewModel::refresh, enabled = !refreshing) {
                        Icon(Icons.Default.Refresh, "Обновить почту", Modifier.size(20.dp))
                    }
                }
            }
        },
        bottomBar = {
            NavigationBar(
                containerColor = MaterialTheme.colorScheme.background,
                tonalElevation = 0.dp,
            ) {
                NavigationBarItem(
                    selected = folder != "important",
                    onClick = {
                        unreadOnly = false
                        viewModel.selectFolder("inbox")
                    },
                    icon = { Icon(Icons.Outlined.Inbox, null) },
                    label = { Text("Почта") },
                )
                NavigationBarItem(
                    selected = folder == "important",
                    onClick = {
                        unreadOnly = false
                        viewModel.selectFolder("important")
                    },
                    icon = { Icon(Icons.Outlined.StarBorder, null) },
                    label = { Text("Важное") },
                )
                NavigationBarItem(
                    selected = false,
                    onClick = onSettingsClick,
                    icon = { Icon(Icons.Outlined.Tune, null) },
                    label = { Text("Настройки") },
                )
            }
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = onComposeClick,
                expanded = expandedFab,
                icon = { Icon(Icons.Default.Edit, if (expandedFab) null else "Написать письмо") },
                text = { Text("Написать письмо") },
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                shape = RoundedCornerShape(20.dp),
            )
        },
    ) { padding ->
        PullToRefreshBox(
            refreshing,
            { viewModel.refresh() },
            Modifier.fillMaxSize().padding(padding),
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 96.dp),
            ) {
                if (RemoteConfigManager.maintenanceMode)
                    item("maintenance") {
                        MessageStrip(
                            RemoteConfigManager.maintenanceMessage,
                            true,
                            Modifier.padding(bottom = 8.dp),
                        )
                    }
                if (RemoteConfigManager.hasMOTD)
                    item("motd") {
                        MessageStrip(
                            RemoteConfigManager.motd,
                            modifier = Modifier.padding(bottom = 8.dp),
                        )
                    }
                item("promo") { PromoBanner(rc = RemoteConfigManager, configTick = configTick) }
                if (error != null)
                    item("error") {
                        Column(Modifier.padding(bottom = 12.dp)) {
                            MessageStrip(error.orEmpty(), true)
                            TextButton(viewModel::refresh) { Text("Повторить загрузку") }
                        }
                    }
                if (!refreshing && visible.isEmpty()) {
                    item("empty") {
                        EmptyState(
                            if (query.isNotBlank()) Icons.Default.SearchOff
                            else Icons.Outlined.MarkEmailRead,
                            if (query.isNotBlank()) "Ничего не найдено"
                            else if (unreadOnly) "Всё прочитано" else "Писем пока нет",
                            if (query.isNotBlank()) "Попробуйте другое имя или тему"
                            else "Новые письма появятся здесь",
                            if (query.isNotBlank() || unreadOnly) "Показать все письма"
                            else "Обновить",
                            {
                                if (query.isNotBlank()) viewModel.onSearchQueryChanged("")
                                unreadOnly = false
                                if (query.isBlank()) viewModel.refresh()
                            },
                            Modifier.fillMaxWidth().heightIn(min = 260.dp),
                        )
                    }
                } else if (refreshing && visible.isEmpty()) {
                    item("loading") {
                        Box(
                            Modifier.fillMaxWidth().height(220.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.dp)
                        }
                    }
                }
                items(visible, key = { it.id }, contentType = { "mail" }) { mail ->
                    Surface(
                        color = MaterialTheme.colorScheme.surface,
                        shape = RoundedCornerShape(18.dp),
                        modifier = Modifier.padding(bottom = 2.dp),
                    ) {
                        MailListItem(
                            mail,
                            { onMailClick(mail.id) },
                            { viewModel.toggleImportant(mail.id, mail.important) },
                            onDeleteClick = { viewModel.deleteMail(mail.id) },
                        )
                    }
                }
                if (hasMore && !refreshing)
                    item("more") {
                        Box(
                            Modifier.fillMaxWidth().padding(16.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (loadingMore)
                                CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                            else TextButton(viewModel::loadMore) { Text("Загрузить ещё") }
                        }
                    }
            }
        }
    }

    if (showFolders)
        ModalBottomSheet(
            onDismissRequest = { showFolders = false },
            containerColor = MaterialTheme.colorScheme.surface,
        ) {
            Column(
                Modifier.fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp)
                    .padding(bottom = 32.dp),
            ) {
                Text("Ваши папки", style = MaterialTheme.typography.headlineMedium)
                Text(
                    email,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp, bottom = 20.dp),
                )
                val systemFolders =
                    listOf(
                        "inbox" to "Входящие",
                        "sent" to "Отправленные",
                        "important" to "Важное",
                        "draft" to "Черновики",
                        "spam" to "Спам",
                        "trash" to "Корзина",
                    )
                systemFolders
                    .filter { it.first != "draft" || RemoteConfigManager.draftsEnabled }
                    .forEach { (key, label) ->
                        val icon =
                            when (key) {
                                "inbox" -> Icons.Outlined.Inbox
                                "sent" -> Icons.AutoMirrored.Filled.Send
                                "important" -> Icons.Outlined.StarBorder
                                "draft" -> Icons.Outlined.Drafts
                                "trash" -> Icons.Outlined.DeleteOutline
                                else -> Icons.Outlined.Report
                            }
                        NavigationDrawerItem(
                            label = { Text(label) },
                            selected = folder == key,
                            onClick = {
                                unreadOnly = false
                                viewModel.selectFolder(key)
                                showFolders = false
                            },
                            icon = { Icon(icon, null) },
                        )
                    }
                if (RemoteConfigManager.foldersEnabled && folders.isNotEmpty()) {
                    SectionLabel("Мои папки", Modifier.padding(top = 24.dp, bottom = 8.dp))
                    folders.forEach { f ->
                        NavigationDrawerItem(
                            label = { Text(f.name) },
                            selected = folder == f.name,
                            onClick = {
                                viewModel.selectFolder(f.name)
                                showFolders = false
                            },
                            icon = { Icon(Icons.Outlined.Folder, null) },
                        )
                    }
                }
                if (tags.isNotEmpty()) {
                    SectionLabel("Теги", Modifier.padding(top = 24.dp, bottom = 8.dp))
                    tags.forEach { tag ->
                        NavigationDrawerItem(
                            label = { Text(tag.name) },
                            selected = folder == "tag:${tag.name}",
                            onClick = {
                                viewModel.selectFolder("tag:${tag.name}")
                                showFolders = false
                            },
                            icon = { Icon(Icons.Outlined.Label, null) },
                        )
                    }
                }
                HorizontalDivider(Modifier.padding(vertical = 16.dp))
                TextButton(
                    {
                        showFolders = false
                        viewModel.markAllRead()
                    },
                ) {
                    Icon(Icons.Outlined.DoneAll, null)
                    Spacer(Modifier.width(8.dp))
                    Text("Отметить всё прочитанным")
                }
            }
        }
}
