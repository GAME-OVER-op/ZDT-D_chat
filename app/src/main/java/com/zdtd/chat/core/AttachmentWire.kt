package com.zdtd.chat.core

import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.Base64
import java.util.BitSet

/** FILE payloads are signed by ChatProtocol after sealing. V2 binds every signed part to one SHA-256 manifest. */
internal object AttachmentWire {
    const val CHUNK_BYTES = 16_000
    const val SINGLE_FRAME_BYTES = 19_000
    const val MAX_BYTES = 128 * 1024 * 1024
    private const val LEGACY_CHUNK_BYTES = 32_000
    private const val PART = "part-v2"
    private const val CHECK = "check-v2"
    private const val MISSING = "missing-v2"
    private const val RECEIVED = "received-v2"
    private const val REJECTED = "rejected-v2"
    const val BASE_SEND_TIMEOUT_MS = 10L * 60_000
    const val PER_PART_TIMEOUT_MS = 1_500L
    /** Верхняя граница независимо от числа частей: 30 минут на одну передачу. */
    const val MAX_SEND_TIMEOUT_MS = 30L * 60_000

    /** Большой файл не должен обрываться по таймауту, рассчитанному на один маленький. */
    fun sendTimeoutMs(total: Int): Long =
        (BASE_SEND_TIMEOUT_MS + total.coerceAtLeast(0).toLong() * PER_PART_TIMEOUT_MS)
            .coerceAtMost(MAX_SEND_TIMEOUT_MS)

    data class Reference(val id: String, val sha256: String)
    data class Manifest(val id: String, val name: String, val mime: String, val size: Int,
        val total: Int, val stride: Int, val sha256: String = "") {
        val reference get() = Reference(id, sha256)
    }

    data class Chunk(
        val id: String, val name: String, val mime: String, val size: Int,
        val index: Int, val total: Int, val bytes: ByteArray,
        val stride: Int, val sha256: String = "",
    ) {
        val manifest get() = Manifest(id, name, mime, size, total, stride, sha256)
    }

    sealed interface Control {
        val ref: Reference
        data class Check(override val ref: Reference) : Control
        data class Received(override val ref: Reference) : Control
        data class Rejected(override val ref: Reference) : Control
        data class Missing(override val ref: Reference, val parts: BitSet) : Control
    }

    fun partCount(size: Int): Int = if (size <= SINGLE_FRAME_BYTES) 1 else count(size, CHUNK_BYTES)

    fun v2Manifest(id: String, name: String, mime: String, size: Int, sha256: String): Manifest {
        require(size in 1..MAX_BYTES && ConversationKeySync.validNonce(id) && validDigest(sha256))
        val total = partCount(size)
        return Manifest(id, name, mime, size, total, if (total == 1) size else CHUNK_BYTES, sha256)
    }

    fun encodePart(manifest: Manifest, index: Int, bytes: ByteArray): String {
        require(index in 0 until manifest.total && bytes.size == partLength(manifest, index))
        return FieldCodec.encode(listOf(PART, manifest.id, manifest.name, manifest.mime, manifest.size.toString(),
            index.toString(), manifest.total.toString(), manifest.sha256, Base64.getEncoder().encodeToString(bytes)))
    }

    fun decodePart(opened: String): Chunk? {
        val fields = FieldCodec.decode(opened, 9) ?: return FieldCodec.decode(opened, 7)?.let(::decode)
        if (fields[0] != PART || !ConversationKeySync.validNonce(fields[1])) return null
        val name = fields[2].takeIf { it.length <= 120 && it == MediaGuard.safeDisplayName(it) } ?: return null
        val mime = fields[3].takeIf { it.length in 1..120 && it.all { c -> c in '!'..'~' } } ?: return null
        val size = fields[4].toIntOrNull()?.takeIf { it in 1..MAX_BYTES } ?: return null
        val sha256 = fields[7].takeIf(::validDigest) ?: return null
        val manifest = v2Manifest(fields[1], name, mime, size, sha256)
        val index = fields[5].toIntOrNull()?.takeIf { it in 0 until manifest.total } ?: return null
        if (fields[6].toIntOrNull() != manifest.total) return null
        val bytes = decodeBytes(fields[8], partLength(manifest, index)) ?: return null
        return Chunk(manifest.id, name, mime, size, index, manifest.total, bytes, manifest.stride, sha256)
    }

    /** Seven-field legacy payloads, retained for compatibility fixtures. */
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
        val bytes = decodeBytes(fields[6], minOf(stride, size - index * stride)) ?: return null
        return Chunk(id, MediaGuard.safeDisplayName(fields[1]), fields[2].take(120), size, index, total, bytes, stride)
    }

    fun encodeControl(control: Control): String {
        val type = when (control) {
            is Control.Check -> CHECK
            is Control.Received -> RECEIVED
            is Control.Rejected -> REJECTED
            is Control.Missing -> MISSING
        }
        val base = listOf(type, control.ref.id, control.ref.sha256)
        return FieldCodec.encode(if (control is Control.Missing) {
            base + Base64.getUrlEncoder().withoutPadding().encodeToString(control.parts.toByteArray())
        } else base)
    }

    fun decodeControl(opened: String): Control? {
        val fields = FieldCodec.decode(opened, 3) ?: FieldCodec.decode(opened, 4) ?: return null
        val id = fields[1].takeIf(ConversationKeySync::validNonce) ?: return null
        val sha256 = fields[2].takeIf(::validDigest) ?: return null
        val ref = Reference(id, sha256)
        if (fields.size == 3) return when (fields[0]) {
            CHECK -> Control.Check(ref)
            RECEIVED -> Control.Received(ref)
            REJECTED -> Control.Rejected(ref)
            else -> null
        }
        if (fields[0] != MISSING) return null
        val maxParts = partCount(MAX_BYTES)
        val maxMapBytes = (maxParts + 7) / 8
        if (fields[3].length !in 1..((maxMapBytes + 2) / 3 * 4)) return null
        val bytes = runCatching { Base64.getUrlDecoder().decode(fields[3]) }.getOrNull() ?: return null
        if (bytes.size > maxMapBytes) return null
        val parts = BitSet.valueOf(bytes)
        return Control.Missing(ref, parts).takeIf { !parts.isEmpty && parts.length() <= maxParts }
    }

    // Legacy completion receipt: cannot confirm a V2 send.
    fun receipt(id: String): String = FieldCodec.encode(listOf("received", id))

    fun receiptId(opened: String): String? = FieldCodec.decode(opened, 2)
        ?.takeIf { it[0] == "received" }?.get(1)?.takeIf(ConversationKeySync::validNonce)

    fun readPart(file: RandomAccessFile, manifest: Manifest, index: Int): ByteArray {
        file.seek(index.toLong() * manifest.stride)
        return ByteArray(partLength(manifest, index)).also { file.readFully(it) }
    }

    /** Out-of-order assembly without one file per packet or a file-sized allocation. */
    class Assembly(val file: File, val manifest: Manifest) {
        private val received = BitSet(manifest.total)
        val count get() = received.cardinality()
        val complete get() = count == manifest.total

        fun add(part: Chunk): Boolean {
            require(part.manifest == manifest)
            if (received[part.index]) return false
            RandomAccessFile(file, "rw").use {
                it.seek(part.index.toLong() * manifest.stride)
                it.write(part.bytes)
            }
            received.set(part.index)
            return true
        }

        fun missing(): BitSet = (received.clone() as BitSet).apply { flip(0, manifest.total) }

        fun verify(): Boolean = complete && file.length() == manifest.size.toLong() &&
            (manifest.sha256.isEmpty() || file.inputStream().use { sha256(it) } == manifest.sha256)
    }

    fun sha256(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(32 * 1024)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            digest.update(buffer, 0, n)
        }
        return digest.digest().toHex()
    }

    fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    private fun validDigest(s: String): Boolean = s.length == 64 && s.all { it in '0'..'9' || it in 'a'..'f' }
    private fun partLength(m: Manifest, index: Int) = minOf(m.stride, m.size - index * m.stride)
    private fun count(size: Int, stride: Int) = (size + stride - 1) / stride

    private fun decodeBytes(raw: String, expected: Int): ByteArray? {
        if (raw.length != (expected + 2) / 3 * 4) return null
        return runCatching { Base64.getDecoder().decode(raw) }.getOrNull()?.takeIf { it.size == expected }
    }
}

/** A learned overlay identity is not enough: a route must be usable before sending bulk data. */
internal interface DirectAttachmentTransport {
    suspend fun hasAttachmentRoute(peer: String): Boolean
}
