package com.zdtd.chat.core

import org.junit.Assert.*
import org.junit.Test

class CommunityRoutesTest {
    @Test fun rotatingHintsCoverEveryOtherAuthorEvenIfHelloRefreshesBetweenRounds() {
        val now = 1_700_000_000_000L
        val authors = (1..9).map { it.toString(16).padStart(64, '0') }
        val routes = CommunityRoutes()
        fun announce(at: Long) = authors.forEach { author ->
            routes.remember(ChatFrame("HELLO", AutoConfig.ROOM_ID, ChatProtocol.newId(), author, "", author, at, ""), at)
        }
        fun batch(at: Long) = routes.introductions(authors.first(), at)!!.lines().map { ChatProtocol.decode(it, AutoConfig.ROOM_ID)!!.fromKeyHex }
        announce(now)
        val first = batch(now)
        announce(now + 45_000)
        val second = batch(now + 45_000)
        assertEquals(4, first.size)
        assertEquals(4, second.size)
        assertEquals(authors.drop(1).toSet(), (first + second).toSet())
        assertNull(routes.introductions(authors.first(), now + 45_000 + CommunityRoutes.TTL))
    }
}
