package com.zdtd.chat.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FieldCodecTest {

    @Test
    fun roundtripPreservesUnicodeSeparatorsAndEmptyFields() {
        val fields = listOf("Привет\nмир\u001E|таб\t🙂", "", "👍", "")
        val encoded = FieldCodec.encode(fields)

        // U+001E встречается ровно между полями, но никогда внутри закодированного поля.
        assertEquals(fields.size - 1, encoded.count { it == '\u001E' })
        assertFalse(encoded.contains('\n'))
        assertFalse(encoded.contains('|'))
        assertEquals(fields, FieldCodec.decode(encoded, fields.size))
    }

    @Test
    fun encodedFieldsAreUrlSafeAndHaveNoPadding() {
        val encoded = FieldCodec.encode(listOf("@@ ??? 🙂 a/b+c="))

        assertFalse(encoded.contains('='))
        assertFalse(encoded.contains('+'))
        assertFalse(encoded.contains('/'))
        assertTrue(encoded.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '-' || it == '_' })
    }

    @Test
    fun decodeRejectsBrokenAndIncompleteValues() {
        val two = FieldCodec.encode(listOf("alpha", "beta"))
        assertEquals(listOf("alpha", "beta"), FieldCodec.decode(two, 2))

        assertNull(FieldCodec.decode(two, 1))
        assertNull(FieldCodec.decode(two, 3))
        assertNull(FieldCodec.decode("@@@", 1))
        assertNull(FieldCodec.decode("YQ=", 1)) // паддинг не выпускается кодировщиком
        assertNull(FieldCodec.decode("YQ+", 1)) // не url-safe алфавит
        assertNull(FieldCodec.decode("YQ\u001E@@@", 2))
        assertNull(FieldCodec.decode(two, -1))
    }

    @Test
    fun emptyFieldListIsReversible() {
        assertEquals("", FieldCodec.encode(emptyList()))
        assertEquals(emptyList<String>(), FieldCodec.decode("", 0))
        assertNull(FieldCodec.decode("YQ", 0))
    }
}
