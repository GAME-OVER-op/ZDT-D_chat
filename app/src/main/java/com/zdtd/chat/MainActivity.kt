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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.zdtd.chat.ui.MaintainChatNetwork
import com.zdtd.chat.ui.MessengerApp
import com.zdtd.chat.ui.rememberCallEntry
import com.zdtd.chat.ui.theme.ZDTChatTheme
import java.io.File

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT))

        val app = application as ZdtChatApp
        setContent {
            ZDTChatTheme {
                val vm: ChatViewModel = viewModel(
                    viewModelStoreOwner = app,
                    factory = viewModelFactory { initializer { ChatViewModel(app) } },
                )
                val state by vm.uiState.collectAsState()
                val conversationId = state.activeConversationId
                val context = LocalContext.current

                MaintainChatNetwork(this@MainActivity, app, vm)

                val startCall = rememberCallEntry(vm)
                MessengerApp(
                    state = state,
                    conversationId = conversationId,
                    onSendText = { vm.sendText(it) },
                    onSendPrivate = { peerKey, text -> vm.sendPrivateText(peerKey, text) },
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
                        val path = attachment.localPath
                        if (path.isNotBlank() && attachment.warning.isBlank()) {
                            runCatching {
                                val file = File(path)
                                val uri: Uri = FileProvider.getUriForFile(
                                    context, "${context.packageName}.fileprovider", file
                                )
                                ContextCompat.startActivity(
                                    context,
                                    Intent(Intent.ACTION_VIEW)
                                        .setDataAndType(uri, attachment.mime.ifBlank { "*/*" })
                                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                                    null,
                                )
                            }
                        }
                    },
                )
            }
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
