package com.zdtd.chat.core

/** The reference is inside the same encrypted and signed envelope as the reply text. */
internal data class ReplyPayload(val text: String, val target: String = "") {
    fun encode(author: String): String = FieldCodec.encode(listOf(author, target, text))

    companion object {
        const val TYPE = "MSG_REPLY"

        fun validTarget(id: String): Boolean = id.length in 1..128 && id.none { it.isWhitespace() || it.isISOControl() }

        fun decode(opened: String, author: String): ReplyPayload? {
            val (claimedAuthor, target, text) = FieldCodec.decode(opened, 3) ?: return null
            if (!claimedAuthor.equals(author, ignoreCase = true) || !validTarget(target) ||
                text.isBlank() || text.length > AutoConfig.MAX_MESSAGE_CHARS) return null
            return ReplyPayload(text, target)
        }
    }
}

/** Outgoing files are keyed by wire nonce locally; recipients scope it to the sender and destination. */
internal fun ChatMessage.replyReference(): String {
    if (!outgoing || attachment == null || id != "file-${attachment.id}" ||
        !ConversationKeySync.validNonce(attachment.id)) return id
    val recipient = conversationId.takeUnless { it == "general" }.orEmpty()
    return "file-" + AutoConfig.sha256Hex("attachment:${authorKeyHex.lowercase()}:${recipient.lowercase()}:${attachment.id}").take(32)
}

internal fun isTextFrame(type: String): Boolean = type == "MSG" || type == ReplyPayload.TYPE
