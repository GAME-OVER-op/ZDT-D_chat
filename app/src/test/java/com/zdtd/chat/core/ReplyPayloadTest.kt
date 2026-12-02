package com.zdtd.chat.core

import com.zdtd.chat.crypto.Ed25519
import org.junit.Assert.*
import org.junit.Test

class ReplyPayloadTest {
    private val author = "1".repeat(64)
    private val recipient = "2".repeat(64)

    @Test fun replyKeepsItsReferenceAndRejectsAConflictingAuthor() {
        val reply = ReplyPayload("ответ\nсо второй строкой", ChatProtocol.newId())
        assertEquals(reply, ReplyPayload.decode(reply.encode(author), author))
        assertNull(ReplyPayload.decode(reply.encode(author), recipient))
        assertNull(ReplyPayload.decode(reply.copy(target = "bad\nreference").encode(author), author))
        assertNull(ReplyPayload.decode(reply.copy(text = "а".repeat(AutoConfig.MAX_MESSAGE_CHARS + 1)).encode(author), author))
    }

    @Test fun onlyTheSameProtectedRoomCanReadAQuotedMessage() {
        val room = ProtectedRoom.create("Чат")
        val reply = ReplyPayload("Ответ", ChatProtocol.newId())
        val (id, payload) = FieldCodec.decode(room.sealReply(author, reply), 2)!!
        assertEquals(room.id, id)
        assertEquals(reply, room.openMessage(author, payload))
        assertNull(room.openMessage(recipient, payload))
        assertNull(ProtectedRoom.create("Другой чат").openMessage(author, payload))
        assertNull(room.open(author, payload)) // старый формат текста не показывает служебные поля
    }

    @Test fun anEndToEndReplyCanUseTheTextRelayWithoutSharingTheReference() {
        val personalKey = ConversationCipher.generateKey()
        val payload = ReplyPayload("частный ответ", ChatProtocol.newId())
        val seed = ByteArray(32) { 11 }
        val signer = Ed25519.publicKeyFromSeed(seed).joinToString("") { "%02x".format(it) }
        val timestamp = 1_800_000_000_000L
        val sealed = ConversationCipher.seal(payload.encode(signer), personalKey)
        val original = ChatProtocol.sign(ChatFrame(ReplyPayload.TYPE, AutoConfig.ROOM_ID, ChatProtocol.newId(), signer, recipient,
            sealed, timestamp, ""), seed)
        val outer = ChatProtocol.sign(ChatFrame(ForwardedFrame.TYPE, AutoConfig.ROOM_ID, ChatProtocol.newId(), signer, author,
            ForwardedFrame(ForwardLeg.REQUEST, original).encode(), timestamp, ""), seed)
        assertEquals(original, ForwardedFrame.decode(outer, timestamp)?.inner)
        assertNull(ChatContentCipher.open(sealed))
        assertEquals(payload, ReplyPayload.decode(ConversationCipher.open(sealed, personalKey)!!, signer))
        assertFalse(ChatProtocol.verify(original.copy(text = ConversationCipher.seal(payload.copy(target = ChatProtocol.newId()).encode(signer), personalKey))))
    }

    @Test fun bothSidesResolveAReplyToTheSameAttachment() {
        val wireId = ChatProtocol.newId()
        val file = ChatAttachment(id = wireId, name = "photo.jpg", mime = "image/jpeg", sizeBytes = 1, chunksTotal = 1)
        val sent = ChatMessage("file-$wireId", author, "", ChatRole.PEER, "", 1, outgoing = true,
            attachment = file, conversationId = recipient)
        val incomingId = AutoConfig.sha256Hex("attachment:$author:$recipient:$wireId").take(32)
        val received = sent.copy(id = "file-$incomingId", outgoing = false, attachment = file.copy(id = incomingId), conversationId = author)
        assertNotEquals(sent.id, received.id)
        assertEquals(received.replyReference(), sent.replyReference())
    }

    @Test fun reactionsCanUseTheSameNormalizedAttachmentReference() {
        val wireId = ChatProtocol.newId()
        val file = ChatAttachment(id = wireId, name = "photo.jpg", mime = "image/jpeg", sizeBytes = 1, chunksTotal = 1)
        for (chat in listOf(recipient, "general")) {
            val recipientScope = if (chat == "general") "" else chat
            val sent = ChatMessage("file-$wireId", author, "", ChatRole.PEER, "", 1, outgoing = true,
                attachment = file, conversationId = chat)
            val incomingId = AutoConfig.sha256Hex("attachment:$author:$recipientScope:$wireId").take(32)
            val received = sent.copy(id = "file-$incomingId", outgoing = false,
                attachment = file.copy(id = incomingId), conversationId = author)
            assertNotEquals(sent.id, received.id)
            assertEquals(received.id, sent.replyReference())
            assertTrue(ReplyPayload.validTarget(sent.replyReference()))
        }
        val text = ChatMessage("plain-id", author, "", ChatRole.PEER, "текст", 1, outgoing = true)
        assertEquals("plain-id", text.replyReference())
    }
}
