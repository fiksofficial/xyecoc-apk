package com.xyecoc.mail.ui.screens.inbox

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.launch
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.xyecoc.mail.XyecocApp
import com.xyecoc.mail.data.model.Folder
import com.xyecoc.mail.data.model.Tag
import com.xyecoc.mail.ui.components.*
import com.xyecoc.mail.ui.viewmodel.InboxViewModel
import com.xyecoc.mail.util.RemoteConfigManager

private val SYSTEM_FOLDERS =
    listOf(
        "inbox" to "Входящие",
        "sent" to "Отправленные",
        "important" to "Важное",
        "draft" to "Черновики",
        "spam" to "Спам",
        "trash" to "Корзина",
    )

@Composable
fun InboxScreen(
    onMailClick: (Long) -> Unit,
    onComposeClick: () -> Unit,
    onSettingsClick: () -> Unit,
    onSupportClick: () -> Unit,
    viewModel: InboxViewModel = viewModel(),
    accountEmail: String = remember { XyecocApp.instance.securePrefs.getEmail().orEmpty() },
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
    var searching by rememberSaveable { mutableStateOf(query.isNotEmpty()) }
    val drawer = rememberDrawerState(DrawerValue.Closed)
    var selection by rememberSaveable(folder, unreadOnly, query) {
        mutableStateOf(longArrayOf())
    }
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    val visible = remember(mails, unreadOnly) {
        if (unreadOnly) mails.filterNot { it.read } else mails
    }
    val selectedIds = remember(selection) { selection.toSet() }
    val selected = remember(visible, selectedIds) { visible.filter { it.id in selectedIds } }
    val selecting = selected.isNotEmpty()
    val unread = remember(mails) { mails.count { !it.read } }
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val maintenance = RemoteConfigManager.maintenanceMode
    val showMotd = RemoteConfigManager.hasMOTD
    // One permanent promo slot, plus the optional notices before the first mail.
    val firstMailIndex = 1 + listOf(maintenance, showMotd, error != null).count { it }
    val rows = rememberInboxRows(
        mails = visible,
        folder = folder,
        enabled = !searching && query.isBlank() && !selecting && !folder.startsWith("tag:"),
        unreadOnly = unreadOnly,
        listState = listState,
        firstMailIndex = firstMailIndex,
    )
    val window = currentWindowSize()
    val compact = window.height < 480.dp
    val title = SYSTEM_FOLDERS.firstOrNull { it.first == folder }?.second ?: folder.removePrefix("tag:")
    val expandedFab by remember { derivedStateOf { !listState.canScrollBackward } }
    fun clearSelection() {
        selection = longArrayOf()
        confirmDelete = false
    }
    fun finishSearch() {
        focus.clearFocus()
        searching = false
        if (query.isNotEmpty()) viewModel.onSearchQueryChanged("")
    }
    fun openFolder(key: String) {
        unreadOnly = false
        if (!drawer.isClosed) scope.launch { drawer.close() }
        finishSearch()
        viewModel.selectFolder(key)
        scope.launch { listState.scrollToItem(0) }
    }
    BackHandler(selecting || searching || unreadOnly || drawer.isOpen) {
        when {
            drawer.isOpen -> scope.launch { drawer.close() }
            selecting -> clearSelection()
            searching -> finishSearch()
            else -> unreadOnly = false
        }
    }
    ModalNavigationDrawer(
        drawerState = drawer,
        gesturesEnabled = !selecting && !searching,
        drawerContent = {
            FolderMenu(
                accountEmail = accountEmail,
                current = folder,
                folders = folders,
                tags = tags,
                showDrafts = RemoteConfigManager.draftsEnabled,
                showFolders = RemoteConfigManager.foldersEnabled,
                onOpen = ::openFolder,
                onClose = { scope.launch { drawer.close() } },
                onSettings = {
                    scope.launch { drawer.close() }
                    onSettingsClick()
                },
            )
        },
    ) {
        Scaffold(
            modifier = Modifier.imePadding(),
            topBar = {
                Column(
                    Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                ) {
                    when {
                        selecting -> {
                            val read = selected.any { !it.read }
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                IconButton(::clearSelection) { Icon(Icons.Default.Close, "Отменить выбор") }
                                Text(
                                    "Выбрано: ${selected.size}",
                                    Modifier.weight(1f),
                                    style = MaterialTheme.typography.titleMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                IconButton({
                                    selection = visible.map { it.id }.toLongArray()
                                }, enabled = selected.size < visible.size) {
                                    Icon(Icons.Default.SelectAll, "Выбрать все показанные письма")
                                }
                                IconButton({
                                    viewModel.setRead(selected.filter { it.read != read }.map { it.id }, read)
                                    clearSelection()
                                }) {
                                    Icon(
                                        if (read) Icons.Outlined.MarkEmailRead else Icons.Outlined.MarkEmailUnread,
                                        if (read) "Отметить прочитанными" else "Отметить непрочитанными",
                                    )
                                }
                                IconButton({ confirmDelete = true }) {
                                    Icon(Icons.Outlined.DeleteOutline, "Удалить выбранные", tint = MaterialTheme.colorScheme.error)
                                }
                            }
                        }
                        searching -> {
                            val requester = remember { FocusRequester() }
                            TextField(
                                value = query,
                                onValueChange = {
                                    viewModel.onSearchQueryChanged(it)
                                    scope.launch { listState.scrollToItem(0) }
                                },
                                placeholder = { Text("Имя, адрес, тема или текст", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                leadingIcon = {
                                    IconButton(::finishSearch) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Закрыть поиск") }
                                },
                                trailingIcon = {
                                    if (query.isNotEmpty())
                                        IconButton({ viewModel.onSearchQueryChanged("") }) {
                                            Icon(Icons.Default.Close, "Очистить поиск")
                                        }
                                },
                                singleLine = true,
                                shape = RoundedCornerShape(18.dp),
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                keyboardActions = KeyboardActions(onSearch = {
                                    focus.clearFocus()
                                    viewModel.refresh()
                                }),
                                colors = TextFieldDefaults.colors(
                                    focusedContainerColor = MaterialTheme.colorScheme.surface,
                                    unfocusedContainerColor = MaterialTheme.colorScheme.surface,
                                    focusedIndicatorColor = Color.Transparent,
                                    unfocusedIndicatorColor = Color.Transparent,
                                ),
                                modifier = Modifier.fillMaxWidth().focusRequester(requester),
                            )
                            LaunchedEffect(Unit) { requester.requestFocus() }
                        }
                        else -> Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            FilledTonalIconButton(onClick = { scope.launch { drawer.open() } }, shape = RoundedCornerShape(14.dp)) {
                                Icon(Icons.Default.Menu, "Открыть меню папок")
                            }
                            Column(Modifier.weight(1f).padding(start = 8.dp)) {
                                Text(
                                    title,
                                    style = if (window.width < 360.dp) MaterialTheme.typography.titleMedium
                                        else MaterialTheme.typography.headlineSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (!compact) Text(
                                    accountEmail,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            IconButton(onClick = viewModel::markAllRead, enabled = unread > 0 || hasMore) {
                                Icon(Icons.Outlined.MarkEmailRead, "Отметить всё прочитанным")
                            }
                            IconButton({ searching = true }) { Icon(Icons.Default.Search, "Поиск писем") }
                            IconButton(onSupportClick) { Icon(Icons.Outlined.HelpOutline, "Поддержка") }
                        }
                    }
                    if (!selecting && !(compact && searching)) {
                        Row(
                            Modifier.fillMaxWidth().padding(start = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                FilterChip(
                                    selected = unreadOnly,
                                    onClick = {
                                        unreadOnly = !unreadOnly
                                        scope.launch { listState.scrollToItem(0) }
                                    },
                                    label = { Text(if (unread > 0) "Непрочитанные · $unread" else "Непрочитанные") },
                                    leadingIcon = if (unreadOnly) {{ Icon(Icons.Default.Check, null, Modifier.size(16.dp)) }} else null,
                                )
                            }
                            if (searching && query.isNotBlank())
                                Text("Найдено: ${visible.size}", style = MaterialTheme.typography.labelMedium)
                            else IconButton(viewModel::refresh, enabled = !refreshing) {
                                Icon(Icons.Default.Refresh, "Обновить почту", Modifier.size(20.dp))
                            }
                        }
                    }
                }
            },
            floatingActionButton = {
                if (!selecting && !searching) ExtendedFloatingActionButton(
                    onClick = onComposeClick,
                    expanded = expandedFab && !compact,
                    icon = { Icon(Icons.Default.Edit, if (expandedFab && !compact) null else "Написать письмо") },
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
                    if (maintenance)
                        item("maintenance") {
                            MessageStrip(
                                RemoteConfigManager.maintenanceMessage,
                                true,
                                Modifier.padding(bottom = 8.dp),
                            )
                        }
                    if (showMotd)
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
                    if (!refreshing && visible.isEmpty() && error == null) {
                        item("empty") {
                            val filtered = query.isNotBlank() || unreadOnly
                            EmptyState(
                                if (filtered) Icons.Default.SearchOff else Icons.Outlined.MarkEmailRead,
                                when {
                                    hasMore -> "В загруженных письмах совпадений нет"
                                    query.isNotBlank() -> "Ничего не найдено"
                                    unreadOnly -> "Всё прочитано"
                                    else -> "Писем пока нет"
                                },
                                if (hasMore) "Загрузите следующую страницу или измените фильтры"
                                else if (filtered) "Попробуйте изменить условия поиска"
                                else "Новые письма появятся здесь",
                                if (filtered) "Показать все письма" else "Обновить",
                                {
                                    if (filtered) openFolder(folder) else viewModel.refresh()
                                },
                                Modifier.fillMaxWidth().heightIn(min = 240.dp),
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
                    items(rows.mails, key = { it.id }, contentType = { "mail" }) { mail ->
                        val checked = mail.id in selectedIds
                        MailListItem(
                            mail = mail,
                            onClick = { onMailClick(mail.id) },
                            onStarClick = { viewModel.toggleImportant(mail.id, mail.important) },
                            onSelect = {
                                focus.clearFocus()
                                selection = if (checked) selection.filterNot { it == mail.id }.toLongArray()
                                    else selection + mail.id
                            },
                            selected = checked,
                            selecting = selecting,
                            modifier = Modifier.revealNewMail(mail.id, rows.arrival).padding(bottom = 6.dp),
                        )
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
    }
    if (confirmDelete && selecting) {
        val permanent = folder == "trash"
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(if (permanent) "Удалить навсегда?" else "Переместить в корзину?") },
            text = { Text("Выбрано писем: ${selected.size}") },
            confirmButton = {
                TextButton({
                    viewModel.batchDelete(selected.map { it.id })
                    clearSelection()
                }) { Text(if (permanent) "Удалить" else "В корзину", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton({ confirmDelete = false }) { Text("Отмена") } },
        )
    }
}

@Composable
private fun FolderMenu(
    accountEmail: String,
    current: String,
    folders: List<Folder>,
    tags: List<Tag>,
    showDrafts: Boolean,
    showFolders: Boolean,
    onOpen: (String) -> Unit,
    onClose: () -> Unit,
    onSettings: () -> Unit,
) {
    ModalDrawerSheet(
        modifier = Modifier.widthIn(max = (currentWindowSize().width - 40.dp).coerceIn(240.dp, 360.dp)),
        drawerContainerColor = MaterialTheme.colorScheme.surface,
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 20.dp, top = 12.dp, end = 8.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AccountAvatar(accountEmail)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("Xyecoc Mail", style = MaterialTheme.typography.titleMedium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(accountEmail, style = MaterialTheme.typography.bodySmall, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(onClose) { Icon(Icons.Default.Close, "Закрыть меню") }
        }
        HorizontalDivider()
        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 20.dp),
        ) {
            item { DrawerHeading("Главные папки") }
            items(SYSTEM_FOLDERS.filter { showDrafts || it.first != "draft" }) { (key, name) ->
                val icon = when (key) {
                    "inbox" -> Icons.Outlined.Inbox
                    "sent" -> Icons.AutoMirrored.Filled.Send
                    "important" -> Icons.Outlined.StarBorder
                    "draft" -> Icons.Outlined.Drafts
                    "trash" -> Icons.Outlined.DeleteOutline
                    else -> Icons.Outlined.Report
                }
                NavigationDrawerItem(
                    label = { Text(name) },
                    selected = current == key,
                    onClick = { onOpen(key) },
                    icon = { Icon(icon, null) },
                )
            }
            if (showFolders) {
                item { DrawerHeading("Мои папки") }
                if (folders.isEmpty()) item { EmptyMenuHint("Папок пока нет") }
                items(folders) { folder ->
                    NavigationDrawerItem(
                        label = { Text(folder.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                        selected = current == folder.name,
                        onClick = { onOpen(folder.name) },
                        icon = { Icon(Icons.Outlined.Folder, null) },
                        badge = { if (folder.unreadCount > 0) Text(folder.unreadCount.toString()) },
                    )
                }
            }
            item { DrawerHeading("Теги") }
            if (tags.isEmpty()) item { EmptyMenuHint("Тегов пока нет") }
            items(tags) { tag ->
                NavigationDrawerItem(
                    label = { Text(tag.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                    selected = current == "tag:${tag.name}",
                    onClick = { onOpen("tag:${tag.name}") },
                    icon = { TagMarker(tag.color) },
                )
            }
        }
        HorizontalDivider()
        NavigationDrawerItem(
            label = { Text("Настройки") },
            selected = false,
            onClick = onSettings,
            icon = { Icon(Icons.Outlined.Settings, null) },
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
        )
    }
}

@Composable
private fun DrawerHeading(text: String) {
    Text(
        text, Modifier.padding(start = 16.dp, top = 20.dp, bottom = 6.dp),
        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
    )
}

@Composable
private fun EmptyMenuHint(text: String) {
    Text(
        text, Modifier.padding(start = 16.dp, top = 8.dp, bottom = 8.dp),
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
