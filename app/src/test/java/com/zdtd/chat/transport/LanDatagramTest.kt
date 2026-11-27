package com.zdtd.chat.transport

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import org.junit.Assert.assertArrayEquals
import org.junit.Test

class LanDatagramTest {
    @Test fun shortDiscoveryPacketDoesNotShortenTheNextReceive() {
        val host = InetAddress.getLoopbackAddress()
        DatagramSocket(0, host).use { target ->
            target.soTimeout = 2_000
            DatagramSocket(0, host).use { source ->
                val buffer = ByteArray(256)
                val packet = DatagramPacket(buffer, buffer.size)
                for (data in listOf(byteArrayOf(7), ByteArray(128) { it.toByte() })) {
                    source.send(DatagramPacket(data, data.size, host, target.localPort))
                    receiveLanDatagram(target, packet, buffer.size)
                    assertArrayEquals(data, packet.data.copyOf(packet.length))
                }
            }
        }
    }
}
