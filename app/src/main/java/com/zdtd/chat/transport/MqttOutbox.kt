package com.zdtd.chat.transport

/** Подписанный кадр, ожидающий повторной отправки после восстановления соединения. */
internal data class MqttPendingFrame(
    val id: String,
    val payload: ByteArray,
    val createdAtMs: Long,
)

/**
 * Ограниченная очередь кадров на время разрыва. Один кадр на id, TTL и вытеснение
 * самого старого; ничего не обещает вызывающему об успешной доставке.
 */
internal class MqttOutbox(
    private val capacity: Int = 128,
    private val ttlMs: Long = 60_000L,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val entries = LinkedHashMap<String, MqttPendingFrame>()

    @Synchronized
    fun add(id: String, payload: ByteArray) {
        if (id.isBlank() || capacity <= 0) return
        pruneLocked()
        entries.remove(id)
        entries[id] = MqttPendingFrame(id, payload.copyOf(), clockMs())
        while (entries.size > capacity) {
            val eldest = entries.keys.firstOrNull() ?: break
            entries.remove(eldest)
        }
    }

    /** Забирает все непросроченные кадры; повторная отправка — задача вызывающего. */
    @Synchronized
    fun drain(): List<MqttPendingFrame> {
        pruneLocked()
        val result = entries.values.toList()
        entries.clear()
        return result
    }

    @Synchronized
    fun clear() {
        entries.clear()
    }

    private fun pruneLocked() {
        val cutoff = clockMs() - ttlMs
        val iterator = entries.values.iterator()
        while (iterator.hasNext()) {
            if (iterator.next().createdAtMs < cutoff) iterator.remove()
        }
    }
}
