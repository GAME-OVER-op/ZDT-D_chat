package com.zdtd.chat.transport

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

class MqttCodecTest {

    @Test
    fun remainingLengthUsesMqttVariableByteEncoding() {
        assertArrayEquals(byteArrayOf(0x00), MqttCodec.encodeRemainingLength(0))
        assertArrayEquals(byteArrayOf(0x7f), MqttCodec.encodeRemainingLength(127))
        assertArrayEquals(byteArrayOf(0x80.toByte(), 0x01), MqttCodec.encodeRemainingLength(128))
        assertArrayEquals(byteArrayOf(0xff.toByte(), 0xff.toByte(), 0x7f), MqttCodec.encodeRemainingLength(2_097_151))
    }

    @Test
    fun connectAndSubscribeAreWellFormed() {
        val connect = MqttCodec.encodeConnect("zdtd-client", 60)
        assertEquals(0x10, connect[0].toInt() and 0xff)
        assertArrayEquals(
            byteArrayOf(0x00, 0x04, 'M'.code.toByte(), 'Q'.code.toByte(), 'T'.code.toByte(), 'T'.code.toByte(), 0x04, 0x02, 0x00, 0x3c),
            connect.copyOfRange(2, 12)
        )

        val subscribe = MqttCodec.encodeSubscribe("zdtd/chat/v1/room", 7)
        assertEquals(0x82, subscribe[0].toInt() and 0xff)
        assertEquals(0x00, subscribe[2].toInt())
        assertEquals(0x07, subscribe[3].toInt())
        val parsed = MqttCodec.readPacket(ByteArrayInputStream(subscribe))
        assertEquals(0x8, parsed.type)
        assertTrue(parsed.payload.size > 4)
    }

    @Test
    fun publishRoundtripKeepsTopicAndBinaryPayload() {
        val payload = byteArrayOf(0x00, 0x01, 0x7f, 0x80.toByte(), 0xff.toByte())
        val encoded = MqttCodec.encodePublish("zdtd/chat/v1/room", payload)
        val packet = MqttCodec.readPacket(ByteArrayInputStream(encoded))
        val parsed = MqttCodec.parsePublish(packet)
        assertNotNull(parsed)
        assertEquals("zdtd/chat/v1/room", parsed!!.first)
        assertArrayEquals(payload, parsed.second)
    }

    @Test
    fun connackIsAcceptedOnlyWhenReturnCodeIsZero() {
        assertTrue(MqttCodec.isConnack(MqttCodec.Packet(0x2, byteArrayOf(0x00, 0x00))))
        assertEquals(
            false,
            MqttCodec.isConnack(MqttCodec.Packet(0x2, byteArrayOf(0x00, 0x05)))
        )
    }
}
