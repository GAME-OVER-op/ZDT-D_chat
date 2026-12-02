package com.zdtd.chat.core

import java.io.DataInputStream
import java.io.File
import java.util.zip.CRC32

/** Structural allowlist before handing untrusted bytes to Android media APIs. Not a malware scanner. */
internal object MediaGuard {
    const val MAX_BYTES = 20 * 1024 * 1024
    const val MAX_SIDE = 8_192
    const val MAX_PIXELS = 34_000_000L
    private val pngMagic = byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)

    data class Type(val mime: String, val kind: AttachmentKind, val width: Int = 0, val height: Int = 0)

    fun declaredKind(mime: String, name: String): AttachmentKind = when {
        mime.startsWith("image/", true) || name.substringAfterLast('.', "").lowercase() in setOf("jpg", "jpeg", "png", "webp", "gif", "svg", "heic", "avif") -> AttachmentKind.IMAGE
        mime.startsWith("video/", true) || name.substringAfterLast('.', "").lowercase() in setOf("mp4", "m4v", "mov", "mkv", "webm", "avi", "3gp", "mpeg", "mpg") -> AttachmentKind.VIDEO
        else -> AttachmentKind.FILE
    }

    fun safeDisplayName(raw: String): String = raw.substringAfterLast('/').substringAfterLast('\\')
        .filter { !it.isISOControl() && Character.getType(it) != Character.FORMAT.toInt() }
        .take(120).trim().takeUnless { it.isEmpty() || it == "." || it == ".." } ?: "Вложение"

    fun isM4a(name: String, mime: String): Boolean = name.endsWith(".m4a", ignoreCase = true) &&
        mime.substringBefore(';').trim().lowercase() in setOf("audio/mp4", "audio/x-m4a", "application/octet-stream", "")

    /** Only inspect bounded, local media. M4A remains a FILE and is never given to the chat's video player. */
    fun inspectFile(file: File, m4a: Boolean = false): Type? {
        val size = file.length().takeIf { it in 12L..MAX_BYTES.toLong() }?.toInt() ?: return null
        val data = ByteArray(size)
        DataInputStream(file.inputStream()).use {
            it.readFully(data)
            if (it.read() != -1) return null
        }
        return if (!m4a) inspect(data)
        else if (data.tag(4) == "ftyp" && mp4(data, audioOnly = true)) Type("audio/mp4", AttachmentKind.FILE) else null
    }

    fun matchesDeclared(type: Type?, kind: AttachmentKind, mime: String, name: String): Boolean {
        if (type == null || type.kind != kind) return false
        val declaredMime = mime.substringBefore(';').trim().lowercase().let { if (it == "image/jpg") "image/jpeg" else it }
        if ((declaredMime.startsWith("image/") || declaredMime.startsWith("video/")) && declaredMime != type.mime) return false
        val extension = name.substringAfterLast('.', "").lowercase()
        return when (extension) {
            "jpg", "jpeg" -> type.mime == "image/jpeg"
            "png" -> type.mime == "image/png"
            "mp4", "m4v" -> type.mime == "video/mp4"
            "webp", "gif", "svg", "heic", "avif", "mov", "mkv", "webm", "avi", "3gp", "mpeg", "mpg" -> false
            else -> true
        }
    }

    fun inspect(data: ByteArray): Type? {
        if (data.size !in 12..MAX_BYTES) return null
        if (pngMagic.indices.all { data[it] == pngMagic[it] }) return png(data)
        if (data.u8(0) == 255 && data.u8(1) == 216) return jpeg(data)
        if (data.tag(4) == "ftyp" && mp4(data)) return Type("video/mp4", AttachmentKind.VIDEO)
        return null
    }

    /** Only for a user-selected QR import. Chat attachments retain their stricter allowlist. */
    fun qrRasterMime(data: ByteArray): String? {
        if (data.size !in 12..MAX_BYTES) return null
        if (pngMagic.indices.all { data[it] == pngMagic[it] }) return png(data, allowAncillary = true)?.mime
        if (data.u8(0) == 255 && data.u8(1) == 216) return jpeg(data)?.mime
        if (data.tag(0) == "RIFF" && data.tag(8) == "WEBP" && stillWebp(data)) return "image/webp"
        return null
    }

    private fun stillWebp(data: ByteArray): Boolean {
        fun le32(offset: Int): Long = (0..3).sumOf { data.u8(offset + it).toLong() shl (it * 8) }
        if (le32(4) + 8L != data.size.toLong()) return false
        var found = false
        var index = 12
        while (index < data.size) {
            if (index > data.size - 8) return false
            val tag = data.tag(index)
            val length = le32(index + 4)
            val body = index + 8
            val next = body + length + (length and 1L)
            if (next > data.size) return false
            when (tag) {
                "VP8 ", "VP8L" -> { if (found || length < 5) return false; found = true }
                "VP8X" -> if (index != 12 || length != 10L || (data.u8(body) and 2) != 0) return false
                "ALPH", "ICCP", "EXIF", "XMP " -> Unit
                else -> return false
            }
            index = next.toInt()
        }
        return found
    }

    private fun image(mime: String, width: Long, height: Long): Type? =
        if (width in 1..MAX_SIDE.toLong() && height in 1..MAX_SIDE.toLong() && width * height <= MAX_PIXELS) {
            Type(mime, AttachmentKind.IMAGE, width.toInt(), height.toInt())
        } else null

    private fun png(data: ByteArray, allowAncillary: Boolean = false): Type? {
        var index = 8
        var result: Type? = null
        var hasData = false
        while (index <= data.size - 12) {
            val length = data.u32(index)
            if (length > data.size - index - 12) return null
            val n = length.toInt()
            val tag = data.tag(index + 4)
            val body = index + 8
            val crc = CRC32().apply { update(data, index + 4, n + 4) }
            if (crc.value != data.u32(body + n)) return null
            if (index == 8 && tag != "IHDR") return null
            when (tag) {
                "IHDR" -> {
                    if (index != 8 || n != 13) return null
                    result = image("image/png", data.u32(body), data.u32(body + 4)) ?: return null
                }
                "IDAT" -> if (n > 0) hasData = true
                "IEND" -> return result.takeIf { n == 0 && hasData && body + 4 == data.size }
                // Exclude animated images and arbitrary/unknown extension chunks.
                "PLTE", "tRNS", "sRGB", "gAMA", "cHRM", "pHYs", "sBIT", "bKGD", "iCCP", "eXIf", "tEXt", "zTXt", "iTXt", "tIME" -> Unit
                else -> if (!allowAncillary || !tag.first().isLowerCase() || tag in setOf("acTL", "fcTL", "fdAT")) return null
            }
            index = body + n + 4
        }
        return null
    }

    private fun jpeg(data: ByteArray): Type? {
        var index = 2
        var scanning = false
        var result: Type? = null
        while (index < data.size) {
            if (scanning) {
                while (index < data.size && data.u8(index) != 255) index++
                if (index == data.size) return null
            }
            if (data.u8(index++) != 255) return null
            while (index < data.size && data.u8(index) == 255) index++
            if (index == data.size) return null
            val marker = data.u8(index++)
            if (marker == 0 || marker in 0xd0..0xd7) {
                if (!scanning) return null
                continue
            }
            if (marker == 0xd9) return result.takeIf { scanning && index == data.size }
            if (marker == 0xd8 || index > data.size - 2) return null
            val length = data.u16(index)
            if (length < 2 || length > data.size - index) return null
            when (marker) {
                0xc0, 0xc1, 0xc2 -> {
                    if (result != null || length < 8 || data.u8(index + 2) != 8) return null
                    result = image("image/jpeg", data.u16(index + 5).toLong(), data.u16(index + 3).toLong()) ?: return null
                }
                0xda, 0xc4, 0xdb, 0xdd, 0xfe, in 0xe0..0xef -> Unit
                else -> return null
            }
            scanning = marker == 0xda
            if (scanning && (result == null || length < 6)) return null
            index += length
        }
        return null
    }

    private fun mp4(data: ByteArray, audioOnly: Boolean = false): Boolean {
        var movie = false
        var media = false
        var movieTracks = 0
        var boxes = 0
        fun walk(start: Int, end: Int, parent: String, depth: Int): Boolean {
            if (depth > 6) return false
            var pos = start
            var mediaBoxes = 0
            var audioHandlers = 0
            while (pos < end) {
                if (end - pos < 8 || ++boxes > 4_096) return false
                val len = data.u32(pos)
                if (len < 8 || len > end - pos) return false // no open-ended/extended-length boxes at this size limit
                val tag = data.tag(pos + 4)
                val next = pos + len.toInt()
                val body = pos + 8
                when {
                    parent == "dref" -> if (tag != "url " || next - body != 4 || data.u32(body) != 1L || pos != start || next != end) return false
                    parent.isEmpty() && tag == "ftyp" -> if (pos != 0 || len < 16 || len > 1024) return false
                    parent.isEmpty() && tag == "moov" -> {
                        if (movie || !walk(body, next, tag, depth + 1)) return false
                        movie = true
                    }
                    parent.isEmpty() && tag == "mdat" -> if (body < next) media = true
                    parent.isEmpty() && tag !in setOf("free", "skip", "wide") -> return false
                    audioOnly && tag == "hdlr" && parent == "mdia" -> {
                        if (next - body < 24 || data.tag(body + 8) != "soun" || ++audioHandlers != 1) return false
                    }
                    tag in setOf("trak", "mdia", "minf", "dinf") -> {
                        if (tag == "trak") {
                            if (parent == "moov") movieTracks++ else if (audioOnly) return false
                        }
                        if (audioOnly && tag == "mdia" && (parent != "trak" || ++mediaBoxes != 1)) return false
                        if (!walk(body, next, tag, depth + 1)) return false
                    }
                    tag == "dref" -> {
                        if (next - body != 20 || data.u32(body) != 0L || data.u32(body + 4) != 1L) return false
                        if (!walk(body + 8, next, tag, depth + 1)) return false
                    }
                }
                pos = next
            }
            return pos == end && (!audioOnly || when (parent) {
                "trak" -> mediaBoxes == 1
                "mdia" -> audioHandlers == 1
                else -> true
            })
        }
        return walk(0, data.size, "", 0) && movie && media && if (audioOnly) movieTracks == 1 else movieTracks > 0
    }

    private fun ByteArray.u8(i: Int): Int = this[i].toInt() and 0xff
    private fun ByteArray.u16(i: Int): Int = u8(i) * 256 + u8(i + 1)
    private fun ByteArray.u32(i: Int): Long = u16(i).toLong() * 65_536 + u16(i + 2)
    private fun ByteArray.tag(i: Int): String = String(this, i, 4, Charsets.ISO_8859_1)
}
