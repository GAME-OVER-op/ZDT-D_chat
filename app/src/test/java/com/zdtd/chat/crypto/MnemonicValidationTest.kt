package com.zdtd.chat.crypto

import com.example.engine.YggCryptoEngine
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MnemonicValidationTest {
    private val zeroEntropy = List(11) { "abandon" } + "about"
    private val maxEntropy = List(11) { "zoo" } + "wrong"

    @Test
    fun acceptsKnownBip39VectorsAndFreshPhrases() {
        assertTrue(YggCryptoEngine.isValidMnemonic12(zeroEntropy))
        assertTrue(YggCryptoEngine.isValidMnemonic12(maxEntropy))
        repeat(32) { assertTrue(YggCryptoEngine.isValidMnemonic12(YggCryptoEngine.generateFreshMnemonic12())) }
    }

    @Test
    fun rejectsUnknownWordsWrongWordCountAndWrongChecksum() {
        assertFalse(YggCryptoEngine.isValidMnemonic12(zeroEntropy.dropLast(1)))
        assertFalse(YggCryptoEngine.isValidMnemonic12(zeroEntropy + "about"))
        assertFalse(YggCryptoEngine.isValidMnemonic12(zeroEntropy.dropLast(1) + "notsuchword"))
        assertFalse(YggCryptoEngine.isValidMnemonic12(zeroEntropy.dropLast(1) + "abandon"))
    }
}
