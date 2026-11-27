package com.zdtd.chat.transport

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.InputStream

/** Минимальный MQTT 3.1.1: только CONNECT/SUBSCRIBE/PUBLISH/PINGREQ QoS 0. */
internal object MqttCodec {

    data class Packet(val type: Int, val payload: ByteArray)

    fun encodeRemainingLength(length: Int): ByteArray {
        val out = ByteArrayOutputStream()
        var value = length
        do {
            var digit = value and 0x7f
            value = value shr 7
            if (value > 0) digit = digit or 0x80
            out.write(digit)
        } while (value > 0)
        return out.toByteArray()
    }

    private fun utf8(value: String): ByteArray {
        val bytes = value.toByteArray(Charsets.UTF_8)
        val out = ByteArrayOutputStream()
        out.write((bytes.size shr 8) and 0xff)
        out.write(bytes.size and 0xff)
        out.write(bytes)
        return out.toByteArray()
    }

    fun encodeConnect(clientId: String, keepAliveSeconds: Int = 60): ByteArray {
        val variable = ByteArrayOutputStream().apply {
            write(0x00); write(0x04)
            write('M'.code); write('Q'.code); write('T'.code); write('T'.code)
            write(0x04) // protocol level 3.1.1
            write(0x02) // clean session
            write((keepAliveSeconds shr 8) and 0xff)
            write(keepAliveSeconds and 0xff)
            write(utf8(clientId))
        }.toByteArray()
        return byteArrayOf(0x10) + encodeRemainingLength(variable.size) + variable
    }

    fun encodeSubscribe(topic: String, packetId: Int = 1): ByteArray {
        val body = ByteArrayOutputStream().apply {
            write((packetId shr 8) and 0xff)
            write(packetId and 0xff)
            write(utf8(topic))
            write(0x00) // QoS 0
        }.toByteArray()
        return byteArrayOf(0x82.toByte()) + encodeRemainingLength(body.size) + body
    }

    fun encodePublish(topic: String, payload: ByteArray): ByteArray {
        val body = ByteArrayOutputStream().apply {
            write(utf8(topic))
            write(payload)
        }.toByteArray()
        return byteArrayOf(0x30) + encodeRemainingLength(body.size) + body
    }

    fun encodePing(): ByteArray = byteArrayOf(0xC0.toByte(), 0x00)

    /** Читает один полный MQTT-пакет из потока; бросает EOFException на закрытии сокета. */
    fun readPacket(input: InputStream): Packet {
        val data = DataInputStream(input)
        val first = data.readUnsignedByte()
        var multiplier = 1
        var remaining = 0
        var digit: Int
        do {
            digit = data.readUnsignedByte()
            remaining += (digit and 0x7f) * multiplier
            multiplier *= 128
            check(multiplier <= 128 * 128 * 128) { "sizeof remaining length" }
        } while ((digit and 0x80) != 0)
        check(remaining in 0..MAX_PACKET_BYTES) { "packet size $remaining" }
        val body = ByteArray(remaining)
        data.readFully(body)
        return Packet(first shr 4, body)
    }

    /** PUBLISH → (topic, payload). Для QoS 0 в теле нет packet id. */
    fun parsePublish(packet: Packet): Pair<String, ByteArray>? {
        if (packet.type != 0x3) return null
        val body = packet.payload
        if (body.size < 2) return null
        val length = ((body[0].toInt() and 0xff) shl 8) or (body[1].toInt() and 0xff)
        if (length > body.size - 2) return null
        val topic = String(body, 2, length, Charsets.UTF_8)
        return topic to body.copyOfRange(2 + length, body.size)
    }

    fun isConnack(packet: Packet): Boolean =
        packet.type == 0x2 && packet.payload.size >= 2 && packet.payload[1].toInt() == 0

    private const val MAX_PACKET_BYTES = 256 * 1024
}
