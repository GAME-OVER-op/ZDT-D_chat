package com.zdtd.chat.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Чистые проверки таймингов: без Compose, Robolectric и Android-рантайма. */
class MotionTest {
    @Test
    fun timingsMatchClassicTelegramRange() {
        val timings = motionTimings
        assertTrue(timings.bubble in 180..220)
        assertTrue(timings.unreadDivider in 150..250)
        assertTrue(timings.fab in 150..180)
        assertEquals(220, timings.sheet)
        assertTrue(timings.secondaryScreen in 150..250)
        assertTrue(timings.recordingPulse in 600..1_200)
    }

    @Test
    fun offsetsStaySmallEnoughForLists() {
        val timings = motionTimings
        assertTrue(timings.bubbleOffsetDp in 0f..8f)
        assertTrue(timings.bubbleSlideDivisor >= 16)
        assertTrue(timings.sheetSlideDivisor >= 8)
    }

    @Test
    fun scaleHonoursReducedMotionAndClampsExtremes() {
        assertEquals(0, scaledMotionDuration(motionTimings.bubble, 0f))
        assertEquals(0, scaledMotionDuration(motionTimings.bubble, -1f))
        assertEquals(100, scaledMotionDuration(200, 0.5f))
        assertEquals(200, scaledMotionDuration(200, 1f))
        assertEquals(400, scaledMotionDuration(200, 5f))
        assertEquals(1, scaledMotionDuration(200, Float.MIN_VALUE))
        assertEquals(0, scaledMotionDuration(0, 1f))
    }
}
