package com.zdtd.chat.core

import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

enum class ConversationSecurity {
    NO_KEY, WAITING, PEER_NO_KEY, MISMATCH, LOCAL_KEY_ERROR, VERIFIED;

    val canSend: Boolean get() = this == NO_KEY || this == VERIFIED
}

/** Volatile proof of possession. Call under the owner's lock; never persist a verified flag. */
internal class ConversationKeySync(private val key: ByteArray) {
    private var nonce: String? = null
    private var requestedAt = 0L
    private var lastPoll: Long? = null
    private var result = ConversationSecurity.WAITING
    private var answeredAt = 0L

    fun status(now: Long): ConversationSecurity =
        if (now - answeredAt >= PROOF_TTL_MS) ConversationSecurity.WAITING else result

    // A socket/route change says nothing about the peer's key; keep the proof but probe now.
    fun routeChanged() { lastPoll = null }

    /** An already-started transfer may finish after a missed poll, but not after a negative proof. */
    fun allowsContinuation(): Boolean = result == ConversationSecurity.VERIFIED

    fun needsAlternateRoute(now: Long): Boolean = status(now) == ConversationSecurity.WAITING ||
        (result == ConversationSecurity.VERIFIED && now - answeredAt >= PROOF_TTL_MS / 2)

    fun poll(now: Long, eager: Boolean = false): String? {
        val spacing = if (eager && (result == ConversationSecurity.PEER_NO_KEY || result == ConversationSecurity.MISMATCH)) 1_000L else RETRY_MS
        if (lastPoll?.let { now - it < spacing } == true) return null
        // Re-send the live challenge. A slow but valid reply to the first transmission
        // must not be rejected just because a different transport needed a retry.
        nonce?.takeIf { now - requestedAt in 0 until REPLY_TTL_MS }?.let { lastPoll = now; return it }
        return ChatProtocol.newId().also {
            nonce = it
            requestedAt = now
            lastPoll = now
        }
    }

    fun accept(now: Long, token: String, proof: String, room: String, self: String, peer: String): Boolean {
        if (nonce != token || now - requestedAt !in 0 until REPLY_TTL_MS) return false
        if (proof != NO_KEY && !isHex(proof, 64)) return false
        nonce = null
        answeredAt = now
        result = when {
            proof == NO_KEY -> ConversationSecurity.PEER_NO_KEY
            MessageDigest.isEqual(proof.toByteArray(Charsets.US_ASCII), makeProof(key, room, token, self, peer).toByteArray(Charsets.US_ASCII)) -> ConversationSecurity.VERIFIED
            else -> ConversationSecurity.MISMATCH
        }
        return true
    }

    companion object {
        const val QUERY = "KEY_QUERY"
        const val REPLY = "KEY_REPLY"
        const val NO_KEY = "no-key"
        internal const val RETRY_MS = 15_000L
        internal const val REPLY_TTL_MS = 30_000L
        internal const val PROOF_TTL_MS = 90_000L

        fun validNonce(value: String): Boolean = isHex(value, 32)

        fun makeProof(key: ByteArray, room: String, token: String, requester: String, responder: String): String {
            val payload = FieldCodec.encode(listOf("ZDTChat:key-proof:v1", room, token, requester, responder))
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(key, "HmacSHA256"))
            return mac.doFinal(payload.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        }

        private fun isHex(value: String, size: Int): Boolean =
            value.length == size && value.all { it in '0'..'9' || it in 'a'..'f' }
    }
}
