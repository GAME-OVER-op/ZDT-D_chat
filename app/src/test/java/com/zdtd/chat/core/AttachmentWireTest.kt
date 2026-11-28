package com.zdtd.chat.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class AttachmentWireTest {
    private val id = "ab".repeat(16)

    @Test fun inlineUsesLegacyReadableLayoutAndFitsInDatagram() {
        val bytes = ByteArray(AttachmentWire.SINGLE_FRAME_BYTES) { it.toByte() }
        val filename = "界".repeat(120)
        val total = AttachmentWire.partCount(bytes.size)
        assertEquals(1, total)
        val payload = AttachmentWire.encode(id, filename, "application/octet-stream", bytes, 0, total)
        val fields = checkNotNull(FieldCodec.decode(payload, 7))
        // The old decoder accepted a single part sized up to the legacy 32,000-byte stride.
        assertEquals(1, (fields[3].toInt() + 31_999) / 32_000)
        assertArrayEquals(bytes, AttachmentWire.decode(fields)?.bytes)

        val frame = ChatFrame("FILE", AutoConfig.ROOM_ID, id, "aa".repeat(32), "bb".repeat(32),
            ConversationCipher.seal(payload, ByteArray(32)), 1_700_000_000_000L, "x".repeat(86))
        val wire = ChatProtocol.encode(frame)
        assertTrue(wire.toByteArray(Charsets.UTF_8).size <= 65_507)
        assertNotNull(ChatProtocol.decode(wire, AutoConfig.ROOM_ID))
    }

    @Test fun multipartRejectsWrongLengthAndAcceptsLegacyStride() {
        val bytes = ByteArray(AttachmentWire.SINGLE_FRAME_BYTES + 1) { it.toByte() }
        val total = AttachmentWire.partCount(bytes.size)
        assertEquals(2, total)
        val fields = checkNotNull(FieldCodec.decode(AttachmentWire.encode(id, "video.mp4", "video/mp4", bytes, 1, total), 7))
        assertArrayEquals(bytes.copyOfRange(AttachmentWire.CHUNK_BYTES, bytes.size), AttachmentWire.decode(fields)?.bytes)
        assertNull(AttachmentWire.decode(fields.toMutableList().apply { set(4, "0") }))
        assertNull(AttachmentWire.decode(fields.toMutableList().apply { set(5, "99999999") }))

        val legacyTail = ByteArray(3) { 4 }
        val legacy = listOf(id, "video.mp4", "video/mp4", "32003", "1", "2", Base64.getEncoder().encodeToString(legacyTail))
        assertArrayEquals(legacyTail, AttachmentWire.decode(legacy)?.bytes)
    }

    @Test fun receiptIsDistinctFromFileData() {
        val receipt = AttachmentWire.receipt(id)
        assertEquals(id, AttachmentWire.receiptId(receipt))
        assertNull(FieldCodec.decode(receipt, 7))
        assertNull(AttachmentWire.receiptId(AttachmentWire.receipt("invalid")))
    }
}
