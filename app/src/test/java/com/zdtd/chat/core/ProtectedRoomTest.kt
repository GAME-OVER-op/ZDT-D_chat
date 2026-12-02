package com.zdtd.chat.core

import com.zdtd.chat.crypto.Ed25519
import org.junit.Assert.*
import org.junit.Test
import java.util.Base64

class ProtectedRoomTest {
    private val seed = ByteArray(32) { 17 }
    private val otherSeed = ByteArray(32) { 23 }
    private val author = publicKey(seed)
    private val other = publicKey(otherSeed)
    private val room = ProtectedRoom.create("Первое название")

    @Test
    fun legacyRoomTextAndInviteStillWorkButMetadataIsNotText() {
        val joined = checkNotNull(ProtectedRoom.join("Локальное имя", room.invite()))
        assertEquals(room.id, joined.id)
        assertEquals("Локальное имя", joined.name)
        val text = payload(room.seal(author, "Текст комнаты"))
        assertFalse(ProtectedRoom.isMetadata(text))
        assertEquals("Текст комнаты", joined.open(author, text))

        val change = sign(RoomMetadataField.NAME, 1, "Новое название")
        val encrypted = payload(room.sealMetadataUpdate(author, "", change))
        assertTrue(ProtectedRoom.isMetadata(encrypted))
        assertNull(joined.open(author, encrypted))
        assertNull(ProtectedRoom.create("Другая комната").openMetadata(author, "", encrypted))
        assertEquals("Новое название", joined.withMetadata(update(joined.openMetadata(author, "", encrypted))).name)
    }

    @Test
    fun relayKeepsOriginalAuthorAndCannotChangeRoomOrAddress() {
        val change = sign(RoomMetadataField.NAME, 1, "Подпись автора")
        val encrypted = payload(room.sealMetadataUpdate(other, author, change))
        assertEquals(author, update(room.openMetadata(other, author, encrypted)).revision.author)
        assertNull(room.openMetadata(other, "", encrypted))
        assertNull(room.openMetadata(author, author, encrypted))

        val falseSignature = sign(RoomMetadataField.NAME, 2, "Подмена", author, otherSeed)
        assertNull(room.openMetadata(other, "", payload(room.sealMetadataUpdate(other, "", falseSignature))))
        val anotherRoom = ProtectedRoom.create("Другая комната")
        assertNull(anotherRoom.openMetadata(other, "", payload(anotherRoom.sealMetadataUpdate(other, "", change))))
    }

    @Test
    fun independentRevisionsConvergeAndAvatarRemovalCannotBeReplayedOver() {
        val name = sign(RoomMetadataField.NAME, 40, "Имя А")
        val concurrent = sign(RoomMetadataField.NAME, 40, "Имя Б", other, otherSeed)
        val avatar = sign(RoomMetadataField.AVATAR, 20, pixels())
        val removed = sign(RoomMetadataField.AVATAR, 30, "", other, otherSeed)
        val first = room.withMetadata(name).withMetadata(avatar).withMetadata(concurrent).withMetadata(removed)
        val second = room.withMetadata(removed).withMetadata(concurrent).withMetadata(avatar).withMetadata(name)
        assertEquals(first.name, second.name)
        assertEquals("", first.avatarBase64)
        assertEquals("", second.avatarBase64)
        assertSame(second, second.withMetadata(avatar))

        val q = first.openMetadata(author, "", payload(first.sealMetadataQuery(author))) as RoomMetadataPacket.Query
        assertEquals(first.metadata(RoomMetadataField.NAME)?.revision, q.name)
        assertEquals(removed.revision, q.avatar)
    }

    @Test
    fun worstCaseRasterFitsLegacyFrameLimitAndRendersLocally() {
        val value = pixels()
        val avatar = sign(RoomMetadataField.AVATAR, System.currentTimeMillis(), value)
        val text = room.sealMetadataUpdate(author, other, avatar)
        assertTrue(text.length <= AutoConfig.maxTextChars("ROOM_MSG"))
        val frame = ChatProtocol.sign(ChatFrame("ROOM_MSG", "community", ChatProtocol.newId(), author,
            other, text, System.currentTimeMillis(), ""), seed)
        assertTrue(ChatProtocol.verify(checkNotNull(ChatProtocol.decode(ChatProtocol.encode(frame), "community"))))
        val received = room.withMetadata(update(room.openMetadata(author, other, payload(text))))
        val display = MediaGuard.inspect(Base64.getDecoder().decode(received.avatarBase64))
        assertEquals(MediaGuard.Type("image/png", AttachmentKind.IMAGE, RoomAvatar.SIDE, RoomAvatar.SIDE), display)
    }

    @Test
    fun encryptedStorageRestoresOnlyValidMetadataForSameRoomAndField() {
        val avatar = sign(RoomMetadataField.AVATAR, 1, pixels())
        val saved = room.saveMetadata(avatar)
        val rejoined = checkNotNull(ProtectedRoom.join("Локальное имя", room.invite()))
        val restored = rejoined.restoreMetadata(RoomMetadataField.AVATAR, saved)
        assertEquals(avatar.value, restored.metadata(RoomMetadataField.AVATAR)?.value)
        assertEquals("Локальное имя", restored.name)
        assertSame(room, room.restoreMetadata(RoomMetadataField.NAME, saved))
        val unrelated = ProtectedRoom.create("Другая комната")
        assertSame(unrelated, unrelated.restoreMetadata(RoomMetadataField.AVATAR, saved))
        assertSame(rejoined, rejoined.restoreMetadata(RoomMetadataField.AVATAR, "битая запись"))
    }

    @Test
    fun invalidNamesAndRastersAreRejected() {
        assertNull(ProtectedRoom.normalizeName(" \t\u202E  "))
        assertNull(ProtectedRoom.normalizeName("Ключ: ${room.invite()}"))
        assertEquals("Моя комната", ProtectedRoom.normalizeName("  Моя комната\u202e  "))
        assertEquals("a".repeat(47), ProtectedRoom.normalizeName("a".repeat(47) + "😀"))
        assertNull(RoomAvatar.pack(IntArray(4)))
        assertNull(RoomAvatar.pixels(pixels() + "A"))
        assertNull(RoomMetadataChange.sign(room.id, RoomMetadataField.AVATAR, 1, author, "file://image", seed))
        val transparent = RoomAvatar.pack(IntArray(RoomAvatar.SIDE * RoomAvatar.SIDE) { 0x00123456 })
        val transparentOtherRgb = RoomAvatar.pack(IntArray(RoomAvatar.SIDE * RoomAvatar.SIDE) { 0x00abcdef })
        assertEquals(transparent, transparentOtherRgb)
    }

    @Test
    fun historyIsBoundToRoomAndRecipient() {
        val room = ProtectedRoom.create("Тест")
        val token = ChatProtocol.newId()
        val guest = "ba".repeat(32)
        val batch = payload(room.sealHistory(author, guest, token, "signed-wire"))
        assertEquals(token to "signed-wire", room.openHistory(author, guest, batch))
        assertNull(room.openHistory(author, "ca".repeat(32), batch))
        assertNull(ProtectedRoom.create("Другая").openHistory(author, guest, batch))
        val known = ChatProtocol.newId()
        assertEquals(token to known, room.openHistory(guest, "", payload(room.sealHistory(guest, "", token, known))))
        assertNull(room.openHistory(guest, "", payload(room.sealHistory(guest, "", token, "not-a-message-id"))))
    }

    private fun sign(field: RoomMetadataField, stamp: Long, value: String, by: String = author, with: ByteArray = seed) =
        checkNotNull(RoomMetadataChange.sign(room.id, field, stamp, by, value, with))

    private fun publicKey(seed: ByteArray) = Ed25519.publicKeyFromSeed(seed).joinToString("") { "%02x".format(it) }
    private fun payload(text: String) = checkNotNull(FieldCodec.decode(text, 2))[1]
    private fun update(packet: RoomMetadataPacket?) = (packet as RoomMetadataPacket.Update).change
    private fun pixels() = checkNotNull(RoomAvatar.pack(IntArray(RoomAvatar.SIDE * RoomAvatar.SIDE) { it * 1_103_515_245 or 0xff000000.toInt() }))
}
