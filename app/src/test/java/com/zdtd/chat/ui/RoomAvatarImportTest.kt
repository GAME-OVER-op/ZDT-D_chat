package com.zdtd.chat.ui

import com.zdtd.chat.core.RoomAvatar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RoomAvatarImportTest {
    @Test
    fun cropsPngAndJpegToFixedRaster() {
        for (format in listOf("png", "jpeg")) {
            val raster = encodeRoomAvatar(image(format, 720, 480))
            assertNotNull(raster)
            assertEquals(RoomAvatar.SIDE * RoomAvatar.SIDE * 2, raster?.let { RoomAvatar.pixels(it)?.size })
        }
    }

    @Test
    fun rejectsOverlongOversizedAndCorruptImages() {
        assertNull(encodeRoomAvatar(ByteArray(5 * 1024 * 1024 + 1)))
        assertNull(encodeRoomAvatar(image("png", 4097, 2)))
        val png = image("png", 32, 16)
        assertNull(encodeRoomAvatar(png.copyOf(png.size - 1)))
        assertNull(encodeRoomAvatar("<svg width='16' height='16'/>".toByteArray()))
    }

    private fun image(format: String, width: Int, height: Int): ByteArray = ByteArrayOutputStream().use { output ->
        check(ImageIO.write(BufferedImage(width, height, BufferedImage.TYPE_INT_RGB), format, output))
        output.toByteArray()
    }
}
