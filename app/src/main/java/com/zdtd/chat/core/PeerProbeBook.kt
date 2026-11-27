package com.zdtd.chat.core

/** Only a signed response from the intended peer to a live nonce counts as a ping. */
internal class PeerProbeBook {
    private data class Pending(val nonce: String, val sent: Long)
    private data class Sample(val elapsed: Long, val latency: PeerLatency)
    private val pending = HashMap<String, Pending>()
    private val samples = HashMap<String, Sample>()
    private var cursor = 0

    @Synchronized
    fun select(online: List<String>, now: Long): List<String> {
        pending.entries.removeAll { now - it.value.sent >= TIMEOUT }
        samples.entries.removeAll { now - it.value.elapsed >= RETENTION }
        if (online.isEmpty()) return emptyList()
        val start = cursor % online.size
        val result = (0 until minOf(8, online.size)).map { online[(start + it) % online.size] }
        cursor = (start + result.size) % online.size
        return result
    }

    @Synchronized
    fun start(peer: String, nonce: String, now: Long) {
        pending[peer] = Pending(nonce, now)
    }

    @Synchronized
    fun accept(peer: String, nonce: String, now: Long, transport: String): Boolean {
        val request = pending[peer] ?: return false
        val rtt = now - request.sent
        if (request.nonce != nonce || rtt !in 0 until TIMEOUT) return false
        pending.remove(peer)
        samples[peer] = Sample(now, PeerLatency(rtt, transport))
        return true
    }

    @Synchronized
    fun snapshot(now: Long): Map<String, PeerLatency> = samples
        .filterValues { now - it.elapsed < RETENTION }.mapValues { it.value.latency }

    @Synchronized
    fun clear() { pending.clear(); samples.clear(); cursor = 0 }

    private companion object {
        const val TIMEOUT = 8_000L
        const val RETENTION = 75_000L
    }
}
