package com.zdtd.chat.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Key
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Badge
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.zdtd.chat.ChatUiState
import com.zdtd.chat.core.ChatConversation
import com.zdtd.chat.core.ConversationSecurity
import com.zdtd.chat.ui.theme.ZdtPalette

private fun ChatConversation.isPrivate(): Boolean = type.toString() == "PRIVATE"

/** Общий чат — канал по умолчанию. */
private const val GENERAL_CONVERSATION_ID = "general"

/**
 * Нижняя шторка со списком диалогов: общий чат и личные чаты.
 * Для личного чата доступен диалог ключа шифрования.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConversationsSheet(
    state: ChatUiState,
    onDismiss: () -> Unit,
    onConversationClick: (String) -> Unit,
    onSaveKey: (peerKeyHex: String, keyBase64: String) -> Boolean,
    onCopyKey: (peerKeyHex: String) -> Boolean,
    modifier: Modifier = Modifier,
) {
    var keyTarget by remember { mutableStateOf<ChatConversation?>(null) }
    var keyInput by rememberSaveable { mutableStateOf("") }
    var keyError by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = ZdtPalette.Surface,
    ) {
        ConversationsContent(
            state = state,
            modifier = modifier,
            onConversationClick = { id ->
                onConversationClick(id)
                onDismiss()
            },
            onKeyClick = { conversation ->
                keyTarget = conversation
                keyInput = ""
                keyError = false
            },
        )
    }

    val target = keyTarget
    if (target != null) {
        ConversationKeyDialog(
            conversation = target,
            keyBase64 = keyInput,
            onKeyChange = { keyInput = it },
            error = keyError,
            onSave = { key ->
                if (onSaveKey(target.peerKeyHex, key.trim())) {
                    keyTarget = null
                } else {
                    keyError = true
                }
            },
            onCopy = { onCopyKey(target.peerKeyHex) },
            onDismiss = { keyTarget = null },
        )
    }
}

/** Полноэкранный вариант списка диалогов, если понадобится отдельная вкладка. */
@Composable
fun ConversationsScreen(
    state: ChatUiState,
    onConversationClick: (String) -> Unit,
    onSaveKey: (peerKeyHex: String, keyBase64: String) -> Boolean,
    onCopyKey: (peerKeyHex: String) -> Boolean,
    modifier: Modifier = Modifier,
) {
    var keyTarget by remember { mutableStateOf<ChatConversation?>(null) }
    var keyInput by rememberSaveable { mutableStateOf("") }
    var keyError by remember { mutableStateOf(false) }

    ConversationsContent(
        state = state,
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(16.dp),
        onConversationClick = onConversationClick,
        onKeyClick = { conversation ->
            keyTarget = conversation
            keyInput = ""
            keyError = false
        },
    )

    val target = keyTarget
    if (target != null) {
        ConversationKeyDialog(
            conversation = target,
            keyBase64 = keyInput,
            onKeyChange = { keyInput = it },
            error = keyError,
            onSave = { key ->
                if (onSaveKey(target.peerKeyHex, key.trim())) {
                    keyTarget = null
                } else {
                    keyError = true
                }
            },
            onCopy = { onCopyKey(target.peerKeyHex) },
            onDismiss = { keyTarget = null },
        )
    }
}

@Composable
private fun ConversationsContent(
    state: ChatUiState,
    onConversationClick: (String) -> Unit,
    onKeyClick: (ChatConversation) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 20.dp)) {
        FilledTonalButton(
            onClick = { onConversationClick(GENERAL_CONVERSATION_ID) },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Общий чат")
        }
        Spacer(Modifier.height(12.dp))
        Text(
            text = "Личные чаты",
            style = MaterialTheme.typography.titleMedium,
            color = ZdtPalette.TextPrimary,
        )
        Spacer(Modifier.height(8.dp))

        val privateChats = state.conversations.filter { it.isPrivate() }
        LazyColumn(
            modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(privateChats, key = { it.id }) { conversation ->
                ConversationRow(
                    conversation = conversation,
                    status = state.knownPeers.firstOrNull { it.publicKeyHex == conversation.peerKeyHex }?.statusText.orEmpty(),
                    onClick = { onConversationClick(conversation.id) },
                    onKeyClick = { onKeyClick(conversation) },
                )
            }
            if (privateChats.isEmpty()) {
                item {
                    Text(
                        text = "Личных чатов пока нет. Начните переписку с пиром из списка онлайн-пиров.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = ZdtPalette.TextMuted,
                        modifier = Modifier.padding(vertical = 12.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun ConversationRow(
    conversation: ChatConversation,
    status: String,
    onClick: () -> Unit,
    onKeyClick: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth().bubbleAppearOnce(conversation.id),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = ZdtPalette.SurfaceAlt,
            contentColor = ZdtPalette.TextPrimary,
        ),
        border = BorderStroke(1.dp, ZdtPalette.Border),
        onClick = onClick,
    ) {
        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box {
                Avatar(
                    base64 = conversation.avatarBase64,
                    name = conversation.displayName.ifEmpty { conversation.cryptoId },
                    accent = ZdtPalette.BrandBlue,
                    size = 44.dp,
                )
                if (conversation.unread > 0) {
                    Badge(
                        modifier = Modifier.align(Alignment.TopEnd),
                        containerColor = ZdtPalette.BrandRed,
                    ) {
                        Text(conversation.unread.toString())
                    }
                }
            }
            Spacer(Modifier.size(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = conversation.displayName.ifEmpty { cryptoLabel(conversation.cryptoId) },
                    style = MaterialTheme.typography.titleSmall,
                    color = ZdtPalette.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = cryptoLabel(conversation.cryptoId),
                    style = MaterialTheme.typography.labelSmall.copy(color = ZdtPalette.TextMuted),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (status.isNotBlank()) {
                    Text(
                        text = status,
                        style = MaterialTheme.typography.bodySmall,
                        color = ZdtPalette.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = if (conversation.lastText.isEmpty()) {
                        "Сообщений пока нет"
                    } else {
                        "${formatTime(conversation.lastTs)} ${conversation.lastText}".trim()
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = ZdtPalette.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (conversation.encrypted) {
                    Text(
                        text = "🔒 E2E",
                        style = MaterialTheme.typography.labelSmall,
                        color = ZdtPalette.Green,
                    )
                } else {
                    Text(
                        text = "Без шифрования",
                        style = MaterialTheme.typography.labelSmall,
                        color = ZdtPalette.BrandRed,
                    )
                }
            }
            TextButton(onClick = onKeyClick, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("Ключ шифрования")
            }
        }
    }
}

/** Диалог ввода ключа шифрования для личного чата. */
@Composable
fun ConversationKeyDialog(
    conversation: ChatConversation,
    keyBase64: String,
    error: Boolean = false,
    onKeyChange: (String) -> Unit,
    onSave: (String) -> Unit,
    onCopy: () -> Boolean,
    onDismiss: () -> Unit,
) {
    var copied by remember { mutableStateOf<Boolean?>(null) }
    val colors = MaterialTheme.colorScheme
    val accent = if (conversation.encrypted) ZdtPalette.Green else colors.secondary
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Ключ шифрования") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Filled.Key, null, modifier = Modifier.size(18.dp), tint = accent)
                    Text(conversation.security.title(), style = MaterialTheme.typography.labelLarge, color = accent)
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "Передайте ключ ${conversation.displayName.ifEmpty { cryptoLabel(conversation.cryptoId) }} по другому защищённому каналу. " +
                        "Для проверки на двух устройствах должен быть один и тот же ключ.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = ZdtPalette.TextSecondary,
                )
                Spacer(Modifier.size(12.dp))
                OutlinedTextField(
                    value = keyBase64,
                    onValueChange = onKeyChange,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Ключ (base64)") },
                    singleLine = true,
                    shape = MaterialTheme.shapes.small,
                    isError = error,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = ZdtPalette.TextPrimary,
                        unfocusedTextColor = ZdtPalette.TextPrimary,
                        cursorColor = accent,
                        focusedBorderColor = accent,
                        unfocusedBorderColor = ZdtPalette.Border,
                        focusedContainerColor = ZdtPalette.SurfaceAlt,
                        unfocusedContainerColor = ZdtPalette.SurfaceAlt,
                    ),
                )
                if (error) {
                    Text(
                        text = "Ключ не принят. Проверьте строку целиком и доступность хранилища.",
                        style = MaterialTheme.typography.labelSmall,
                        color = ZdtPalette.BrandRed,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
                TextButton(onClick = { copied = onCopy() }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text("Скопировать мой ключ")
                }
                copied?.let { ok ->
                    Text(if (ok) "Ключ скопирован в буфер обмена" else "Не удалось скопировать ключ",
                        style = MaterialTheme.typography.labelMedium, color = if (ok) ZdtPalette.Green else ZdtPalette.BrandRed)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(keyBase64) }, enabled = keyBase64.isNotBlank()) {
                Text("Сохранить")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Отмена") }
        },
    )
}

/** Сплошная полоса под шапкой: ожидание подтверждения отличается от ошибки или отсутствия ключа. */
@Composable
fun EncryptionWarningBanner(
    modifier: Modifier = Modifier,
    security: ConversationSecurity = ConversationSecurity.NO_KEY,
    onKeyClick: (() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val waiting = security == ConversationSecurity.WAITING
    val safe = security == ConversationSecurity.VERIFIED
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = if (waiting || safe) colors.secondaryContainer else colors.errorContainer,
        contentColor = if (waiting || safe) colors.onSecondaryContainer else colors.onErrorContainer,
    ) {
        Row(
            Modifier.fillMaxWidth().then(if (onKeyClick == null) Modifier else Modifier.clickable(
                onClickLabel = "Настроить ключ", onClick = onKeyClick)).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = if (safe) Icons.Filled.Lock else if (waiting) Icons.Filled.Key else Icons.Filled.LockOpen,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.size(10.dp))
            Column(Modifier.weight(1f)) {
                Text(if (security == ConversationSecurity.NO_KEY) "Шифрования нет" else security.title(), style = MaterialTheme.typography.labelLarge)
                val hint = when (security) {
                    ConversationSecurity.NO_KEY -> "Другие участники сети могут прочитать эту переписку."
                    ConversationSecurity.PEER_NO_KEY -> "Попросите собеседника импортировать ваш ключ. Отправка приостановлена."
                    ConversationSecurity.MISMATCH -> "Импортируйте одинаковый ключ на обоих устройствах. Отправка приостановлена."
                    ConversationSecurity.LOCAL_KEY_ERROR -> "Не удалось прочитать сохранённый ключ. Импортируйте его заново."
                    ConversationSecurity.WAITING -> "Текст можно оставить в очереди. Он уйдёт только после подтверждения ключа собеседником."
                    ConversationSecurity.VERIFIED -> "Подтверждено собеседником."
                }
                Text(hint, style = MaterialTheme.typography.bodySmall)
                if (onKeyClick != null) Text("Настроить ключ", style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(top = 3.dp))
            }
        }
    }
}

internal fun ConversationSecurity.title(): String = when (this) {
    ConversationSecurity.NO_KEY -> "Без шифрования"
    ConversationSecurity.WAITING -> "Ожидаем подтверждения ключа"
    ConversationSecurity.PEER_NO_KEY -> "У собеседника нет ключа"
    ConversationSecurity.MISMATCH -> "Ключи не совпадают"
    ConversationSecurity.LOCAL_KEY_ERROR -> "Ключ на устройстве не читается"
    ConversationSecurity.VERIFIED -> "Сквозное шифрование"
}

/** Зелёный бейдж активного E2E под заголовком личного чата. */
@Composable
fun EncryptionBadge(modifier: Modifier = Modifier) {
    AssistChip(
        onClick = {},
        modifier = modifier,
        label = { Text("🔒 E2E", style = MaterialTheme.typography.labelSmall) },
        leadingIcon = {
            Icon(Icons.Filled.Lock, contentDescription = null, modifier = Modifier.size(14.dp))
        },
        colors = AssistChipDefaults.assistChipColors(
            containerColor = ZdtPalette.Green.copy(alpha = 0.12f),
            labelColor = ZdtPalette.Green,
            leadingIconContentColor = ZdtPalette.Green,
        ),
    )
}
