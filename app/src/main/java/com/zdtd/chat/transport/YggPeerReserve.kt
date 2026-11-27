package com.zdtd.chat.transport

/** Только кандидаты каталога; встроенные пиры и подтверждённые линки не удаляем. */
internal class YggPeerReserve(seeds: Collection<String>) {
    private data class Dial(val candidate: YggCandidate, val since: Long)

    private val seedIds = seeds.mapNotNull(YggPeerDirectory::endpointId).toSet()
    private val managed = LinkedHashMap<String, Dial>()
    private val tried = HashSet<String>()

    val size: Int get() = managed.size

    fun retryRoundIfExhausted(candidates: List<YggCandidate>) {
        tried.retainAll(candidates.mapTo(HashSet()) { it.endpoint })
        if (candidates.none { it.endpoint !in tried && it.endpoint !in seedIds }) tried.clear()
    }

    fun update(
        candidates: List<YggCandidate>,
        confirmed: Set<String>,
        now: Long,
        add: (String) -> Boolean,
        remove: (String) -> Boolean,
    ) {
        val live = confirmed.mapNotNull(YggPeerDirectory::endpointId).toSet()
        val iterator = managed.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val (id, dial) = entry
            if (id in live) {
                entry.setValue(dial.copy(since = now))
            } else if (now - dial.since >= CONFIRM_GRACE_MS && remove(dial.candidate.dialUri)) {
                iterator.remove()
            }
        }
        if (live.size >= TARGET_LINKS) return
        val pending = managed.keys.count { it !in live }
        val slots = minOf(MAX_RESERVE - size, TARGET_LINKS - live.size - pending)
        if (slots <= 0) return

        val activeKeys = managed.values.mapTo(HashSet()) { it.candidate.key }
        candidates.asSequence()
            .filter { it.endpoint !in seedIds && it.endpoint !in managed && it.endpoint !in live }
            .filter { it.key !in activeKeys && it.endpoint !in tried }
            .distinctBy { it.key }
            .take(slots)
            .forEach { candidate ->
                tried += candidate.endpoint
                if (add(candidate.dialUri)) managed[candidate.endpoint] = Dial(candidate, now)
            }
    }

    companion object {
        const val TARGET_LINKS = 2
        private const val MAX_RESERVE = 4
        internal const val CONFIRM_GRACE_MS = 16_000L
    }
}
