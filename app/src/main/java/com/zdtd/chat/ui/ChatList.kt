package com.zdtd.chat.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDrawerState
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.zdtd.chat.ChatUiState
import com.zdtd.chat.core.ChatConversation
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
                    Column(
                        Modifier.fillMaxWidth().background(colors.primaryContainer).padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        val name = state.me.displayName.ifBlank { "Мой профиль" }
                        Avatar(state.me.avatarBase64, name, colors.primary, 58.dp)
                        Text(name, color = colors.onPrimaryContainer, style = MaterialTheme.typography.titleMedium,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (state.me.statusText.isNotBlank()) {
                            Text(state.me.statusText, color = colors.onPrimaryContainer, style = MaterialTheme.typography.bodyMedium,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    DrawerAction("Мой профиль", Icons.Filled.Person) { fromMenu(onProfileClick) }
                    DrawerAction("QR-контакт", Icons.Filled.QrCode2) { fromMenu(onQrClick) }
                    if (onSettingsClick != null) {
                        HorizontalDivider(color = ZdtPalette.Divider)
                        DrawerAction("Настройки", Icons.Filled.Settings) { fromMenu(onSettingsClick) }
                    }
                }
            }
        },
    ) {
        ChatListContent(
            state = state,
            onOpenConversation = onOpenConversation,
            onProfileClick = onProfileClick,
            onQrClick = onQrClick,
            onCreateRoom = onCreateRoom,
            onClearChat = onClearChat,
            onMenuClick = {
                focus.clearFocus(force = true)
                scope.launch { drawer.open() }
            },
        )
    }
}

@Composable
private fun DrawerAction(label: String, icon: ImageVector, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 52.dp).padding(horizontal = 20.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(label, style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun ChatListContent(
    state: ChatUiState,
    onOpenConversation: (String) -> Unit,
    onProfileClick: () -> Unit,
    onQrClick: () -> Unit,
    onCreateRoom: () -> Unit,
    onClearChat: ((String) -> Boolean)?,
    onMenuClick: () -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var selectedForClear by remember { mutableStateOf<ChatConversation?>(null) }
    val colors = MaterialTheme.colorScheme
    val general = remember(state.conversations, state.communityJoined) {
        if (state.communityJoined) {
            (state.conversations.firstOrNull { it.id == "general" } ?: ChatConversation("general", ChatType.GENERAL))
                .copy(displayName = "Общий чат ZDT-D")
        } else null
    }
    val dialogs = remember(state.conversations, state.self.publicKeyHex) {
        state.conversations.filter { it.type != ChatType.GENERAL && it.id != state.self.publicKeyHex }
            .sortedByDescending { it.lastTs }
    }
    val filter = query.trim()
    val visibleGeneral = general?.takeIf { it.matches(filter) }
    val visibleDialogs = remember(dialogs, filter) { dialogs.filter { it.matches(filter) } }
    val onlineKeys = remember(state.onlinePeers) { state.onlinePeers.mapTo(HashSet()) { it.publicKeyHex } }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = colors.surface,
        topBar = {
            Surface(color = colors.surface) {
                Column(Modifier.statusBarsPadding().fillMaxWidth()) {
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = onMenuClick) { Icon(Icons.Filled.Menu, "Открыть меню") }
                        ChatsConnectionTitle(state, Modifier.weight(1f).padding(start = 12.dp))
                        IconButton(onClick = onQrClick) { Icon(Icons.Filled.QrCode2, "QR-контакт") }
                        IconButton(onClick = onProfileClick, modifier = Modifier.semantics { contentDescription = "Мой профиль" }) {
                            Avatar(state.me.avatarBase64, state.me.displayName, colors.primary, 32.dp)
                        }
                    }
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 8.dp),
                        singleLine = true,
                        shape = CircleShape,
                        textStyle = MaterialTheme.typography.bodyMedium,
                        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                        placeholder = { Text("Поиск по чатам", style = MaterialTheme.typography.bodyMedium) },
                        trailingIcon = if (query.isEmpty()) null else {
                            { IconButton(onClick = { query = "" }) { Icon(Icons.Filled.Close, "Очистить поиск") } }
                        },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = colors.surfaceContainerLow,
                            unfocusedContainerColor = colors.surfaceContainerLow,
                            unfocusedBorderColor = Color.Transparent,
                        ),
                    )
                    HorizontalDivider(color = ZdtPalette.Divider)
                }
            }
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = onCreateRoom,
                shape = CircleShape,
                containerColor = colors.primary,
                contentColor = colors.onPrimary,
            ) { Icon(Icons.Filled.Edit, "Создать закрытый чат") }
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.padding(padding).fillMaxSize(),
            contentPadding = PaddingValues(bottom = 88.dp),
        ) {
            visibleGeneral?.let { conversation ->
                item(key = conversation.id) {
                    ChatListRow(
                        conversation = conversation,
                        online = false,
                        onlineCount = state.onlineCount,
                        onClick = { onOpenConversation(conversation.id) },
                        onLongClick = onClearChat?.let { { selectedForClear = conversation } },
                    )
                }
            }
            items(visibleDialogs, key = { it.id }) { conversation ->
                ChatListRow(
                    conversation = conversation,
                    online = conversation.id in onlineKeys,
                    onClick = { onOpenConversation(conversation.id) },
                    onLongClick = onClearChat?.let { { selectedForClear = conversation } },
                )
            }
            if (visibleDialogs.isEmpty() && (filter.isEmpty() || visibleGeneral == null)) {
                item(key = "empty") { ChatListEmpty(search = filter.isNotEmpty(), communityJoined = state.communityJoined) }
            }
        }
    }
    selectedForClear?.takeIf { it.type != ChatType.GENERAL || state.communityJoined }?.let { chat ->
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
}

@Composable
private fun ChatsConnectionTitle(state: ChatUiState, modifier: Modifier = Modifier) {
    val title = when (state.connectionLabel) {
        "Подключение…" -> "Подключение"
        "Нет соединения" -> "Нет соединения"
        "Ожидание пиров" -> "Поиск пиров"
        else -> "Чаты"
    }
    val link = state.transports.firstOrNull { it.name == "YGG" }
    val extra = when {
        state.pollingPeers -> " · опрос"
        state.connectionLabel == "Локальная сеть" -> " · LAN"
        link?.latencyMs != null -> " · YGG ${link.latencyMs} мс"
        else -> ""
    }
    Column(modifier.padding(vertical = 4.dp)) {
        Crossfade(targetState = title, animationSpec = tween(200), label = "chat-connection") { label ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    label, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
                )
                if (label == "Подключение" || label == "Поиск пиров") ConnectionDots()
            }
        }
        Text(
            "Онлайн ${state.onlineCount}$extra", style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ConnectionDots() {
    val phase by rememberInfiniteTransition(label = "connection-dots").animateFloat(
        initialValue = 0f, targetValue = 3.99f,
        animationSpec = infiniteRepeatable(tween(1_600, easing = LinearEasing)), label = "phase",
    )
    Box(Modifier.width(18.dp)) {
        Text(".".repeat(phase.toInt().coerceIn(0, 3)), style = MaterialTheme.typography.titleMedium, maxLines = 1)
    }
}

@Composable
private fun ChatListRow(
    conversation: ChatConversation,
    online: Boolean,
    onClick: () -> Unit,
    onlineCount: Int = 0,
    onLongClick: (() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val pinned = conversation.type == ChatType.GENERAL
    val fallbackName = if (conversation.type == ChatType.ROOM) "Закрытый чат" else "Личный чат"
    val name = conversation.displayName.ifBlank { conversation.cryptoId.ifBlank { fallbackName } }
    val preview = conversation.lastText.ifBlank {
        when {
            !pinned -> "Сообщений пока нет"
            onlineCount > 0 -> "Участников онлайн: $onlineCount"
            else -> "Нет участников онлайн"
        }
    }
    Column(
        Modifier.fillMaxWidth().background(if (pinned) colors.surfaceContainerLow else colors.surface)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick, onLongClickLabel = "Действия с чатом"),
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 72.dp).padding(horizontal = 14.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            if (pinned) {
                Box(Modifier.size(54.dp).background(colors.primaryContainer, CircleShape), contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.Forum, contentDescription = null, tint = colors.onPrimaryContainer)
                }
            } else {
                Avatar(conversation.avatarBase64, name, colors.secondary, 54.dp, online)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (conversation.encrypted) {
                        Icon(Icons.Filled.Lock, "Сквозное шифрование", tint = ZdtPalette.Green, modifier = Modifier.size(14.dp))
                    }
                    Text(
                        name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                    )
                    if (conversation.lastTs > 0L) {
                        Text(chatListTime(conversation.lastTs), color = ZdtPalette.TextMuted, style = MaterialTheme.typography.labelSmall)
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        preview, color = ZdtPalette.TextMuted, style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                    )
                    if (pinned) Icon(Icons.Filled.PushPin, "Закреплено", tint = colors.onSurfaceVariant, modifier = Modifier.size(14.dp))
                    if (conversation.unread > 0) UnreadBadge(conversation.unread)
                }
            }
        }
        HorizontalDivider(Modifier.padding(start = 80.dp), color = ZdtPalette.Divider)
    }
}

@Composable
private fun UnreadBadge(count: Int) {
    Badge(
        modifier = Modifier.semantics { contentDescription = "Непрочитанных: $count" },
        containerColor = MaterialTheme.colorScheme.primary,
        contentColor = MaterialTheme.colorScheme.onPrimary,
    ) { Text(if (count > 99) "99+" else count.toString()) }
}

@Composable
private fun ChatListEmpty(search: Boolean, communityJoined: Boolean) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 28.dp, vertical = 36.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(if (search) "Ничего не найдено" else "Пока нет диалогов", style = MaterialTheme.typography.titleMedium)
        Text(
            when {
                search -> "Попробуйте другое имя, ID или слово из последнего сообщения."
                communityJoined -> "Откройте QR-контакт или нажмите на автора сообщения в общем чате."
                else -> "Откройте QR-контакт, чтобы начать диалог."
            },
            textAlign = TextAlign.Center, color = ZdtPalette.TextMuted, style = MaterialTheme.typography.bodyMedium,
        )
    }
}

private fun ChatConversation.matches(query: String): Boolean =
    query.isEmpty() || displayName.contains(query, true) || cryptoId.contains(query, true) || lastText.contains(query, true)
