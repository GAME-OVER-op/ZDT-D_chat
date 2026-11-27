package com.zdtd.chat.core

import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.nio.ByteBuffer

internal object QrRasterDecoder {
    private val harder = mapOf(DecodeHintType.TRY_HARDER to true)
    private val pure = mapOf(DecodeHintType.PURE_BARCODE to true)

    fun decode(luma: ByteArray, width: Int, height: Int, fromGallery: Boolean): String? {
        if (width <= 0 || height <= 0 || width.toLong() * height != luma.size.toLong()) return null
        val source = PlanarYUVLuminanceSource(luma, width, height, 0, 0, width, height, false)
        attempt(source)?.let { return it }
        if (width >= 96 && height >= 96) {
            val w = width * 3 / 4
            val h = height * 3 / 4
            attempt(source.crop((width - w) / 2, (height - h) / 2, w, h))?.let { return it }
            if (fromGallery) {
                // Overlapping regions keep a small code readable inside a larger screenshot.
                for (x in intArrayOf(0, width - w)) for (y in intArrayOf(0, height - h)) {
                    attempt(source.crop(x, y, w, h))?.let { return it }
                }
            }
        }
        if (!fromGallery) return null
        return attempt(source.invert()) ?: attempt(source, global = true) ?: attempt(source, plain = true)
    }

    private fun attempt(source: LuminanceSource, global: Boolean = false, plain: Boolean = false): String? = try {
        val bitmap = BinaryBitmap(if (global) GlobalHistogramBinarizer(source) else HybridBinarizer(source))
        QRCodeReader().decode(bitmap, if (plain) pure else harder).text.takeIf { it.length <= 2_200 }
    } catch (_: ReaderException) {
        null
    }

    /** CameraX Y planes need not be tightly packed; the final row may omit its padding. */
    fun copyLuma(buffer: ByteBuffer, width: Int, height: Int, rowStride: Int, pixelStride: Int): ByteArray? {
        if (width <= 0 || height <= 0 || rowStride <= 0 || pixelStride <= 0) return null
        val rowBytes = (width - 1L) * pixelStride + 1
        val length = width.toLong() * height
        val needed = (height - 1L) * rowStride + rowBytes
        if (rowBytes > rowStride || length > 3_000_000L || needed > buffer.remaining()) return null
        val input = buffer.duplicate()
        val start = input.position()
        val bytes = ByteArray(length.toInt())
        if (pixelStride == 1 && rowStride == width) {
            input.get(bytes)
        } else if (pixelStride == 1) {
            for (y in 0 until height) {
                input.position(start + y * rowStride)
                input.get(bytes, y * width, width)
            }
        } else {
            for (y in 0 until height) for (x in 0 until width) {
                bytes[y * width + x] = input.get(start + y * rowStride + x * pixelStride)
            }
        }
        return bytes
    }
}
