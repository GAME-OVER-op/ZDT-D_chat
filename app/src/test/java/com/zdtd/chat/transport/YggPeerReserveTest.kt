package com.zdtd.chat.transport

import org.junit.Assert.assertEquals
import org.junit.Test

class YggPeerReserveTest {
    private val seeds = listOf("tls://seed.example:443")
    private val candidates = (0..4).map { YggCandidate("tls://peer$it.example:443", "a$it".repeat(32)) }
    private val held = mutableSetOf<String>()
    private val removed = mutableListOf<String>()

    @Test
    fun keepsLiveLinksAndRotatesOnlyFailedReserveAfterGracePeriod() {
        val reserve = YggPeerReserve(seeds)
        runPass(reserve, emptySet(), 0L)
        assertEquals(candidates.take(2).map { it.dialUri }.toSet(), held)
        runPass(reserve, setOf(candidates[0].endpoint), 15_000L)
        assertEquals(2, reserve.size)
        runPass(reserve, setOf(candidates[0].endpoint), YggPeerReserve.CONFIRM_GRACE_MS)
        assertEquals(listOf(candidates[1].dialUri), removed)
        assertEquals(setOf(candidates[0].dialUri, candidates[2].dialUri), held)

        runPass(reserve, setOf(seeds.single(), candidates[0].endpoint), 95_000L)
        assertEquals(setOf(candidates[0].dialUri), held)
    }

    @Test
    fun doesNotDialPublishedDuplicatesOfSeedsOrTheSameNode() {
        val reserve = YggPeerReserve(seeds)
        val duplicate = candidates[0].copy(endpoint = "quic://peer0.example:443")
        val listedSeed = candidates[0].copy(endpoint = seeds.single())
        reserve.update(listOf(listedSeed, candidates[0], duplicate, candidates[1]), emptySet(), 0L, held::add, held::remove)
        assertEquals(setOf(candidates[0].dialUri, candidates[1].dialUri), held)
    }

    @Test
    fun doesNotUseDirectoryCandidatesWhenTwoCoreLinksAreAlreadyConfirmed() {
        val reserve = YggPeerReserve(seeds)
        runPass(reserve, setOf(seeds.single(), "quic://other.example:443"), 0L)
        assertEquals(0, reserve.size)
        assertEquals(emptySet<String>(), held)
    }

    private fun runPass(reserve: YggPeerReserve, live: Set<String>, now: Long) =
        reserve.update(candidates, live, now, held::add, { uri -> removed.add(uri); held.remove(uri) })
}
