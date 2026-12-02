package com.zdtd.chat

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.PersistableBundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.Composable
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.zdtd.chat.core.ChatAttachment
import com.zdtd.chat.service.ChatNotifications
import com.zdtd.chat.service.ChatSettings
import com.zdtd.chat.service.ChatThemeMode
import com.zdtd.chat.store.AccountIdentity
import com.zdtd.chat.ui.AccountOnboardingScreen
import com.zdtd.chat.ui.MaintainChatNetwork
import com.zdtd.chat.ui.MessengerApp
import com.zdtd.chat.ui.rememberCallEntry
import com.zdtd.chat.ui.theme.ZDTChatTheme
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private var incomingChat by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        readNotificationIntent(intent)

        val app = application as ZdtChatApp
        setContent {
            val prefs by remember(app) { ChatSettings(app).state }.collectAsStateWithLifecycle()
            val dark = when (prefs.theme) {
                ChatThemeMode.SYSTEM -> isSystemInDarkTheme()
                ChatThemeMode.LIGHT -> false
                ChatThemeMode.DARK -> true
            }
            LaunchedEffect(dark) {
                val transparent = android.graphics.Color.TRANSPARENT
                val status = if (dark) SystemBarStyle.dark(transparent) else SystemBarStyle.light(transparent, transparent)
                val darkScrim = 0xCC10171E.toInt()
                val navigation = if (dark) SystemBarStyle.dark(darkScrim) else SystemBarStyle.light(0xE6F0F4F7.toInt(), darkScrim)
                enableEdgeToEdge(statusBarStyle = status, navigationBarStyle = navigation)
            }
            var identityReady by remember(app) { mutableStateOf<Boolean?>(null) }
            LaunchedEffect(app) {
                identityReady = withContext(Dispatchers.IO) { AccountIdentity(app).exists() }
            }
            ZDTChatTheme(mode = prefs.theme) {
                if (identityReady == null) {
                    ChatStartupPane()
                    return@ZDTChatTheme
                }
                if (identityReady == false) {
                    AccountOnboardingScreen(onReady = { identityReady = true })
                    return@ZDTChatTheme
                }
                val vm: ChatViewModel = viewModel(
                    viewModelStoreOwner = app,
                    factory = remember(app) { viewModelFactory { initializer { ChatViewModel(app, deferStartup = true) } } },
                )
                val startup by vm.startup.collectAsStateWithLifecycle()
                if (startup != ChatStartup.READY) {
                    ChatStartupPane(onRetry = if (startup == ChatStartup.FAILED) ({
                        ZdtChatApp.clearChatRuntime(this@MainActivity)
                        recreate()
                    }) else null)
                    return@ZDTChatTheme
                }
                val state by vm.uiState.collectAsStateWithLifecycle()
                val conversationId = state.activeConversationId
                val context = LocalContext.current
                var externalAttachment by remember { mutableStateOf<ChatAttachment?>(null) }
                var requestedConversation by remember(vm) { mutableStateOf<String?>(null) }
                LaunchedEffect(incomingChat, vm) {
                    val id = incomingChat ?: return@LaunchedEffect
                    incomingChat = null
                    if (vm.openNotificationChat(id)) requestedConversation = id
                }

                MaintainChatNetwork(this@MainActivity, app, vm)

                val startCall = rememberCallEntry(vm)
                MessengerApp(
                    state = state,
                    vm = vm,
                    conversationId = conversationId,
                    requestedConversationId = requestedConversation,
                    onConversationRequestHandled = { requestedConversation = null },
                    onSendText = { vm.sendText(it) },
                    onSendPrivate = { peerKey, text -> vm.sendPrivateText(peerKey, text) },
                    onSendReply = vm::sendReply,
                    onSendRecordedVoice = vm::sendVoiceNote,
                    onSendImage = { vm.sendImage(it, conversationId) },
                    onSendVideo = { vm.sendVideo(it, conversationId) },
                    onSendFile = { vm.sendFile(it, conversationId) },
                    onReact = { messageId, emoji -> vm.react(messageId, emoji) },
                    onSaveProfile = { name, status, avatar -> vm.updateProfile(name, status, avatar) },
                    onOpenConversation = { vm.openConversation(it) },
                    onCloseConversation = { vm.closeConversation() },
                    onSaveConversationKey = { peer, key -> vm.setConversationKey(peer, key) },
                    onCopyConversationKey = { peer -> copyKey(context, vm.shareConversationKey(peer)) },
                    onIssueContact = vm::issueContactCode,
                    onAcceptContact = vm::acceptContactCode,
                    onRepairContact = vm::repairContactCode,
                    onResolveRepair = vm::resolveContactRepair,
                    onDismissAttachmentNotice = vm::dismissAttachmentNotice,
                    onCreateRoom = vm::createRoom,
                    onRoomCode = vm::roomInvite,
                    onJoinRoom = vm::joinRoom,
                    onSendRoom = vm::sendRoomText,
                    onShareRoom = { id -> shareRoomKey(context, vm.roomInvite(id)) },
                    onCopyRoom = { id -> copyKey(context, vm.roomInvite(id)) },
                    onLeaveRoom = vm::leaveRoom,
                    onStartCall = startCall,
                    onChangeMessage = vm::changeOwnMessage,
                    onRemoveMessageHere = vm::removeMessageHere,
                    onClearChat = vm::clearChat,
                    onOpenAttachment = { attachment ->
                        if (attachment.localPath.isNotBlank() && attachment.warning.isBlank()) {
                            if (attachment.previewDisabled) externalAttachment = attachment
                            else openExternalAttachment(context, attachment)
                        }
                    },
                )
                externalAttachment?.let { attachment ->
                    AlertDialog(
                        onDismissRequest = { externalAttachment = null },
                        title = { Text("Открыть большой файл?") },
                        text = { Text("Чат проверил целостность, но не проверял формат этого файла. Открывайте его только если доверяете отправителю.") },
                        confirmButton = { TextButton(onClick = {
                            externalAttachment = null
                            openExternalAttachment(context, attachment)
                        }) { Text("Открыть") } },
                        dismissButton = { TextButton(onClick = { externalAttachment = null }) { Text("Отмена") } },
                    )
                }
            }
        }
    }

    private fun openExternalAttachment(context: Context, attachment: ChatAttachment) {
        runCatching {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", File(attachment.localPath))
            ContextCompat.startActivity(context, Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, attachment.mime.ifBlank { "*/*" })
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        readNotificationIntent(intent)
    }

    private fun readNotificationIntent(intent: Intent?) {
        if (intent?.action == ChatNotifications.OPEN_CONVERSATION) {
            incomingChat = intent.getStringExtra(ChatNotifications.EXTRA_CHAT)?.takeIf { it.length <= 80 }
            intent.removeExtra(ChatNotifications.EXTRA_CHAT)
        }
    }

    private fun copyKey(context: Context, key: String?): Boolean = runCatching {
        if (key == null) return false
        val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return false
        val clip = ClipData.newPlainText("Ключ чата ZDT", key)
        clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
        clipboard.setPrimaryClip(clip)
        true
    }.getOrDefault(false)

    private fun shareRoomKey(context: Context, key: String?): Boolean = runCatching {
        if (key == null) return false
        context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, key)
        }, "Поделиться ключом закрытого чата"))
        true
    }.getOrDefault(false)
}

@Composable
private fun ChatStartupPane(onRetry: (() -> Unit)? = null) {
    Surface {
        Column(Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically)) {
            if (onRetry == null) {
                CircularProgressIndicator()
                Text("Загрузка чатов…")
            } else {
                Text("Не удалось загрузить чаты. Попробуйте ещё раз.", textAlign = TextAlign.Center)
                Button(onClick = onRetry) { Text("Повторить") }
            }
        }
    }
}
