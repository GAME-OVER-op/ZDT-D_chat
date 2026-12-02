package com.zdtd.chat.core

import com.zdtd.chat.crypto.Ed25519
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.Base64
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream

/** Separate from 1:1 keys; knowledge of the invite admits a member. Room metadata is encrypted. */
internal class ProtectedRoom private constructor(
    val localName: String,
    private val key: ByteArray,
    private val title: RoomMetadataChange? = null,
    private val avatar: RoomMetadataChange? = null,
) {
    val id: String = "room-" + AutoConfig.sha256Hex("zdt-private-room:v1:" + Base64.getEncoder().encodeToString(key))
    val name: String get() = title?.value ?: localName
    val avatarBase64: String get() = avatar?.displayAvatar.orEmpty()
    private val metadataKey by lazy { subkey("zdt-room-metadata-v1") }
    private val historyKey by lazy { subkey("zdt-room-history-v1") }

    fun invite(): String = ConversationCipher.exportKey(key).replaceFirst("ZDTC1-", INVITE_PREFIX)

    fun callControlKey(): ByteArray = subkey("zdt-room-call-control-v1")

    fun mutationKey(): ByteArray = subkey("zdt-room-mutation-v1")

    fun sealHistory(sender: String, recipient: String, token: String, wires: String = ""): String =
        FieldCodec.encode(listOf(id, ConversationCipher.seal(
            FieldCodec.encode(listOf("room-history-v1", id, sender, recipient, token, wires)), historyKey)))

    fun openHistory(sender: String, recipient: String, payload: String): Pair<String, String>? {
        val opened = ConversationCipher.open(payload, historyKey) ?: return null
        val parts = FieldCodec.decode(opened, 6) ?: return null
        if (parts[0] != "room-history-v1" || parts[1] != id || parts[2] != sender || parts[3] != recipient ||
            !ConversationKeySync.validNonce(parts[4])) return null
        if (recipient.isEmpty()) {
            if (parts[5].length > HISTORY_KNOWN_LIMIT * 33 ||
                (parts[5].isNotEmpty() && parts[5].split('\n').any { !ConversationKeySync.validNonce(it) })) return null
        } else if (parts[5].length !in 1..HISTORY_WIRE_LIMIT) return null
        return parts[4] to parts[5]
    }

    private fun subkey(domain: String): ByteArray = javax.crypto.Mac.getInstance("HmacSHA256").run {
        init(javax.crypto.spec.SecretKeySpec(key, "HmacSHA256"))
        doFinal(domain.toByteArray(Charsets.US_ASCII))
    }

    fun seal(author: String, text: String): String = FieldCodec.encode(listOf(id,
        ConversationCipher.seal(FieldCodec.encode(listOf("room-text-v1", id, author, text)), key)))

    fun sealReply(author: String, reply: ReplyPayload): String = FieldCodec.encode(listOf(id,
        ConversationCipher.seal(FieldCodec.encode(listOf("room-reply-v1", id, author, reply.target, reply.text)), key)))

    fun open(author: String, ciphertext: String): String? {
        return openMessage(author, ciphertext)?.takeIf { it.target.isEmpty() }?.text
    }

    fun openMessage(author: String, ciphertext: String): ReplyPayload? {
        val body = ConversationCipher.open(ciphertext, key) ?: return null
        FieldCodec.decode(body, 4)?.let { fields ->
            if (fields[0] != "room-text-v1" || fields[1] != id || fields[2] != author) return null
            return fields[3].takeIf { it.isNotBlank() && it.length <= AutoConfig.MAX_MESSAGE_CHARS }?.let { ReplyPayload(it) }
        }
        val (domain, room, claimedAuthor, target, text) = FieldCodec.decode(body, 5) ?: return null
        if (domain != "room-reply-v1" || room != id || claimedAuthor != author || !ReplyPayload.validTarget(target) ||
            text.isBlank() || text.length > AutoConfig.MAX_MESSAGE_CHARS) return null
        return ReplyPayload(text, target)
    }

    fun metadata(field: RoomMetadataField): RoomMetadataChange? = when (field) {
        RoomMetadataField.NAME -> title
        RoomMetadataField.AVATAR -> avatar
    }

    fun withMetadata(change: RoomMetadataChange): ProtectedRoom {
        if (metadata(change.field)?.revision?.let { it >= change.revision } == true) return this
        return when (change.field) {
            RoomMetadataField.NAME -> ProtectedRoom(localName, key, change, avatar)
            RoomMetadataField.AVATAR -> ProtectedRoom(localName, key, title, change)
        }
    }

    fun sealMetadataQuery(sender: String): String = sealMetadata(sender, "", "query",
        listOf(title?.revision?.encode().orEmpty(), avatar?.revision?.encode().orEmpty(), "", "", ""))

    fun sealMetadataUpdate(sender: String, recipient: String, change: RoomMetadataChange): String =
        sealMetadata(sender, recipient, "update", change.fields())

    private fun sealMetadata(sender: String, recipient: String, command: String, fields: List<String>): String =
        FieldCodec.encode(listOf(id, METADATA_PREFIX + ConversationCipher.seal(
            FieldCodec.encode(listOf("room-metadata-v1", id, sender, recipient, command) + fields), metadataKey)))

    /** Outer frame signature/freshness must already be checked. Updates retain the original author's signature. */
    fun openMetadata(sender: String, recipient: String, payload: String): RoomMetadataPacket? {
        if (!isMetadata(payload) || payload.length > MAX_METADATA_PAYLOAD) return null
        val clear = ConversationCipher.open(payload.removePrefix(METADATA_PREFIX), metadataKey) ?: return null
        val parts = FieldCodec.decode(clear, 10) ?: return null
        if (parts[0] != "room-metadata-v1" || parts[1] != id || parts[2] != sender || parts[3] != recipient) return null
        return when (parts[4]) {
            "query" -> {
                if (recipient.isNotEmpty() || parts.subList(7, 10).any { it.isNotEmpty() }) return null
                val name = if (parts[5].isEmpty()) null else RoomMetadataRevision.decode(parts[5]) ?: return null
                val avatar = if (parts[6].isEmpty()) null else RoomMetadataRevision.decode(parts[6]) ?: return null
                RoomMetadataPacket.Query(name, avatar)
            }
            "update" -> RoomMetadataChange.decode(id, parts.subList(5, 10))?.let { RoomMetadataPacket.Update(it) }
            else -> null
        }
    }

    fun saveMetadata(change: RoomMetadataChange): String =
        ConversationCipher.seal(FieldCodec.encode(change.fields()), metadataKey)

    fun restoreMetadata(field: RoomMetadataField, record: String): ProtectedRoom {
        if (record.length > MAX_METADATA_PAYLOAD) return this
        val clear = ConversationCipher.open(record, metadataKey) ?: return this
        val parts = FieldCodec.decode(clear, 5) ?: return this
        val change = RoomMetadataChange.decode(id, parts)?.takeIf { it.field == field } ?: return this
        return withMetadata(change)
    }

    companion object {
        const val INVITE_PREFIX = "ZDTROOM1-"
        const val MAX_NAME_CHARS = 48
        const val HISTORY_TYPE = "ROOM_HIST"
        const val HISTORY_WIRE_LIMIT = 22_000
        const val HISTORY_KNOWN_LIMIT = 64
        private const val METADATA_PREFIX = "meta1:" // ':' is not in the legacy room ciphertext alphabet.
        private const val MAX_METADATA_PAYLOAD = 10_400 // Leaves space for FieldCodec under ROOM_MSG's 14,000 chars.

        fun isMetadata(payload: String): Boolean = payload.startsWith(METADATA_PREFIX)

        fun create(name: String): ProtectedRoom = ProtectedRoom(normalizeName(name) ?: "Закрытый чат", ConversationCipher.generateKey())
        fun join(name: String, invite: String): ProtectedRoom? {
            val code = invite.trim()
            if (!code.startsWith(INVITE_PREFIX) || code.length > 128) return null
            val key = ConversationCipher.importKey(code.replaceFirst(INVITE_PREFIX, "ZDTC1-")) ?: return null
            return ProtectedRoom(normalizeName(name) ?: "Закрытый чат", key)
        }

        fun normalizeName(name: String): String? = name.filterIndexed { i, c ->
            when {
                c.isHighSurrogate() -> name.getOrNull(i + 1)?.isLowSurrogate() == true
                c.isLowSurrogate() -> name.getOrNull(i - 1)?.isHighSurrogate() == true
                else -> !c.isISOControl() && (Character.getType(c) != Character.FORMAT.toInt() || c == '\u200d')
            }
        }.trim().take(MAX_NAME_CHARS).trimEnd().dropLastWhile { it.isHighSurrogate() }
            .takeUnless { it.isBlank() || it.all { c -> c.isWhitespace() || c == '\u200d' } ||
                INVITE_PREFIX in it || ContactInvitation.PREFIX in it || "ZDTC1-" in it }
    }
}

internal enum class RoomMetadataField(val tag: String) { NAME("name"), AVATAR("avatar") }

/** Last writer wins independently per field. Equal timestamps converge by author then signature. */
internal data class RoomMetadataRevision(val timestampMs: Long, val author: String, val signature: String) : Comparable<RoomMetadataRevision> {
    override fun compareTo(other: RoomMetadataRevision): Int =
        compareValuesBy(this, other, { it.timestampMs }, { it.author }, { it.signature })

    fun encode(): String = FieldCodec.encode(listOf(timestampMs.toString(), author, signature))

    companion object {
        fun decode(encoded: String): RoomMetadataRevision? {
            if (encoded.length > 250) return null
            val (timestamp, author, signature) = FieldCodec.decode(encoded, 3) ?: return null
            return parse(timestamp, author, signature)
        }

        fun parse(timestamp: String, author: String, signature: String): RoomMetadataRevision? {
            val stamp = timestamp.toLongOrNull()?.takeIf { it > 0 && it.toString() == timestamp } ?: return null
            if (!isMetadataAuthor(author) || signature.length != 86) return null
            val bytes = runCatching { Base64.getUrlDecoder().decode(signature) }.getOrNull() ?: return null
            if (bytes.size != 64 || Base64.getUrlEncoder().withoutPadding().encodeToString(bytes) != signature) return null
            return RoomMetadataRevision(stamp, author, signature)
        }
    }
}

internal sealed interface RoomMetadataPacket {
    data class Query(val name: RoomMetadataRevision?, val avatar: RoomMetadataRevision?) : RoomMetadataPacket
    data class Update(val change: RoomMetadataChange) : RoomMetadataPacket
}

/** Every key holder may write. A signature attributes a change; it does not confer a privileged role. */
internal class RoomMetadataChange private constructor(val field: RoomMetadataField, val revision: RoomMetadataRevision, val value: String) {
    val displayAvatar by lazy { RoomAvatar.displayBase64(value) }

    fun fields(): List<String> = listOf(field.tag, revision.timestampMs.toString(), revision.author, value, revision.signature)

    companion object {
        private fun payload(room: String, field: RoomMetadataField, stamp: Long, author: String, value: String) =
            FieldCodec.encode(listOf("room-metadata-update-v1", room, field.tag, stamp.toString(), author, value)).toByteArray(Charsets.UTF_8)

        private fun valid(field: RoomMetadataField, value: String): Boolean = when (field) {
            RoomMetadataField.NAME -> value.length <= ProtectedRoom.MAX_NAME_CHARS && ProtectedRoom.normalizeName(value) == value
            RoomMetadataField.AVATAR -> value.isEmpty() || RoomAvatar.pixels(value) != null
        }

        fun sign(room: String, field: RoomMetadataField, stamp: Long, author: String, value: String, seed: ByteArray): RoomMetadataChange? {
            if (stamp <= 0 || !isMetadataAuthor(author) || !valid(field, value)) return null
            val bytes = Ed25519.sign(payload(room, field, stamp, author, value), seed)
            val signature = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
            return RoomMetadataChange(field, RoomMetadataRevision(stamp, author, signature), value)
        }

        fun decode(room: String, fields: List<String>): RoomMetadataChange? {
            if (fields.size != 5) return null
            val (tag, stamp, author, value, signature) = fields
            val field = RoomMetadataField.entries.firstOrNull { it.tag == tag } ?: return null
            val revision = RoomMetadataRevision.parse(stamp, author, signature) ?: return null
            if (!valid(field, value)) return null
            val key = ByteArray(32) { i -> author.substring(2 * i, 2 * i + 2).toInt(16).toByte() }
            if (!Ed25519.verify(payload(room, field, revision.timestampMs, author, value), Base64.getUrlDecoder().decode(signature), key)) return null
            return RoomMetadataChange(field, revision, value)
        }
    }
}

private fun isMetadataAuthor(value: String): Boolean =
    value.length == 64 && value.all { it in '0'..'9' || it in 'a'..'f' }

/** Fixed RGB565 raster on the wire: a peer never supplies a compressed image or decoder metadata. */
internal object RoomAvatar {
    const val SIDE = 44
    private const val BYTES = SIDE * SIDE * 2
    private const val ENCODED_CHARS = (BYTES + 2) / 3 * 4

    fun pack(argb: IntArray): String? {
        if (argb.size != SIDE * SIDE) return null
        val bytes = ByteArray(BYTES)
        argb.forEachIndexed { i, color ->
            val alpha = color ushr 24
            // Flatten transparency onto white, preserving neither source metadata nor hidden RGB channels.
            fun channel(shift: Int): Int = 255 - ((255 - ((color ushr shift) and 255)) * alpha + 127) / 255
            val rgb = ((channel(16) shr 3) shl 11) or ((channel(8) shr 2) shl 5) or (channel(0) shr 3)
            bytes[i * 2] = (rgb ushr 8).toByte()
            bytes[i * 2 + 1] = rgb.toByte()
        }
        return Base64.getEncoder().encodeToString(bytes)
    }

    fun pixels(value: String): ByteArray? {
        if (value.length != ENCODED_CHARS) return null
        val bytes = runCatching { Base64.getDecoder().decode(value) }.getOrNull() ?: return null
        return bytes.takeIf { it.size == BYTES && Base64.getEncoder().encodeToString(it) == value }
    }

    /** Build a small RGB PNG locally for the existing avatar UI. All structure is generated here. */
    fun displayBase64(value: String): String {
        val pixels = pixels(value) ?: return ""
        val compressed = ByteArrayOutputStream()
        DeflaterOutputStream(compressed).use { deflate ->
            for (y in 0 until SIDE) {
                deflate.write(0) // PNG scan line without filters.
                for (x in 0 until SIDE) {
                    val index = (y * SIDE + x) * 2
                    val rgb = ((pixels[index].toInt() and 255) shl 8) or (pixels[index + 1].toInt() and 255)
                    deflate.write((rgb ushr 11) * 255 / 31)
                    deflate.write(((rgb ushr 5) and 63) * 255 / 63)
                    deflate.write((rgb and 31) * 255 / 31)
                }
            }
        }
        val output = ByteArrayOutputStream()
        DataOutputStream(output).use { png ->
            png.write(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10))
            fun chunk(tag: String, data: ByteArray) {
                val type = tag.toByteArray(Charsets.US_ASCII)
                png.writeInt(data.size)
                png.write(type)
                png.write(data)
                png.writeInt(CRC32().apply { update(type); update(data) }.value.toInt())
            }
            // Width and height are fixed below 256; RGB, 8 bits, non-interlaced.
            chunk("IHDR", byteArrayOf(0, 0, 0, SIDE.toByte(), 0, 0, 0, SIDE.toByte(), 8, 2, 0, 0, 0))
            chunk("IDAT", compressed.toByteArray())
            chunk("IEND", ByteArray(0))
        }
        return Base64.getEncoder().encodeToString(output.toByteArray())
    }
}
