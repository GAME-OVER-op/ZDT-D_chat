package com.zdtd.chat.core

import java.util.Base64

/**
 * Компактный кодировщик полей служебных кадров (PROFILE/REACTION/FILE/HISTORY).
 *
 * Каждое поле кодируется url-safe base64 без паддинга, поля разделяются U+001E.
 * Так разделитель, переводы строк и произвольный Unicode внутри поля не могут
 * сдвинуть границы полей. Чистый JVM: никаких Android API.
 */
object FieldCodec {
    private const val SEP = '\u001E'

    private val encoder = Base64.getUrlEncoder().withoutPadding()
    private val decoder = Base64.getUrlDecoder()

    /** Закодировать список полей; пустые поля допустимы и кодируются в пустую строку. */
    fun encode(fields: List<String>): String =
        fields.joinToString(SEP.toString()) { encoder.encodeToString(it.toByteArray(Charsets.UTF_8)) }

    /**
     * Разобрать ровно [count] полей. Битый base64, паддинг, символы вне url-safe
     * алфавита или неверное число полей дают null. Никогда не бросает.
     */
    fun decode(value: String, count: Int): List<String>? {
        if (count < 0) return null
        if (count == 0) return if (value.isEmpty()) emptyList() else null
        return try {
            val parts = split(value)
            if (parts.size != count) return null
            val result = ArrayList<String>(count)
            for (part in parts) {
                if (!isUrlSafeBase64(part)) return null
                result.add(String(decoder.decode(part), Charsets.UTF_8))
            }
            result
        } catch (_: Throwable) {
            null
        }
    }

    /** Split on U+001E preserving empty fields, unlike String.split defaults. */
    private fun split(value: String): List<String> {
        val parts = ArrayList<String>()
        var start = 0
        for (i in value.indices) {
            if (value[i] == SEP) {
                parts.add(value.substring(start, i))
                start = i + 1
            }
        }
        parts.add(value.substring(start))
        return parts
    }

    private fun isUrlSafeBase64(value: String): Boolean {
        for (c in value) {
            if (!(c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c == '-' || c == '_')) return false
        }
        return true
    }
}
