package com.zdtd.chat.service

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class NetworkConsentTest {
    @Test fun declineIsNotPromptedAgainAndRelayIsIndependent() {
        val app = RuntimeEnvironment.getApplication()
        val consent = NetworkConsent(app)
        assertEquals(BackgroundChoice.ASK, consent.background)
        assertFalse(consent.relay)
        consent.decide(keepOn = false, relay = true)
        val reopened = NetworkConsent(app)
        reopened.decide(keepOn = true, relay = true)
        assertEquals(BackgroundChoice.APP_ONLY, reopened.background)
        assertTrue(reopened.relay)
        reopened.setRelay(false)
        assertFalse(consent.relay)
    }
}
