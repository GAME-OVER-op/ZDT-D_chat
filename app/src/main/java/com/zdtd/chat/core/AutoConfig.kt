package com.zdtd.chat.core

import com.zdtd.chat.BuildConfig
import java.security.MessageDigest
import java.util.Base64

/**
 * Внутренняя автоматическая конфигурация. У приложения нет экрана настроек:
 * все параметры вычисляются здесь и не меняются пользователем.
 */
object AutoConfig {
    /** Версия берётся из Gradle, чтобы экран статистiki и User-Agent не расходились с APK. */
    val APP_VERSION: String = BuildConfig.VERSION_NAME

    /** Метка сообщества. Кадры с другой меткой отбрасываются. */
    val ROOM_ID: String = BuildConfig.COMMUNITY_ROOM_ID.ifEmpty { sha256Hex("ZDT Chat development room").take(16) }

    /** Общая тема rendezvous-брокера: через неё узлы находят друг друга до Yggdrasil-соединения. */
    val RENDEZVOUS_TOPIC: String = String(Base64.getDecoder().decode(BuildConfig.COMMUNITY_TOPIC_BASE64), Charsets.UTF_8)

    /** Публичные Yggdrasil-узлы для автоматического входа в оверлей. */
    val BOOTSTRAP_PEERS: List<String> = listOf(
        "tls://95.217.35.148:443",
        "tls://publicpeers.neilalexander.dev:443",
        "tls://ygg-uplink.de:443",
        "tls://ygg.it4.org:443",
        "tls://51.15.204.214:54321",
        "tls://45.147.198.155:6010",
        "tls://176.53.160.19:443",
        "tls://ru.ygg.mimir.im:65534"
    )

    const val PROFILE_ID = "zdtd-community-general"
    const val LAN_PORT = 44771
    const val LAN_DISCOVERY_PERIOD_MS = 15_000L
    const val POLL_TIMEOUT_MS = 700
    const val PEER_TIMEOUT_MS = 90_000L
    const val HELLO_PERIOD_MS = 20_000L
    const val MESSAGE_HISTORY_LIMIT = 500
    const val MAX_MESSAGE_CHARS = 2000
    const val PROFILE_WIRE_AVATAR = 18_000
    const val MAX_FRAME_BYTES = 256000

    /** MSG/HELLO/ACK/REACTION: обычный текстовый кадр. */
    const val MAX_SHORT_TEXT_CHARS = 4_000

    /** PROFILE/FILE/HISTORY_REQ/HISTORY: служебный кадр с крупным телом. */
    const val MAX_LONG_TEXT_CHARS = 150_000

    /** Предел текста кадра зависит от его типа. */
    fun maxTextChars(type: String): Int =
        if (type == "PROFILE" || type == "FILE" || type == "HISTORY_REQ" || type == "HISTORY") {
            MAX_LONG_TEXT_CHARS
        } else {
            when (type) {
                "MSG", "ROOM_MSG", ReplyPayload.TYPE -> 16_000
                ProtectedRoom.HISTORY_TYPE -> 55_000
                "MSG_EDIT", "MSG_DELETE" -> 24_000
                CallSignal.TYPE -> 34_000
                ForwardedFrame.TYPE -> 34_000
                else -> MAX_SHORT_TEXT_CHARS
            }
        }

    const val MAX_FUTURE_SKEW_MS = 300_000L
    const val MAX_PAST_SKEW_MS = 7 * 24 * 60 * 60 * 1000L

    /** Роль определяется из открытого ключа детерминированно, без ввода и без сервера. */
    fun roleFor(publicKeyHex: String): ChatRole {
        val normalized = publicKeyHex.trim().lowercase()
        if (normalized.length < 2) return ChatRole.PEER
        val digest = sha256Hex("zdtd-role:v1:$normalized")
        return when (digest[0]) {
            '0', '1' -> ChatRole.NODE
            else -> ChatRole.PEER
        }
    }

    /** Короткий видимый идентификатор, как в макете: crypto_id: a1b2c3. */
    fun cryptoIdFor(publicKeyHex: String): String =
        sha256Hex("zdtd-crypto-id:v1:" + publicKeyHex.trim().lowercase()).take(6)

    fun sha256Hex(value: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }
}
