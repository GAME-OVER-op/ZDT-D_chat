package com.zdtd.chat.transport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MqttBrokerPolicyTest {

    @Test
    fun brokersAreIndependentWithTlsFirstAndCompatibleFallback() {
        val brokers = MqttBrokerPolicy.BROKERS
        assertTrue(brokers.size >= 3)
        assertTrue(brokers.first().tls)
        assertEquals(brokers.size, brokers.map { it.host to it.port }.toSet().size)
        assertTrue(brokers.any { it.host == "broker.emqx.io" })
    }

    @Test
    fun nextBrokerWrapsAroundAndHandlesDegenerateSizes() {
        val size = MqttBrokerPolicy.BROKERS.size
        assertEquals(1, MqttBrokerPolicy.nextIndex(0, size))
        assertEquals(0, MqttBrokerPolicy.nextIndex(size - 1, size))
        assertEquals(2, MqttBrokerPolicy.nextIndex(6, 5))
        assertEquals(0, MqttBrokerPolicy.nextIndex(0, 1))
        assertEquals(0, MqttBrokerPolicy.nextIndex(0, 0))
    }

    @Test
    fun backoffIsExponentialCappedAndJitterIsBounded() {
        val fixed = { 1.0 }
        assertEquals(1_000L, MqttBrokerPolicy.backoffMs(0, fixed))
        assertEquals(1_000L, MqttBrokerPolicy.backoffMs(1, fixed))
        assertEquals(2_000L, MqttBrokerPolicy.backoffMs(2, fixed))
        assertEquals(8_000L, MqttBrokerPolicy.backoffMs(4, fixed))
        assertEquals(MqttBrokerPolicy.MAX_BACKOFF_MS, MqttBrokerPolicy.backoffMs(50, fixed))
        assertEquals(800L, MqttBrokerPolicy.backoffMs(1) { 0.1 })
        assertEquals(1_200L, MqttBrokerPolicy.backoffMs(1) { 9.0 })
    }
}
