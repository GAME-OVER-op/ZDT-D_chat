package com.zdtd.chat.core

import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.zdtd.chat.crypto.Ed25519
import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QrRasterDecoderTest {
    @Test
    fun recognizesADenseRotatedInvitationInsideAScreenshot() {
        val seed = ByteArray(32) { 19 }
        val owner = Ed25519.publicKeyFromSeed(seed).joinToString("") { "%02x".format(it) }
        val now = 1_000_000L
        val (_, code) = ContactInvitation.issue(owner, "Длинное имя с кириллицей для QR", seed, now)
        val matrix = QRCodeWriter().encode(code, BarcodeFormat.QR_CODE, 230, 230)
        val width = 1080
        val height = 1920
        val screenshot = ByteArray(width * height) { 244.toByte() }
        for (y in 0 until matrix.height) for (x in 0 until matrix.width) {
            if (matrix[y, matrix.width - x - 1]) screenshot[(720 + y) * width + 610 + x] = 18
        }

        val recognized = QrRasterDecoder.decode(screenshot, width, height, fromGallery = true)
        assertEquals(code, recognized)
        assertEquals(owner, recognized?.let { ContactInvitation.parse(it, now)?.owner })
    }

    @Test
    fun roomQrCanBeScannedAndJoinedWithoutBecomingAContact() {
        val room = ProtectedRoom.create("Чат команды")
        val matrix = QRCodeWriter().encode(room.invite(), BarcodeFormat.QR_CODE, 200, 200)
        val pixels = ByteArray(matrix.width * matrix.height) { i -> if (matrix[i % matrix.width, i / matrix.width]) 0 else 255.toByte() }
        val decoded = checkNotNull(QrRasterDecoder.decode(pixels, matrix.width, matrix.height, fromGallery = false))
        assertEquals(room.id, ProtectedRoom.join("Моя команда", decoded)?.id)
        assertNull(ContactInvitation.parse(decoded, System.currentTimeMillis()))
    }

    @Test
    fun galleryRecoversAnInvertedCode() {
        val code = "qr fixture"
        val matrix = QRCodeWriter().encode(code, BarcodeFormat.QR_CODE, 128, 128)
        val luma = ByteArray(matrix.width * matrix.height) { i ->
            if (matrix[i % matrix.width, i / matrix.width]) 255.toByte() else 0
        }
        assertEquals(code, QrRasterDecoder.decode(luma, matrix.width, matrix.height, fromGallery = true))
    }

    @Test
    fun cameraRowsCanIncludePaddingAndPixelStride() {
        val padded = ByteBuffer.wrap(byteArrayOf(50, 1, 0, 2, 0, 0, 3, 0, 4)).apply { position(1) }
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), QrRasterDecoder.copyLuma(padded, 2, 2, 5, 2))
        assertEquals(1, padded.position())
        assertNull(QrRasterDecoder.copyLuma(padded, 2, 3, 5, 2))
        val normal = ByteBuffer.wrap(byteArrayOf(1, 2, 3, 0, 4, 5, 6))
        assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5, 6), QrRasterDecoder.copyLuma(normal, 3, 2, 4, 1))
    }
}
