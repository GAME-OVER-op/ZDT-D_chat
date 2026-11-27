package com.zdtd.chat.core

import org.junit.Assert.*
import org.junit.Test

class PeerProbeBookTest {
    @Test fun acceptsOneMatchingReplyWithinDeadlineAndExpiresTheMeasurement() {
        val book = PeerProbeBook()
        book.start("a", "first", 1_000)
        assertFalse(book.accept("b", "first", 1_040, "LAN"))
        assertFalse(book.accept("a", "other", 1_040, "LAN"))
        assertTrue(book.accept("a", "first", 1_048, "LAN"))
        assertFalse(book.accept("a", "first", 1_110, "YGG"))
        assertEquals(PeerLatency(48, "LAN"), book.snapshot(1_200)["a"])
        book.start("a", "next", 2_000)
        assertFalse(book.accept("a", "next", 10_000, "LAN"))
        assertTrue(book.snapshot(80_000).isEmpty())
    }

    @Test fun limitsEachRoundAndRotatesThroughTheList() {
        val book = PeerProbeBook()
        val peers = (1..12).map(Int::toString)
        assertEquals(peers.take(8), book.select(peers, 0))
        assertEquals(peers.drop(8) + peers.take(4), book.select(peers, 20_000))
    }
}
