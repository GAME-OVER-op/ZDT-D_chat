package com.zdtd.chat.transport

/** Один независимый MQTT-эндпоинт сообщества. */
internal data class MqttBroker(val host: String, val port: Int, val tls: Boolean)

/**
 * Чистые правила выбора брокера и задержки повтора — без сети и без Android API,
 * чтобы их можно было проверять обычными JVM-тестами.
 */
internal object MqttBrokerPolicy {

    /** TLS-брокеры идут первыми; последний endpoint — совместимый открытый брокер. */
    val BROKERS: List<MqttBroker> = listOf(
        MqttBroker("broker.emqx.io", 8883, true),
        MqttBroker("broker.hivemq.com", 8883, true),
        MqttBroker("test.mosquitto.org", 8883, true),
        MqttBroker("broker.emqx.io", 1883, false),
    )

    const val BASE_BACKOFF_MS = 1_000L
    const val MAX_BACKOFF_MS = 20_000L
    const val JITTER_MIN = 0.8
    const val JITTER_MAX = 1.2

    /** Индекс следующего брокера по кругу; корректно обрабатывает пустой список. */
    fun nextIndex(current: Int, size: Int): Int {
        if (size <= 0) return 0
        val safe = (current % size + size) % size
        return (safe + 1) % size
    }

    /**
     * Экспоненциальная задержка с потолком и джиттером. Jitter внедрён параметром,
     * поэтому тест может подставить детерминированное значение.
     */
    fun backoffMs(failures: Int, jitter: () -> Double = { Math.random() }): Long {
        val attempt = failures.coerceAtLeast(1)
        val exponent = minOf(attempt - 1, 20)
        val base = minOf(MAX_BACKOFF_MS, BASE_BACKOFF_MS shl exponent)
        val factor = jitter().coerceIn(JITTER_MIN, JITTER_MAX)
        return minOf(MAX_BACKOFF_MS, maxOf(1L, Math.round(base * factor)))
    }
}
