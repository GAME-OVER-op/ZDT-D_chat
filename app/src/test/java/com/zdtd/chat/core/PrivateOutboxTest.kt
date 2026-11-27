package com.zdtd.chat.core

import org.junit.Assert.*
import org.junit.Test

class PrivateOutboxTest {
    @Test fun repeatsBackOffUnlessARouteReturnsAndDoNotBurstAcrossTransports() {
        val box = PrivateOutbox()
        assertTrue(box.claim("one", 1_000, false))
        assertFalse(box.claim("one", 1_010, true))
        assertFalse(box.claim("one", 10_999, false))
        assertTrue(box.claim("one", 11_000, false))
        assertFalse(box.claim("one", 21_000, false))
        assertTrue(box.claim("one", 21_000, true))
        assertFalse(box.claim("one", 21_001, true))
        box.retain(emptySet())
        assertTrue(box.claim("one", 21_002, false))
    }
}
