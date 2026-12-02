package com.zdtd.chat.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.LayoutDirection
import com.zdtd.chat.ChatUiState
import com.zdtd.chat.ChatViewModel
import com.zdtd.chat.core.ChatAttachment
import com.zdtd.chat.core.AttachmentKind
import com.zdtd.chat.core.MediaGuard
import com.zdtd.chat.ui.theme.ZdtPalette
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val PROFILE_ROUTE = "profile"
private const val SETTINGS_ROUTE = "settings"
private const val ACCOUNT_TRANSFER_ROUTE = "account-transfer"

private enum class AttachmentPicker(val mime: String) { IMAGE("image/*"), VIDEO("video/*"), FILE("*/*") }

/** Список чатов — корневой экран; диалоги, профиль и настройки открываются поверх него. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun MessengerApp(
    state: ChatUiState,
    onSendText: (String) -> Unit,
    onSendImage: (Uri) -> Unit,
    onSendFile: (Uri) -> Unit,
    onReact: (String, String) -> Unit,
    onSaveProfile: (name: String, status: String, avatarBase64: String) -> Unit,
    modifier: Modifier = Modifier,
    onOpenAttachment: (ChatAttachment) -> Unit = {},
    onSendPrivate: (peerKeyHex: String, text: String) -> Boolean = { _, _ -> false },
    conversationId: String = "general",
    onOpenConversation: (String) -> Unit = {},
    onCloseConversation: () -> Unit = {},
    onSaveConversationKey: (peerKeyHex: String, keyBase64: String) -> Boolean = { _, _ -> false },
    onCopyConversationKey: (peerKeyHex: String) -> Boolean = { false },
    onSendVideo: (Uri) -> Unit = {},
    onIssueContact: () -> String = { "" },
    onAcceptContact: (String) -> String? = { null },
    onDismissAttachmentNotice: () -> Unit = {},
    onCreateRoom: (String) -> String? = { null },
    onJoinRoom: (String, String) -> String? = { _, _ -> null },
    onSendRoom: (String, String) -> Boolean = { _, _ -> false },
    onShareRoom: (String) -> Boolean = { false },
    onCopyRoom: (String) -> Boolean = { false },
    onLeaveRoom: (String) -> Boolean = { false },
    onRoomCode: (String) -> String? = { null },
    onStartCall: ((String) -> Unit)? = null,
    onChangeMessage: ((String, String?) -> Boolean)? = null,
    onRemoveMessageHere: ((String) -> Boolean)? = null,
    onClearChat: ((String) -> Boolean)? = null,
    onRepairContact: (String) -> String? = { null },
    onResolveRepair: (String, Boolean) -> Unit = { _, _ -> },
    vm: ChatViewModel? = null,
    requestedConversationId: String? = null,
    onConversationRequestHandled: () -> Unit = {},
    onSendReply: ((conversationId: String, text: String, replyToId: String) -> Boolean)? = null,
    onSendRecordedVoice: ((conversationId: String, uri: Uri) -> Boolean)? = null,
) {
    var showContact by rememberSaveable { mutableStateOf(false) }
    var showPeers by rememberSaveable { mutableStateOf(false) }
    var roomSetup by rememberSaveable { mutableStateOf(false) }
    var roomSettings by rememberSaveable { mutableStateOf<String?>(null) }
    // Store only the room ID (or empty for scan-only), never a room secret in saved instance state.
    var roomQr by rememberSaveable { mutableStateOf<String?>(null) }
    var contactCode by remember { mutableStateOf("") }
    var profilePhotoError by remember { mutableStateOf(false) }
    var dialogId by rememberSaveable { mutableStateOf(conversationId.takeUnless { it == "general" }) }
    var pendingAttachmentRoute by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingAttachmentKind by rememberSaveable { mutableStateOf<AttachmentPicker?>(null) }
    var viewerAttachment by remember { mutableStateOf<ChatAttachment?>(null) }
    val screenState = rememberSaveableStateHolder()
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val scope = rememberCoroutineScope()
    val currentProfile by rememberUpdatedState(state.me)
    val saveProfile by rememberUpdatedState(onSaveProfile)
    val direction = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1
    val panelOpening = panelMotion(opening = true)
    val panelClosing = panelMotion(opening = false)
    val clearInputFocus: () -> Unit = {
        focus.clearFocus(force = true)
        keyboard?.hide()
    }

    val activeConversationId = state.activeConversationId
    val communityJoined = state.communityJoined
    fun isActiveAttachmentRoute(route: String): Boolean = route == dialogId && route == activeConversationId &&
        (route != "general" || communityJoined)

    fun sendAttachment(route: String, kind: AttachmentPicker, uri: Uri): Boolean {
        // Системный выбор файла может вернуться после перехода по уведомлению в другой чат.
        if (!isActiveAttachmentRoute(route)) return false
        when (kind) {
            AttachmentPicker.IMAGE -> onSendImage(uri)
            AttachmentPicker.VIDEO -> onSendVideo(uri)
            AttachmentPicker.FILE -> onSendFile(uri)
        }
        return true
    }
    val attachmentPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val route = pendingAttachmentRoute
        val kind = pendingAttachmentKind
        pendingAttachmentRoute = null
        pendingAttachmentKind = null
        if (uri != null && route != null && kind != null) sendAttachment(route, kind, uri)
    }
    fun pickAttachment(route: String, kind: AttachmentPicker) {
        if (!isActiveAttachmentRoute(route) || pendingAttachmentRoute != null) return
        pendingAttachmentRoute = route
        pendingAttachmentKind = kind
        if (runCatching { attachmentPicker.launch(arrayOf(kind.mime)) }.isFailure) {
            pendingAttachmentRoute = null
            pendingAttachmentKind = null
        }
    }
    val avatarPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) scope.launch {
            val encoded = withContext(Dispatchers.IO) { encodeAvatar(context, uri) }
            if (encoded == null) profilePhotoError = true
            else saveProfile(currentProfile.displayName, currentProfile.statusText, encoded)
        }
    }

    fun navigateToChat(id: String, selectConversation: Boolean = true) {
        if (id != "general" || communityJoined) {
            clearInputFocus()
            showPeers = false
            if (selectConversation) onOpenConversation(id)
            dialogId = id
        }
    }
    val openChat: (String) -> Unit = { navigateToChat(it) }
    val closeChat: () -> Unit = {
        clearInputFocus()
        showPeers = false
        if (dialogId.isConversationRoute()) onCloseConversation()
        dialogId = null
    }
    val showProfile: () -> Unit = {
        clearInputFocus()
        if (dialogId.isConversationRoute()) onCloseConversation()
        dialogId = PROFILE_ROUTE
    }
    val showCode: () -> Unit = {
        clearInputFocus()
        showContact = true
    }
    val navigateBack: () -> Unit = {
        if (dialogId == ACCOUNT_TRANSFER_ROUTE) {
            clearInputFocus()
            dialogId = SETTINGS_ROUTE
        } else {
            closeChat()
        }
    }

    val visibleDialogId = dialogId.takeUnless { it == "general" && !state.communityJoined }

    // При восстановлении Activity открытая беседа должна соответствовать фильтру ViewModel.
    LaunchedEffect(Unit) {
        if (requestedConversationId == null) {
            visibleDialogId?.takeIf { it.isConversationRoute() && it != state.activeConversationId }?.let(onOpenConversation)
        }
    }
    LaunchedEffect(state.communityJoined) {
        if (!state.communityJoined && dialogId == "general") closeChat()
    }
    LaunchedEffect(requestedConversationId) {
        val id = requestedConversationId ?: return@LaunchedEffect
        if (id.isConversationRoute() && (id != "general" || state.communityJoined)) {
            showContact = false
            contactCode = ""
            roomSetup = false
            roomSettings = null
            roomQr = null
            viewerAttachment = null
            navigateToChat(id, selectConversation = state.activeConversationId != id)
        }
        onConversationRequestHandled()
    }
    // Пока открыта шторка или диалог, системная «Назад» должна закрывать его, а не экран под ним.
    val overlayOpen = showContact || showPeers || roomSetup || roomSettings != null || roomQr != null ||
        viewerAttachment != null || profilePhotoError || state.qrRepairPeer != null || state.attachmentNotice.isNotBlank()
    BackHandler(enabled = visibleDialogId != null && !overlayOpen, onBack = navigateBack)

    val background = MaterialTheme.colorScheme.background
    val dialogFadeInOpen = rememberMotionDuration(180)
    val dialogFadeInClose = rememberMotionDuration(155)
    val dialogFadeOutOpen = rememberMotionDuration(160)
    val dialogFadeOutClose = rememberMotionDuration(175)
    val dialogSlide = rememberMotionDuration(260)
    AnimatedContent(
        targetState = visibleDialogId,
        modifier = modifier.fillMaxSize().background(background).clipToBounds(),
        transitionSpec = {
            val opening = targetState.routeDepth() >= initialState.routeDepth()
            // Второстепенные экраны приходят как панель; чат/рут сохраняют короткий горизонтальный сдвиг ZDT-D.
            if (targetState.isSecondaryRoute() || initialState.isSecondaryRoute()) {
                if (opening) panelOpening else panelClosing
            } else dialogMotion(
                opening = opening, direction = direction,
                fadeInMs = if (opening) dialogFadeInOpen else dialogFadeInClose,
                fadeOutMs = if (opening) dialogFadeOutOpen else dialogFadeOutClose,
                slideMs = dialogSlide,
            )
        },
        label = "dialog-transition",
    ) { routeId ->
        val foreground = routeId == visibleDialogId
        if (routeId == PROFILE_ROUTE) {
            Box(Modifier.fillMaxSize().navigationInteraction(foreground).background(background).navigationBarsPadding().imePadding()) {
                screenState.SaveableStateProvider(PROFILE_ROUTE) {
                    ProfilePage(onBack = navigateBack) {
                        ProfileScreen(state = state, onSave = onSaveProfile, onPickAvatar = { avatarPicker.launch("image/*") })
                    }
                }
            }
        } else if (routeId == SETTINGS_ROUTE && vm != null) {
            Box(Modifier.fillMaxSize().navigationInteraction(foreground).background(background)) {
                screenState.SaveableStateProvider(SETTINGS_ROUTE) {
                    SettingsScreen(vm = vm, onBack = navigateBack, onTransfer = {
                        clearInputFocus()
                        dialogId = ACCOUNT_TRANSFER_ROUTE
                    })
                }
            }
        } else if (routeId == ACCOUNT_TRANSFER_ROUTE && vm != null) {
            Box(Modifier.fillMaxSize().navigationInteraction(foreground).background(background)) {
                AccountTransferScreen(vm = vm, onBack = navigateBack)
            }
        } else if (routeId != null && routeId.isConversationRoute() && (routeId != "general" || state.communityJoined)) {
            val snapshot = remember(routeId) { DialogSnapshot(state.forDialog(routeId)) }
            val dialogState = if (foreground && state.activeConversationId == routeId) state else snapshot.state
            SideEffect { if (foreground && state.activeConversationId == routeId) snapshot.state = state }
            Box(Modifier.fillMaxSize().navigationInteraction(foreground).background(background).navigationBarsPadding().imePadding()) {
                ChatHomeScreen(
                    state = dialogState,
                    conversationId = routeId,
                    interactive = foreground,
                    onBack = closeChat,
                    onSend = onSendText,
                    onTrySend = when {
                        routeId == "general" -> null
                        routeId.startsWith("room-") -> { text -> onSendRoom(routeId, text) }
                        else -> { text -> onSendPrivate(routeId, text) }
                    },
                    onRoomSettings = { roomSettings = routeId },
                    onStartCall = onStartCall?.let { start -> { start(routeId) } },
                    onChangeMessage = onChangeMessage,
                    onRemoveMessageHere = onRemoveMessageHere,
                    onSendReply = onSendReply?.let { send -> { text, replyToId -> send(routeId, text, replyToId) } },
                    onWritePrivate = openChat,
                    onPeersClick = { if (dialogId == "general") showPeers = true },
                    onReact = onReact,
                    onPickImage = { pickAttachment(routeId, AttachmentPicker.IMAGE) },
                    onPickVideo = { pickAttachment(routeId, AttachmentPicker.VIDEO) },
                    onPickFile = { pickAttachment(routeId, AttachmentPicker.FILE) },
                    onSendMedia = { uri, video -> sendAttachment(routeId, if (video) AttachmentPicker.VIDEO else AttachmentPicker.IMAGE, uri) },
                    onSendVoice = { uri ->
                        if (!isActiveAttachmentRoute(routeId)) false
                        else onSendRecordedVoice?.invoke(routeId, uri) ?: sendAttachment(routeId, AttachmentPicker.FILE, uri)
                    },
                    onProfileClick = showProfile,
                    onAttachmentClick = { attachment ->
                        val kind = attachment.previewKind()
                        if (kind == AttachmentKind.IMAGE || kind == AttachmentKind.VIDEO) {
                            viewerAttachment = attachment
                        } else if (attachment.warning.isBlank()) {
                            onOpenAttachment(if (attachment.previewDisabled) attachment.copy(mime = "application/octet-stream") else attachment)
                        }
                    },
                    onSaveKey = onSaveConversationKey,
                    onCopyKey = onCopyConversationKey,
                    onMarkRead = vm?.let { model -> { model.markActiveConversationRead() } },
                )
            }
        } else if (routeId == null) {
            screenState.SaveableStateProvider("chats") {
                ChatListScreen(
                    state = state, onOpenConversation = openChat, onProfileClick = showProfile, onQrClick = showCode,
                    modifier = Modifier.navigationInteraction(foreground).imePadding(),
                    onCreateRoom = { clearInputFocus(); roomSetup = true },
                    onClearChat = onClearChat,
                    onSettingsClick = vm?.let { { clearInputFocus(); dialogId = SETTINGS_ROUTE } },
                    interactive = foreground,
                )
            }
        }
    }

    if (showContact) {
        LaunchedEffect(Unit) { contactCode = onIssueContact() }
        val closeContact = { showContact = false; contactCode = "" }
        ContactQrSheet(
            code = contactCode, onRefresh = { contactCode = onIssueContact() },
            onDismiss = closeContact,
            onAccept = { scanned -> onAcceptContact(scanned)?.let { id -> closeContact(); openChat(id); true } ?: false },
            onRepair = { scanned -> onRepairContact(scanned)?.let { id -> closeContact(); openChat(id); true } ?: false },
            onJoinRoom = { name, key -> onJoinRoom(name, key)?.let { closeContact(); openChat(it); true } ?: false },
        )
    }
    state.qrRepairPeer?.let { peer ->
        val name = state.knownPeers.firstOrNull { it.publicKeyHex == peer }?.displayName.orEmpty()
        AlertDialog(onDismissRequest = { onResolveRepair(peer, false) }, title = { Text("Заменить ключ диалога?") },
            text = { Text("${name.ifBlank { "Собеседник" }} (${peer.take(12)}…) принял ваше QR-приглашение. Сохранён другой ключ. Замените его только если вы договорились заново связать этот диалог.") },
            confirmButton = { TextButton(onClick = { onResolveRepair(peer, true) }) { Text("Заменить ключ") } },
            dismissButton = { TextButton(onClick = { onResolveRepair(peer, false) }) { Text("Оставить прежний") } })
    }
    if (showPeers && visibleDialogId == "general") {
        PeerSheet(
            peers = state.onlinePeers.filterNot { it.isSelf },
            onDismiss = { showPeers = false },
            onWritePrivate = openChat,
            latencies = state.peerLatencies,
            overlayLinks = state.transports.firstOrNull { it.name == "YGG" }?.peers ?: 0,
        )
    }
    if (roomSetup) RoomSetupDialog(
        onDismiss = { roomSetup = false },
        onCreate = { name -> onCreateRoom(name)?.let { roomSetup = false; openChat(it); roomQr = it; true } ?: false },
        onJoin = { name, code -> onJoinRoom(name, code)?.let { roomSetup = false; openChat(it); true } ?: false },
        onScan = { roomSetup = false; roomQr = "" },
    )
    roomSettings?.takeIf { it == dialogId }?.let { id ->
        RoomSettingsDialog(
            onDismiss = { roomSettings = null }, onShare = { onShareRoom(id) }, onCopy = { onCopyRoom(id) },
            onLeave = { onLeaveRoom(id).also { success -> if (success) { roomSettings = null; closeChat() } } },
            onQr = { roomSettings = null; roomQr = id },
            room = vm?.let { state.conversations.firstOrNull { it.id == id } },
            onSaveMetadata = { name, avatar -> vm?.updateRoomMetadata(id, name, avatar) == true },
        )
    }
    roomQr?.let { id ->
        val code = if (id.isEmpty()) "" else onRoomCode(id).orEmpty()
        ContactQrSheet(code, onDismiss = { roomQr = null }, onRefresh = {}, onAccept = { false }, roomMode = true,
            startScanning = code.isEmpty(), onJoinRoom = { name, scanned ->
                onJoinRoom(name, scanned)?.let { roomQr = null; openChat(it); true } ?: false
            })
    }
    if (profilePhotoError) AlertDialog(
        onDismissRequest = { profilePhotoError = false },
        title = { Text("Фото профиля не открыто") },
        text = { Text("Файл повреждён, слишком большой или не прошёл проверку JPEG/PNG.") },
        confirmButton = { TextButton(onClick = { profilePhotoError = false }) { Text("Понятно") } },
    )
    if (state.attachmentNotice.isNotBlank()) AlertDialog(
        onDismissRequest = onDismissAttachmentNotice,
        title = { Text("Вложение не отправлено") }, text = { Text(state.attachmentNotice) },
        confirmButton = { TextButton(onClick = onDismissAttachmentNotice) { Text("Понятно") } },
    )

    viewerAttachment?.let { original ->
        val attachment = remember(state.messages, original) {
            state.messages.firstNotNullOfOrNull { it.attachment?.takeIf { part -> part.id == original.id } } ?: original
        }
        if (!attachment.previewDisabled) AttachmentViewer(
            attachment = attachment,
            onDismiss = { viewerAttachment = null },
            onOpenExternal = { onOpenAttachment(attachment) },
        ) else SideEffect { viewerAttachment = null }
    }
}

private fun String?.isConversationRoute(): Boolean =
    !isNullOrBlank() && this != PROFILE_ROUTE && this != SETTINGS_ROUTE && this != ACCOUNT_TRANSFER_ROUTE

private fun String?.isSecondaryRoute(): Boolean =
    this == PROFILE_ROUTE || this == SETTINGS_ROUTE || this == ACCOUNT_TRANSFER_ROUTE

private fun String?.routeDepth(): Int = when (this) {
    null -> 0
    ACCOUNT_TRANSFER_ROUTE -> 2
    else -> 1
}

// На выходе ViewModel уже может переключить историю на general. Уходящий экран оставляем
// с последним кадром этого диалога, а не показываем пустой чат посреди анимации.
private class DialogSnapshot(var state: ChatUiState)

private fun ChatUiState.forDialog(id: String): ChatUiState =
    if (activeConversationId == id) this else copy(messages = messages.filter { it.conversationId == id })

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun ProfilePage(onBack: () -> Unit, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text("Профиль", style = MaterialTheme.typography.titleLarge) },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Назад к чатам") } },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
        )
        HorizontalDivider(color = ZdtPalette.Divider)
        Box(Modifier.fillMaxSize().weight(1f)) { content() }
    }
}

/** Аватар компактируется до 256 px и кодируется в base64 для PROFILE-кадра. */
private fun encodeAvatar(context: Context, uri: Uri): String? = runCatching {
    val data = context.contentResolver.openInputStream(uri)?.use { stream ->
        val buffer = ByteArray(16_384)
        val output = ByteArrayOutputStream()
        while (true) {
            val count = stream.read(buffer)
            if (count < 0) break
            if (output.size() + count > MediaGuard.MAX_BYTES) return@runCatching null
            output.write(buffer, 0, count)
        }
        output.toByteArray()
    } ?: return@runCatching null
    val bounds = MediaGuard.inspect(data)?.takeIf { it.kind == AttachmentKind.IMAGE } ?: return@runCatching null
    var sample = 1
    while (max(bounds.width, bounds.height) / sample > 512) sample *= 2
    run {
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        val original = BitmapFactory.decodeByteArray(data, 0, data.size, options) ?: return@runCatching null
        val side = max(original.width, original.height)
        val bitmap = if (side > 256) {
            val ratio = 256f / side.toFloat()
            Bitmap.createScaledBitmap(
                original,
                (original.width * ratio).toInt().coerceAtLeast(1),
                (original.height * ratio).toInt().coerceAtLeast(1),
                true,
            )
        } else original
        try { encodeCompactAvatar(bitmap).takeIf { it.isNotBlank() } }
        finally { if (bitmap !== original) bitmap.recycle(); original.recycle() }
    }
}.getOrNull()

internal fun encodeCompactAvatar(bitmap: Bitmap): String {
    fun encode(image: Bitmap): String {
        val output = ByteArrayOutputStream()
        for (quality in listOf(82, 72, 62, 48, 34)) {
            output.reset()
            if (image.compress(Bitmap.CompressFormat.JPEG, quality, output) && output.size() * 4 / 3 + 3 <= com.zdtd.chat.core.AutoConfig.PROFILE_WIRE_AVATAR) {
                return Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP)
            }
        }
        return ""
    }
    val side = max(bitmap.width, bitmap.height)
    val preview = if (side > 256) Bitmap.createScaledBitmap(bitmap, (bitmap.width * (256f / side)).toInt().coerceAtLeast(1),
        (bitmap.height * (256f / side)).toInt().coerceAtLeast(1), true) else bitmap
    return try { encode(preview) } finally { if (preview !== bitmap) preview.recycle() }
}
