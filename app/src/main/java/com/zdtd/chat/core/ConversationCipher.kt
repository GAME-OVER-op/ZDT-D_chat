package com.zdtd.chat.core

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Ключ личного чата: случайные 32 байта, которые двое пользователей передают друг другу
 * вне приложения (например, голосом или через другой канал). После импорта ключа переписка
 * в этом диалоге запечатывается AES-256-GCM и брокер/other участники читают только шифротекст.
 *
 * Экспортируемая форма: `ZDTC1-<base64(key)>-<checksum8>` — контрольная сумма ловит опечатку.
 */
object ConversationCipher {
    private const val PREFIX = "ZDTC1"
    private val random = SecureRandom()

    fun generateKey(): ByteArray = ByteArray(32).also { random.nextBytes(it) }

    fun exportKey(key: ByteArray): String {
        require(key.size == 32) { "Key must be 32 bytes" }
        return "$PREFIX-${base64(key)}-${checksum(key)}"
    }

    fun importKey(value: String): ByteArray? = try {
        val parts = value.trim().split('-')
        if (parts.size != 3 || parts[0] != PREFIX) return null
        val key = Base64.getDecoder().decode(parts[1])
        if (key.size != 32 || checksum(key) != parts[2]) return null
        key
    } catch (_: Throwable) {
        null
    }

    fun seal(plain: String, key: ByteArray): String {
        val iv = ByteArray(12).also { random.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        return base64(iv + cipher.doFinal(plain.toByteArray(Charsets.UTF_8)))
    }

    fun open(payload: String, key: ByteArray): String? = try {
        val bytes = Base64.getDecoder().decode(payload)
        if (bytes.size < 29) null
        else {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
            String(cipher.doFinal(bytes.copyOfRange(12, bytes.size)), Charsets.UTF_8)
        }
    } catch (_: Throwable) {
        null
    }

    private fun checksum(key: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(key).joinToString("") { "%02x".format(it) }.take(8)

    private fun base64(value: ByteArray): String = Base64.getEncoder().encodeToString(value)
}
