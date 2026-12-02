package com.zdtd.chat.core

import com.zdtd.chat.crypto.Ed25519
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class ChatProtocolTest {
    companion object {
        private const val SEP = '\u001E'
        private const val ROOM = "zdtd-community-general"
        private const val TEXT = "Привет, мир!\nвторая строка\u001Eразделитель\t🙂"

        private val seed = hex("00112233445566778899aabbccddeeff00112233445566778899aabbccddeeff")
        private val publicHex = Ed25519.publicKeyFromSeed(seed).toHex()
        private val otherPublicHex =
            Ed25519.publicKeyFromSeed(hex("ffeeddccbbaa99887766554433221100ffeeddccbbaa99887766554433221100")).toHex()

        private fun hex(value: String): ByteArray {
            val result = ByteArray(value.length / 2)
            for (i in result.indices) {
                result[i] = value.substring(i * 2, i * 2 + 2).toInt(16).toByte()
            }
            return result
        }

        private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

        private fun b64(value: String): String = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(value.toByteArray(Charsets.UTF_8))

        private fun unsignedFrame(
            text: String = TEXT,
            room: String = ROOM,
            type: String = "MSG"
        ) = ChatFrame(
            type = type,
            room = room,
            id = "id-123",
            fromKeyHex = publicHex,
            toKeyHex = "",
            text = text,
            timestampMs = 1_700_000_000_000L,
            signature = ""
        )
    }

    @Test
    fun roundtripPreservesUnicodeAndSignature() {
        val signed = ChatProtocol.sign(unsignedFrame(), seed)
        val raw = ChatProtocol.encode(signed)

        assertEquals(8, raw.count { it == SEP })
        assertFalse(raw.contains('\n'))
        assertFalse(raw.contains("Привет"))

        val decoded = ChatProtocol.decode(raw, ROOM)
        assertNotNull(decoded)
        assertEquals(signed, decoded)
        assertTrue(ChatProtocol.verify(decoded!!))
    }

    @Test
    fun tamperingInvalidatesSignature() {
        val signed = ChatProtocol.sign(unsignedFrame(), seed)
        assertTrue(ChatProtocol.verify(signed))
        assertFalse(ChatProtocol.verify(signed.copy(text = "$TEXT!")))
        assertFalse(ChatProtocol.verify(signed.copy(fromKeyHex = otherPublicHex)))
        assertFalse(ChatProtocol.verify(signed.copy(toKeyHex = otherPublicHex)))
        assertFalse(ChatProtocol.verify(signed.copy(room = "another-room")))
        assertFalse(ChatProtocol.verify(signed.copy(id = "id-other")))
        assertFalse(ChatProtocol.verify(signed.copy(timestampMs = signed.timestampMs + 1)))
        assertFalse(ChatProtocol.verify(signed.copy(signature = "AAAA")))
    }

    @Test
    fun decodeRejectsForeignRoomAndBrokenStrings() {
        val raw = ChatProtocol.encode(ChatProtocol.sign(unsignedFrame(), seed))
        assertNotNull(ChatProtocol.decode(raw, ROOM))
        assertNull(ChatProtocol.decode(raw, "another-room"))

        val badTimestamp = listOf(
            "ZDTC1", b64("MSG"), b64(ROOM), b64("id-123"), publicHex, "",
            b64(TEXT), "not-a-number", b64("signature")
        ).joinToString(SEP.toString())
        val badBase64 = listOf(
            "ZDTC1", "@@@", b64(ROOM), b64("id-123"), publicHex, "",
            b64(TEXT), "1700000000000", b64("signature")
        ).joinToString(SEP.toString())

        for (broken in listOf("", "garbage", "ZDTC1", raw.replace("ZDTC1", "BAD"), raw + SEP + "extra", badTimestamp, badBase64)) {
            assertNull(ChatProtocol.decode(broken, ROOM))
        }
        // Corrupt input must never throw, whatever it looks like.
        ChatProtocol.decode(raw.dropLast(3), ROOM)
        ChatProtocol.decode("\u0000\u001E".repeat(20), ROOM)
    }

    @Test
    fun malformedFramesAreNotVerified() {
        val frame = unsignedFrame()
        assertFalse(ChatProtocol.verify(frame.copy(signature = "@@@")))
        assertFalse(ChatProtocol.verify(frame.copy(signature = "AAAA")))
        assertFalse(ChatProtocol.verify(frame.copy(fromKeyHex = "abc")))
        assertFalse(ChatProtocol.verify(frame.copy(fromKeyHex = publicHex.dropLast(2) + "zz")))
        assertFalse(ChatProtocol.verify(frame.copy(room = "")))
        assertFalse(ChatProtocol.verify(frame.copy(id = "")))
    }

    @Test
    fun newIdIsRandomHex() {
        val first = ChatProtocol.newId()
        val second = ChatProtocol.newId()
        assertEquals(32, first.length)
        assertTrue(first.matches(Regex("[0-9a-f]{32}")))
        assertTrue(second.matches(Regex("[0-9a-f]{32}")))
        assertFalse(first == second)
    }

    @Test
    fun validTypesIncludeServiceAndHistoryFrames() {
        assertTrue(ChatProtocol.VALID_TYPES.containsAll(
            listOf("MSG", "HELLO", "ACK", "REACTION", "PROFILE", "FILE", "HISTORY_REQ", "HISTORY")
        ))

        for (type in ChatProtocol.VALID_TYPES) {
            val unsigned = unsignedFrame(type = type)
            val addressed = type in setOf("PING", "PONG", ConversationKeySync.QUERY, ConversationKeySync.REPLY, ContactInvitation.ACCEPT)
            if (addressed) assertFalse(ChatProtocol.verify(ChatProtocol.sign(unsigned, seed)))
            val signed = ChatProtocol.sign(if (addressed) unsigned.copy(toKeyHex = "ab".repeat(32)) else unsigned, seed)
            assertTrue(type, ChatProtocol.verify(signed))
            assertEquals(type, signed, ChatProtocol.decode(ChatProtocol.encode(signed), ROOM))
        }
    }

    @Test
    fun textLimitDependsOnFrameType() {
        val shortLimit = AutoConfig.MAX_SHORT_TEXT_CHARS
        val longLimit = AutoConfig.MAX_LONG_TEXT_CHARS
        assertEquals(4000, shortLimit)
        assertEquals(150000, longLimit)

        for (type in listOf("HELLO", "ACK", "REACTION")) {
            assertTrue(type, ChatProtocol.verify(ChatProtocol.sign(unsignedFrame(type = type, text = "x".repeat(shortLimit)), seed)))
            assertFalse(type, ChatProtocol.verify(ChatProtocol.sign(unsignedFrame(type = type, text = "x".repeat(shortLimit + 1)), seed)))
        }
        for (type in listOf("MSG", ReplyPayload.TYPE, "ROOM_MSG")) {
            assertTrue(type, ChatProtocol.verify(ChatProtocol.sign(unsignedFrame(type = type, text = "x".repeat(16_000)), seed)))
            assertFalse(type, ChatProtocol.verify(ChatProtocol.sign(unsignedFrame(type = type, text = "x".repeat(16_001)), seed)))
        }
        for (type in listOf("PROFILE", "FILE", "HISTORY_REQ", "HISTORY")) {
            assertTrue(type, ChatProtocol.verify(ChatProtocol.sign(unsignedFrame(type = type, text = "x".repeat(longLimit)), seed)))
            assertFalse(type, ChatProtocol.verify(ChatProtocol.sign(unsignedFrame(type = type, text = "x".repeat(longLimit + 1)), seed)))
        }
    }

    @Test
    fun largeFrameFitsMaxFrameBytesAndOversizedRawIsRejected() {
        assertEquals(256000, AutoConfig.MAX_FRAME_BYTES)

        val large = ChatProtocol.sign(unsignedFrame(type = "FILE", text = "x".repeat(150_000)), seed)
        val raw = ChatProtocol.encode(large)
        assertTrue(raw.length <= AutoConfig.MAX_FRAME_BYTES)
        assertEquals(large, ChatProtocol.decode(raw, ROOM))

        assertNull(ChatProtocol.decode("A".repeat(AutoConfig.MAX_FRAME_BYTES + 1), ROOM))
    }

    @Test
    fun serviceFieldFormatsAreDecodedByFieldCodec() {
        val profile = FieldCodec.encode(listOf("Имя", "статус", "avatar", "42"))
        assertEquals(
            listOf("Имя", "статус", "avatar", "42"),
            FieldCodec.decode(profile, 4)
        )
        val reaction = FieldCodec.encode(listOf("msg-1", "👍"))
        assertEquals(listOf("msg-1", "👍"), FieldCodec.decode(reaction, 2))
        val file = FieldCodec.encode(listOf("tr-1", "a.txt", "text/plain", "10", "0", "2", "YQ", "FILE"))
        assertEquals(8, FieldCodec.decode(file, 8)?.size)
        val history = FieldCodec.encode(listOf("req-1", "1234", "3"))
        assertEquals(listOf("req-1", "1234", "3"), FieldCodec.decode(history, 3))
    }
}
