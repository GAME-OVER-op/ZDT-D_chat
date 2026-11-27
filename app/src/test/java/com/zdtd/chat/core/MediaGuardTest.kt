package com.zdtd.chat.core

import org.junit.Assert.*
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import javax.imageio.ImageIO

class MediaGuardTest {
    @Test fun onlyCompleteImagesOfTheDeclaredKindPass() {
        for ((format, mime) in listOf("png" to "image/png", "jpg" to "image/jpeg")) {
            val data = ByteArrayOutputStream().also { ImageIO.write(BufferedImage(14, 32, BufferedImage.TYPE_INT_RGB), format, it) }.toByteArray()
            val type = MediaGuard.inspect(data)
            assertEquals(14, type?.width)
            assertEquals(32, type?.height)
            assertTrue(MediaGuard.matchesDeclared(type, AttachmentKind.IMAGE, mime, "photo.$format"))
            assertFalse(MediaGuard.matchesDeclared(type, AttachmentKind.IMAGE, "image/svg+xml", "photo.svg"))
            assertNull(MediaGuard.inspect(data.copyOf(data.size - 1)))
            assertNull(MediaGuard.inspect(data + byteArrayOf(1)))
        }
        assertNull(MediaGuard.inspect("not a media file".toByteArray()))
        assertEquals("photo.jpg", MediaGuard.safeDisplayName("../../folder\\photo.jpg"))
    }

    @Test fun mp4RequiresBoundedBoxesAndLocalDataReference() {
        fun box(tag: String, body: ByteArray): ByteArray = ByteBuffer.allocate(8 + body.size)
            .putInt(8 + body.size).put(tag.toByteArray(Charsets.US_ASCII)).put(body).array()
        fun movie(dataReference: Int): ByteArray {
            val ref = box("dref", ByteBuffer.allocate(8).putInt(0).putInt(1).array() +
                box("url ", ByteBuffer.allocate(4).putInt(dataReference).array()))
            val track = box("trak", box("mdia", box("minf", box("dinf", ref))))
            return box("ftyp", "isom0000".toByteArray()) + box("moov", track) + box("mdat", byteArrayOf(5))
        }
        assertEquals(AttachmentKind.VIDEO, MediaGuard.inspect(movie(1))?.kind)
        assertNull(MediaGuard.inspect(movie(0)))
        assertNull(MediaGuard.inspect(movie(1) + byteArrayOf(0)))
    }
}
