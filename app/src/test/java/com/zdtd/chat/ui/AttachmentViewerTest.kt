package com.zdtd.chat.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class AttachmentViewerTest {
    @Test
    fun tenSecondSeekStaysInsideTheVideo() {
        assertEquals(0L, seekVideoOffset(4_000, -10_000, 30_000))
        assertEquals(17_000L, seekVideoOffset(7_000, 10_000, 30_000))
        assertEquals(30_000L, seekVideoOffset(28_000, 10_000, 30_000))
    }

    @Test
    fun unzoomedImageStaysCenteredAndZoomedImageClampsPanToItsEdges() {
        val viewport = IntSize(400, 600)
        val landscape = IntSize(800, 400)
        assertEquals(Offset.Zero, clampPhotoOffset(Offset(200f, 500f), viewport, landscape, 1f))
        assertEquals(Offset(300f, 0f), clampPhotoOffset(Offset(500f, -400f), viewport, landscape, 2.5f))
        assertEquals(Offset(-600f, 100f), clampPhotoOffset(Offset(-800f, 240f), viewport, landscape, 4f))
    }

    @Test
    fun viewportNotLaidOutYetDoesNotPan() {
        assertEquals(Offset.Zero, clampPhotoOffset(Offset(14f, 8f), IntSize.Zero, IntSize(100, 100), 3f))
    }

    @Test
    fun zoomingOutDropsThePanOffset() {
        val viewport = IntSize(600, 400)
        val image = IntSize(1200, 800)
        val zoomed = clampPhotoOffset(Offset(120f, -90f), viewport, image, 2f)
        assertNotEquals(Offset.Zero, zoomed)
        assertEquals(Offset.Zero, clampPhotoOffset(zoomed, viewport, image, 1f))
    }
}
