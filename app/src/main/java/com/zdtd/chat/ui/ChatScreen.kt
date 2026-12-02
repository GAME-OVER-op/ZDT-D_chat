package com.zdtd.chat.ui

import android.net.Uri
import androidx.activity.compose.BackHandler

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Badge
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import com.zdtd.chat.ChatUiState
import com.zdtd.chat.core.AttachmentKind
import com.zdtd.chat.core.AutoConfig
import com.zdtd.chat.core.ChatAttachment
import com.zdtd.chat.core.ChatConversation
import com.zdtd.chat.core.ChatMessage
import com.zdtd.chat.core.ChatPeer
import com.zdtd.chat.core.ChatRole
import com.zdtd.chat.core.ChatType
import com.zdtd.chat.core.ConversationSecurity
import com.zdtd.chat.core.MediaGuard
import com.zdtd.chat.core.PeerLatency
import com.zdtd.chat.core.replyReference
import com.zdtd.chat.ui.theme.MonoStyle
import com.zdtd.chat.ui.theme.ZdtPalette
import com.zdtd.chat.ui.theme.color
import java.text.SimpleDateFormat
import java.util.Locale
import kotlin.math.ceil
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Видимый вид crypto_id: `crypto_id: a1b2c3`. */
fun cryptoLabel(value: String): String {
    val id = value.trim().removePrefix("crypto_id:").trim()
    return "crypto_id: ${if (id.isEmpty()) "—" else id}"
}

/** Короткий вид публичного ключа для карточки участника. */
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

// Панели занимают всё окно; элементы управления и переписка образуют одну колонку.
private val ConversationColumnWidth = 760.dp
private fun Modifier.conversationColumn() = widthIn(max = ConversationColumnWidth).fillMaxWidth()

@Composable
private fun ReadDraft(draft: State<String>, content: @Composable (String) -> Unit) = content(draft.value)

private fun ChatMessage.groupsWith(other: ChatMessage, dayMatches: Boolean): Boolean =
    dayMatches && delivery != "SYSTEM" && other.delivery != "SYSTEM" && outgoing == other.outgoing &&
        authorKeyHex == other.authorKeyHex && timestampMs - other.timestampMs in 0L..120_000L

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
    // Если реакций нет, не включаем двойной тап: combinedClickable в этом случае
    // откладывает обычный тап на таймаут двойного нажатия.
    onReact: ((String, String) -> Unit)? = null,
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
    onSendReply: ((text: String, replyToId: String) -> Boolean)? = null,
    onSendMedia: ((Uri, isVideo: Boolean) -> Boolean)? = null,
    onSendVoice: ((Uri) -> Boolean)? = null,
    // Возврат к последним сообщениям снимает отметку непрочитанного в хранилище.
    onMarkRead: (() -> Unit)? = null,
) {
    val input = rememberSaveable(conversationId) { mutableStateOf("") }
    val react = onReact
    var reactionTarget by remember(conversationId) { mutableStateOf<String?>(null) }
    var replyTargetId by rememberSaveable(conversationId) { mutableStateOf<String?>(null) }
    var replyRejected by remember(conversationId) { mutableStateOf(false) }
    var jumpTarget by remember(conversationId) { mutableStateOf<String?>(null) }
    var highlightedId by remember(conversationId) { mutableStateOf<String?>(null) }
    var editTarget by remember(conversationId) { mutableStateOf<ChatMessage?>(null) }
    var deleteTarget by remember(conversationId) { mutableStateOf<Pair<String, Boolean>?>(null) }
    var showKey by remember(conversationId) { mutableStateOf(false) }
    var profilePeer by remember(conversationId) { mutableStateOf<ChatPeer?>(null) }
    var showChatInfo by remember(conversationId) { mutableStateOf(false) }
    var searchOpen by remember(conversationId) { mutableStateOf(false) }
    var searchQuery by remember(conversationId) { mutableStateOf("") }
    var searchCursor by remember(conversationId) { mutableIntStateOf(-1) }
    val searchFocus = remember { FocusRequester() }
    var playingVideo by remember(conversationId) { mutableStateOf<String?>(null) }
    val videoSession = remember(conversationId) { InlineVideoSession() }
    DisposableEffect(videoSession) { onDispose { videoSession.release() } }

    BackHandler(enabled = interactive && reactionTarget != null) { reactionTarget = null }
    var pageSize by remember(conversationId) { mutableIntStateOf(80) }
    // Конечные длительности из Motion.kt: анимации не мешают снимкам и тестам доступности.
    val warningMotion = sheetSurfaceMotion()
    val searchMotion = bubbleAppear()
    val latestFabMotion = fabMotion()

    val visibleMessages = remember(state.messages, conversationId) { state.messages.filter { it.conversationId == conversationId } }
    val renderedMessages = remember(visibleMessages, pageSize) { visibleMessages.takeLast(pageSize).asReversed() }
    val hasOlder = visibleMessages.size > pageSize
    val searchText = remember(searchQuery) { searchQuery.trim() }
    val searchMatches = remember(visibleMessages, searchText) {
        if (searchText.isEmpty()) emptyList() else visibleMessages.filter { it.text.contains(searchText, ignoreCase = true) }
    }
    LaunchedEffect(searchText) { searchCursor = -1 }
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
        if (interactive && latestId != null && latestAnchor.id != null && latestId != latestAnchor.id && !awayFromLatest && !listState.isScrollInProgress) {
            listState.requestScrollToItem(0)
        }
        latestAnchor.id = latestId
    }
    val peersByKey = remember(state.knownPeers) { state.knownPeers.filter { !it.isSelf }.associateBy { it.publicKeyHex } }
    val onlineKeys = remember(state.onlinePeers) { state.onlinePeers.mapTo(HashSet()) { it.publicKeyHex } }
    val selfKey = state.self.publicKeyHex
    // В обычных чатах индекс ответов не нужен. Псевдонимы вложений строим только тогда,
    // когда цитата на экране ссылается на вложение, которое уже ушло из загруженной истории.
    val messagesById = remember(visibleMessages) { lazy(LazyThreadSafetyMode.NONE) { visibleMessages.associateBy { it.id } } }
    val attachmentAliases = remember(visibleMessages) { lazy(LazyThreadSafetyMode.NONE) {
        visibleMessages.asSequence().filter { it.outgoing && it.attachment != null }.associateBy { it.replyReference() }
    } }
    val conversation: ChatConversation? = remember(state.conversations, conversationId) { state.conversations.firstOrNull { it.id == conversationId } }
    // Непрочитанные приходят из модели беседы, поэтому счётчик совпадает со списком чатов.
    val unreadCount = conversation?.unread ?: 0
    val isRoom = conversationId.startsWith("room-")
    val isPrivate = conversationId != "general" && !isRoom
    val security = conversation?.security ?: ConversationSecurity.NO_KEY
    val canSend = if (isRoom) conversation?.type == ChatType.ROOM else !isPrivate || security.canSend
    val canQueueText = canSend || (isPrivate && security == ConversationSecurity.WAITING)
    val canReply = interactive && canQueueText && onSendReply != null
    val replyTarget = replyTargetId?.let { messagesById.value[it] }
    val validReplyTarget = replyTarget != null && !replyTarget.deleted && replyTarget.delivery != "SYSTEM"
    fun quoteFor(message: ChatMessage?): ChatQuote {
        if (message == null) return ChatQuote("Ответ", "Сообщение недоступно")
        val name = if (message.outgoing || message.authorKeyHex == selfKey) "Вы" else {
            peersByKey[message.authorKeyHex]?.displayName.orEmpty()
                .ifBlank { if (isPrivate) conversation?.displayName.orEmpty() else "" }
                .ifBlank { message.authorCryptoId.ifBlank { "Участник" } }
        }
        return message.quote(name)
    }
    fun selectReply(message: ChatMessage) {
        replyTargetId = message.id
        replyRejected = false
    }
    fun jumpToMessage(messageId: String) {
        val index = visibleMessages.indexOfLast { it.id == messageId }
        if (index < 0) return
        pageSize = maxOf(pageSize, minOf(visibleMessages.size, visibleMessages.size - index + 16))
        jumpTarget = messageId
    }
    fun moveSearch(forward: Boolean) {
        if (searchMatches.isEmpty()) return
        val next = if (searchCursor < 0) {
            if (forward) 0 else searchMatches.lastIndex
        } else (searchCursor + if (forward) 1 else searchMatches.size - 1) % searchMatches.size
        searchCursor = next
        jumpToMessage(searchMatches[next].id)
    }
    fun openPrivateProfile() {
        val id = conversation?.peerKeyHex.orEmpty()
        profilePeer = peersByKey[id] ?: ChatPeer(id, conversation?.cryptoId.orEmpty(), ChatRole.PEER,
            0L, "", displayName = conversation?.displayName.orEmpty(), avatarBase64 = conversation?.avatarBase64.orEmpty())
    }
    LaunchedEffect(jumpTarget, renderedMessages) {
        val target = jumpTarget ?: return@LaunchedEffect
        val index = renderedMessages.indexOfFirst { it.id == target }
        if (index >= 0) {
            // В списке есть строка-разделитель новых сообщений, поэтому индекс ряда может быть на единицу больше.
            val row = index + if (unreadCount > 0 && index >= unreadCount) 1 else 0
            listState.scrollToItem(row)
            highlightedId = target
        }
        jumpTarget = null
    }
    LaunchedEffect(highlightedId) {
        if (highlightedId != null) {
            // Это время подсветки найденного сообщения, а не анимация: при системном
            // отключении анимаций задержка не меняется и подсветка всё равно гаснет.
            delay(1200)
            highlightedId = null
        }
    }
    val audioSession = rememberChatAudioSession(conversationId, interactive)
    val context = LocalContext.current.applicationContext
    val voice = remember(conversationId, context) { VoiceDraft(context) }
    val voiceEnabled = interactive && !isRoom && canSend && onSendVoice != null
    val recordVoice = voiceRecorderAction(voice, voiceEnabled)
    BackHandler(enabled = voiceEnabled && voice.active) { voice.discard() }
    // Новые обработчики регистрируются последними, поэтому в OnBackPressedDispatcher
    // они были бы первыми. Проверка активных шторок сохраняет приоритет:
    // шторка реакций/голоса → черновик ответа → поиск → выход из чата.
    BackHandler(enabled = interactive && replyTargetId != null && reactionTarget == null && !voice.active) {
        replyTargetId = null
        replyRejected = false
    }
    BackHandler(enabled = interactive && searchOpen && reactionTarget == null && !voice.active && replyTargetId == null) {
        searchOpen = false
        searchQuery = ""
    }

    Column(modifier = modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        ChatHeader(
            connectionLabel = state.connectionLabel,
            onlineCount = state.onlineCount,
            peerOnline = conversation?.peerKeyHex in onlineKeys,
            conversation = conversation,
            isPrivate = isPrivate,
            isRoom = isRoom,
            interactive = interactive,
            onRoomSettings = onRoomSettings,
            onStartCall = onStartCall,
            onPeersClick = onPeersClick,
            onKeyClick = { showKey = true },
            onPeerProfile = if (isPrivate && conversation != null) ::openPrivateProfile else null,
            onInfoClick = { showChatInfo = true },
            onSearchClick = {
                searchOpen = !searchOpen
                highlightedId = null
            },
            onBack = onBack,
        )

        AnimatedVisibility(
            visible = isPrivate && security != ConversationSecurity.VERIFIED,
            enter = warningMotion.enter,
            exit = warningMotion.exit,
        ) {
            EncryptionWarningBanner(security = security, onKeyClick = conversation?.let { { showKey = true } })
        }

        // Поиск только по уже загруженной истории: никаких запросов в сеть.
        AnimatedVisibility(visible = interactive && searchOpen, enter = searchMotion.enter, exit = searchMotion.exit,
            modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).wrapContentWidth()) {
            LaunchedEffect(searchOpen) { if (searchOpen) searchFocus.requestFocus() }
            Column(Modifier.conversationColumn().padding(horizontal = 12.dp, vertical = 4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    BasicTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it.take(160); searchCursor = -1 },
                        singleLine = true,
                        modifier = Modifier.weight(1f).background(MaterialTheme.colorScheme.surfaceContainerLow, RoundedCornerShape(12.dp))
                            .focusRequester(searchFocus).defaultMinSize(minHeight = 48.dp).padding(horizontal = 10.dp, vertical = 8.dp)
                            .testTag("chat-search-input"),
                        textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { moveSearch(true) }),
                        decorationBox = { inner ->
                            if (searchQuery.isEmpty()) Text("Поиск по сообщениям...", color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodyMedium)
                            inner()
                        },
                    )
                    IconButton(onClick = {
                        searchOpen = false
                        searchQuery = ""
                        searchCursor = -1
                        highlightedId = null
                    }) { Icon(Icons.Filled.Close, "Закрыть поиск по сообщениям") }
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Найдено: ${searchMatches.size}", modifier = Modifier.weight(1f).testTag("chat-search-count"),
                        color = ZdtPalette.TextSecondary, style = MaterialTheme.typography.labelMedium)
                    TextButton(onClick = { moveSearch(false) }, enabled = searchMatches.isNotEmpty(),
                        modifier = Modifier.heightIn(min = 48.dp)) { Text("Раньше") }
                    TextButton(onClick = { moveSearch(true) }, enabled = searchMatches.isNotEmpty(),
                        modifier = Modifier.heightIn(min = 48.dp)) { Text("Дальше") }
                }
            }
        }

        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f).conversationBackdrop().testTag("chat-timeline")) {
            if (renderedMessages.isEmpty()) {
                Column(
                    Modifier.align(Alignment.Center).padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                        Icon(Icons.AutoMirrored.Filled.Chat, null, modifier = Modifier.padding(16.dp).size(26.dp))
                    }
                    Text("Сообщений пока нет", color = MaterialTheme.colorScheme.onBackground, style = MaterialTheme.typography.titleMedium)
                    Text("Напишите первое сообщение", color = ZdtPalette.TextSecondary, style = MaterialTheme.typography.bodyMedium)
                }
            } else {
                val laneWidth = minOf(maxWidth, ConversationColumnWidth)
                val inset = if (laneWidth >= 600.dp) 16.dp else 8.dp
                val margin = (maxWidth - laneWidth) / 2 + inset
                val lane = laneWidth - inset * 2
                val oppositeMargin = (lane * 0.11f).coerceIn(16.dp, 56.dp)
                val bubbleWidth = (lane - oppositeMargin).coerceIn(0.dp, 520.dp)
                val groupWidth = (lane - GroupAvatarGutter - oppositeMargin).coerceIn(0.dp, 520.dp)
                LazyColumn(
                    state = listState,
                    reverseLayout = true,
                    modifier = Modifier.fillMaxSize().testTag("chat-history"),
                    contentPadding = PaddingValues(horizontal = margin, vertical = 8.dp),
                ) {
                    val showUnreadDivider = interactive && unreadCount > 0
                    fun rowMessageIndex(row: Int): Int = if (showUnreadDivider && row > unreadCount) row - 1 else row
                    items(renderedMessages.size + if (showUnreadDivider) 1 else 0,
                        key = { row ->
                            if (showUnreadDivider && row == unreadCount) "new-messages-divider"
                            else renderedMessages[rowMessageIndex(row)].id
                        },
                        contentType = { row ->
                            if (showUnreadDivider && row == unreadCount) "divider" else {
                                val message = renderedMessages[rowMessageIndex(row)]
                                if (message.delivery == "SYSTEM") "system" else message.attachment?.kind ?: "text"
                            }
                        }) { row ->
                        if (showUnreadDivider && row == unreadCount) {
                            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 5.dp)
                                .unreadDividerAppear("new-messages-divider"),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                HorizontalDivider(Modifier.weight(1f), thickness = 1.dp, color = MaterialTheme.colorScheme.primary)
                                Text("Новые сообщения", color = MaterialTheme.colorScheme.primary,
                                    style = MaterialTheme.typography.labelMedium,
                                    modifier = Modifier.testTag("chat-new-messages-divider"))
                                HorizontalDivider(Modifier.weight(1f), thickness = 1.dp, color = MaterialTheme.colorScheme.primary)
                            }
                        } else {
                        val index = rowMessageIndex(row)
                        val message = renderedMessages[index]
                        val peer = if (message.outgoing || message.delivery == "SYSTEM") null else peersByKey[message.authorKeyHex]
                        val authorName = peer?.displayName?.ifBlank { peer.cryptoId }
                            ?: if (isPrivate && !message.outgoing) conversation?.displayName.orEmpty() else ""
                        val previous = renderedMessages.getOrNull(index + 1)
                        val next = renderedMessages.getOrNull(index - 1)
                        val day = remember(message.timestampMs) { chatDay(message.timestampMs) }
                        val startsDay = remember(day, previous?.timestampMs) { previous == null || day != chatDay(previous.timestampMs) }
                        val continuesSender = previous != null && message.groupsWith(previous, !startsDay)
                        val endsSender = next == null || !next.groupsWith(message, remember(day, next.timestampMs) { day == chatDay(next.timestampMs) })
                        val quoted = message.replyToId.takeIf { it.isNotBlank() && !message.deleted }?.let { reference ->
                            messagesById.value[reference] ?: if (reference.startsWith("file-")) attachmentAliases.value[reference] else null
                        }
                        Column(
                            Modifier.fillMaxWidth().padding(top = if (continuesSender) 2.dp else 7.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            if (startsDay) {
                                TimelinePill(dayLabel(day), Modifier.align(Alignment.CenterHorizontally).padding(top = 3.dp)
                                    .testTag("chat-day-${message.id}"))
                            }
                            MessageCard(
                                message = message,
                                online = !isPrivate && !message.outgoing && endsSender && message.authorKeyHex in onlineKeys,
                                selfKeyHex = selfKey,
                                peerName = authorName,
                                showSenderDetails = !isPrivate && !continuesSender,
                                groupIncoming = !isPrivate && !message.outgoing,
                                startsGroup = !continuesSender,
                                endsGroup = endsSender,
                                avatarBase64 = if (endsSender && !isPrivate) peer?.avatarBase64.orEmpty() else "",
                                replyQuote = message.replyToId.takeIf { it.isNotBlank() && !message.deleted }?.let { quoteFor(quoted) },
                                onQuoteClick = if (interactive && quoted != null) ({ jumpToMessage(quoted.id) }) else null,
                                highlighted = message.id == highlightedId,
                                onSwipeReply = if (canReply && !message.deleted && message.delivery != "SYSTEM" && message.attachment == null) {
                                    { selectReply(message) }
                                } else null,
                                onReact = { id, emoji -> if (interactive && canSend && !isRoom) react?.invoke(id, emoji) },
                                onLongClick = if (interactive) ({ reactionTarget = it.id }) else null,
                                onAttachmentClick = { attachment -> playingVideo = null; audioSession.stop(); onAttachmentClick(attachment) },
                                playingVideoId = playingVideo.takeIf { interactive },
                                inlineVideoSession = videoSession,
                                onPlayVideo = { id -> audioSession.stop(); playingVideo = if (id == playingVideo) null else id },
                                inlineAudioSession = audioSession,
                                onPlayAudio = { path -> playingVideo = null; audioSession.toggle(path) },
                                onPeerClick = if (interactive && !message.outgoing && message.authorKeyHex.length == 64 &&
                                    message.authorKeyHex != selfKey) ({
                                    profilePeer = peer ?: ChatPeer(message.authorKeyHex, message.authorCryptoId,
                                        message.authorRole, message.timestampMs, "")
                                }) else null,
                                maxBubbleWidth = if (!isPrivate && !message.outgoing) groupWidth else bubbleWidth,
                                searchMatched = searchText.isNotEmpty() && message.text.contains(searchText, true),
                                reactionsEnabled = interactive && react != null && canSend && !isRoom &&
                                    !message.deleted && message.delivery != "SYSTEM",
                                onQuickReact = if (interactive && react != null && canSend && !isRoom &&
                                    !message.deleted && message.delivery != "SYSTEM") ({
                                    react(message.id, "❤️")
                                    reactionTarget = null
                                }) else null,
                            )
                        }
                        }
                    }
                    if (hasOlder) item(key = "load-older") {
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            TextButton(onClick = { pageSize += 60 }, modifier = Modifier.heightIn(min = 48.dp)) {
                                Text("Показать ранее (${visibleMessages.size - pageSize})")
                            }
                        }
                    }
                }
                androidx.compose.animation.AnimatedVisibility(
                    visible = awayFromLatest,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(end = margin, bottom = 8.dp),
                    enter = latestFabMotion.enter, exit = latestFabMotion.exit,
                ) {
                    SmallFloatingActionButton(
                        onClick = {
                            // Возврат к последним сообщениям снимает отметку непрочитанного в хранилище.
                            onMarkRead?.invoke()
                            scope.launch { listState.animateScrollToItem(0) }
                        },
                        modifier = Modifier.testTag("chat-latest-fab"), shape = CircleShape,
                        containerColor = MaterialTheme.colorScheme.surface, contentColor = MaterialTheme.colorScheme.onSurface,
                    ) {
                        Box {
                            Icon(Icons.Filled.ArrowDownward, "К последним сообщениям")
                            if (unreadCount > 0) Badge(
                                modifier = Modifier.align(Alignment.TopEnd).testTag("chat-unread-badge"),
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary,
                            ) { Text(if (unreadCount > 99) "99+" else unreadCount.toString()) }
                        }
                    }
                }
            }
        }

        ReadDraft(input) { draft ->
            Composer(
                value = draft,
                onValueChange = { input.value = it.take(AutoConfig.MAX_MESSAGE_CHARS); replyRejected = false; voice.clearError() },
                onSend = {
                    val text = input.value.trim()
                    if (interactive && canQueueText && text.isNotEmpty()) {
                        val accepted = if (replyTargetId == null) onTrySend?.invoke(text) ?: run { onSend(text); true }
                        else if (validReplyTarget) onSendReply?.invoke(text, replyTarget.id) == true
                        else false
                        replyRejected = !accepted && replyTargetId != null
                        if (accepted) {
                            input.value = ""
                            replyTargetId = null
                            if (renderedMessages.isNotEmpty()) listState.requestScrollToItem(0)
                        }
                    }
                },
                onPickImage = onPickImage,
                onPickVideo = onPickVideo,
                onPickFile = onPickFile,
                sendingEnabled = interactive && canQueueText && (replyTargetId == null || (canReply && validReplyTarget)),
                attachmentsEnabled = interactive && !isRoom && canSend,
                onSendMedia = onSendMedia,
                onRecordVoice = if (voiceEnabled) ({ playingVideo = null; audioSession.stop(); recordVoice() }) else null,
                replacementInput = if (voiceEnabled && voice.active) ({ VoiceDraftBar(voice, onSendVoice) }) else null,
                statusMessage = when {
                    voiceEnabled && voice.error != null -> voice.error
                    replyRejected -> "Не удалось отправить ответ. Попробуйте ещё раз."
                    else -> null
                },
                replyBar = replyTargetId?.let {
                    {
                        Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            ChatQuoteBlock(quoteFor(replyTarget), Modifier.weight(1f).testTag("chat-reply-draft"),
                                onClick = replyTarget?.let { selected -> { jumpToMessage(selected.id) } })
                            IconButton(onClick = { replyTargetId = null; replyRejected = false }) {
                                Icon(Icons.Filled.Close, "Отменить ответ")
                            }
                        }
                    }
                },
            )
        }
    }

    reactionTarget?.takeIf { interactive }?.let { target ->
        val selected = messagesById.value[target]
        ReactionSheet(
            messageId = target,
            onReact = { id, emoji ->
                react?.invoke(id, emoji)
                reactionTarget = null
            },
            onDismiss = { reactionTarget = null },
             text = selected?.text.orEmpty(),
             onReply = if (canReply && selected != null && !selected.deleted && selected.delivery != "SYSTEM") {
                 { selectReply(selected) }
             } else null,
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
            }, confirmButton = { TextButton(enabled = replacement.isNotBlank() && replacement.trim() != selected.text,
                modifier = Modifier.heightIn(min = 48.dp), onClick = {
                if (onChangeMessage?.invoke(selected.id, replacement) == true) editTarget = null else error = true
            }) { Text("Сохранить") } }, dismissButton = { TextButton(onClick = { editTarget = null },
                modifier = Modifier.heightIn(min = 48.dp)) { Text("Отмена") } })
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
            }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Удалить", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { deleteTarget = null },
                modifier = Modifier.heightIn(min = 48.dp)) { Text("Отмена") } })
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
        ModalBottomSheet(onDismissRequest = { profilePeer = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            PeerProfileSheet(
                peer = peer, online = peer.publicKeyHex in onlineKeys, onClose = { profilePeer = null },
                onWrite = if (isPrivate) null else onWritePrivate?.let { write ->
                    { profilePeer = null; write(peer.publicKeyHex) }
                },
            )
        }
    }

    if (interactive && showChatInfo) {
        val participants = remember(peersByKey) { peersByKey.values.sortedByDescending { it.lastSeenAtMs } }
        val attachments = remember(visibleMessages) { visibleMessages.mapNotNull { it.attachment }.distinctBy { it.id } }
        ModalBottomSheet(onDismissRequest = { showChatInfo = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            ChatInfoSheet(
                conversation = conversation, isPrivate = isPrivate, isRoom = isRoom,
                participants = participants, attachments = attachments, showActions = true,
                onClose = { showChatInfo = false },
                onRoomSettings = { showChatInfo = false; onRoomSettings() },
                onPeerProfile = { showChatInfo = false; openPrivateProfile() },
                onPeersClick = { showChatInfo = false; onPeersClick() },
                onParticipantClick = { peer -> showChatInfo = false; profilePeer = peer },
            )
        }
    }
}

@Composable
private fun PeerProfileSheet(peer: ChatPeer, online: Boolean, onClose: () -> Unit, onWrite: (() -> Unit)?) {
    var photoOpen by remember(peer.publicKeyHex) { mutableStateOf(false) }
    val name = peer.displayName.ifBlank { peer.cryptoId.ifBlank { "Участник сообщества" } }
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp).padding(bottom = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Avatar(peer.avatarBase64, name, peer.role.color(), 88.dp, online,
            onClick = if (peer.avatarBase64.isNotBlank()) ({ photoOpen = true }) else null)
        Spacer(Modifier.size(12.dp))
        Text(
            name,
            style = MaterialTheme.typography.titleLarge,
            color = ZdtPalette.TextPrimary,
            maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
        )
        if (peer.statusText.isNotBlank()) {
            Spacer(Modifier.size(4.dp))
            Text(peer.statusText, style = MaterialTheme.typography.bodyMedium, color = ZdtPalette.TextSecondary)
        }
        Spacer(Modifier.size(10.dp))
        RoleChip(label = peer.role.label, accent = peer.role.color())
        Spacer(Modifier.size(14.dp))
        Text(cryptoLabel(peer.cryptoId), style = MonoStyle.copy(fontSize = 12.sp, color = ZdtPalette.TextSecondary),
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.size(4.dp))
        Text(shortHex(peer.publicKeyHex), style = MonoStyle.copy(fontSize = 10.sp, color = ZdtPalette.TextMuted),
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.size(18.dp))
        if (peer.avatarBase64.isNotBlank()) TextButton(onClick = { photoOpen = true },
            modifier = Modifier.heightIn(min = 48.dp)) { Text("Открыть фото профиля") }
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
    connectionLabel: String,
    onlineCount: Int,
    peerOnline: Boolean,
    conversation: ChatConversation?,
    isPrivate: Boolean,
    isRoom: Boolean,
    interactive: Boolean,
    onPeersClick: () -> Unit,
    onKeyClick: () -> Unit,
    onPeerProfile: (() -> Unit)?,
    onRoomSettings: () -> Unit,
    onStartCall: (() -> Unit)?,
    onBack: () -> Unit,
    onInfoClick: () -> Unit,
    onSearchClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var menuOpen by remember { mutableStateOf(false) }
    val title = if (isRoom) conversation?.displayName ?: "Закрытый чат" else if (isPrivate) {
        conversation?.displayName?.ifBlank { conversation.cryptoId }?.ifBlank { "Личный чат" } ?: "Личный чат"
    } else {
        "Общий чат"
    }
    val security = conversation?.security ?: ConversationSecurity.NO_KEY
    val encrypted = security == ConversationSecurity.VERIFIED
    val subtitle = when {
        isRoom -> "Шифрование ключом комнаты"
        !isPrivate -> if (onlineCount > 0) "Пиры: $onlineCount" else connectionLabel
        encrypted && peerOnline -> "В сети"
        encrypted -> "Сквозное шифрование"
        else -> security.title()
    }
    val online = !isRoom && if (isPrivate) encrypted && peerOnline else onlineCount > 0
    val onTitleClick = if (isRoom) onRoomSettings else if (isPrivate) onPeerProfile else onPeersClick
    val titleAction = when {
        isRoom -> "Настройки закрытого чата"
        isPrivate -> "Профиль собеседника"
        else -> "Участники общего чата"
    }
    val call = onStartCall?.takeIf { isRoom || (isPrivate && encrypted) }
    val callLabel = if (isRoom) "Войти в звонок комнаты" else "Голосовой вызов"
    val callIcon = if (isRoom) Icons.Filled.Videocam else Icons.Filled.Call
    BoxWithConstraints(Modifier.fillMaxWidth().background(colors.surface).testTag("chat-header").statusBarsPadding(),
        contentAlignment = Alignment.Center) {
        // При сжатии окна сначала сворачиваем второстепенные действия, а не имя собеседника.
        val directCall = call != null && maxWidth >= 280.dp
        val directInfo = maxWidth >= 300.dp && (!directCall || maxWidth >= 400.dp)
        val directSearch = maxWidth >= when {
            directCall -> 420.dp
            isRoom || isPrivate -> 344.dp
            else -> 300.dp
        }
        val needsMenu = isRoom || isPrivate || !directSearch || !directInfo
        Row(Modifier.conversationColumn().heightIn(min = 56.dp).padding(end = 4.dp),
            verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack, enabled = interactive) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "Назад к чатам", tint = colors.onSurface)
            }
            Row(Modifier.weight(1f).heightIn(min = 48.dp)
                .then(if (onTitleClick != null) Modifier.clickable(enabled = interactive, onClickLabel = titleAction, onClick = onTitleClick) else Modifier)
                .padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (isPrivate || isRoom) Avatar(conversation?.avatarBase64.orEmpty(), title, colors.secondary, 38.dp, decorative = true)
                else Box(Modifier.size(38.dp).background(colors.surfaceContainerHigh, CircleShape), contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.Forum, titleAction, tint = colors.onSurfaceVariant, modifier = Modifier.size(19.dp))
                }
                Column(Modifier.testTag("chat-header-identity").padding(vertical = 3.dp)) {
                    Text(
                        text = title,
                        color = colors.onSurface,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (online) Spacer(Modifier.size(6.dp).background(ZdtPalette.Green, CircleShape))
                        Text(subtitle, color = if (isPrivate && !encrypted) colors.error else colors.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            if (directCall && call != null) IconButton(onClick = call, enabled = interactive) {
                Icon(callIcon, callLabel, modifier = Modifier.size(21.dp), tint = colors.onSurface)
            }
            if (directSearch) IconButton(onClick = onSearchClick, enabled = interactive) {
                Icon(Icons.Filled.Search, "Поиск по сообщениям", modifier = Modifier.size(21.dp), tint = colors.onSurfaceVariant)
            }
            if (directInfo) IconButton(onClick = onInfoClick, enabled = interactive) {
                Icon(Icons.Filled.Info, "Информация о чате", modifier = Modifier.size(20.dp), tint = colors.onSurfaceVariant)
            }
            if (needsMenu) Box {
                IconButton(onClick = { menuOpen = true }, enabled = interactive) { Icon(Icons.Filled.MoreVert, "Меню чата", tint = colors.onSurface) }
                DropdownMenu(expanded = menuOpen && interactive, onDismissRequest = { menuOpen = false }) {
                    if (!directCall && call != null) DropdownMenuItem(text = { Text(callLabel) },
                        leadingIcon = { Icon(callIcon, null) }, onClick = { menuOpen = false; call() })
                    if (!directSearch) DropdownMenuItem(text = { Text("Поиск по сообщениям") },
                        leadingIcon = { Icon(Icons.Filled.Search, null) }, onClick = { menuOpen = false; onSearchClick() })
                    if (!directInfo) DropdownMenuItem(text = { Text("Информация о чате") },
                        leadingIcon = { Icon(Icons.Filled.Info, null) }, onClick = { menuOpen = false; onInfoClick() })
                    if (isRoom) DropdownMenuItem(text = { Text("Настройки закрытого чата") },
                        leadingIcon = { Icon(Icons.Filled.Settings, null) }, onClick = { menuOpen = false; onRoomSettings() })
                    else if (isPrivate) DropdownMenuItem(text = { Text("Ключ шифрования") }, enabled = conversation != null,
                        leadingIcon = { Icon(Icons.Filled.Key, null) }, onClick = { menuOpen = false; onKeyClick() })
                }
            }
        }
        HorizontalDivider(Modifier.align(Alignment.BottomCenter), thickness = Dp.Hairline, color = ZdtPalette.Divider)
    }
}

/** Единая шторка сведений о беседе: открывается и из шапки, и из списка чатов. */
@Composable
internal fun ChatInfoSheet(
    conversation: ChatConversation?,
    isPrivate: Boolean,
    isRoom: Boolean,
    participants: List<ChatPeer>,
    // null — данные о вложениях недоступны: секцию вложений не показываем вообще.
    attachments: List<ChatAttachment>?,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    showActions: Boolean = true,
    onRoomSettings: () -> Unit = {},
    onPeerProfile: () -> Unit = {},
    onPeersClick: () -> Unit = {},
    onParticipantClick: ((ChatPeer) -> Unit)? = null,
) {
    val security = conversation?.security ?: ConversationSecurity.NO_KEY
    val type = when {
        isRoom -> "Закрытый чат"
        isPrivate -> "Личный чат"
        else -> "Общий чат"
    }
    Column(
        modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp).padding(bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text("Информация о чате", style = MaterialTheme.typography.titleLarge, color = ZdtPalette.TextPrimary)
        InfoLine("Тип чата", type)
        InfoLine("Шифрование", if (isRoom) "Ключ комнаты · ${security.title()}" else security.title())
        val cryptoId = conversation?.cryptoId.orEmpty()
        if (cryptoId.isNotBlank()) InfoLine("Идентификатор", cryptoLabel(cryptoId))
        if ((conversation?.lastTs ?: 0L) > 0L) InfoLine("Последнее сообщение", chatListTime(conversation?.lastTs ?: 0L))

        Spacer(Modifier.size(6.dp))
        Text("Участники: ${participants.size}", style = MaterialTheme.typography.titleSmall, color = ZdtPalette.TextPrimary)
        if (participants.isEmpty()) {
            Text("Участников пока нет", color = ZdtPalette.TextMuted, style = MaterialTheme.typography.bodyMedium)
        } else participants.take(16).forEach { peer ->
            Row(
                Modifier.fillMaxWidth().heightIn(min = 52.dp).then(
                    if (onParticipantClick == null) Modifier else Modifier.clickable(onClickLabel = "Профиль участника") { onParticipantClick(peer) }
                ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Avatar(peer.avatarBase64, peer.displayName.ifBlank { peer.cryptoId }, peer.role.color(), 36.dp, false)
                Column(Modifier.weight(1f)) {
                    Text(peer.displayName.ifBlank { peer.cryptoId.ifBlank { "Участник" } },
                        style = MaterialTheme.typography.labelLarge, color = ZdtPalette.TextPrimary,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${peer.role.label} · ${cryptoLabel(peer.cryptoId)}",
                        style = MonoStyle.copy(fontSize = 11.sp, color = ZdtPalette.TextSecondary),
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }

        if (attachments != null) {
            Spacer(Modifier.size(6.dp))
            Text("Вложения: ${attachments.size}", style = MaterialTheme.typography.titleSmall, color = ZdtPalette.TextPrimary)
            if (attachments.isEmpty()) {
                Text("Вложений пока нет", color = ZdtPalette.TextMuted, style = MaterialTheme.typography.bodyMedium)
            } else attachments.take(16).forEach { attachment ->
                Text("${attachment.name} · ${formatBytes(attachment.sizeBytes)}",
                    style = MaterialTheme.typography.bodyMedium, color = ZdtPalette.TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }

        if (showActions) {
            Spacer(Modifier.size(8.dp))
            if (isRoom) TextButton(onClick = onRoomSettings, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Настройки закрытого чата") }
            if (isPrivate) TextButton(onClick = onPeerProfile, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Профиль собеседника") }
            if (!isPrivate && !isRoom) TextButton(onClick = onPeersClick, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Участники общего чата") }
        }
        androidx.compose.material3.FilledTonalButton(onClick = onClose,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Закрыть") }
    }
}

@Composable
private fun InfoLine(label: String, value: String) {
    Text("$label: $value", style = MaterialTheme.typography.bodyMedium, color = ZdtPalette.TextPrimary)
}

@Composable
private fun TimelinePill(label: String, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Text(label, modifier.widthIn(max = 320.dp).background(colors.surfaceContainerHigh, CircleShape)
        .padding(horizontal = 10.dp, vertical = 3.dp), color = colors.onSurfaceVariant,
        style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center)
}

private val PhotoPreviewMaxHeight = 300.dp
private val BubbleHorizontalPadding = 9.dp

/** Пузырёк сообщения с действиями, вложением, реакциями, временем и статусом доставки. */
@Composable
internal fun MessageCard(
    message: ChatMessage,
    modifier: Modifier = Modifier,
    online: Boolean = false,
    selfKeyHex: String = "",
    replyPreview: String = "",
    peerName: String = "",
    avatarBase64: String = "",
    onReact: (String, String) -> Unit = { _, _ -> },
    onLongClick: ((ChatMessage) -> Unit)? = null,
    onAttachmentClick: (ChatAttachment) -> Unit = {},
    onPeerClick: (() -> Unit)? = null,
    maxBubbleWidth: Dp = 560.dp,
    playingVideoId: String? = null,
    inlineVideoSession: InlineVideoSession? = null,
    onPlayVideo: (String) -> Unit = {},
    replyQuote: ChatQuote? = null,
    onQuoteClick: (() -> Unit)? = null,
    highlighted: Boolean = false,
    onSwipeReply: (() -> Unit)? = null,
    inlineAudioSession: ChatAudioSession? = null,
    onPlayAudio: (String) -> Unit = {},
    showSenderDetails: Boolean = true,
    groupIncoming: Boolean = !message.outgoing && showSenderDetails,
    startsGroup: Boolean = true,
    endsGroup: Boolean = true,
    searchMatched: Boolean = false,
    reactionsEnabled: Boolean = false,
    onQuickReact: (() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val accent = message.authorRole.color()
    val outgoing = message.outgoing
    if (message.delivery == "SYSTEM") {
        Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            TimelinePill(message.text, Modifier.testTag("chat-system-${message.id}"))
        }
        return
    }
    val author = peerName.ifBlank { message.authorCryptoId }
    val attachment = message.attachment
    val image = if (attachment?.previewKind() == AttachmentKind.IMAGE && attachment.warning.isBlank()) {
        rememberAttachmentBitmap(attachment.localPath)
    } else null
    val shape = remember(outgoing, startsGroup, endsGroup) { RoundedCornerShape(
        topStart = if (!outgoing && !startsGroup) 5.dp else 15.dp,
        topEnd = if (outgoing && !startsGroup) 5.dp else 15.dp,
        bottomStart = if (outgoing) 15.dp else if (endsGroup) 3.dp else 5.dp,
        bottomEnd = if (!outgoing) 15.dp else if (endsGroup) 3.dp else 5.dp,
    ) }
    val fill = when {
        highlighted -> colors.secondaryContainer
        outgoing -> colors.surfaceContainerHighest
        else -> ZdtPalette.IncomingBubble
    }
    val ink = when {
        highlighted -> colors.onSecondaryContainer
        outgoing -> colors.onSurface
        else -> ZdtPalette.IncomingBubbleText
    }
    val deliveryNote = if (outgoing) when (message.delivery) {
        "KEY_CHANGED" -> "Ключ изменился — отправьте заново"
        "EXPIRED" -> "Срок доставки истёк"
        else -> null
    } else null
    val inlineMeta = !message.deleted && message.text.isNotEmpty() && attachment == null && message.reactions.isEmpty() && deliveryNote == null
    val showAuthor = !outgoing && showSenderDetails
    val heading: (@Composable () -> Unit)? = if (showAuthor || replyQuote != null || replyPreview.isNotEmpty()) ({
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            if (showAuthor) Row(
                Modifier.testTag("chat-author-${message.id}").then(if (onPeerClick == null) Modifier else Modifier.clickable(
                    onClickLabel = "Профиль участника", onClick = onPeerClick)),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(author.ifBlank { "Участник" }, color = accent, style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false))
                if (message.authorRole != ChatRole.PEER) Text(message.authorRole.label, color = colors.onSurfaceVariant,
                    style = MaterialTheme.typography.labelSmall, maxLines = 1)
            }
            if (replyQuote != null) {
                ChatQuoteBlock(replyQuote, Modifier.testTag("chat-quote-${message.id}"), onQuoteClick)
            } else if (replyPreview.isNotEmpty()) {
                Text(replyPreview.take(120), Modifier.background(ZdtPalette.QuoteBackground, MaterialTheme.shapes.extraSmall)
                    .padding(horizontal = 8.dp, vertical = 4.dp), color = colors.onSurface,
                    style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }) else null
    // combinedClickable откладывает одиночный тап на таймаут только при включённом
    // двойном тапе. Когда реакции недоступны, onDoubleClick = null и тап срабатывает сразу.
    val menuModifier = if (onLongClick == null) Modifier else Modifier.combinedClickable(
        onClick = { onLongClick(message) }, onLongClick = { onLongClick(message) },
        onDoubleClick = if (reactionsEnabled) onQuickReact else null,
        onClickLabel = "Действия с сообщением", onLongClickLabel = "Действия с сообщением",
    )
    ReplySwipeBubble(message.id, outgoing, maxBubbleWidth, modifier, onSwipeReply, reserveAvatar = groupIncoming,
        avatar = if (groupIncoming && endsGroup) ({
            Box(
                Modifier.size(48.dp).testTag("chat-avatar-${message.id}").then(if (onPeerClick == null) Modifier else Modifier.clickable(
                    onClickLabel = "Профиль участника", onClick = { onPeerClick?.invoke() },
                )),
                contentAlignment = Alignment.BottomStart,
            ) {
                Avatar(avatarBase64, author, accent, 30.dp, online)
            }
        }) else null) { bubbleMotion ->
      Surface(
          modifier = bubbleMotion.clip(shape).then(menuModifier)
              .then(if (highlighted) Modifier.testTag("chat-highlight-${message.id}") else Modifier),
          shape = shape, color = fill, contentColor = ink,
          border = when {
              highlighted -> BorderStroke(1.dp, colors.primary)
              searchMatched -> BorderStroke(1.dp, colors.primary.copy(alpha = 0.6f))
              !outgoing -> BorderStroke(1.dp, ZdtPalette.IncomingBubbleBorder)
              else -> null
          },
      ) {
        Column(Modifier.padding(horizontal = BubbleHorizontalPadding, vertical = 5.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            if (!inlineMeta) heading?.invoke()
            if (message.deleted) Text("Сообщение удалено", color = ZdtPalette.TextMuted, style = MaterialTheme.typography.bodyMedium)
            else if (inlineMeta) BubbleTextWithMeta(message.text, heading) { MessageMeta(message, ink) }
            else if (message.text.isNotEmpty()) Text(message.text, style = MaterialTheme.typography.bodyLarge)

            if (attachment != null) {
                AttachmentPreview(
                    attachment = attachment,
                    image = image,
                    accent = accent,
                    onOpen = { onAttachmentClick(attachment) },
                    onActions = onLongClick?.let { show -> { show(message) } },
                    playing = playingVideoId == attachment.id,
                    videoSession = inlineVideoSession,
                    onPlay = { onPlayVideo(attachment.id) },
                    audioSession = inlineAudioSession,
                    onPlayAudio = { onPlayAudio(attachment.localPath) },
                )
                if (attachment.warning.isBlank()) AttachmentTransferStatus(attachment, outgoing, message.delivery, accent)
            }

            val reactions = remember(message.reactions) { message.reactions.groupBy { it.emoji } }
            if (reactions.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    reactions.forEach { (emoji, authors) ->
                        val mine = authors.any {
                            it.authorKeyHex.equals(selfKeyHex, ignoreCase = true)
                        }
                        // Нажимается вся область 48 dp, а не только строчка с эмодзи.
                        Box(Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp).testTag("chat-reaction-${message.id}-$emoji")
                            .clip(CircleShape)
                            .toggleable(value = mine, role = Role.Checkbox, onValueChange = { onReact(message.id, emoji) })
                            .semantics { contentDescription = "Реакция $emoji: ${authors.size}" },
                            contentAlignment = Alignment.Center) {
                            Text("$emoji ${authors.size}",
                                modifier = Modifier.background(if (mine) colors.primaryContainer else colors.surfaceContainer, CircleShape)
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                                color = if (mine) colors.onPrimaryContainer else colors.onSurfaceVariant,
                                style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
            if (deliveryNote != null) Text(deliveryNote, color = ink, style = MaterialTheme.typography.labelSmall)
            if (!inlineMeta) MessageMeta(message, ink, Modifier.align(Alignment.End))
        }
      }
    }
}

// Text сообщает результат прямо в фазе измерения. Он нужен лишь родителю в том же проходе:
// запись в состояние Compose потребовала бы ещё одного кадра и сдвинула бы пузырь.
private class MeasuredParagraph(var result: TextLayoutResult? = null)

@Composable
private fun BubbleTextWithMeta(text: String, heading: (@Composable () -> Unit)?, metadata: @Composable () -> Unit) {
    val paragraph = remember { MeasuredParagraph() }
    Layout(content = {
        heading?.invoke()
        Text(text, style = MaterialTheme.typography.bodyLarge, onTextLayout = { paragraph.result = it })
        metadata()
    }) { items, constraints ->
        val available = constraints.copy(minWidth = 0, minHeight = 0)
        val head = if (heading == null) null else items.first().measure(available)
        val body = items[items.lastIndex - 1].measure(available)
        val meta = items.last().measure(available)
        val lines = paragraph.result
        val last = (lines?.lineCount ?: 1) - 1
        // Ширина Text — это самая широкая строка. Для часов важен занятый край именно
        // последней строки; выбираем его с той стороны, где физически окажутся часы.
        val occupied = if (lines == null) body.width else ceil(if (layoutDirection == LayoutDirection.Ltr)
            lines.getLineRight(last) else body.width - lines.getLineLeft(last)).toInt().coerceIn(0, body.width)
        val inlineWidth = occupied + 6.dp.roundToPx() + meta.width
        val inline = inlineWidth <= available.maxWidth
        val width = maxOf(body.width, head?.width ?: 0, if (inline) inlineWidth else meta.width)
            .coerceIn(constraints.minWidth, constraints.maxWidth)
        val bodyY = if (head == null) 0 else head.height + 3.dp.roundToPx()
        val metaY = bodyY + if (inline) maxOf(body.height - meta.height, lines?.getLineTop(last)?.toInt() ?: 0)
            else body.height + 1.dp.roundToPx()
        val height = maxOf(bodyY + body.height, metaY + meta.height).coerceIn(constraints.minHeight, constraints.maxHeight)
        layout(width, height) {
            head?.placeRelative(0, 0)
            body.placeRelative(0, bodyY)
            meta.placeRelative(width - meta.width, metaY)
        }
    }
}

@Composable
private fun MessageMeta(message: ChatMessage, ink: Color, modifier: Modifier = Modifier) {
    val time = remember(message.timestampMs) { formatTime(message.timestampMs) }
    val fullDate = remember(message.timestampMs) {
        try {
            SimpleDateFormat("d MMMM yyyy, HH:mm", Locale.forLanguageTag("ru")).format(java.util.Date(message.timestampMs))
        } catch (_: Throwable) {
            time
        }
    }
    val mutedInk = ink.copy(alpha = 0.74f)
    Row(modifier.testTag("chat-meta-${message.id}"), horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
        Text((if (!message.deleted && message.revisionAt > 0) "изм. " else "") + time,
            modifier = Modifier.semantics { contentDescription = "Время: $fullDate" },
            color = mutedInk, style = MaterialTheme.typography.labelSmall, maxLines = 1)
        if (message.outgoing) DeliveryIcon(message.delivery, mutedInk)
    }
}

@Composable
private fun DeliveryIcon(delivery: String, tint: Color) {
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
    Icon(icon, description, modifier = Modifier.size(15.dp), tint = if (icon == Icons.Filled.ErrorOutline) MaterialTheme.colorScheme.error else tint)
}

internal fun ChatAttachment.previewKind(): AttachmentKind = when {
    previewDisabled -> AttachmentKind.FILE
    kind != AttachmentKind.FILE -> kind
    else -> MediaGuard.declaredKind(mime, name)
}

@Composable
internal fun InlineChatPhoto(image: ImageBitmap, name: String, onOpen: () -> Unit, onActions: (() -> Unit)? = null) {
    Image(
        bitmap = image,
        contentDescription = name,
        contentScale = ContentScale.Fit,
        modifier = Modifier
            .inlinePhotoSize(image.width.toFloat() / image.height)
            .clip(RoundedCornerShape(14.dp))
            .attachmentClick("Открыть фото", onOpen, onActions),
    )
}

internal fun Modifier.inlinePhotoSize(aspect: Float): Modifier = heightIn(max = PhotoPreviewMaxHeight).aspectRatio(aspect)

private fun Modifier.attachmentClick(label: String, onOpen: () -> Unit, onActions: (() -> Unit)?): Modifier =
    if (onActions == null) clickable(onClickLabel = label, onClick = onOpen)
    else combinedClickable(onClickLabel = label, onClick = onOpen,
        onLongClickLabel = "Действия с сообщением", onLongClick = onActions)

@Composable
private fun AttachmentPreview(
    attachment: ChatAttachment,
    image: ImageBitmap?,
    accent: Color,
    onOpen: () -> Unit,
    onActions: (() -> Unit)?,
    playing: Boolean,
    videoSession: InlineVideoSession?,
    onPlay: () -> Unit,
    audioSession: ChatAudioSession?,
    onPlayAudio: () -> Unit,
) {
    if (attachment.warning.isNotBlank()) {
        MediaWarning(attachment.warning)
        return
    }
    val kind = attachment.previewKind()
    if (attachment.isChatVoice() && attachment.localPath.isNotBlank() && audioSession != null) {
        InlineChatAudio(attachment.localPath, audioSession, onPlayAudio)
        return
    }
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
                if (playing) TextButton(onClick = onPlay, modifier = Modifier.heightIn(min = 48.dp)) { Text("Закрыть плеер") }
                IconButton(onClick = onOpen) { Icon(Icons.Filled.Fullscreen, "Открыть видео на весь экран") }
            }
        }
        return
    }
    if (kind != AttachmentKind.IMAGE) {
        AttachmentFileCard(attachment = attachment, accent = accent, onOpen = onOpen, onActions = onActions)
        return
    }
    if (image != null) {
        InlineChatPhoto(image, attachment.name, onOpen, onActions)
        return
    }
    Box(
        Modifier.fillMaxWidth().height(168.dp).clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .then(if (attachment.localPath.isNotBlank()) Modifier.attachmentClick("Открыть фото", onOpen, onActions) else Modifier),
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
private fun AttachmentFileCard(attachment: ChatAttachment, accent: Color, onOpen: () -> Unit, onActions: (() -> Unit)?) {
    val kind = attachment.previewKind()
    val voice = attachment.isChatVoice()
    Row(
        modifier = Modifier.clip(RoundedCornerShape(10.dp)).then(
            if (attachment.localPath.isNotBlank()) Modifier.attachmentClick("Открыть файл", onOpen, onActions) else Modifier,
        ).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(Modifier.size(42.dp).background(accent.copy(alpha = 0.18f), CircleShape), contentAlignment = Alignment.Center) {
            Icon(when (kind) {
                AttachmentKind.IMAGE -> Icons.Filled.Image
                AttachmentKind.VIDEO -> Icons.Filled.Videocam
                AttachmentKind.FILE -> if (voice) Icons.Filled.Mic else Icons.AutoMirrored.Filled.InsertDriveFile
            }, contentDescription = null, tint = accent)
        }
        Column(Modifier.weight(1f, fill = false)) {
            Text(if (voice) "Голосовое сообщение" else attachment.name,
                style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(remember(attachment.sizeBytes) { formatBytes(attachment.sizeBytes) },
                style = MaterialTheme.typography.labelSmall)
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
            "WAIT_ACK" -> Text("Ждём подтверждения", style = MaterialTheme.typography.labelSmall)
            "SENT" -> Text("Доставка не подтверждена", style = MaterialTheme.typography.labelSmall)
        }
    }
}

/** Поле сообщения со шторкой вложений, цитатой и управлением записью. */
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
    onSendMedia: ((Uri, isVideo: Boolean) -> Boolean)? = null,
    onRecordVoice: (() -> Unit)? = null,
    replyBar: (@Composable () -> Unit)? = null,
    replacementInput: (@Composable () -> Unit)? = null,
    statusMessage: String? = null,
) {
    var sheetOpen by rememberSaveable { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val panels = remember { ComposerPanels() }
    SideEffect {
        if (replyBar != null) panels.reply = replyBar
        if (replacementInput != null) panels.recording = replacementInput
        if (statusMessage != null) panels.status = statusMessage
    }
    LaunchedEffect(attachmentsEnabled, replacementInput != null) {
        if (!attachmentsEnabled || replacementInput != null) sheetOpen = false
    }
    val canSend = sendingEnabled && value.isNotBlank()
    val showMic = value.isBlank() && onRecordVoice != null
    val recording = replacementInput != null
    val colors = MaterialTheme.colorScheme

    Surface(modifier.fillMaxWidth().testTag("chat-composer"), color = colors.surface, contentColor = colors.onSurface) {
        HorizontalDivider(thickness = Dp.Hairline, color = ZdtPalette.Divider)
        Column(Modifier.fillMaxWidth().wrapContentWidth().conversationColumn()) {
            AnimatedVisibility(replyBar != null, enter = composerPanelEnter(), exit = composerPanelExit(), label = "reply-bar") {
                Box(Modifier.navigationInteraction(replyBar != null)) { (replyBar ?: panels.reply)?.invoke() }
            }
            val composerFadeIn = rememberMotionDuration(170)
            val composerScaleIn = rememberMotionDuration(210)
            val composerFadeOut = rememberMotionDuration(115)
            val composerScaleOut = rememberMotionDuration(150)
            AnimatedContent(recording, transitionSpec = {
                controlMotion(composerFadeIn, composerScaleIn, composerFadeOut, composerScaleOut)
            }, label = "composer-mode") { showRecording ->
                if (showRecording) {
                    Box(Modifier.fillMaxWidth().navigationInteraction(recording)) { (replacementInput ?: panels.recording)?.invoke() }
                } else Row(
                    modifier = Modifier.fillMaxWidth().navigationInteraction(!recording)
                        .padding(start = 6.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.Bottom,
                ) {
                    Row(Modifier.weight(1f).background(colors.surfaceContainerLow, RoundedCornerShape(20.dp)),
                        verticalAlignment = Alignment.Bottom) {
                        if (attachmentsEnabled) IconButton(onClick = { focus.clearFocus(); sheetOpen = true }) {
                            Icon(Icons.Filled.AttachFile, "Прикрепить файл", tint = colors.onSurfaceVariant, modifier = Modifier.size(21.dp))
                        }
                        BasicTextField(
                            value = value,
                            onValueChange = onValueChange,
                            modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp).testTag("chat-compose-input"),
                            enabled = !recording,
                            minLines = 1,
                            maxLines = 4,
                            textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface),
                            cursorBrush = SolidColor(colors.primary),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                            keyboardActions = KeyboardActions(onSend = { if (canSend && !recording) onSend() }),
                            decorationBox = { inner ->
                                Box(Modifier.fillMaxWidth().padding(start = if (attachmentsEnabled) 0.dp else 14.dp,
                                    end = 12.dp, top = 10.dp, bottom = 10.dp),
                                    contentAlignment = Alignment.CenterStart) {
                                    if (value.isEmpty()) Text("Сообщение...", color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge)
                                    inner()
                                }
                            },
                        )
                    }
                    IconButton(
                        onClick = {
                            if (showMic) { focus.clearFocus(); onRecordVoice() } else onSend()
                        },
                        enabled = !recording && (showMic || canSend),
                    ) {
                        Box(Modifier.size(36.dp).background(if (canSend) colors.primary else colors.surfaceContainerHigh, CircleShape),
                            contentAlignment = Alignment.Center) {
                            Icon(if (showMic) Icons.Filled.Mic else Icons.AutoMirrored.Filled.Send,
                                if (showMic) "Записать голосовое сообщение" else "Отправить", Modifier.size(19.dp),
                                tint = when {
                                    canSend -> colors.onPrimary
                                    showMic -> colors.onSurfaceVariant
                                    else -> colors.onSurfaceVariant.copy(alpha = 0.5f)
                                })
                        }
                    }
                }
            }
            AnimatedVisibility(statusMessage != null, enter = composerPanelEnter(), exit = composerPanelExit(), label = "composer-status") {
                Text(statusMessage ?: panels.status.orEmpty(), Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
                    color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
    if (sheetOpen && attachmentsEnabled && replacementInput == null) ChatAttachmentsSheet(
        onDismiss = { sheetOpen = false }, onPickImage = onPickImage, onPickVideo = onPickVideo,
        onPickFile = onPickFile, onSendMedia = onSendMedia,
    )
}

private class ComposerPanels {
    var reply: (@Composable () -> Unit)? = null
    var recording: (@Composable () -> Unit)? = null
    var status: String? = null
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
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    var closing by remember { mutableStateOf(false) }
    // Единый путь закрытия: жест «Назад» и действия идут через одну функцию,
    // чтобы блокировка повторного нажатия не застревала после жеста.
    fun closeSheet() {
        closing = false
        onDismiss()
    }
    fun finish(action: () -> Unit) {
        if (closing) return
        closing = true
        scope.launch {
            sheet.hide()
            closeSheet()
            action()
        }
    }
    ModalBottomSheet(
        onDismissRequest = { closeSheet() },
        containerColor = ZdtPalette.Surface,
        sheetState = sheet,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp).padding(bottom = 24.dp),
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
                        onClick = { finish { onReact(messageId, emoji) } },
                        enabled = reactionsEnabled && !closing,
                        modifier = Modifier.heightIn(min = 48.dp),
                        label = { Text(emoji, fontSize = 22.sp) },
                        colors = AssistChipDefaults.assistChipColors(
                            containerColor = ZdtPalette.SurfaceAlt,
                            labelColor = ZdtPalette.TextPrimary,
                        ),
                    )
                }
            }
            if (reactionsEnabled) Spacer(Modifier.height(8.dp))
            HorizontalDivider(color = ZdtPalette.Divider)
            if (onReply != null) MessageAction("Ответить", Icons.AutoMirrored.Filled.Reply, !closing) { finish(onReply) }
            if (text.isNotBlank()) MessageAction("Копировать", Icons.Filled.ContentCopy, !closing) {
                finish {
                    runCatching {
                        val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                        clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("Сообщение ZDT Чат", text))
                    }
                }
            }
            if (onEdit != null) MessageAction("Изменить", Icons.Filled.Edit, !closing) { finish(onEdit) }
            if (onDeleteHere != null) MessageAction("Удалить у себя", Icons.Filled.DeleteOutline, !closing) { finish(onDeleteHere) }
            if (onDeleteForAll != null) MessageAction("Удалить у всех", Icons.Filled.DeleteOutline, !closing, destructive = true) { finish(onDeleteForAll) }
        }
    }
}

@Composable
private fun MessageAction(label: String, icon: ImageVector, enabled: Boolean, destructive: Boolean = false, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val tint = if (destructive) colors.error else colors.onSurface
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(enabled = enabled, role = Role.Button, onClick = onClick)
        .padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Icon(icon, null, tint = if (destructive) tint else colors.onSurfaceVariant, modifier = Modifier.size(20.dp))
        Text(label, style = MaterialTheme.typography.bodyLarge, color = tint)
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
            val countMotion = bubbleAppear()
            AnimatedContent(
                targetState = peers.size,
                transitionSpec = { countMotion.asContentTransform() },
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
