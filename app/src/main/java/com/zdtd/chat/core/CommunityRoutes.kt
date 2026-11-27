package com.zdtd.chat.core

/** A small cache of original self-announcements, not third-party presence assertions. */
internal class CommunityRoutes {
    private val announcements = LinkedHashMap<String, ChatFrame>()
    private val lastShared = LinkedHashMap<String, String>()
    @Synchronized fun remember(frame: ChatFrame, now: Long): Boolean {
        if (frame.type != "HELLO" || frame.toKeyHex.isNotEmpty() || !nodeKey(frame.text) ||
            frame.timestampMs !in now - TTL..now + 30_000L || (announcements[frame.fromKeyHex]?.timestampMs ?: 0L) >= frame.timestampMs) return false
        announcements.remove(frame.fromKeyHex)
        if (announcements.size >= 64) announcements.remove(announcements.keys.first())
        announcements[frame.fromKeyHex] = frame
        return true
    }

    @Synchronized fun introductions(exclude: String, now: Long): String? {
        val live = announcements.values.filter { it.fromKeyHex != exclude && now - it.timestampMs < TTL }.sortedBy { it.fromKeyHex }
        if (live.isEmpty()) return null
        // Self-announcements are refreshed often. A cursor by author (not frame ID or insertion order)
        // gives each neighbour different hints on its next round, even after a refresh.
        val cursor = lastShared.remove(exclude) ?: exclude
        val start = live.indexOfFirst { it.fromKeyHex > cursor }.coerceAtLeast(0)
        val batch = (0 until minOf(4, live.size)).map { live[(start + it) % live.size] }
        if (lastShared.size >= 64) lastShared.remove(lastShared.keys.first())
        lastShared[exclude] = batch.last().fromKeyHex
        return batch.joinToString("\n", transform = ChatProtocol::encode)
    }

    companion object {
        const val TTL = 180_000L
        const val RECONNECT_TTL = 7 * 24 * 60 * 60_000L
        fun nodeKey(value: String) = value.length == 64 && value.all { it in '0'..'9' || it in 'a'..'f' } && value.any { it != '0' }
    }
}
