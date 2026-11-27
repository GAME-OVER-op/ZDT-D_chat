package com.zdtd.chat.core

import com.zdtd.chat.crypto.Ed25519
import org.junit.Assert.*
import org.junit.Test
import java.util.Base64

class ContactInvitationTest {
    @Test fun signedInvitationIsBoundToContactAndExpires() {
        val seed = ByteArray(32) { 7 }
        val owner = Ed25519.publicKeyFromSeed(seed).joinToString("") { "%02x".format(it) }
        val peer = "ba".repeat(32)
        val other = "cd".repeat(32)
        val now = 1_000_000L
        val (original, code) = ContactInvitation.issue(owner, "Профиль", seed, now)
        val scanned = checkNotNull(ContactInvitation.parse(code, now + 1))
        assertEquals(owner, scanned.owner)
        assertEquals("Профиль", scanned.name)
        assertNull(scanned.overlayNode)
        assertArrayEquals(original.keyFor(peer), scanned.keyFor(peer))
        assertFalse(scanned.keyFor(peer).contentEquals(scanned.keyFor(other)))
        assertTrue(original.accepts(peer, scanned.acceptance(peer)))
        assertFalse(original.accepts(other, scanned.acceptance(peer)))
        assertNull(ContactInvitation.parse(code, original.expiry))
        val index = code.length / 2
        val tampered = code.replaceRange(index, index + 1, if (code[index] == 'A') "B" else "A")
        assertNull(ContactInvitation.parse(tampered, now))
    }

    @Test fun routeIsSignedAndCannotBeReplacedOrChangedToAnEndpoint() {
        val now = 1_000_000L
        val seed = ByteArray(32) { 11 }
        val owner = Ed25519.publicKeyFromSeed(seed).joinToString("") { "%02x".format(it) }
        val node = "ab".repeat(32)
        val (_, code) = ContactInvitation.issue(owner, "Профиль", seed, now, node)
        assertEquals(node, ContactInvitation.parse(code, now)?.overlayNode)
        val original = ChatProtocol.decode(String(Base64.getUrlDecoder().decode(code.removePrefix(ContactInvitation.PREFIX)), Charsets.UTF_8), AutoConfig.ROOM_ID)!!
        val fields = FieldCodec.decode(original.text, 4)!!.take(3)
        fun encode(frame: ChatFrame) = ContactInvitation.PREFIX + Base64.getUrlEncoder().withoutPadding()
            .encodeToString(ChatProtocol.encode(frame).toByteArray(Charsets.UTF_8))
        val substituted = original.copy(text = FieldCodec.encode(fields + "bc".repeat(32)))
        assertNull(ContactInvitation.parse(encode(substituted), now))
        val malformed = ChatProtocol.sign(original.copy(text = FieldCodec.encode(fields + "not-a-node-key")), seed)
        assertNull(ContactInvitation.parse(encode(malformed), now))
    }
}
