package com.zdtd.chat.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ConversationCipherTest {

    @Test
    fun exportedKeyRoundtripAndTypoDetection() {
        val key = ConversationCipher.generateKey()
        val exported = ConversationCipher.exportKey(key)
        assertEquals("ZDTC1", exported.substringBefore('-'))
        org.junit.Assert.assertArrayEquals(key, ConversationCipher.importKey(exported))

        val typo = exported.dropLast(1) + if (exported.last() == '0') '1' else '0'
        assertNull(ConversationCipher.importKey(typo))
        assertNull(ConversationCipher.importKey("not-a-key"))
    }

    @Test
    fun sealIsBoundToKeyAndRandomised() {
        val a = ConversationCipher.generateKey()
        val b = ConversationCipher.generateKey()
        val plain = "Личное сообщение 🔐"
        val sealed = ConversationCipher.seal(plain, a)
        assertNotEquals(plain, sealed)
        assertEquals(plain, ConversationCipher.open(sealed, a))
        assertNull(ConversationCipher.open(sealed, b))
    }
}
