package com.zdtd.chat.core

import com.zdtd.chat.crypto.Ed25519
import java.security.SecureRandom
import java.util.Base64

/**
 * Wire format and signing rules for community chat frames. Pure JVM code:
 * no Android APIs are used, so the protocol can be tested without Robolectric.
 *
 * Signing payload (v1): the constant prefix "ZDTC-PAYLOAD-V1" followed by
 * U+001E and seven fields in the fixed order
 * type, room, id, fromKeyHex, toKeyHex, text, timestampMs.
 * Every field is written as `<UTF-8 byte length>:<UTF-8 bytes>`; fields are
 * separated by U+001E. Length prefixes make the encoding injective, so
 * separators, newlines and arbitrary Unicode inside [text] cannot shift the
 * field boundaries. The timestamp is a decimal signed Long. `signature` is
 * never part of the payload.
 *
 * Wire format (v1): nine U+001E-separated fields:
 * `ZDTC1`, type*, room*, id*, fromKeyHex, toKeyHex, text*, timestampMs, signature*.
 * Fields marked with `*` are url-safe base64 without padding of their UTF-8
 * bytes (for `signature`, base64 of the raw 64-byte Ed25519 signature).
 * Hex public keys and the decimal timestamp are stored verbatim. Base64 keeps
 * U+001E, line breaks and any other text content from corrupting the frame.
 */
object ChatProtocol {
    private const val SEP = '\u001E'
    private const val PAYLOAD_TAG = "ZDTC-PAYLOAD-V1"
    private const val WIRE_TAG = "ZDTC1"

    private val encoder = Base64.getUrlEncoder().withoutPadding()
    private val decoder = Base64.getUrlDecoder()
    private val random = SecureRandom()

    /** Deterministic bytes signed by [sign]. */
    fun signedPayload(
        type: String,
        room: String,
        id: String,
        fromKeyHex: String,
        toKeyHex: String,
        text: String,
        timestampMs: Long
    ): ByteArray {
        val fields = listOf(type, room, id, fromKeyHex, toKeyHex, text, timestampMs.toString())
        val body = fields.joinToString(SEP.toString()) { field ->
            val bytes = field.toByteArray(Charsets.UTF_8)
            "${bytes.size}:${field}"
        }
        return (PAYLOAD_TAG + SEP + body).toByteArray(Charsets.UTF_8)
    }

    /** Return a copy of [frame] with the signature recomputed from its unsigned fields. */
    fun sign(frame: ChatFrame, seed: ByteArray): ChatFrame {
        val payload = signedPayload(
            frame.type,
            frame.room,
            frame.id,
            frame.fromKeyHex,
            frame.toKeyHex,
            frame.text,
            frame.timestampMs
        )
        return frame.copy(signature = encodeBase64(Ed25519.sign(payload, seed)))
    }

    /**
     * Check shape and signature of a frame. Timestamp freshness is intentionally
     * not checked here. Returns false instead of throwing on any malformed input.
     */
    fun verify(frame: ChatFrame): Boolean {
        if (!hasValidShape(frame)) return false
        return try {
            val signature = decodeBase64(frame.signature)
            if (signature.size != 64) return false
            val publicKey = hexToBytes(frame.fromKeyHex) ?: return false
            val payload = signedPayload(
                frame.type,
                frame.room,
                frame.id,
                frame.fromKeyHex,
                frame.toKeyHex,
                frame.text,
                frame.timestampMs
            )
            Ed25519.verify(payload, signature, publicKey)
        } catch (e: Exception) {
            false
        }
    }

    /** Serialize a frame into one compact, reversible line. */
    fun encode(frame: ChatFrame): String = listOf(
        WIRE_TAG,
        encodeBase64(frame.type.toByteArray(Charsets.UTF_8)),
        encodeBase64(frame.room.toByteArray(Charsets.UTF_8)),
        encodeBase64(frame.id.toByteArray(Charsets.UTF_8)),
        frame.fromKeyHex,
        frame.toKeyHex,
        encodeBase64(frame.text.toByteArray(Charsets.UTF_8)),
        frame.timestampMs.toString(),
        encodeBase64(frame.signature.toByteArray(Charsets.UTF_8))
    ).joinToString(SEP.toString())

    /**
     * Parse a frame only if its room matches [expectedRoom]. Never throws:
     * malformed base64, timestamps, field counts or key hex yield null.
     */
    fun decode(raw: String, expectedRoom: String): ChatFrame? {
        // Ограничение размера кадра защищает сокеты и историю от памяти/переполнения.
        if (raw.isEmpty() || raw.length > AutoConfig.MAX_FRAME_BYTES) return null
        return try {
            val parts = splitFields(raw)
            if (parts.size != 9 || parts[0] != WIRE_TAG) return null
            val type = decodeText(parts[1])
            val room = decodeText(parts[2])
            val id = decodeText(parts[3])
            val fromKeyHex = parts[4]
            val toKeyHex = parts[5]
            val text = decodeText(parts[6])
            val timestampMs = parts[7].toLongOrNull() ?: return null
            val signature = decodeText(parts[8])
            if (room != expectedRoom) return null
            val decoded = ChatFrame(type, room, id, fromKeyHex, toKeyHex, text, timestampMs, signature)
            if (!hasValidShape(decoded)) return null
            decoded
        } catch (e: Exception) {
            null
        }
    }

    /** Random 16-byte lowercase hex identifier. */
    fun newId(): String {
        val bytes = ByteArray(16)
        random.nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    private fun encodeBase64(bytes: ByteArray): String = encoder.encodeToString(bytes)

    private fun decodeBase64(value: String): ByteArray = decoder.decode(value)

    private fun decodeText(value: String): String = String(decodeBase64(value), Charsets.UTF_8)

    /** Split on U+001E preserving empty fields, unlike String.split defaults. */
    private fun splitFields(raw: String): List<String> {
        val parts = ArrayList<String>(9)
        var start = 0
        for (i in raw.indices) {
            if (raw[i] == SEP) {
                parts.add(raw.substring(start, i))
                start = i + 1
            }
        }
        parts.add(raw.substring(start))
        return parts
    }

    /** Единые ограничения для sign/verify/decode: один набор правил на все точки входа. */
    private fun hasValidShape(frame: ChatFrame): Boolean {
        if (frame.type !in VALID_TYPES) return false
        if (frame.room.isBlank() || frame.id.isBlank() || frame.id.length > 128) return false
        // Addressed MSG wraps UTF-8 text twice (FieldCodec then GCM/base64). A valid 2000-character
        // message can exceed the short control-frame budget. The plaintext limit is checked on open.
        val limit = if (frame.type == "MSG" && frame.toKeyHex.isNotEmpty()) 16_000 else AutoConfig.maxTextChars(frame.type)
        if (frame.text.length > limit) return false
        if (frame.signature.length > 256) return false
        if (frame.timestampMs <= 0L) return false
        if (!isHexKey(frame.fromKeyHex)) return false
        if (frame.toKeyHex.isNotEmpty() && !isHexKey(frame.toKeyHex)) return false
        if ((frame.type == "PING" || frame.type == "PONG") && frame.toKeyHex.isEmpty()) return false
        if ((frame.type == ConversationKeySync.QUERY || frame.type == ConversationKeySync.REPLY || frame.type == ContactInvitation.ACCEPT) && frame.toKeyHex.isEmpty()) return false
        return true
    }

    /** Типы кадров, проходящие общую проверку формы. */
    val VALID_TYPES: Set<String> = setOf(
        "MSG", "HELLO", "ACK", "REACTION", "PROFILE", "FILE", "HISTORY_REQ", "HISTORY",
        "PING", "PONG", "ROOM_MSG", "PEER_HINTS", "MSG_EDIT", "MSG_DELETE", CallSignal.TYPE, ForwardedFrame.TYPE,
        ConversationKeySync.QUERY, ConversationKeySync.REPLY, ContactInvitation.QR, ContactInvitation.ACCEPT
    )

    private fun isHexKey(value: String): Boolean =
        value.length == 64 && value.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }

    private fun hexToBytes(value: String): ByteArray? {
        if (value.length % 2 != 0) return null
        val result = ByteArray(value.length / 2)
        for (i in result.indices) {
            val high = Character.digit(value[i * 2], 16)
            val low = Character.digit(value[i * 2 + 1], 16)
            if (high < 0 || low < 0) return null
            result[i] = ((high shl 4) or low).toByte()
        }
        return result
    }
}
