package com.zdtd.chat.transport

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MqttOutboxTest {

    @Test
    fun boundedOutboxKeepsNewestFramesAndDeduplicatesById() {
        var now = 1_000L
        val outbox = MqttOutbox(capacity = 2, ttlMs = 10_000L, clockMs = { now })
        outbox.add("a", byteArrayOf(1))
        outbox.add("b", byteArrayOf(2))
        outbox.add("a", byteArrayOf(3)) // заменяем старую версию того же кадра
        outbox.add("c", byteArrayOf(4))

        val pending = outbox.drain()
        assertEquals(2, pending.size)
        assertEquals(listOf("a", "c"), pending.map { it.id })
        assertArrayEquals(byteArrayOf(3), pending[0].payload)
        assertTrue(outbox.drain().isEmpty())
    }

    @Test
    fun expiredFramesAreNeverReplayed() {
        var now = 50_000L
        val outbox = MqttOutbox(capacity = 8, ttlMs = 1_000L, clockMs = { now })
        outbox.add("old", byteArrayOf(1))
        now += 1_001L
        outbox.add("fresh", byteArrayOf(2))
        val pending = outbox.drain()
        assertEquals(listOf("fresh"), pending.map { it.id })
    }

    @Test
    fun payloadIsCopiedAndBlankIdsAreIgnored() {
        val source = byteArrayOf(7, 8, 9)
        val outbox = MqttOutbox(clockMs = { 0L })
        outbox.add(" ", source)
        source[0] = 0
        outbox.add("id", source)
        val pending = outbox.drain()
        assertEquals(1, pending.size)
        assertArrayEquals(byteArrayOf(0, 8, 9), pending[0].payload)
    }
}
