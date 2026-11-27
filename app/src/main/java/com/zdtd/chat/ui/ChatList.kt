package com.zdtd.chat.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.FloatingActionButton
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.*
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Badge
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.zdtd.chat.ChatUiState
import com.zdtd.chat.core.ChatConversation
import com.zdtd.chat.core.ChatType
import com.zdtd.chat.ui.theme.ZdtPalette

/**
 * Экран списка чатов в стиле Telegram: общий чат закреплён сверху, ниже — личные диалоги.
 */
@Composable
fun ChatListScreen(
    state: ChatUiState,
    onOpenConversation: (String) -> Unit,
    onProfileClick: () -> Unit,
    onQrClick: () -> Unit,
    modifier: Modifier = Modifier,
    onCreateRoom: () -> Unit = {},
    onClearChat: ((String) -> Boolean)? = null,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var selectedForClear by remember { mutableStateOf<ChatConversation?>(null) }
    val colors = MaterialTheme.colorScheme
    val general = remember(state.conversations) {
        (state.conversations.firstOrNull { it.id == "general" } ?: ChatConversation("general", ChatType.GENERAL))
            .copy(displayName = "Общий чат ZDT-D")
    }
    val privateChats = remember(state.conversations, state.self.publicKeyHex) {
        state.conversations.filter { it.type != ChatType.GENERAL && it.id != state.self.publicKeyHex }
            .sortedByDescending { it.lastTs }
    }
    val filter = query.trim()
    val visiblePrivate = remember(privateChats, filter) { privateChats.filter { it.matches(filter) } }
    val visibleGeneral = general.matches(filter)
    val onlineKeys = remember(state.onlinePeers) { state.onlinePeers.mapTo(HashSet()) { it.publicKeyHex } }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            Surface(
                modifier = Modifier.fillMaxWidth().statusBarsPadding().padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 6.dp),
                shape = RoundedCornerShape(24.dp), color = colors.surface.copy(alpha = 0.96f),
                border = BorderStroke(1.dp, colors.outline.copy(alpha = 0.18f)),
            ) {
                Row(Modifier.height(58.dp).padding(start = 16.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { ChatsConnectionTitle(state) }
                    IconButton(onClick = onQrClick) {
                        Icon(Icons.Filled.QrCode2, contentDescription = "QR-контакт")
                    }
                    IconButton(onClick = onProfileClick, modifier = Modifier.semantics { contentDescription = "Мой профиль" }) {
                        Avatar(state.me.avatarBase64, state.me.displayName, ZdtPalette.BrandRed, 32.dp)
                    }
                }
            }
        },
        floatingActionButton = {
            FloatingActionButton(onClick = onCreateRoom) { Icon(Icons.Filled.Add, "Создать закрытый чат") }
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                singleLine = true,
                shape = CircleShape,
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                placeholder = { Text("Поиск по чатам") },
                trailingIcon = if (query.isEmpty()) null else {
                    { IconButton(onClick = { query = "" }) { Icon(Icons.Filled.Close, "Очистить поиск") } }
                },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = colors.surfaceContainerLow,
                    unfocusedContainerColor = colors.surfaceContainerLow,
                    unfocusedBorderColor = Color.Transparent,
                ),
            )
            LazyColumn(
                modifier = Modifier.fillMaxSize().weight(1f),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 84.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (visibleGeneral) {
                    item(key = "general") {
                        CommunityCard(general, state.onlineCount, { onOpenConversation("general") },
                            onLongClick = onClearChat?.let { { selectedForClear = general } })
                    }
                }
                if (visiblePrivate.isNotEmpty() || filter.isEmpty()) {
                    item(key = "header-private") { SectionHeader("Диалоги") }
                    items(visiblePrivate, key = { it.id }) { conversation ->
                        ChatListRow(
                            conversation = conversation,
                            online = conversation.id in onlineKeys,
                            onClick = { onOpenConversation(conversation.id) },
                            onLongClick = onClearChat?.let { { selectedForClear = conversation } },
                        )
                    }
                }
                if (visiblePrivate.isEmpty() && (filter.isEmpty() || !visibleGeneral)) {
                    item(key = "empty") { ChatListEmpty(search = filter.isNotEmpty()) }
                }
            }
        }
    }
    selectedForClear?.let { chat ->
        var error by remember(chat.id) { mutableStateOf(false) }
        AlertDialog(onDismissRequest = { selectedForClear = null }, title = { Text("Очистить чат у себя?") },
            text = { Text(if (error) "Не удалось очистить историю." else "Сообщения исчезнут только на этом устройстве. Чат и его ключ останутся.") },
            confirmButton = { TextButton(onClick = {
                if (onClearChat?.invoke(chat.id) == true) selectedForClear = null else error = true
            }) { Text("Очистить", color = colors.error) } },
            dismissButton = { TextButton(onClick = { selectedForClear = null }) { Text("Отмена") } })
    }
}

@Composable
private fun ChatsConnectionTitle(state: ChatUiState) {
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
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Crossfade(targetState = title, modifier = Modifier.weight(1f, fill = false), animationSpec = tween(200), label = "chat-connection") { label ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(label, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false))
                if (label == "Подключение" || label == "Поиск пиров") ConnectionDots()
            }
        }
        Text("Онлайн ${state.onlineCount}$extra", modifier = Modifier.padding(start = 6.dp).widthIn(max = 110.dp),
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun ConnectionDots() {
    val phase by rememberInfiniteTransition(label = "connection-dots").animateFloat(
        initialValue = 0f, targetValue = 3.99f, animationSpec = infiniteRepeatable(tween(1_600, easing = LinearEasing)), label = "phase",
    )
    Box(Modifier.width(13.dp)) { Text(".".repeat(phase.toInt().coerceIn(0, 3)), style = MaterialTheme.typography.titleMedium, maxLines = 1) }
}

@Composable
private fun SectionHeader(text: String) {
    Text(
        text = text,
        color = MaterialTheme.colorScheme.onSurface,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(start = 4.dp, top = 14.dp, bottom = 4.dp),
    )
}

@Composable
private fun ChatListRow(conversation: ChatConversation, online: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = MaterialTheme.shapes.large,
        color = colors.surfaceContainerLow, modifier = modifier.fillMaxWidth().clip(MaterialTheme.shapes.large)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick, onLongClickLabel = "Действия с чатом"),
    ) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            val name = conversation.displayName.ifBlank { conversation.cryptoId.ifBlank { "Личный чат" } }
            Avatar(conversation.avatarBase64, name, colors.secondary, 46.dp, online)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = name, style = MaterialTheme.typography.titleSmall, maxLines = 1,
                        overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                    )
                    if (conversation.lastTs > 0L) {
                        Text(chatListTime(conversation.lastTs), color = ZdtPalette.TextMuted, style = MaterialTheme.typography.labelSmall)
                    }
                }
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = conversation.lastText.ifBlank { "Сообщений пока нет" },
                        color = ZdtPalette.TextMuted, style = MaterialTheme.typography.bodySmall,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                    )
                    if (conversation.encrypted) {
                        Icon(Icons.Filled.Lock, "Сквозное шифрование", tint = ZdtPalette.Green, modifier = Modifier.size(14.dp))
                    }
                    if (conversation.unread > 0) UnreadBadge(conversation.unread)
                }
            }
        }
    }
}

@Composable
private fun CommunityCard(conversation: ChatConversation, onlineCount: Int, onClick: () -> Unit, modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = modifier.fillMaxWidth().clip(MaterialTheme.shapes.extraLarge)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick, onLongClickLabel = "Действия с чатом"), color = colors.surfaceContainerLow,
        shape = MaterialTheme.shapes.extraLarge, border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.26f)),
    ) {
        Column(
            Modifier.circuitBackdrop(emphasis = true).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Filled.PushPin, null, tint = colors.primary, modifier = Modifier.size(14.dp))
                Text("Закреплено", color = colors.primary, style = MaterialTheme.typography.labelMedium)
                Spacer(Modifier.weight(1f))
                if (conversation.unread > 0) UnreadBadge(conversation.unread)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.size(48.dp).clip(MaterialTheme.shapes.medium).background(colors.primaryContainer), contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.Forum, null, tint = colors.onPrimaryContainer)
                }
                Column(Modifier.weight(1f)) {
                    Text(conversation.displayName, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(
                        conversation.lastText.ifBlank { "Сообщество ZDT-D" },
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
                    )
                }
                Icon(Icons.AutoMirrored.Filled.ArrowForward, null, tint = colors.onSurfaceVariant, modifier = Modifier.size(18.dp))
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                val statusColor = if (onlineCount > 0) ZdtPalette.Green else colors.onSurfaceVariant
                OnlineDot(Modifier.size(7.dp), color = statusColor, animated = onlineCount > 0)
                Text(if (onlineCount > 0) "$onlineCount онлайн" else "Нет участников онлайн", color = statusColor, style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
private fun UnreadBadge(count: Int) {
    Badge(modifier = Modifier.semantics { contentDescription = "Непрочитанных: $count" }, containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary) {
        Text(if (count > 99) "99+" else count.toString())
    }
}

@Composable
private fun ChatListEmpty(search: Boolean) {
    val colors = MaterialTheme.colorScheme
    Surface(shape = MaterialTheme.shapes.large, color = colors.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(if (search) "Ничего не найдено" else "Пока нет личных чатов", style = MaterialTheme.typography.titleSmall)
            Text(
                if (search) "Попробуйте другое имя, ID или слово из последнего сообщения."
                else "Откройте QR-контакт в шапке или нажмите на автора сообщения в общем чате.",
                color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

private fun ChatConversation.matches(query: String): Boolean =
    query.isEmpty() || displayName.contains(query, true) || cryptoId.contains(query, true) || lastText.contains(query, true)
