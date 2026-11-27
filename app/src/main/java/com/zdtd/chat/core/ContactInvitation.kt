package com.zdtd.chat.core

import java.security.MessageDigest
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Signed, one-time contact invitation. The invitation secret never goes into a transport frame. */
internal class ContactInvitation(
    val owner: String, val name: String, val id: String, val expiry: Long, private val secret: ByteArray,
    val overlayNode: String?,
) {
    val issuedAt: Long get() = expiry - LIFETIME
    fun keyFor(recipient: String): ByteArray = hmac(secret, listOf("ZDTChat:contact-key:v1", AutoConfig.ROOM_ID, id, owner, recipient))

    fun acceptance(recipient: String): String = hmac(keyFor(recipient), listOf("ZDTChat:contact-accept:v1", id, owner, recipient))
        .joinToString("") { "%02x".format(it) }

    fun accepts(recipient: String, proof: String): Boolean = proof.length == 64 &&
        MessageDigest.isEqual(acceptance(recipient).toByteArray(Charsets.US_ASCII), proof.toByteArray(Charsets.US_ASCII))

    companion object {
        const val QR = "CONTACT_QR"
        const val ACCEPT = "CONTACT_OK"
        const val PREFIX = "zdtd-contact:"
        private const val LIFETIME = 10 * 60_000L

        fun issue(owner: String, name: String, seed: ByteArray, now: Long, overlayNode: String? = null): Pair<ContactInvitation, String> {
            val node = overlayNode?.takeIf(CommunityRoutes::nodeKey)
            val invite = ContactInvitation(owner, name.trim().take(40), ChatProtocol.newId(), now + LIFETIME, ConversationCipher.generateKey(), node)
            val fields = FieldCodec.encode(listOfNotNull(invite.name, invite.expiry.toString(), Base64.getUrlEncoder().withoutPadding().encodeToString(invite.secret), node))
            val signed = ChatProtocol.sign(ChatFrame(QR, AutoConfig.ROOM_ID, invite.id, owner, "", fields, now, ""), seed)
            val code = Base64.getUrlEncoder().withoutPadding().encodeToString(ChatProtocol.encode(signed).toByteArray(Charsets.UTF_8))
            return invite to "$PREFIX$code"
        }

        fun parse(code: String, now: Long): ContactInvitation? = runCatching {
            if (code.length > 2_200 || !code.startsWith(PREFIX)) return null
            val wire = String(Base64.getUrlDecoder().decode(code.removePrefix(PREFIX)), Charsets.UTF_8)
            val frame = ChatProtocol.decode(wire, AutoConfig.ROOM_ID) ?: return null
            if (frame.type != QR || frame.toKeyHex.isNotEmpty() || !ConversationKeySync.validNonce(frame.id) || !ChatProtocol.verify(frame)) return null
            val fields = FieldCodec.decode(frame.text, 4) ?: FieldCodec.decode(frame.text, 3) ?: return null
            val node = fields.getOrNull(3)
            if (node != null && !CommunityRoutes.nodeKey(node)) return null
            val (name, expiration, encoded) = fields
            val expiry = expiration.toLongOrNull() ?: return null
            if (name.length > 40 || expiry <= now || frame.timestampMs > now + 60_000L || expiry - frame.timestampMs != LIFETIME) return null
            val secret = Base64.getUrlDecoder().decode(encoded)
            if (secret.size != 32 || secret.all { it == 0.toByte() }) return null
            ContactInvitation(frame.fromKeyHex.lowercase(), name, frame.id, expiry, secret, node)
        }.getOrNull()

        private fun hmac(key: ByteArray, fields: List<String>): ByteArray = Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(key, "HmacSHA256"))
            doFinal(FieldCodec.encode(fields).toByteArray(Charsets.UTF_8))
        }
    }
}
