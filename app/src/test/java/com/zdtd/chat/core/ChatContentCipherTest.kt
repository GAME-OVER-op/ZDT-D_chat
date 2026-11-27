package com.zdtd.chat.core

import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChatContentCipherTest {

    @Test
    fun sealOpenRoundtripAndTamperDetection() {
        val plain = "Привет из Germany 🇩🇪\nвторая строка"
        val first = ChatContentCipher.seal(plain)
        val second = ChatContentCipher.seal(plain)
        assertNotEquals(first, second) // у каждого кадра свой IV
        assertEquals(plain, ChatContentCipher.open(first))
        assertEquals(plain, ChatContentCipher.open(second))

        val modified = Base64.getUrlDecoder().decode(first)
        modified[modified.lastIndex] = (modified.last().toInt() xor 1).toByte()
        val tampered = Base64.getUrlEncoder().withoutPadding().encodeToString(modified)
        assertNull(ChatContentCipher.open(tampered))
        assertNull(ChatContentCipher.open("не-шифротекст"))
    }
}
