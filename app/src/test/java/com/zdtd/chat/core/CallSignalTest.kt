package com.zdtd.chat.core

import org.junit.Assert.*
import org.junit.Test

class CallSignalTest {
    private val alice = "ab".repeat(32)
    private val bob = "bc".repeat(32)
    private val secret = ByteArray(32) { 3 }
    private val one = "11".repeat(16)
    private val two = "22".repeat(16)
    private val three = "33".repeat(16)
    private val audio = "v=0\r\na=fingerprint:sha-256 AB:CD\r\nm=audio 9 UDP/TLS/RTP/SAVPF 111\r\n"

    @Test fun callSignalBindsKeyAndAddressedIdentities() {
        val offer = CallSignal(CallSignal.PRIVATE_SCOPE, one, two, three, CallAction.OFFER, audio)
        val frame = ChatFrame(CallSignal.TYPE, AutoConfig.ROOM_ID, one, alice, bob, checkNotNull(offer.seal(alice, bob, secret)), 123, "")
        assertEquals(offer, CallSignal.open(frame) { _, _ -> secret })
        assertNull(CallSignal.open(frame.copy(toKeyHex = alice)) { _, _ -> secret })
        assertNull(CallSignal.open(frame.copy(fromKeyHex = bob)) { _, _ -> secret })
        assertNull(CallSignal.open(frame) { _, _ -> ByteArray(32) })
        assertNull(CallSignal.open(frame) { _, _ -> null })
        assertFalse(frame.text.contains("fingerprint"))
        assertNull(CallSignal.open(frame.copy(text = FieldCodec.encode(listOf("private", ChatContentCipher.seal(audio))))) { _, _ -> secret })
    }

    @Test fun noPlainRtpOrTurnCandidateInCallProtocol() {
        val offer = CallSignal(CallSignal.PRIVATE_SCOPE, one, two, three, CallAction.OFFER, audio)
        assertNull(offer.copy(sdp = audio.replace("UDP/TLS/RTP/SAVPF", "RTP/AVP")).seal(alice, bob, secret))
        assertNull(offer.copy(sdp = audio + "a=crypto:1 AES_CM_128_HMAC_SHA1_80 any\r\n").seal(alice, bob, secret))
        val host = CallIce("0", 0, "candidate:1 1 udp 123 192.0.2.1 3456 typ host")
        assertEquals(host, CallIce.decode(host.encode()))
        assertNull(CallIce.decode(host.copy(value = host.value.replace("host", "relay")).encode()))
        assertNull(CallIce.decode(host.copy(value = host.value.replace("udp", "tcp")).encode()))
        val tcp = host.copy(value = host.value.replace("udp", "tcp") + " tcptype passive generation 0")
        assertEquals(tcp, CallIce.decode(tcp.encode()))
        assertNull(CallIce.decode(tcp.copy(value = tcp.value.replace("passive", "invalid")).encode()))
        assertNotNull(offer.copy(sdp = audio.replace("UDP/TLS/RTP/SAVPF", "TCP/TLS/RTP/SAVPF") +
            "a=${tcp.value}\r\n").seal(alice, bob, secret))
        assertFalse(CallSignal.validTime(100, 60_000))
    }

    @Test fun roomPresenceIsEncryptedAndOnlyDescriptionsOrIceAreAddressed() {
        val room = ProtectedRoom.create("Тест")
        val join = CallSignal(room.id, room.id, one, "", CallAction.JOIN)
        assertNotNull(join.seal(alice, "", room.callControlKey()))
        assertNull(join.seal(alice, bob, room.callControlKey()))
        assertNull(join.copy(call = one).seal(alice, "", room.callControlKey()))
        assertTrue(CallSignal.offersInRoom(alice, bob))
        assertFalse(CallSignal.offersInRoom(bob, alice))
    }
}
