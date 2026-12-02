package com.zdtd.chat.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationKeySyncTest {
    private val key = ByteArray(32) { 7 }
    private val room = "room"
    private val self = "aa".repeat(32)
    private val peer = "bb".repeat(32)

    @Test
    fun acceptsOnlyFreshUnconsumedProofAndExpiresConfirmation() {
        val sync = ConversationKeySync(key)
        val token = checkNotNull(sync.poll(1_000L))
        val proof = ConversationKeySync.makeProof(key, room, token, self, peer)
        assertFalse(sync.status(1_000L).canSend)
        assertNull(sync.poll(1_100L))
        assertFalse(sync.accept(1_100L, "ff".repeat(16), proof, room, self, peer))
        assertTrue(sync.accept(1_100L, token, proof, room, self, peer))
        assertFalse(sync.accept(1_200L, token, proof, room, self, peer))
        assertEquals(ConversationSecurity.VERIFIED, sync.status(1_200L))
        assertEquals(ConversationSecurity.WAITING, sync.status(1_100L + ConversationKeySync.PROOF_TTL_MS))
    }

    @Test
    fun wrongKeyOrWrongIdentityDoesNotEnableEncryptionAndMissingKeyHasSeparateState() {
        val sync = ConversationKeySync(key)
        val token = checkNotNull(sync.poll(1_000L))
        val wrong = ConversationKeySync.makeProof(key, room, token, peer, self)
        assertTrue(sync.accept(2_000L, token, wrong, room, self, peer))
        assertEquals(ConversationSecurity.MISMATCH, sync.status(2_000L))

        val fresh = checkNotNull(sync.poll(2_000L, eager = true))
        assertTrue(sync.accept(3_000L, fresh, ConversationKeySync.NO_KEY, room, self, peer))
        assertEquals(ConversationSecurity.PEER_NO_KEY, sync.status(3_000L))
        assertFalse(sync.status(3_000L).canSend)
    }

    @Test
    fun retryDoesNotInvalidateASlowResponse() {
        val sync = ConversationKeySync(key)
        val token = checkNotNull(sync.poll(100))
        val proof = ConversationKeySync.makeProof(key, room, token, self, peer)
        assertEquals(token, sync.poll(16_000))
        assertTrue(sync.accept(18_000, token, proof, room, self, peer))
    }

    @Test
    fun routeChangeKeepsProofAndMissedPollDoesNotAbortExistingTransfer() {
        val sync = ConversationKeySync(key)
        val first = checkNotNull(sync.poll(100L))
        assertTrue(sync.accept(200L, first, ConversationKeySync.makeProof(key, room, first, self, peer), room, self, peer))
        sync.routeChanged()
        assertTrue(sync.poll(300L) != null)
        assertEquals(ConversationSecurity.VERIFIED, sync.status(300L))
        assertFalse(sync.needsAlternateRoute(300L))
        assertTrue(sync.needsAlternateRoute(200L + ConversationKeySync.PROOF_TTL_MS / 2))
        val expired = 200L + ConversationKeySync.PROOF_TTL_MS
        assertEquals(ConversationSecurity.WAITING, sync.status(expired))
        assertTrue(sync.allowsContinuation())
        val fresh = checkNotNull(sync.poll(expired))
        assertTrue(sync.accept(expired + 1, fresh, ConversationKeySync.NO_KEY, room, self, peer))
        assertFalse(sync.allowsContinuation())
    }

    @Test
    fun lateAnswerCannotConfirmEvenWithTheCorrectKey() {
        val sync = ConversationKeySync(key)
        val token = checkNotNull(sync.poll(1_000L))
        val proof = ConversationKeySync.makeProof(key, room, token, self, peer)
        assertFalse(sync.accept(1_000L + ConversationKeySync.REPLY_TTL_MS, token, proof, room, self, peer))
        assertEquals(ConversationSecurity.WAITING, sync.status(40_000L))
    }
}
