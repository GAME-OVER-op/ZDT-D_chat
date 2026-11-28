package com.zdtd.chat.core

import java.util.Base64

/** Keep seven-field FILE data readable by old clients, including the single-frame fast path. */
internal object AttachmentWire {
    const val CHUNK_BYTES = 16_000
    const val SINGLE_FRAME_BYTES = 19_000
    private const val LEGACY_CHUNK_BYTES = 32_000

    data class Chunk(
        val id: String, val name: String, val mime: String, val size: Int,
        val index: Int, val total: Int, val bytes: ByteArray,
    )

    fun partCount(size: Int): Int = if (size <= SINGLE_FRAME_BYTES) 1 else count(size, CHUNK_BYTES)

    fun encode(id: String, name: String, mime: String, bytes: ByteArray, index: Int, total: Int): String {
        val part = if (total == 1) bytes else bytes.copyOfRange(index * CHUNK_BYTES, minOf((index + 1) * CHUNK_BYTES, bytes.size))
        return FieldCodec.encode(listOf(id, name, mime, bytes.size.toString(), index.toString(), total.toString(),
            Base64.getEncoder().encodeToString(part)))
    }

    fun decode(fields: List<String>): Chunk? {
        if (fields.size != 7) return null
        val id = fields[0].takeIf(ConversationKeySync::validNonce) ?: return null
        val size = fields[3].toIntOrNull()?.takeIf { it in 1..MediaGuard.MAX_BYTES } ?: return null
        val index = fields[4].toIntOrNull() ?: return null
        val total = fields[5].toIntOrNull() ?: return null
        if (index !in 0 until total) return null
        val stride = when (total) {
            count(size, CHUNK_BYTES) -> CHUNK_BYTES
            count(size, LEGACY_CHUNK_BYTES) -> LEGACY_CHUNK_BYTES
            else -> return null
        }
        val expected = minOf(stride, size - index * stride)
        if (fields[6].length != (expected + 2) / 3 * 4) return null
        val bytes = runCatching { Base64.getDecoder().decode(fields[6]) }.getOrNull()?.takeIf { it.size == expected } ?: return null
        return Chunk(id, MediaGuard.safeDisplayName(fields[1]), fields[2].take(120), size, index, total, bytes)
    }

    // Old clients ignore this two-field FILE payload. It is addressed and sealed like FILE data.
    fun receipt(id: String): String = FieldCodec.encode(listOf("received", id))

    fun receiptId(opened: String): String? = FieldCodec.decode(opened, 2)
        ?.takeIf { it[0] == "received" }?.get(1)?.takeIf(ConversationKeySync::validNonce)

    private fun count(size: Int, stride: Int) = (size + stride - 1) / stride
}

/** A learned overlay identity is not enough: a route must be usable before sending bulk data. */
internal interface DirectAttachmentTransport {
    suspend fun hasAttachmentRoute(peer: String): Boolean
}
