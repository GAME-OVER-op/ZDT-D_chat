package com.zdtd.chat.core

import kotlinx.coroutines.flow.Flow

/** Роль участника общего чата. Назначается автоматически, без настроек. */
enum class ChatRole(val label: String) {
    PEER("PEER"),
    NODE("NODE"),
    ADMIN("ADMIN")
}

/** Вид вложения: картинка отображается в чате, остальное — файлом. */
enum class AttachmentKind { IMAGE, VIDEO, FILE }

/** Передаваемое вложение и прогресс: записанные части для входящих, принятые транспортом для исходящих. */
data class ChatAttachment(
    val id: String,
    val name: String,
    val mime: String,
    val sizeBytes: Long,
    val chunksTotal: Int,
    val chunksReceived: Int = 0,
    val localPath: String = "",
    val kind: AttachmentKind = AttachmentKind.FILE,
    val warning: String = "",
    /** Empty for legacy attachments; V2 delivery receipts must name this digest. */
    val sha256: String = "",
) {
    /** Large images/videos are offered as files, never handed to an inline decoder. */
    val previewDisabled: Boolean
        get() = sizeBytes > MediaGuard.MAX_BYTES && MediaGuard.declaredKind(mime, name) != AttachmentKind.FILE
}

/** Реакция на сообщение: один emoji от одного автора. */
data class ChatReaction(val emoji: String, val authorKeyHex: String)

/** Участник сообщества, о котором приложение знает из полученных кадров. */
data class ChatPeer(
    val publicKeyHex: String,
    val cryptoId: String,
    val role: ChatRole,
    val lastSeenAtMs: Long,
    val transport: String,
    val isSelf: Boolean = false,
    val displayName: String = "",
    val statusText: String = "",
    val avatarBase64: String = "",
    val profileVersion: Long = 0L
)

/** Сообщение общего чата. */
data class ChatMessage(
    val id: String,
    val authorKeyHex: String,
    val authorCryptoId: String,
    val authorRole: ChatRole,
    val text: String,
    val timestampMs: Long,
    val outgoing: Boolean,
    val delivery: String = "SENT",
    val attachment: ChatAttachment? = null,
    val reactions: List<ChatReaction> = emptyList(),
    val replyToId: String = "",
    /** Исходный подписанный wire-кадр, которым сообщение получено или создано. */
    val wire: String = "",
    /** "general" или hex публичного ключа собеседника для личного чата. */
    val conversationId: String = "general",
    val revisionAt: Long = 0L,
    val revisionWire: String = "",
    val deleted: Boolean = false,
)

/** Вид чата: общий или личный между двумя участниками. */
enum class ChatType { GENERAL, PRIVATE, ROOM }

/** Сводка по беседе для списка чатов. */
data class ChatConversation(
    val id: String,
    val type: ChatType,
    val peerKeyHex: String = "",
    val displayName: String = "",
    val cryptoId: String = "",
    val lastText: String = "",
    val lastTs: Long = 0L,
    val unread: Int = 0,
    val avatarBase64: String = "",
    val security: ConversationSecurity = ConversationSecurity.NO_KEY
) {
    val encrypted: Boolean get() = security == ConversationSecurity.VERIFIED
}

/** Запечатанный кадр протокола: подпись подтверждает автора, room — границу сообщества. */
data class ChatFrame(
    val type: String,
    val room: String,
    val id: String,
    val fromKeyHex: String,
    val toKeyHex: String = "",
    val text: String,
    val timestampMs: Long,
    val signature: String
)

/** Кадр вместе с транспортом, через который он пришёл. */
data class IncomingFrame(val frame: ChatFrame, val transport: String)

/** Состояние одного транспорта (только для диагностики, не для настроек). */
data class TransportStatus(
    val name: String,
    val available: Boolean,
    val detail: String,
    val peers: Int = 0,
    val probing: Boolean = false,
    val latencyMs: Int? = null,
)

data class PeerLatency(val millis: Long, val transport: String)

interface ChatTransport {
    val name: String
    val incoming: Flow<IncomingFrame>
    val status: Flow<TransportStatus>
    suspend fun start()
    fun stop()
    /** Отправить кадр всем известным участникам; true — хотя бы одна отправка принята сокетом. */
    suspend fun send(frame: ChatFrame): Boolean
}

/** Signed HELLO announces the node key, not an IP address; native routing finds the path. */
interface OverlayDiscovery {
    fun localNodeKey(): String?
    fun learnNode(author: String, node: String, seenAt: Long)
}
