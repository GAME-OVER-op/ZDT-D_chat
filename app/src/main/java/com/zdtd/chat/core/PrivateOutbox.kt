package com.zdtd.chat.core

/** The signed message and delivery state live in ChatStore. Only retry timers are volatile. */
internal class PrivateOutbox {
    private data class Attempt(val last: Long, val count: Int)
    private val attempts = HashMap<String, Attempt>()

    @Synchronized
    fun claim(id: String, now: Long, routeImproved: Boolean): Boolean {
        val old = attempts[id]
        if (old != null) {
            val wait = if (routeImproved) 2_000L else minOf(10_000L shl (old.count - 1).coerceIn(0, 6), 600_000L)
            if (now - old.last < wait) return false
        }
        attempts[id] = Attempt(now, (old?.count ?: 0) + 1)
        return true
    }

    @Synchronized fun retain(ids: Set<String>) { attempts.keys.retainAll(ids) }

    companion object {
        const val QUEUED = "QUEUED"
        const val WAIT_ACK = "WAIT_ACK"
        const val LIMIT = 128
        fun pending(message: ChatMessage) = message.outgoing && message.wire.isNotEmpty() &&
            (message.delivery == QUEUED || message.delivery == WAIT_ACK)
    }
}
