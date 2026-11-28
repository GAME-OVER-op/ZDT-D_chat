package com.zdtd.chat.store

import com.zdtd.chat.core.AutoConfig
import com.zdtd.chat.core.ChatFrame
import com.zdtd.chat.core.ChatProtocol
import com.zdtd.chat.core.ConversationCipher
import com.zdtd.chat.crypto.Ed25519
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RelayCacheTest {
    @get:Rule val temp = TemporaryFolder()
    private val sender = ByteArray(32) { 1 }
    private val receiver = ByteArray(32) { 2 }
    private val now = 1_800_000_000_000L

    private fun key(seed: ByteArray) = Ed25519.publicKeyFromSeed(seed).joinToString("") { "%02x".format(it) }

    private fun message(): ChatFrame = ChatProtocol.sign(ChatFrame("MSG", AutoConfig.ROOM_ID, ChatProtocol.newId(), key(sender),
        key(receiver), ConversationCipher.seal("text", ConversationCipher.generateKey()), now, ""), sender)

    @Test fun storesOneCopyAndRetriesAfterRestartUntilRecipientAcknowledges() {
        val dir = temp.newFolder()
        val frame = message()
        val cache = RelayCache(dir)
        cache.enqueueValidated(frame, 10_000L, now)
        cache.enqueueValidated(frame, 10_000L, now)
        assertEquals(1, dir.listFiles()!!.size)
        val reopened = RelayCache(dir)
        assertTrue(reopened.retry(emptySet(), 10_000L, now, 0).isEmpty())
        assertEquals(listOf(frame), reopened.retry(setOf(frame.toKeyHex), 10_000L, now, 0))
        assertTrue(reopened.retry(setOf(frame.toKeyHex), 10_000L, now, 1).isEmpty())
        val acknowledgement = ChatFrame("ACK", frame.room, ChatProtocol.newId(), key(receiver), key(sender), frame.id, now, "")
        assertFalse(reopened.acknowledgeValidated(acknowledgement.copy(fromKeyHex = "0".repeat(64))))
        assertTrue(reopened.acknowledgeValidated(ChatProtocol.sign(acknowledgement, receiver)))
        assertTrue(RelayCache(dir).retry(setOf(frame.toKeyHex), 10_000L, now, 60_000L).isEmpty())
    }

    @Test fun enforcesQuotaExpiryAndDisable() {
        val dir = temp.newFolder()
        val cache = RelayCache(dir)
        val frame = message()
        cache.enqueueValidated(frame, 5, now)
        assertTrue(dir.listFiles()!!.isEmpty())
        cache.enqueueValidated(frame, 10_000L, now)
        cache.maintain(10_000L, now + 24 * 60 * 60_000L)
        assertTrue(dir.listFiles()!!.isEmpty())
        cache.enqueueValidated(frame, 10_000L, now)
        cache.maintain(0, now)
        assertTrue(dir.listFiles()!!.isEmpty())
    }
}
