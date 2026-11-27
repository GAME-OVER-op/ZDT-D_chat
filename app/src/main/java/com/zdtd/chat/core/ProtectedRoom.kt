package com.zdtd.chat.core

import java.util.Base64

/** Separate from 1:1 keys; knowledge of the invite admits a member, no public metadata is sent. */
internal class ProtectedRoom private constructor(val name: String, private val key: ByteArray) {
    val id: String = "room-" + AutoConfig.sha256Hex("zdt-private-room:v1:" + Base64.getEncoder().encodeToString(key))

    fun invite(): String = ConversationCipher.exportKey(key).replaceFirst("ZDTC1-", INVITE_PREFIX)

    fun callControlKey(): ByteArray = subkey("zdt-room-call-control-v1")

    fun mutationKey(): ByteArray = subkey("zdt-room-mutation-v1")

    private fun subkey(domain: String): ByteArray = javax.crypto.Mac.getInstance("HmacSHA256").run {
        init(javax.crypto.spec.SecretKeySpec(key, "HmacSHA256"))
        doFinal(domain.toByteArray(Charsets.US_ASCII))
    }

    fun seal(author: String, text: String): String = FieldCodec.encode(listOf(id,
        ConversationCipher.seal(FieldCodec.encode(listOf("room-text-v1", id, author, text)), key)))

    fun open(author: String, ciphertext: String): String? {
        val body = ConversationCipher.open(ciphertext, key) ?: return null
        val fields = FieldCodec.decode(body, 4) ?: return null
        if (fields[0] != "room-text-v1" || fields[1] != id || fields[2] != author) return null
        return fields[3].takeIf { it.isNotBlank() && it.length <= AutoConfig.MAX_MESSAGE_CHARS }
    }

    companion object {
        const val INVITE_PREFIX = "ZDTROOM1-"
        fun create(name: String): ProtectedRoom = ProtectedRoom(normalize(name), ConversationCipher.generateKey())
        fun join(name: String, invite: String): ProtectedRoom? {
            val code = invite.trim()
            if (!code.startsWith(INVITE_PREFIX) || code.length > 128) return null
            val key = ConversationCipher.importKey(code.replaceFirst(INVITE_PREFIX, "ZDTC1-")) ?: return null
            return ProtectedRoom(normalize(name), key)
        }
        private fun normalize(name: String): String = name.trim().filterNot { it.isISOControl() }.take(48).ifBlank { "Закрытый чат" }
    }
}
