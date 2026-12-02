package com.zdtd.chat.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.RandomAccessFile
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

    @Test fun signedV2PartFitsEncryptedDatagramAndCannotBeChanged() {
        val bytes = ByteArray(AttachmentWire.SINGLE_FRAME_BYTES) { it.toByte() }
        val manifest = AttachmentWire.v2Manifest(id, "界".repeat(120), "application/octet-stream", bytes.size,
            AttachmentWire.sha256(bytes.inputStream()))
        val key = ByteArray(32)
        val seed = ByteArray(32) { 3 }
        val sender = with(AttachmentWire) { com.zdtd.chat.crypto.Ed25519.publicKeyFromSeed(seed).toHex() }
        val payload = ConversationCipher.seal(AttachmentWire.encodePart(manifest, 0, bytes), key)
        val signed = ChatProtocol.sign(ChatFrame("FILE", AutoConfig.ROOM_ID, id, sender, "bb".repeat(32), payload,
            1_700_000_000_000L, ""), seed)
        val wire = ChatProtocol.encode(signed)
        assertTrue(wire.toByteArray(Charsets.UTF_8).size <= 65_507)
        val decoded = checkNotNull(ChatProtocol.decode(wire, AutoConfig.ROOM_ID))
        assertTrue(ChatProtocol.verify(decoded))
        assertFalse(ChatProtocol.verify(decoded.copy(text = payload.dropLast(1))))
        val part = checkNotNull(AttachmentWire.decodePart(checkNotNull(ConversationCipher.open(decoded.text, key))))
        assertEquals(manifest, part.manifest)
        assertArrayEquals(bytes, part.bytes)
    }

    @Test fun assemblesLargeFileOnDiskOutOfOrderAndDetectsCorruption() {
        val source = kotlin.io.path.createTempFile("attachment-source").toFile()
        val target = kotlin.io.path.createTempFile("attachment-target").toFile()
        try {
            val size = MediaGuard.MAX_BYTES + 123_456
            RandomAccessFile(source, "rw").use {
                it.setLength(size.toLong())
                it.writeInt(42)
                it.seek(size.toLong() - 4)
                it.writeInt(43)
            }
            val sha256 = source.inputStream().use(AttachmentWire::sha256)
            val manifest = AttachmentWire.v2Manifest(id, "large.bin", "application/octet-stream", size, sha256)
            val assembly = AttachmentWire.Assembly(target, manifest)
            RandomAccessFile(source, "r").use { input ->
                fun part(index: Int): AttachmentWire.Chunk = checkNotNull(AttachmentWire.decodePart(
                    AttachmentWire.encodePart(manifest, index, AttachmentWire.readPart(input, manifest, index))))
                val omitted = manifest.total - 1
                for (index in omitted - 1 downTo 0) assertTrue(assembly.add(part(index)))
                assertFalse(assembly.add(part(0)))
                assertFalse(assembly.verify())
                val feedback = AttachmentWire.Control.Missing(manifest.reference, assembly.missing())
                val decoded = AttachmentWire.decodeControl(AttachmentWire.encodeControl(feedback)) as AttachmentWire.Control.Missing
                assertEquals(1, decoded.parts.cardinality())
                assertTrue(decoded.parts[omitted])
                assertTrue(assembly.add(part(omitted)))
            }
            assertTrue(assembly.verify())
            RandomAccessFile(target, "rw").use { it.write(255) }
            assertFalse(assembly.verify())
        } finally {
            source.delete()
            target.delete()
        }
    }

    @Test fun sendTimeoutScalesWithPartCountAndIsCapped() {
        val base = AttachmentWire.BASE_SEND_TIMEOUT_MS
        val perPart = AttachmentWire.PER_PART_TIMEOUT_MS
        val cap = AttachmentWire.MAX_SEND_TIMEOUT_MS
        assertEquals(base, AttachmentWire.sendTimeoutMs(0))
        assertEquals(base + perPart, AttachmentWire.sendTimeoutMs(1))
        assertEquals(base + 100 * perPart, AttachmentWire.sendTimeoutMs(100))
        // Среднее число частей ещё укладывается в лимит, большее — упирается в кап.
        assertTrue(base + 2_000 * perPart > cap)
        assertEquals(cap, AttachmentWire.sendTimeoutMs(2_000))
        assertEquals(cap, AttachmentWire.sendTimeoutMs(Int.MAX_VALUE))
    }

    @Test fun legacyLimitAndV2GeometryAreEnforced() {
        val bytes = ByteArray(AttachmentWire.CHUNK_BYTES)
        val manifest = AttachmentWire.v2Manifest(id, "large.bin", "application/octet-stream", AttachmentWire.MAX_BYTES, "0".repeat(64))
        val payload = AttachmentWire.encodePart(manifest, 0, bytes)
        val fields = checkNotNull(FieldCodec.decode(payload, 9))
        assertNotNull(AttachmentWire.decodePart(payload))
        assertNull(AttachmentWire.decodePart(FieldCodec.encode(fields.toMutableList().apply {
            set(4, (AttachmentWire.MAX_BYTES + 1).toString())
        })))
        assertNull(AttachmentWire.decodePart(FieldCodec.encode(fields.toMutableList().apply { set(6, "2") })))
        assertNull(AttachmentWire.decodePart(FieldCodec.encode(fields.toMutableList().apply { set(7, "0".repeat(63)) })))
        val invalidLegacy = listOf(id, "large.bin", "application/octet-stream", (MediaGuard.MAX_BYTES + 1).toString(),
            "0", AttachmentWire.partCount(MediaGuard.MAX_BYTES + 1).toString(), Base64.getEncoder().encodeToString(bytes))
        assertNull(AttachmentWire.decodePart(FieldCodec.encode(invalidLegacy)))
    }
}
