package com.zdtd.chat.ui

import androidx.activity.compose.BackHandler

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import com.zdtd.chat.ChatUiState
import com.zdtd.chat.core.AttachmentKind
import com.zdtd.chat.core.ChatAttachment
import com.zdtd.chat.core.ChatConversation
import com.zdtd.chat.core.ChatMessage
import com.zdtd.chat.core.ChatPeer
import com.zdtd.chat.core.ChatType
import com.zdtd.chat.core.ConversationSecurity
import com.zdtd.chat.core.MediaGuard
import com.zdtd.chat.core.PeerLatency
import com.zdtd.chat.ui.theme.MonoStyle
import com.zdtd.chat.ui.theme.ZdtPalette
import com.zdtd.chat.ui.theme.color
import kotlinx.coroutines.launch

/** Видимый вид crypto_id: `crypto_id: a1b2c3`. */
fun cryptoLabel(value: String): String {
    val id = value.trim().removePrefix("crypto_id:").trim()
    return "crypto_id: ${if (id.isEmpty()) "—" else id}"
}

/** Короткий вид публичного ключа для карточки identity. */
fun shortHex(value: String): String =
    if (value.length <= 18) value else "${value.take(10)}…${value.takeLast(6)}"

private fun lastSeenLabel(timestampMs: Long, nowMs: Long): String {
    val diff = (nowMs - timestampMs).coerceAtLeast(0L)
    return when {
        diff < 60_000L -> "только что"
        diff < 3_600_000L -> "${diff / 60_000L} мин назад"
        diff < 86_400_000L -> "${diff / 3_600_000L} ч назад"
        else -> "${diff / 86_400_000L} дн назад"
    }
}

private class LatestMessageAnchor(var id: String? = null)

/**
 * Главный экран мессенджера. `onSettingsClick` оставлен для совместимости со старым
 * вызовом и не используется: настроек в чате нет, только профиль.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatHomeScreen(
    state: ChatUiState,
    onSend: (String) -> Unit,
    onPeersClick: () -> Unit,
    onSettingsClick: () -> Unit = {},
    onReact: (String, String) -> Unit = { _, _ -> },
    onPickImage: () -> Unit = {},
    onPickVideo: () -> Unit = {},
    onPickFile: () -> Unit = {},
    onProfileClick: () -> Unit = {},
    onAttachmentClick: (ChatAttachment) -> Unit = {},
    conversationId: String = "general",
    onBack: () -> Unit = {},
    onSaveKey: (peerKeyHex: String, keyBase64: String) -> Boolean = { _, _ -> false },
    onCopyKey: (peerKeyHex: String) -> Boolean = { false },
    onTrySend: ((String) -> Boolean)? = null,
    onWritePrivate: ((String) -> Unit)? = null,
    modifier: Modifier = Modifier,
    interactive: Boolean = true,
    onRoomSettings: () -> Unit = {},
    onStartCall: (() -> Unit)? = null,
    onChangeMessage: ((String, String?) -> Boolean)? = null,
    onRemoveMessageHere: ((String) -> Boolean)? = null,
) {
    var input by rememberSaveable(conversationId) { mutableStateOf("") }
    var reactionTarget by remember(conversationId) { mutableStateOf<String?>(null) }
    var editTarget by remember(conversationId) { mutableStateOf<ChatMessage?>(null) }
    var deleteTarget by remember(conversationId) { mutableStateOf<Pair<String, Boolean>?>(null) }
    var showKey by remember(conversationId) { mutableStateOf(false) }
    var profilePeer by remember(conversationId) { mutableStateOf<ChatPeer?>(null) }
    var playingVideo by remember(conversationId) { mutableStateOf<String?>(null) }
    val videoSession = remember(conversationId) { InlineVideoSession() }
    DisposableEffect(videoSession) { onDispose { videoSession.release() } }

    BackHandler(enabled = interactive && reactionTarget != null) { reactionTarget = null }
    var pageSize by remember(conversationId) { mutableIntStateOf(80) }

    val visibleMessages = remember(state.messages, conversationId) { state.messages.filter { it.conversationId == conversationId } }
    val renderedMessages = remember(visibleMessages, pageSize) { visibleMessages.takeLast(pageSize).asReversed() }
    val days = remember(renderedMessages) { renderedMessages.map { chatDay(it.timestampMs) } }
    val hasOlder = visibleMessages.size > pageSize
    // reverseLayout: нулевой элемент — самый свежий и находится внизу, поэтому чат
    // всегда открывается снизу без хрупких scrollToItem-эффектов.
    val listState = key(conversationId) { rememberLazyListState() }
    val scope = rememberCoroutineScope()
    val awayFromLatest by remember(listState) {
        derivedStateOf { listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0 }
    }
    val latestAnchor = remember(listState) { LatestMessageAnchor() }
    SideEffect {
        val latestId = renderedMessages.firstOrNull()?.id
        // При вставке в начало LazyColumn держит старый ключ. Переключаемся на новый
        // только когда пользователь был в самом низу, а не листал историю.
        if (latestId != null && latestAnchor.id != null && latestId != latestAnchor.id && !awayFromLatest && !listState.isScrollInProgress) {
            listState.requestScrollToItem(0)
        }
        latestAnchor.id = latestId
    }
    val peersByKey = remember(state.knownPeers) { state.knownPeers.filter { !it.isSelf }.associateBy { it.publicKeyHex } }
    val onlineKeys = remember(state.onlinePeers) { state.onlinePeers.mapTo(HashSet()) { it.publicKeyHex } }
    val messagesById = remember(visibleMessages) { visibleMessages.associateBy { it.id } }
    val conversation: ChatConversation? = state.conversations.firstOrNull { it.id == conversationId }
    val isRoom = conversationId.startsWith("room-")
    val isPrivate = conversationId != "general" && !isRoom
    val security = conversation?.security ?: ConversationSecurity.NO_KEY
    val canSend = if (isRoom) conversation?.type == ChatType.ROOM else !isPrivate || security.canSend
    val canQueueText = canSend || (isPrivate && security == ConversationSecurity.WAITING)

    Column(modifier = modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        ChatHeader(
            state = state,
            conversation = conversation,
            isPrivate = isPrivate,
            isRoom = isRoom,
            onRoomSettings = onRoomSettings,
            onStartCall = onStartCall,
            onPeersClick = onPeersClick,
            onProfileClick = onProfileClick,
            onKeyClick = { showKey = true },
            onPeerProfile = if (isPrivate && conversation != null) ({
                val id = conversation.peerKeyHex
                profilePeer = peersByKey[id] ?: ChatPeer(id, conversation.cryptoId, com.zdtd.chat.core.ChatRole.PEER,
                    0, "", displayName = conversation.displayName, avatarBase64 = conversation.avatarBase64)
            }) else null,
            onBack = onBack,
        )
        HorizontalDivider(thickness = 1.dp, color = MaterialTheme.colorScheme.outlineVariant)

        AnimatedVisibility(
            visible = isPrivate && security != ConversationSecurity.VERIFIED,
            enter = fadeIn(tween(150)) + expandVertically(tween(210), expandFrom = Alignment.Top),
            exit = fadeOut(tween(120)) + shrinkVertically(tween(190), shrinkTowards = Alignment.Top),
        ) {
            EncryptionWarningBanner(security = security, onKeyClick = conversation?.let { { showKey = true } })
        }

        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f).circuitBackdrop()) {
            if (renderedMessages.isEmpty()) {
                Column(
                    Modifier.align(Alignment.Center).padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                        Icon(Icons.AutoMirrored.Filled.Chat, null, modifier = Modifier.padding(16.dp).size(26.dp))
                    }
                    Text("Сообщений пока нет", style = MaterialTheme.typography.titleMedium)
                    Text("Напишите первое сообщение", color = ZdtPalette.TextSecondary, style = MaterialTheme.typography.bodyMedium)
                }
            } else {
                val bubbleWidth = ((maxWidth - 24.dp) * 0.87f).coerceIn(48.dp, 560.dp)
                LazyColumn(
                    state = listState,
                    reverseLayout = true,
                    modifier = Modifier.fillMaxSize().testTag("chat-history"),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(renderedMessages.size, key = { renderedMessages[it].id }) { index ->
                        val message = renderedMessages[index]
                        val peer = peersByKey[message.authorKeyHex]
                        val messagePeer = if (message.outgoing || message.delivery == "SYSTEM" || message.authorKeyHex == state.self.publicKeyHex) null
                            else peer ?: message.authorKeyHex.takeIf { it.length == 64 }?.let {
                                ChatPeer(it, message.authorCryptoId, message.authorRole, message.timestampMs, "")
                            }
                        val authorName = peer?.displayName?.ifBlank { peer.cryptoId }
                            ?: if (isPrivate && !message.outgoing) conversation?.displayName.orEmpty() else ""
                        val startsDay = days[index] != days.getOrNull(index + 1)
                        Column(
                            Modifier.animateItem(fadeInSpec = tween(140), fadeOutSpec = null, placementSpec = null).fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (startsDay) {
                                Surface(
                                    modifier = Modifier.align(Alignment.CenterHorizontally).padding(top = 4.dp),
                                    shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainer,
                                ) {
                                    Text(dayLabel(days[index]), modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                                        style = MaterialTheme.typography.labelMedium, color = ZdtPalette.TextSecondary)
                                }
                            }
                            MessageCard(
                                message = message,
                                online = message.authorKeyHex in onlineKeys,
                                selfKeyHex = state.self.publicKeyHex,
                                peerName = authorName,
                                avatarBase64 = peer?.avatarBase64 ?: if (isPrivate) conversation?.avatarBase64.orEmpty() else "",
                                replyPreview = messagesById[message.replyToId]?.text.orEmpty(),
                                onReact = { id, emoji -> if (canSend && !isRoom) onReact(id, emoji) },
                                onLongClick = { reactionTarget = it.id },
                                onAttachmentClick = { attachment -> playingVideo = null; onAttachmentClick(attachment) },
                                playingVideoId = playingVideo.takeIf { interactive },
                                inlineVideoSession = videoSession,
                                onPlayVideo = { id -> playingVideo = if (id == playingVideo) null else id },
                                onPeerClick = messagePeer?.let { { profilePeer = it } },
                                maxBubbleWidth = bubbleWidth,
                            )
                        }
                    }
                    if (hasOlder) item(key = "load-older") {
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            TextButton(onClick = { pageSize += 60 }) { Text("Показать ранее (${visibleMessages.size - pageSize})") }
                        }
                    }
                }
                androidx.compose.animation.AnimatedVisibility(
                    visible = awayFromLatest,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(end = 12.dp, bottom = 8.dp),
                    enter = fadeIn(), exit = fadeOut(),
                ) {
                    SmallFloatingActionButton(onClick = { scope.launch { listState.animateScrollToItem(0) } }) {
                        Icon(Icons.Filled.ArrowDownward, "К последним сообщениям")
                    }
                }
            }
        }

        Composer(
            value = input,
            onValueChange = { input = it },
            onSend = {
                val text = input.trim()
                if (canQueueText && text.isNotEmpty() && (onTrySend?.invoke(text) ?: run { onSend(text); true })) {
                    input = ""
                    if (renderedMessages.isNotEmpty()) listState.requestScrollToItem(0)
                }
            },
            onPickImage = onPickImage,
            onPickVideo = onPickVideo,
            onPickFile = onPickFile,
            sendingEnabled = canQueueText,
            attachmentsEnabled = !isRoom && canSend,
        )
    }

    reactionTarget?.takeIf { interactive }?.let { target ->
        val selected = messagesById[target]
        ReactionSheet(
            messageId = target,
            onReact = { id, emoji ->
                onReact(id, emoji)
                reactionTarget = null
            },
            onDismiss = { reactionTarget = null },
            text = messagesById[target]?.text.orEmpty(),
            reactionsEnabled = canSend && !isRoom && selected?.deleted != true,
            onEdit = if (onChangeMessage != null && selected?.outgoing == true && !selected.deleted && selected.attachment == null && canSend) {
                { editTarget = selected }
            } else null,
            onDeleteHere = onRemoveMessageHere?.let { { deleteTarget = target to false } },
            onDeleteForAll = if (onChangeMessage != null && selected?.outgoing == true && !selected.deleted && canSend) {
                { deleteTarget = target to true }
            } else null,
        )
    }
    editTarget?.takeIf { interactive }?.let { selected ->
        var replacement by remember(selected.id) { mutableStateOf(selected.text) }
        var error by remember { mutableStateOf(false) }
        AlertDialog(onDismissRequest = { editTarget = null }, title = { Text("Изменить сообщение") },
            text = {
                Column {
                    OutlinedTextField(replacement, { replacement = it.take(com.zdtd.chat.core.AutoConfig.MAX_MESSAGE_CHARS); error = false },
                        modifier = Modifier.fillMaxWidth(), maxLines = 5)
                    if (error) Text("Не удалось сохранить изменение. Проверьте ключ и доступность хранилища.", color = MaterialTheme.colorScheme.error)
                }
            }, confirmButton = { TextButton(enabled = replacement.isNotBlank() && replacement.trim() != selected.text, onClick = {
                if (onChangeMessage?.invoke(selected.id, replacement) == true) editTarget = null else error = true
            }) { Text("Сохранить") } }, dismissButton = { TextButton(onClick = { editTarget = null }) { Text("Отмена") } })
    }
    deleteTarget?.takeIf { interactive }?.let { (id, everyone) ->
        var error by remember { mutableStateOf(false) }
        AlertDialog(onDismissRequest = { deleteTarget = null }, title = { Text(if (everyone) "Удалить у всех?" else "Удалить у себя?") },
            text = { Text(if (error) "Не удалось удалить сообщение. Попробуйте ещё раз."
                else if (everyone) "У новых клиентов сообщение будет отмечено удалённым. Уже сохранённые копии отозвать нельзя."
                else "Сообщение исчезнет только на этом устройстве.") },
            confirmButton = { TextButton(onClick = {
                val success = if (everyone) onChangeMessage?.invoke(id, null) else onRemoveMessageHere?.invoke(id)
                if (success == true) deleteTarget = null else error = true
            }) { Text("Удалить", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { deleteTarget = null }) { Text("Отмена") } })
    }

    if (interactive && showKey && conversation?.type == ChatType.PRIVATE) {
        var keyInput by remember { mutableStateOf("") }
        var keyError by remember { mutableStateOf(false) }
        ConversationKeyDialog(
            conversation = conversation, keyBase64 = keyInput, error = keyError,
            onKeyChange = { keyInput = it; keyError = false },
            onSave = { if (onSaveKey(conversation.peerKeyHex, it.trim())) showKey = false else keyError = true },
            onCopy = { onCopyKey(conversation.peerKeyHex) },
            onDismiss = { showKey = false },
        )
    }

    profilePeer?.takeIf { interactive }?.let { peer ->
        ModalBottomSheet(onDismissRequest = { profilePeer = null }) {
            PeerProfileSheet(
                peer = peer, online = peer.publicKeyHex in onlineKeys, onClose = { profilePeer = null },
                onWrite = if (isPrivate) null else onWritePrivate?.let { write ->
                    { profilePeer = null; write(peer.publicKeyHex) }
                },
            )
        }
    }
}

@Composable
private fun PeerProfileSheet(peer: ChatPeer, online: Boolean, onClose: () -> Unit, onWrite: (() -> Unit)?) {
    var photoOpen by remember(peer.publicKeyHex) { mutableStateOf(false) }
    val name = peer.displayName.ifBlank { peer.cryptoId.ifBlank { "Участник сообщества" } }
    Column(
        Modifier.fillMaxWidth().padding(20.dp).padding(bottom = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Avatar(peer.avatarBase64, name, peer.role.color(), 88.dp, online,
            onClick = if (peer.avatarBase64.isNotBlank()) ({ photoOpen = true }) else null)
        Spacer(Modifier.size(12.dp))
        Text(
            name,
            style = MaterialTheme.typography.titleLarge,
            color = ZdtPalette.TextPrimary,
        )
        if (peer.statusText.isNotBlank()) {
            Spacer(Modifier.size(4.dp))
            Text(peer.statusText, style = MaterialTheme.typography.bodyMedium, color = ZdtPalette.TextSecondary)
        }
        Spacer(Modifier.size(10.dp))
        RoleChip(label = peer.role.label, accent = peer.role.color())
        Spacer(Modifier.size(14.dp))
        Text(cryptoLabel(peer.cryptoId), style = MonoStyle.copy(fontSize = 12.sp, color = ZdtPalette.TextSecondary))
        Spacer(Modifier.size(4.dp))
        Text(shortHex(peer.publicKeyHex), style = MonoStyle.copy(fontSize = 10.sp, color = ZdtPalette.TextMuted))
        Spacer(Modifier.size(18.dp))
        if (peer.avatarBase64.isNotBlank()) TextButton(onClick = { photoOpen = true }) { Text("Открыть фото профиля") }
        if (onWrite != null) androidx.compose.material3.Button(onClick = onWrite, modifier = Modifier.fillMaxWidth()) {
            Text("Написать в личку")
        }
        androidx.compose.material3.FilledTonalButton(onClick = onClose, modifier = Modifier.fillMaxWidth()) {
            Text("Закрыть")
        }
    }
    if (photoOpen) ProfilePhotoViewer(peer.avatarBase64, name) { photoOpen = false }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChatHeader(
    state: ChatUiState,
    conversation: ChatConversation?,
    isPrivate: Boolean,
    isRoom: Boolean,
    onPeersClick: () -> Unit,
    onProfileClick: () -> Unit,
    onKeyClick: () -> Unit,
    onPeerProfile: (() -> Unit)?,
    onRoomSettings: () -> Unit,
    onStartCall: (() -> Unit)?,
    onBack: () -> Unit,
) {
    val title = if (isRoom) conversation?.displayName ?: "Закрытый чат" else if (isPrivate) {
        conversation?.displayName?.ifBlank { conversation.cryptoId }?.ifBlank { "Личный чат" } ?: "Личный чат"
    } else {
        "Общий чат"
    }
    val security = conversation?.security ?: ConversationSecurity.NO_KEY
    val encrypted = security == ConversationSecurity.VERIFIED
    val subtitle = when {
        isRoom -> "Шифрование ключом комнаты"
        !isPrivate -> state.connectionLabel
        else -> security.title()
    }
    val subtitleColor = when {
        isRoom -> ZdtPalette.Green
        !isPrivate -> ZdtPalette.TextSecondary
        encrypted -> ZdtPalette.Green
        else -> ZdtPalette.BrandRed
    }
    TopAppBar(
        navigationIcon = {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Назад к чатам",
                    tint = ZdtPalette.TextPrimary,
                )
            }
        },
        title = {
            Row(modifier = if (onPeerProfile == null) Modifier else Modifier.clickable(onClickLabel = "Профиль собеседника", onClick = onPeerProfile),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (isPrivate || isRoom) Avatar(conversation?.avatarBase64.orEmpty(), title, ZdtPalette.BrandBlue, 34.dp)
                Column {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(subtitle, color = subtitleColor, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        },
        actions = {
            if (onStartCall != null && (isRoom || (isPrivate && encrypted))) {
                IconButton(onClick = onStartCall) {
                    Icon(if (isRoom) Icons.Filled.Videocam else Icons.Filled.Call,
                        if (isRoom) "Войти в звонок комнаты" else "Голосовой вызов")
                }
            }
            if (isRoom) {
                IconButton(onClick = onRoomSettings) { Icon(Icons.Filled.Settings, "Настройки закрытого чата") }
            } else if (isPrivate) {
                IconButton(onClick = onKeyClick, enabled = conversation != null) {
                    Icon(Icons.Filled.Key, "Ключ шифрования")
                }
            } else {
                AssistChip(
                    onClick = onPeersClick,
                    label = { Text("Пиры: ${state.onlineCount}", maxLines = 1) },
                    leadingIcon = { Icon(Icons.Filled.Groups, contentDescription = null, modifier = Modifier.size(18.dp)) },
                )
            }
        },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = ZdtPalette.Surface,
            titleContentColor = ZdtPalette.TextPrimary,
            actionIconContentColor = ZdtPalette.TextPrimary,
        ),
    )
}

private val PhotoPreviewMaxHeight = 300.dp
private val BubbleHorizontalPadding = 12.dp

/** Пузырёк сообщения с действиями, вложением, реакциями, временем и статусом доставки. */
@Composable
internal fun MessageCard(
    message: ChatMessage,
    modifier: Modifier = Modifier,
    online: Boolean = false,
    selfKeyHex: String = "",
    replyPreview: String = "",
    peerName: String = "",
    peerStatus: String = "",
    avatarBase64: String = "",
    onReact: (String, String) -> Unit = { _, _ -> },
    onLongClick: ((ChatMessage) -> Unit)? = null,
    onAttachmentClick: (ChatAttachment) -> Unit = {},
    onPeerClick: (() -> Unit)? = null,
    maxBubbleWidth: Dp = 560.dp,
    playingVideoId: String? = null,
    inlineVideoSession: InlineVideoSession? = null,
    onPlayVideo: (String) -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    val accent = message.authorRole.color()
    val outgoing = message.outgoing
    val author = peerName.ifBlank { message.authorCryptoId }
    val attachment = message.attachment
    val image = if (attachment?.previewKind() == AttachmentKind.IMAGE && attachment.warning.isBlank()) {
        rememberAttachmentBitmap(attachment.localPath)
    } else null
    val bubbleWidth = if (image == null) maxBubbleWidth else {
        // Превью определяет ширину пузырька. Для очень узкого фото оставляем место времени или аватару.
        val imageWidth = PhotoPreviewMaxHeight * (image.width.toFloat() / image.height)
        val metadataWidth = if (outgoing) {
            if (message.delivery in setOf("SENDING", "WAIT_ACK", "SENT", "FAILED")) 148.dp else 92.dp
        } else 132.dp
        minOf(maxBubbleWidth, maxOf(metadataWidth, imageWidth + BubbleHorizontalPadding * 2))
    }
    val shape = RoundedCornerShape(
        topStart = 20.dp, topEnd = 20.dp,
        bottomStart = if (outgoing) 20.dp else 5.dp,
        bottomEnd = if (outgoing) 5.dp else 20.dp,
    )
    val menuModifier = if (onLongClick == null) Modifier else Modifier.combinedClickable(
        onClick = { onLongClick(message) }, onLongClick = { onLongClick(message) },
        onClickLabel = "Действия с сообщением", onLongClickLabel = "Действия с сообщением",
    )
    Box(modifier.fillMaxWidth(), contentAlignment = if (outgoing) Alignment.CenterEnd else Alignment.CenterStart) {
    Surface(
        modifier = Modifier.widthIn(max = bubbleWidth).clip(shape).then(menuModifier),
        shape = shape,
        color = if (outgoing) colors.primaryContainer else colors.surfaceContainerHigh,
        contentColor = if (outgoing) colors.onPrimaryContainer else colors.onSurface,
    ) {
        Column(Modifier.padding(horizontal = BubbleHorizontalPadding, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (!outgoing) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                Avatar(
                    base64 = avatarBase64,
                    name = author,
                    accent = accent,
                    size = 28.dp,
                    online = online,
                    onClick = onPeerClick,
                )
                RoleChip(label = message.authorRole.label, accent = accent)
                Column(Modifier.weight(1f, fill = false).then(if (onPeerClick == null) Modifier else Modifier.clickable(onClickLabel = "Профиль участника", onClick = onPeerClick))) {
                    if (author != message.authorCryptoId || peerStatus.isNotEmpty()) {
                        Text(author, color = accent, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Text(
                        peerStatus.ifBlank { cryptoLabel(message.authorCryptoId) },
                        color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            if (replyPreview.isNotEmpty()) {
                Surface(shape = MaterialTheme.shapes.extraSmall, color = colors.surface.copy(alpha = 0.55f)) {
                    Text(
                        text = replyPreview.take(120), modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                        color = colors.onSurface,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (message.deleted) Text("Сообщение удалено", color = ZdtPalette.TextMuted, style = MaterialTheme.typography.bodyMedium)
            else if (message.text.isNotEmpty()) Text(message.text, style = MaterialTheme.typography.bodyLarge)

            if (attachment != null) {
                AttachmentPreview(
                    attachment = attachment,
                    image = image,
                    accent = accent,
                    onOpen = { onAttachmentClick(attachment) },
                    playing = playingVideoId == attachment.id,
                    videoSession = inlineVideoSession,
                    onPlay = { onPlayVideo(attachment.id) },
                )
                if (attachment.warning.isBlank()) AttachmentTransferStatus(attachment, outgoing, message.delivery, accent)
            }

            val reactions = message.reactions.groupBy { it.emoji }
            if (reactions.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    reactions.forEach { (emoji, authors) ->
                        val mine = authors.any {
                            it.authorKeyHex.equals(selfKeyHex, ignoreCase = true)
                        }
                        FilterChip(
                            selected = mine,
                            onClick = { onReact(message.id, emoji) },
                            label = { Text("$emoji ${authors.size}", style = MaterialTheme.typography.labelMedium) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = colors.secondaryContainer,
                                selectedLabelColor = colors.onSecondaryContainer,
                                containerColor = colors.surfaceContainerLow,
                                labelColor = colors.onSurfaceVariant,
                            ),
                        )
                    }
                }
            }
            Row(Modifier.align(Alignment.End), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text((if (!message.deleted && message.revisionAt > 0) "изменено · " else "") + formatTime(message.timestampMs), style = MaterialTheme.typography.labelSmall)
                if (outgoing) DeliveryIcon(message.delivery)
            }
        }
    }
    }
}

@Composable
private fun DeliveryIcon(delivery: String) {
    val (icon, description) = when (delivery) {
        "DELIVERED" -> Icons.Filled.DoneAll to "Доставлено"
        "SENT" -> Icons.Filled.Check to "Отправлено, доставка не подтверждена"
        "FAILED" -> Icons.Filled.ErrorOutline to "Не отправлено"
        "QUEUED" -> Icons.Filled.Schedule to "В очереди"
        "WAIT_ACK" -> Icons.Filled.Check to "Ждём подтверждения"
        "KEY_CHANGED" -> Icons.Filled.ErrorOutline to "Ключ изменился — отправьте заново"
        "EXPIRED" -> Icons.Filled.ErrorOutline to "Срок доставки истёк"
        "LOCAL" -> Icons.Filled.Schedule to "Сохранено на устройстве"
        else -> Icons.Filled.Schedule to "Отправляется"
    }
    if (delivery in setOf("QUEUED", "WAIT_ACK", "KEY_CHANGED", "EXPIRED")) Text(description, style = MaterialTheme.typography.labelSmall)
    Icon(icon, description, modifier = Modifier.size(15.dp))
}

private fun ChatAttachment.previewKind(): AttachmentKind =
    kind.takeIf { it != AttachmentKind.FILE } ?: MediaGuard.declaredKind(mime, name)

@Composable
internal fun InlineChatPhoto(image: ImageBitmap, name: String, onOpen: () -> Unit) {
    Image(
        bitmap = image,
        contentDescription = name,
        contentScale = ContentScale.Fit,
        modifier = Modifier
            .inlinePhotoSize(image.width.toFloat() / image.height)
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClickLabel = "Открыть фото", onClick = onOpen),
    )
}

internal fun Modifier.inlinePhotoSize(aspect: Float): Modifier = heightIn(max = PhotoPreviewMaxHeight).aspectRatio(aspect)

@Composable
private fun AttachmentPreview(
    attachment: ChatAttachment,
    image: ImageBitmap?,
    accent: Color,
    onOpen: () -> Unit,
    playing: Boolean,
    videoSession: InlineVideoSession?,
    onPlay: () -> Unit,
) {
    if (attachment.warning.isNotBlank()) {
        MediaWarning(attachment.warning)
        return
    }
    val kind = attachment.previewKind()
    if (kind == AttachmentKind.VIDEO && attachment.localPath.isNotBlank()) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (playing) VideoPlayback(attachment.localPath, Modifier.fillMaxWidth().heightIn(min = 220.dp).aspectRatio(1.1f), videoSession)
            else Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    FilledIconButton(onClick = onPlay) { Icon(Icons.Filled.PlayArrow, "Смотреть видео в чате") }
                    Text("Видео · ${formatBytes(attachment.sizeBytes)}", style = MaterialTheme.typography.labelMedium)
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(attachment.name, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (playing) TextButton(onClick = onPlay) { Text("Закрыть плеер") }
                IconButton(onClick = onOpen) { Icon(Icons.Filled.Fullscreen, "Открыть видео на весь экран") }
            }
        }
        return
    }
    if (kind != AttachmentKind.IMAGE) {
        AttachmentFileCard(attachment = attachment, accent = accent, onOpen = onOpen)
        return
    }
    if (image != null) {
        InlineChatPhoto(image, attachment.name, onOpen)
        return
    }
    Box(
        Modifier.fillMaxWidth().height(168.dp).clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .then(if (attachment.localPath.isNotBlank()) Modifier.clickable(onClick = onOpen) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        Column(Modifier.padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(Icons.Filled.Image, null, tint = accent)
            Text(attachment.name, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (attachment.localPath.isNotBlank()) {
                Text("Открыть фото", style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

@Composable
private fun AttachmentFileCard(attachment: ChatAttachment, accent: Color, onOpen: () -> Unit) {
    OutlinedCard(
        modifier = Modifier.fillMaxWidth().then(if (attachment.localPath.isNotBlank()) Modifier.clickable(onClick = onOpen) else Modifier),
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.45f)),
        colors = CardDefaults.outlinedCardColors(containerColor = ZdtPalette.Surface),
    ) {
        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(accent.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (attachment.kind == AttachmentKind.IMAGE) {
                        Icons.Filled.Image
                    } else {
                        if (attachment.kind == AttachmentKind.VIDEO) Icons.Filled.Videocam else Icons.AutoMirrored.Filled.InsertDriveFile
                    },
                    contentDescription = null,
                    tint = accent,
                )
            }
            Spacer(Modifier.size(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = attachment.name,
                    color = ZdtPalette.TextPrimary,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = formatBytes(attachment.sizeBytes),
                    color = ZdtPalette.TextSecondary,
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        }
    }
}

@Composable
private fun AttachmentTransferStatus(attachment: ChatAttachment, outgoing: Boolean, delivery: String, accent: Color) {
    val transferring = if (outgoing) delivery == "SENDING" else attachment.localPath.isEmpty() && attachment.chunksTotal > 0
    if (transferring) {
        val total = attachment.chunksTotal.coerceAtLeast(1)
        val parts = attachment.chunksReceived.coerceIn(0, total)
        LinearProgressIndicator(
            progress = { parts.toFloat() / total }, color = accent,
            modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)),
        )
        Text("${if (outgoing) "Отправка" else "Получение"} · ${parts * 100 / total}%", style = MaterialTheme.typography.labelSmall)
    } else if (outgoing) {
        when (delivery) {
            "FAILED" -> Text("Не удалось отправить вложение", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall)
            "SENT" -> Text("Доставка не подтверждена", style = MaterialTheme.typography.labelSmall)
        }
    }
}

/** Поле сообщения с меню вложений и анимацией кнопки отправки. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Composer(
    value: String,
    onValueChange: (String) -> Unit,
    onSend: () -> Unit,
    onPickImage: () -> Unit = {},
    onPickVideo: () -> Unit = {},
    onPickFile: () -> Unit = {},
    modifier: Modifier = Modifier,
    sendingEnabled: Boolean = true,
    attachmentsEnabled: Boolean = true,
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val canSend = sendingEnabled && value.isNotBlank()
    val sendRotation by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (canSend) 0f else -24f,
        animationSpec = spring(stiffness = 340f, dampingRatio = 0.7f),
        label = "send-rotation",
    )

    Surface(
        modifier = modifier.fillMaxWidth(),
        color = ZdtPalette.Surface,
        tonalElevation = 3.dp,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (attachmentsEnabled) Box {
                IconButton(onClick = { menuExpanded = true }, enabled = sendingEnabled) {
                    Icon(
                        imageVector = Icons.Filled.AttachFile,
                        contentDescription = "Прикрепить файл",
                        tint = ZdtPalette.TextSecondary,
                    )
                }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                ) {
                    DropdownMenuItem(
                        text = { Text("Изображение") },
                        leadingIcon = {
                            Icon(Icons.Filled.Image, contentDescription = null)
                        },
                        onClick = {
                            menuExpanded = false
                            onPickImage()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Видео") },
                        leadingIcon = { Icon(Icons.Filled.Videocam, contentDescription = null) },
                        onClick = { menuExpanded = false; onPickVideo() },
                    )
                    DropdownMenuItem(
                        text = { Text("Файл") },
                        leadingIcon = {
                            Icon(Icons.AutoMirrored.Filled.InsertDriveFile, contentDescription = null)
                        },
                        onClick = {
                            menuExpanded = false
                            onPickFile()
                        },
                    )
                }
            }
            OutlinedTextField(
                value = value,
                onValueChange = onValueChange,
                modifier = Modifier.weight(1f),
                minLines = 1,
                maxLines = 4,
                shape = RoundedCornerShape(28.dp),
                placeholder = {
                    Text("Сообщение...", color = ZdtPalette.TextMuted, style = MaterialTheme.typography.bodyMedium)
                },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = ZdtPalette.TextPrimary,
                    unfocusedTextColor = ZdtPalette.TextPrimary,
                    cursorColor = ZdtPalette.BrandRed,
                    focusedBorderColor = ZdtPalette.BrandRed,
                    unfocusedBorderColor = Color.Transparent,
                    focusedContainerColor = ZdtPalette.SurfaceAlt,
                    unfocusedContainerColor = ZdtPalette.SurfaceAlt,
                ),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { if (canSend) onSend() }),
            )
            Spacer(Modifier.size(8.dp))
            FilledIconButton(
                onClick = onSend,
                enabled = canSend,
                shape = CircleShape,
                colors = IconButtonDefaults.filledIconButtonColors(),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.Send,
                    contentDescription = "Отправить",
                    modifier = Modifier.graphicsLayer { rotationZ = sendRotation },
                )
            }
        }
    }
}

/** Шторка с рядом эмодзи, вызывающая vm.react(messageId, emoji). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReactionSheet(
    messageId: String,
    onReact: (String, String) -> Unit,
    onDismiss: () -> Unit,
    text: String = "",
    onReply: (() -> Unit)? = null,
    reactionsEnabled: Boolean = true,
    onEdit: (() -> Unit)? = null,
    onDeleteHere: (() -> Unit)? = null,
    onDeleteForAll: (() -> Unit)? = null,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val emojis = listOf("👍", "❤️", "😂", "🔥", "👀", "😢")
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = ZdtPalette.Surface,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 24.dp),
        ) {
            Text(
                text = "Действия с сообщением",
                style = MaterialTheme.typography.titleMedium,
                color = ZdtPalette.TextPrimary,
            )
            Spacer(Modifier.height(12.dp))
            if (reactionsEnabled) FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                emojis.forEach { emoji ->
                    AssistChip(
                        onClick = { onReact(messageId, emoji) },
                        enabled = reactionsEnabled,
                        label = { Text(emoji, fontSize = 22.sp) },
                        colors = AssistChipDefaults.assistChipColors(
                            containerColor = ZdtPalette.SurfaceAlt,
                            labelColor = ZdtPalette.TextPrimary,
                        ),
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (text.isNotBlank()) TextButton(onClick = {
                    if (text.isNotBlank()) {
                        runCatching {
                            val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                            clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("Сообщение ZDT Чат", text))
                        }
                    }
                    onDismiss()
                }) { Text("Копировать") }
                if (onReply != null) {
                    TextButton(onClick = { onReply(); onDismiss() }) { Text("Ответить") }
                }
                if (onEdit != null) TextButton(onClick = { onDismiss(); onEdit() }) { Text("Изменить") }
                if (onDeleteHere != null) TextButton(onClick = { onDismiss(); onDeleteHere() }) { Text("Удалить у себя") }
                if (onDeleteForAll != null) TextButton(onClick = { onDismiss(); onDeleteForAll() }) {
                    Text("Удалить у всех", color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

/** Шторка со списком онлайн-пиров; профиль пира берётся из ChatPeer (v2). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PeerSheet(peers: List<ChatPeer>, onDismiss: () -> Unit, onWritePrivate: ((String) -> Unit)? = null,
    latencies: Map<String, PeerLatency> = emptyMap(), overlayLinks: Int = 0) {
    val now = System.currentTimeMillis()
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = ZdtPalette.Surface,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 24.dp),
        ) {
            Text(
                text = "Онлайн-пиры",
                style = MaterialTheme.typography.titleLarge,
                color = ZdtPalette.TextPrimary,
            )
            Spacer(Modifier.height(4.dp))
            Text("Соединения Yggdrasil: $overlayLinks · это маршруты, не участники", color = ZdtPalette.TextSecondary,
                style = MaterialTheme.typography.labelSmall)
            AnimatedContent(
                targetState = peers.size,
                transitionSpec = {
                    fadeIn(animationSpec = spring(stiffness = 320f)) togetherWith
                        fadeOut(animationSpec = spring(stiffness = 320f))
                },
                label = "peer-count",
            ) { count ->
                Text(
                    text = "В сети: $count",
                    color = ZdtPalette.TextSecondary,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            Spacer(Modifier.height(12.dp))

            LazyColumn(
                modifier = Modifier.fillMaxWidth().heightIn(max = 460.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(peers, key = { it.publicKeyHex }) { peer ->
                    PeerRow(peer, now, latencies[peer.publicKeyHex], if (peer.isSelf) null else onWritePrivate?.let { write -> { write(peer.publicKeyHex) } })
                }
                if (peers.isEmpty()) {
                    item {
                        Text(
                            text = "Пиры пока не обнаружены. Ожидаем кадры от сообщества.",
                            color = ZdtPalette.TextMuted,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(vertical = 12.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PeerRow(peer: ChatPeer, nowMs: Long, latency: PeerLatency?, onWritePrivate: (() -> Unit)?) {
    val accent = if (peer.isSelf) ZdtPalette.BrandRed else peer.role.color()
    OutlinedCard(
        modifier = Modifier.fillMaxWidth().then(
            if (onWritePrivate == null) Modifier else Modifier.clickable(onClickLabel = "Написать в личку", onClick = onWritePrivate)
        ),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.4f)),
        colors = CardDefaults.outlinedCardColors(containerColor = ZdtPalette.SurfaceAlt),
    ) {
        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.Top) {
            Avatar(
                base64 = peer.avatarBase64,
                name = peer.displayName.ifEmpty { peer.cryptoId },
                accent = accent,
                size = 44.dp,
                online = true,
            )
            Spacer(Modifier.size(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RoleChip(
                        label = if (peer.isSelf) "SELF" else peer.role.label,
                        accent = accent,
                    )
                    Spacer(Modifier.size(8.dp))
                    Text(
                        text = peer.displayName.ifEmpty { cryptoLabel(peer.cryptoId) },
                        color = ZdtPalette.TextPrimary,
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (peer.statusText.isNotEmpty()) {
                    Text(
                        text = peer.statusText,
                        color = ZdtPalette.TextSecondary,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = "Транспорт: ${peer.transport}",
                    color = ZdtPalette.TextPrimary,
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    text = "Был(а) в сети ${lastSeenLabel(peer.lastSeenAtMs, nowMs)}",
                    color = ZdtPalette.TextMuted,
                    style = MaterialTheme.typography.labelSmall,
                )
                latency?.let { Text("Пинг: ${it.millis} мс · ${it.transport}", style = MaterialTheme.typography.labelSmall, color = ZdtPalette.Green) }
                if (peer.profileVersion > 0L) {
                    Text(
                        text = "Профиль v${peer.profileVersion}",
                        style = MonoStyle.copy(fontSize = 10.sp, color = ZdtPalette.TextMuted),
                    )
                }
            }
        }
    }
}
