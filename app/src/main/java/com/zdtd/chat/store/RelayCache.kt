package com.zdtd.chat.store

import com.zdtd.chat.core.AutoConfig
import com.zdtd.chat.core.ChatFrame
import com.zdtd.chat.core.ChatProtocol
import com.zdtd.chat.core.ConversationKeySync
import com.zdtd.chat.core.isTextFrame
import java.io.File

/** Store only validated, already encrypted one-hop text frames; never copy attachments here. */
internal class RelayCache(private val dir: File) {
    private data class Entry(val file: File, val at: Long, val from: String, val to: String, val token: String, val bytes: Long) {
        var retried: Long? = null
    }

    private val entries = LinkedHashMap<String, Entry>()
    private var size = 0L
    private var loaded = false

    private fun load() {
        if (loaded) return
        loaded = true
        val files = dir.listFiles() ?: return
        files.filter { it.name.endsWith(".part") }.forEach { it.delete() }
        for (file in files) {
            val parts = file.nameWithoutExtension.split('_')
            if (file.extension != EXT || parts.size != 4) continue
            val at = parts[0].toLongOrNull() ?: continue
            val entry = Entry(file, at, parts[1], parts[2], parts[3], file.length())
            if (!validKey(entry.from) || !validKey(entry.to) || !ConversationKeySync.validNonce(entry.token) ||
                entry.bytes !in 1..MAX_WIRE.toLong()) {
                file.delete()
                continue
            }
            val index = key(entry.from, entry.to, entry.token)
            if (index in entries) { file.delete(); continue }
            entries[index] = entry
            size += entry.bytes
        }
    }

    @Synchronized
    fun maintain(limitBytes: Long, now: Long) {
        load()
        val expired = entries.filterValues { it.at > now + AutoConfig.MAX_FUTURE_SKEW_MS || it.at <= now - TTL }
        expired.keys.forEach(::remove)
        if (size > limitBytes) for ((key, _) in entries.entries.sortedBy { it.value.at }) {
            if (size <= limitBytes) break
            remove(key)
        }
    }

    @Synchronized
    fun enqueueValidated(frame: ChatFrame, limitBytes: Long, now: Long) {
        if (!isTextFrame(frame.type) || !validKey(frame.fromKeyHex) || !validKey(frame.toKeyHex) ||
            !ConversationKeySync.validNonce(frame.id) || frame.timestampMs <= now - TTL) return
        maintain(limitBytes, now)
        val index = key(frame.fromKeyHex, frame.toKeyHex, frame.id)
        if (index in entries || entries.values.count { it.from == frame.fromKeyHex } >= PER_SENDER) return
        val wire = ChatProtocol.encode(frame).toByteArray(Charsets.UTF_8)
        if (wire.size !in 1..MAX_WIRE || size + wire.size > limitBytes) return
        if (!dir.isDirectory && !dir.mkdirs() || dir.usableSpace < MIN_FREE + wire.size) return
        val file = File(dir, "${frame.timestampMs}_${index}.$EXT")
        val temp = File(dir, "${file.name}.part")
        if (runCatching { temp.writeBytes(wire); temp.renameTo(file) }.getOrDefault(false)) {
            entries[index] = Entry(file, frame.timestampMs, frame.fromKeyHex, frame.toKeyHex, frame.id, wire.size.toLong())
            size += wire.size
        } else temp.delete()
    }

    @Synchronized
    fun retry(online: Set<String>, limitBytes: Long, wall: Long, elapsed: Long): List<ChatFrame> {
        maintain(limitBytes, wall)
        if (online.isEmpty()) return emptyList()
        val result = ArrayList<ChatFrame>()
        for ((index, entry) in entries.entries.toList()) {
            if (entry.to !in online || entry.retried?.let { elapsed - it < RETRY_MS } == true) continue
            val frame = runCatching { entry.file.readText() }.getOrNull()?.let { ChatProtocol.decode(it, AutoConfig.ROOM_ID) }
            if (frame == null || !isTextFrame(frame.type) || frame.id != entry.token || frame.fromKeyHex != entry.from ||
                frame.toKeyHex != entry.to || frame.timestampMs != entry.at || !ChatProtocol.verify(frame)) {
                remove(index)
                continue
            }
            entry.retried = elapsed
            result += frame
            if (result.size >= BATCH) break
        }
        return result
    }

    @Synchronized
    fun acknowledgeValidated(frame: ChatFrame): Boolean {
        if (frame.type != "ACK" || !ConversationKeySync.validNonce(frame.text)) return false
        load()
        return remove(key(frame.toKeyHex, frame.fromKeyHex, frame.text))
    }

    private fun remove(index: String): Boolean {
        val entry = entries[index] ?: return false
        if (entry.file.exists() && !entry.file.delete()) return false
        entries.remove(index)
        size -= entry.bytes
        return true
    }

    private fun key(from: String, to: String, id: String) = "${from}_${to}_$id"
    private fun validKey(key: String) = key.length == 64 && key.all { it in 'a'..'f' || it in '0'..'9' }

    private companion object {
        const val EXT = "relay"
        const val TTL = 24 * 60 * 60_000L
        const val RETRY_MS = 60_000L
        const val PER_SENDER = 128
        const val BATCH = 12
        const val MAX_WIRE = 24_000
        const val MIN_FREE = 32L * 1024 * 1024
    }
}
