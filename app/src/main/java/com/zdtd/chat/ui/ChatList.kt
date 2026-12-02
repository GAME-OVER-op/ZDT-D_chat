package com.zdtd.chat.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDrawerState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.zdtd.chat.ChatUiState
import com.zdtd.chat.core.ChatConversation
import com.zdtd.chat.core.ChatPeer
import com.zdtd.chat.core.ChatType
import com.zdtd.chat.ui.theme.ZdtPalette
import kotlinx.coroutines.launch

@Composable
fun ChatListScreen(
    state: ChatUiState,
    onOpenConversation: (String) -> Unit,
    onProfileClick: () -> Unit,
    onQrClick: () -> Unit,
    modifier: Modifier = Modifier,
    onCreateRoom: () -> Unit = {},
    onClearChat: ((String) -> Boolean)? = null,
    onSettingsClick: (() -> Unit)? = null,
    interactive: Boolean = true,
) {
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val colors = MaterialTheme.colorScheme
    LaunchedEffect(interactive) {
        if (!interactive) drawer.snapTo(DrawerValue.Closed)
    }
    fun fromMenu(action: () -> Unit) {
        scope.launch {
            drawer.close()
            action()
        }
    }

    ModalNavigationDrawer(
        drawerState = drawer,
        gesturesEnabled = interactive && drawer.isOpen,
        modifier = modifier.fillMaxSize(),
        drawerContent = {
            ModalDrawerSheet(
                drawerState = drawer,
                modifier = Modifier.widthIn(max = 320.dp),
                drawerShape = RectangleShape,
                drawerContainerColor = colors.surface,
            ) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Row(
                        Modifier.fillMaxWidth().background(colors.surfaceContainerLow).padding(16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val name = state.me.displayName.ifBlank { "Мой профиль" }
                        Avatar(state.me.avatarBase64, name, colors.secondary, 42.dp, decorative = true)
                        Column(Modifier.weight(1f)) {
                            Text(name, color = colors.onSurface, style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.semantics { heading() },
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                            if (state.me.statusText.isNotBlank()) {
                                Text(state.me.statusText, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                    ListSection("Аккаунт")
                    MenuAction("Мой профиль", Icons.Filled.Person) { fromMenu(onProfileClick) }
                    MenuAction("QR-контакт", Icons.Filled.QrCode2) { fromMenu(onQrClick) }
                    if (onSettingsClick != null) {
                        ListSection("Приложение")
                        MenuAction("Настройки", Icons.Filled.Settings) { fromMenu(onSettingsClick) }
                    }
                }
            }
        },
    ) {
        ChatListContent(
            conversations = state.conversations,
            communityJoined = state.communityJoined,
            selfKey = state.self.publicKeyHex,
            onlinePeers = state.onlinePeers,
            knownPeers = state.knownPeers,
            onlineCount = state.onlineCount,
            connectionLabel = state.connectionLabel,
            displayName = state.me.displayName,
            profileAvatar = state.me.avatarBase64,
            onOpenConversation = onOpenConversation,
            onProfileClick = onProfileClick,
            onQrClick = onQrClick,
            onCreateRoom = onCreateRoom,
            onClearChat = onClearChat,
            interactive = interactive,
            onMenuClick = {
                focus.clearFocus(force = true)
                scope.launch { drawer.open() }
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChatListContent(
    conversations: List<ChatConversation>,
    communityJoined: Boolean,
    selfKey: String,
    onlinePeers: List<ChatPeer>,
    knownPeers: List<ChatPeer>,
    onlineCount: Int,
    connectionLabel: String,
    displayName: String,
    profileAvatar: String,
    onOpenConversation: (String) -> Unit,
    onProfileClick: () -> Unit,
    onQrClick: () -> Unit,
    onCreateRoom: () -> Unit,
    onClearChat: ((String) -> Boolean)?,
    interactive: Boolean,
    onMenuClick: () -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var folder by rememberSaveable { mutableStateOf(ChatFolder.ALL) }
    val searchFocus = remember { FocusRequester() }
    val focus = LocalFocusManager.current
    fun closeSearch() {
        focus.clearFocus(force = true)
        query = ""
        searchOpen = false
    }
    BackHandler(enabled = searchOpen && interactive, onBack = ::closeSearch)
    var selectedForClear by remember { mutableStateOf<ChatConversation?>(null) }
    var actionChat by remember { mutableStateOf<ChatConversation?>(null) }
    var infoChat by remember { mutableStateOf<ChatConversation?>(null) }
    val colors = MaterialTheme.colorScheme
    val searchMotion = bubbleAppear()
    val general = remember(conversations, communityJoined) {
        if (communityJoined) {
            (conversations.firstOrNull { it.id == "general" } ?: ChatConversation("general", ChatType.GENERAL))
                .copy(displayName = "Общий чат ZDT-D")
        } else null
    }
    val dialogs = remember(conversations, selfKey) {
        conversations.filter { it.type != ChatType.GENERAL && it.id != selfKey }
            .sortedByDescending { it.lastTs }
    }
    val filter = query.trim()
    val visibleGeneral = general?.takeIf { folder.accepts(it) && it.matches(filter) }
    val visibleDialogs = remember(dialogs, folder, filter) { dialogs.filter { folder.accepts(it) && it.matches(filter) } }
    val onlineKeys = remember(onlinePeers) { onlinePeers.mapTo(HashSet()) { it.publicKeyHex } }
    val unreadTabCount = dialogs.sumOf { it.unread } + (general?.unread ?: 0)
    val unreadDividerMotion = unreadDividerMotion()
    // Как в классическом чате: одна черта отделяет уже прочитанное от новых сообщений.
    val dividerBeforeGeneral = folder == ChatFolder.ALL && filter.isEmpty() && (general?.unread ?: 0) > 0
    val dividerBeforeDialogs = folder == ChatFolder.ALL && filter.isEmpty() &&
        (general?.unread ?: 0) <= 0 && (visibleDialogs.firstOrNull()?.unread ?: 0) > 0
    val showSections = visibleGeneral != null && folder == ChatFolder.ALL && filter.isEmpty()

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = colors.surface,
        topBar = {
            Surface(color = colors.surfaceContainerLow) {
                Column(Modifier.statusBarsPadding().fillMaxWidth()) {
                    AnimatedContent(searchOpen, transitionSpec = { searchMotion.asContentTransform() }, label = "chat-list-search") { searching ->
                        if (searching) {
                            Row(Modifier.fillMaxWidth().navigationInteraction(searchOpen && interactive).padding(start = 4.dp, end = 12.dp, top = 2.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                IconButton(onClick = ::closeSearch) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Закрыть поиск") }
                                OutlinedTextField(
                                    value = query,
                                    onValueChange = { query = it.take(160) },
                                    modifier = Modifier.weight(1f).focusRequester(searchFocus),
                                    singleLine = true,
                                    shape = MaterialTheme.shapes.small,
                                    textStyle = MaterialTheme.typography.bodyLarge,
                                    placeholder = { Text("Поиск по чатам") },
                                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                    keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
                                    trailingIcon = if (query.isEmpty()) null else {
                                        { IconButton(onClick = { query = "" }) { Icon(Icons.Filled.Close, "Очистить поиск") } }
                                    },
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedContainerColor = colors.surface,
                                        unfocusedContainerColor = colors.surface,
                                        focusedBorderColor = colors.secondary,
                                        unfocusedBorderColor = colors.outlineVariant,
                                        cursorColor = colors.secondary,
                                    ),
                                )
                            }
                            LaunchedEffect(searchOpen) { if (searchOpen && interactive && query.isEmpty()) searchFocus.requestFocus() }
                        } else {
                            ChatListHeader(
                                onlineCount = onlineCount, connectionLabel = connectionLabel,
                                displayName = displayName, avatar = profileAvatar,
                                onMenu = onMenuClick, onSearch = { searchOpen = true }, onQr = onQrClick, onProfile = onProfileClick,
                                modifier = Modifier.navigationInteraction(!searchOpen && interactive),
                            )
                        }
                    }
                    FolderStrip(folder, unreadTabCount) { folder = it }
                    HorizontalDivider(color = ZdtPalette.Divider)
                }
            }
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = onCreateRoom,
                modifier = Modifier.bubbleAppearOnce("chat-list-fab"),
                shape = MaterialTheme.shapes.medium,
                containerColor = colors.primary,
                contentColor = colors.onPrimary,
            ) { Icon(Icons.Filled.Edit, "Создать закрытый чат") }
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.padding(padding).fillMaxSize().testTag("chat-list"),
            contentPadding = PaddingValues(bottom = 88.dp),
        ) {
            if (showSections) item(key = ListSectionKey.COMMUNITY) { ListSection("Сообщество") }
            if (dividerBeforeGeneral) {
                item(key = "unread-divider") {
                    ChatUnreadDivider(visible = true, motion = unreadDividerMotion)
                }
            }
            visibleGeneral?.let { conversation ->
                item(key = conversation.id) {
                    ChatListRow(
                        conversation = conversation,
                        online = false,
                        onlineCount = onlineCount,
                        onClick = { onOpenConversation(conversation.id) },
                        onLongClick = { actionChat = conversation },
                    )
                }
            }
            if (showSections) item(key = ListSectionKey.DIALOGS) { ListSection("Переписки") }
            if (!dividerBeforeGeneral) {
                item(key = "unread-divider") {
                    ChatUnreadDivider(visible = dividerBeforeDialogs, motion = unreadDividerMotion)
                }
            }
            items(visibleDialogs, key = { it.id }, contentType = { "dialog" }) { conversation ->
                ChatListRow(
                    conversation = conversation,
                    online = conversation.id in onlineKeys,
                    onClick = { onOpenConversation(conversation.id) },
                    onLongClick = { actionChat = conversation },
                )
            }
            if (visibleDialogs.isEmpty() && (visibleGeneral == null || folder == ChatFolder.ALL && filter.isEmpty())) {
                item(key = "empty") {
                    ChatListEmpty(
                        search = filter.isNotEmpty(), folder = folder, communityJoined = communityJoined,
                        onClearSearch = ::closeSearch, onCreateRoom = onCreateRoom, onQrClick = onQrClick,
                    )
                }
            }
        }
    }
    selectedForClear?.takeIf { it.type != ChatType.GENERAL || communityJoined }?.let { chat ->
        var error by remember(chat.id) { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { selectedForClear = null },
            title = { Text("Очистить чат у себя?") },
            text = { Text(if (error) "Не удалось очистить историю." else "Сообщения исчезнут только на этом устройстве. Чат и его ключ останутся.") },
            confirmButton = {
                TextButton(onClick = {
                    if (onClearChat?.invoke(chat.id) == true) selectedForClear = null else error = true
                }) { Text("Очистить", color = colors.error) }
            },
            dismissButton = { TextButton(onClick = { selectedForClear = null }) { Text("Отмена") } },
        )
    }
    actionChat?.let { chat ->
        ModalBottomSheet(onDismissRequest = { actionChat = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
                ListSection("Действия с чатом")
                MenuAction("Открыть", Icons.AutoMirrored.Filled.OpenInNew) { actionChat = null; onOpenConversation(chat.id) }
                MenuAction("Информация о чате", Icons.Filled.Info) { actionChat = null; infoChat = chat }
                // Без колбэка очистка невозможна, поэтому пункт не предлагаем.
                if (onClearChat != null && (chat.type != ChatType.GENERAL || communityJoined)) {
                    MenuAction("Очистить у себя", Icons.Filled.DeleteOutline, destructive = true) {
                        actionChat = null; selectedForClear = chat
                    }
                }
            }
        }
    }
    infoChat?.let { chat ->
        val participants = remember(chat, knownPeers) {
            knownPeers.filter { peer -> !peer.isSelf && (chat.type != ChatType.PRIVATE || peer.publicKeyHex == chat.peerKeyHex) }
                .sortedByDescending { it.lastSeenAtMs }
        }
        ModalBottomSheet(onDismissRequest = { infoChat = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            ChatInfoSheet(
                conversation = chat,
                isPrivate = chat.type == ChatType.PRIVATE,
                isRoom = chat.type == ChatType.ROOM,
                participants = participants,
                // Список не загружает вложения: null скрывает секцию вместо ложной пустоты.
                attachments = null,
                showActions = false,
                onClose = { infoChat = null },
            )
        }
    }
}

@Composable
private fun MenuAction(label: String, icon: ImageVector, destructive: Boolean = false, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).heightIn(min = 48.dp)
        .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Icon(icon, null, tint = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.secondary,
            modifier = Modifier.size(20.dp))
        Text(label, style = MaterialTheme.typography.bodyLarge,
            color = if (destructive) MaterialTheme.colorScheme.error else ZdtPalette.TextPrimary)
    }
}

@Composable
private fun ChatListHeader(
    onlineCount: Int, connectionLabel: String, displayName: String, avatar: String,
    onMenu: () -> Unit, onSearch: () -> Unit, onQr: () -> Unit, onProfile: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val tools: @Composable () -> Unit = {
        IconButton(onClick = onQr) { Icon(Icons.Filled.QrCode2, "QR-контакт", tint = colors.secondary) }
        IconButton(onClick = onSearch) { Icon(Icons.Filled.Search, "Поиск") }
    }
    BoxWithConstraints(modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
        // Четыре кнопки не должны вытеснять заголовок при увеличении шрифта.
        val split = maxWidth - 192.dp < 112.dp * LocalDensity.current.fontScale
        Column {
            Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onMenu) { Icon(Icons.Filled.Menu, "Открыть меню") }
                Column(Modifier.weight(1f).padding(horizontal = 4.dp, vertical = 4.dp)) {
                    Text("ZDT Чат", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                        modifier = Modifier.semantics { heading() })
                    if (!split) ChatConnectionStatus(onlineCount, connectionLabel)
                }
                if (!split) tools()
                IconButton(onClick = onProfile, modifier = Modifier.semantics { contentDescription = "Мой профиль" }) {
                    Avatar(avatar, displayName, colors.secondary, 30.dp, decorative = true)
                }
            }
            if (split) {
                Row(Modifier.fillMaxWidth().padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    ChatConnectionStatus(onlineCount, connectionLabel, Modifier.weight(1f))
                    tools()
                }
            }
        }
    }
}

@Composable
private fun ChatConnectionStatus(onlineCount: Int, connectionLabel: String, modifier: Modifier = Modifier) {
    val status = if (onlineCount > 0) "В сети: $onlineCount"
    else connectionLabel.trim().ifEmpty { "Поиск участников…" }
    val color = if (onlineCount > 0) ZdtPalette.Green else MaterialTheme.colorScheme.onSurfaceVariant
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        if (status == "Подключение…") {
            CircularProgressIndicator(modifier = Modifier.size(11.dp), strokeWidth = 1.5.dp, color = color)
        } else {
            OnlineDot(modifier = Modifier.size(6.dp), color = color)
        }
        Text(status, style = MaterialTheme.typography.labelMedium, color = color, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun FolderStrip(folder: ChatFolder, unread: Int, onSelect: (ChatFolder) -> Unit) {
    val colors = MaterialTheme.colorScheme
    LazyRow(modifier = Modifier.fillMaxWidth().selectableGroup().testTag("chat-folders"),
        contentPadding = PaddingValues(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        items(ChatFolder.entries, key = { it.name }) { item ->
            val selected = item == folder
            Box(Modifier.selectable(selected, role = Role.Tab, onClick = { onSelect(item) })
                .heightIn(min = 48.dp).widthIn(min = 48.dp), contentAlignment = Alignment.Center) {
                Row(Modifier.background(if (selected) colors.secondaryContainer else Color.Transparent, MaterialTheme.shapes.small)
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                    horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(item.label, style = MaterialTheme.typography.labelLarge, maxLines = 1,
                        color = if (selected) colors.onSecondaryContainer else colors.onSurfaceVariant)
                    if (item == ChatFolder.UNREAD && unread > 0) UnreadBadge(unread)
                }
            }
        }
    }
}

// Enum-ключи не пересекаются со строковыми идентификаторами переписок в LazyColumn.
private enum class ListSectionKey { COMMUNITY, DIALOGS }

@Composable
private fun ListSection(label: String) {
    Text(label, Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLow)
        .padding(horizontal = 16.dp, vertical = 4.dp).semantics { heading() },
        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
}

@Composable
private fun ChatListRow(
    conversation: ChatConversation,
    online: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onlineCount: Int = 0,
    onLongClick: (() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val pinned = conversation.type == ChatType.GENERAL
    val fallbackName = if (conversation.type == ChatType.ROOM) "Закрытый чат" else "Личный чат"
    val name = conversation.displayName.ifBlank { conversation.cryptoId.ifBlank { fallbackName } }
    val preview = chatListPreview(conversation.lastText, pinned, onlineCount)
    val largeText = LocalDensity.current.fontScale >= 1.4f
    val hasMeta = conversation.lastTs > 0L || pinned || conversation.unread > 0
    val time: @Composable () -> Unit = {
        if (conversation.lastTs > 0L) {
            Text(remember(conversation.lastTs) { chatListTime(conversation.lastTs) }, color = colors.onSurfaceVariant,
                style = MaterialTheme.typography.labelMedium)
        }
    }
    val markers: @Composable () -> Unit = {
        if (pinned) Icon(Icons.Filled.PushPin, "Закреплено", tint = colors.onSurfaceVariant, modifier = Modifier.size(14.dp))
        if (conversation.unread > 0) {
            UnreadBadge(conversation.unread, Modifier.semantics { contentDescription = "Непрочитанных: ${conversation.unread}" }
                .unreadDividerAppear("unread-${conversation.id}"))
        }
    }
    Column(
        modifier.fillMaxWidth()
            .combinedClickable(role = Role.Button, onClick = onClick, onLongClick = onLongClick, onLongClickLabel = "Действия с чатом"),
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 14.dp, vertical = 7.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            if (pinned) {
                Box(Modifier.size(42.dp).background(colors.secondaryContainer, CircleShape), contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.Forum, contentDescription = null, tint = colors.onSecondaryContainer, modifier = Modifier.size(21.dp))
                }
            } else {
                Avatar(conversation.avatarBase64, name, colors.secondary, 42.dp, online, decorative = true)
            }
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(name, style = MaterialTheme.typography.titleMedium,
                        fontWeight = if (conversation.unread > 0) FontWeight.Bold else FontWeight.Medium,
                        maxLines = if (largeText) 2 else 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    if (conversation.encrypted) {
                        Icon(Icons.Filled.Lock, "Сквозное шифрование", tint = colors.secondary, modifier = Modifier.size(13.dp))
                    }
                }
                Text(preview, color = if (conversation.unread > 0) colors.onSurface else colors.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium, maxLines = if (largeText) 2 else 1, overflow = TextOverflow.Ellipsis)
                if (largeText && hasMeta) {
                    Row(Modifier.padding(top = 3.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)) { time(); markers() }
                }
            }
            if (!largeText && hasMeta) {
                Column(modifier = Modifier.align(Alignment.Top).padding(top = 2.dp), horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    time()
                    if (pinned || conversation.unread > 0) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) { markers() }
                    }
                }
            }
        }
        HorizontalDivider(Modifier.padding(start = 66.dp), color = ZdtPalette.Divider)
    }
}

@Composable
private fun UnreadBadge(count: Int, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Box(modifier.background(colors.secondary, CircleShape).defaultMinSize(minWidth = 20.dp, minHeight = 18.dp)
        .padding(horizontal = 5.dp), contentAlignment = Alignment.Center) {
        Text(if (count > 99) "99+" else count.toString(), style = MaterialTheme.typography.labelSmall, color = colors.onSecondary)
    }
}

private val chatListFileName = Regex("(?i)^[^\\s.]+\\.[a-z0-9]{1,5}$")

/** В хранилище предпросмотр — просто последний текст; вложения приходят именем файла. */
private fun chatListPreview(raw: String, pinned: Boolean, onlineCount: Int): String {
    if (raw.isBlank()) return when {
        !pinned -> "Сообщений пока нет"
        onlineCount > 0 -> "Участников онлайн: $onlineCount"
        else -> "Нет участников онлайн"
    }
    val text = raw.replace('\n', ' ').replace('\r', ' ').replace(Regex("\\s+"), " ").trim()
    return when {
        text.endsWith(".m4a", ignoreCase = true) -> "Голосовое сообщение"
        text.endsWith(".jpg", ignoreCase = true) || text.endsWith(".jpeg", ignoreCase = true) ||
            text.endsWith(".png", ignoreCase = true) || text.endsWith(".webp", ignoreCase = true) -> "Фото"
        text.endsWith(".mp4", ignoreCase = true) || text.endsWith(".mkv", ignoreCase = true) ||
            text.endsWith(".webm", ignoreCase = true) -> "Видео"
        chatListFileName.matches(text) -> "Файл: $text"
        else -> text
    }
}

@Composable
private fun ChatUnreadDivider(visible: Boolean, motion: EnterExitMotion) {
    AnimatedVisibility(visible = visible, enter = motion.enter, exit = motion.exit, label = "chat-unread-divider") {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp).testTag("chat-unread-divider"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "Новые сообщения", modifier = Modifier.padding(end = 10.dp),
                color = MaterialTheme.colorScheme.secondary, style = MaterialTheme.typography.labelMedium,
            )
            HorizontalDivider(Modifier.weight(1f), color = MaterialTheme.colorScheme.outlineVariant)
        }
    }
}

@Composable
private fun ChatListEmpty(
    search: Boolean,
    folder: ChatFolder,
    communityJoined: Boolean,
    onClearSearch: () -> Unit,
    onCreateRoom: () -> Unit,
    onQrClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        val icon = when {
            search -> Icons.Filled.Search
            folder == ChatFolder.UNREAD -> Icons.Filled.Info
            else -> Icons.Filled.Forum
        }
        Box(Modifier.size(42.dp).background(colors.surfaceContainer, CircleShape), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.size(20.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(when {
                search -> "Ничего не найдено"
                folder == ChatFolder.UNREAD -> "Всё прочитано"
                folder == ChatFolder.ROOMS -> "Пока нет групп"
                else -> "Пока нет диалогов"
            }, style = MaterialTheme.typography.titleMedium, color = colors.onSurface, modifier = Modifier.semantics { heading() })
            Text(when {
                search -> "Попробуйте другое имя, ID или слово из последнего сообщения."
                folder == ChatFolder.UNREAD -> "Новые сообщения появятся здесь."
                folder == ChatFolder.ROOMS -> "Создайте закрытый чат или войдите в группу по приглашению."
                communityJoined -> "Откройте QR-контакт или нажмите на автора сообщения в общем чате."
                else -> "Откройте QR-контакт, чтобы начать диалог."
            }, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
            val action = when {
                search -> "Сбросить поиск" to onClearSearch
                folder == ChatFolder.ROOMS -> "Создать закрытый чат" to onCreateRoom
                folder != ChatFolder.UNREAD -> "Открыть QR-контакт" to onQrClick
                else -> null
            }
            action?.let { (label, onClick) ->
                TextButton(onClick = onClick, modifier = Modifier.heightIn(min = 48.dp),
                    shape = MaterialTheme.shapes.small, colors = ButtonDefaults.textButtonColors(contentColor = colors.secondary)) {
                    Text(label)
                }
            }
        }
    }
}

private enum class ChatFolder(val label: String) {
    ALL("Все"), PRIVATE("Личные"), ROOMS("Группы"), UNREAD("Непрочитанные");

    fun accepts(chat: ChatConversation): Boolean = when (this) {
        ALL -> true
        PRIVATE -> chat.type == ChatType.PRIVATE
        ROOMS -> chat.type == ChatType.ROOM
        UNREAD -> chat.unread > 0
    }
}

private fun ChatConversation.matches(query: String): Boolean =
    query.isEmpty() || displayName.contains(query, true) || cryptoId.contains(query, true) || lastText.contains(query, true)
