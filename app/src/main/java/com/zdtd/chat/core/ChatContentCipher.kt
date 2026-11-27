package com.zdtd.chat.core

import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Шифрование текста сообщения общим ключом комнаты. Rendezvous-брокер видит подписанный кадр,
 * но не содержимое текста: сообщение читают только участники сообщества.
 *
 * Ключ не является секретом пользователя: он выводится из идентификатора комнаты.
 * Это защита от стороннего наблюдателя/брокера, а не от участника сообщества.
 */
object ChatContentCipher {
    private val key: SecretKeySpec by lazy {
        val hex = AutoConfig.sha256Hex("zdtd-room-content:v1:" + AutoConfig.ROOM_ID)
        val bytes = ByteArray(hex.length / 2) { i ->
            ((Character.digit(hex[i * 2], 16) shl 4) or Character.digit(hex[i * 2 + 1], 16)).toByte()
        }
        SecretKeySpec(bytes, "AES")
    }
    private val random = SecureRandom()

    fun seal(plain: String): String {
        val iv = ByteArray(12).also { random.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        val encrypted = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.getUrlEncoder().withoutPadding().encodeToString(iv + encrypted)
    }

    /** null, если кадр не запечатан или подмена: вызывающий может оставить исходный текст. */
    fun open(payload: String): String? = try {
        val bytes = Base64.getUrlDecoder().decode(payload)
        if (bytes.size < 29) null
        else {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
            String(cipher.doFinal(bytes.copyOfRange(12, bytes.size)), Charsets.UTF_8)
        }
    } catch (_: Throwable) {
        null
    }
}
