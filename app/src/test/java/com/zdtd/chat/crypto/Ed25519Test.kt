package com.zdtd.chat.crypto

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest

class Ed25519Test {
    companion object {
        private const val SEED_HEX = "9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60"
        private const val PUBLIC_HEX = "d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a"
        private const val SIGNATURE_HEX =
            "e5564300c360ac729086e2cc806e828a84877f1eb8e5d974d873e06522490155" +
                "5fb8821590a33bacc61e39701cf9b46bd25bf5f0595bbe24655141438e7a100b"

        private fun hex(value: String): ByteArray {
            val result = ByteArray(value.length / 2)
            for (i in result.indices) {
                result[i] = value.substring(i * 2, i * 2 + 2).toInt(16).toByte()
            }
            return result
        }

        private fun seedFor(label: String): ByteArray =
            MessageDigest.getInstance("SHA-256").digest(label.toByteArray(Charsets.UTF_8))
    }

    @Test
    fun rfc8032Test1() {
        val seed = hex(SEED_HEX)
        val expectedPublic = hex(PUBLIC_HEX)
        val expectedSignature = hex(SIGNATURE_HEX)

        assertArrayEquals(expectedPublic, Ed25519.publicKeyFromSeed(seed))
        assertArrayEquals(expectedSignature, Ed25519.sign(ByteArray(0), seed))
        assertTrue(Ed25519.verify(ByteArray(0), expectedSignature, expectedPublic))
    }

    @Test
    fun signAndVerifyWithTamperDetection() {
        val seed = seedFor("zdtd-test-seed-1")
        val otherSeed = seedFor("zdtd-test-seed-2")
        val public = Ed25519.publicKeyFromSeed(seed)
        val otherPublic = Ed25519.publicKeyFromSeed(otherSeed)
        val message = "Привет, ZDT-D!\nстрока 2".toByteArray(Charsets.UTF_8)
        val signature = Ed25519.sign(message, seed)

        assertTrue(Ed25519.verify(message, signature, public))
        assertFalse(Ed25519.verify("Привет, ZDT-D?".toByteArray(Charsets.UTF_8), signature, public))

        val badSignature = signature.copyOf()
        badSignature[10] = (badSignature[10].toInt() xor 0x01).toByte()
        assertFalse(Ed25519.verify(message, badSignature, public))
        assertFalse(Ed25519.verify(message, Ed25519.sign(message, otherSeed), public))
        assertFalse(Ed25519.verify(message, signature, otherPublic))
    }

    @Test
    fun malformedInputsNeverThrow() {
        val seed = seedFor("zdtd-test-seed-1")
        val message = "message".toByteArray(Charsets.UTF_8)
        val signature = Ed25519.sign(message, seed)
        val public = Ed25519.publicKeyFromSeed(seed)

        assertFalse(Ed25519.verify(message, signature.copyOf(63), public))
        assertFalse(Ed25519.verify(message, signature, public.copyOf(31)))
        assertFalse(Ed25519.verify(message, ByteArray(64), public))
        assertFalse(Ed25519.verify(message, signature, ByteArray(32)))
        // S >= L must be rejected (all 0xff bytes).
        assertFalse(Ed25519.verify(message, ByteArray(64) { 0xff.toByte() }, public))
    }

    @Test
    fun smallOrderPublicKeyIsRejected() {
        // Точка порядка 1 (identity): y=1, sign x=0. Подпись с S=0 прошла бы проверку
        // без кофакторного фильтра, поэтому такой «ключ» обязан отвергаться.
        val identityKey = ByteArray(32).apply { this[0] = 1 }
        val forgedSignature = ByteArray(64).apply { this[0] = 1 }
        assertFalse(Ed25519.verify("любое сообщение".toByteArray(Charsets.UTF_8), forgedSignature, identityKey))
    }
}
