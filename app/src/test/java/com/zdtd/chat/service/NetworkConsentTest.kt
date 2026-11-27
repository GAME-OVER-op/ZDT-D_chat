package com.zdtd.chat.service

import android.os.PowerManager
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class NetworkConsentTest {
    @Test fun systemPromptIsOneShotAndOnlyAndroidExemptionAllowsBackground() {
        val app = RuntimeEnvironment.getApplication()
        val consent = NetworkConsent(app)
        assertFalse(consent.backgroundAllowed)
        assertTrue(consent.shouldRequestBatteryExemption())
        assertFalse(NetworkConsent(app).shouldRequestBatteryExemption())
        assertFalse(consent.shouldRequestNotifications())
        val power = shadowOf(app.getSystemService(PowerManager::class.java))
        power.setIgnoringBatteryOptimizations(app.packageName, true)
        assertTrue(consent.backgroundAllowed)
        assertTrue(consent.shouldRequestNotifications())
        assertFalse(NetworkConsent(app).shouldRequestNotifications())
        assertFalse(consent.relay)
        power.setIgnoringBatteryOptimizations(app.packageName, false)
        assertFalse(consent.backgroundAllowed)
        assertFalse(consent.shouldRequestBatteryExemption())
    }

    @Test fun declineIsNotPromptedAgainAndRelayIsIndependent() {
        val app = RuntimeEnvironment.getApplication()
        val consent = NetworkConsent(app)
        assertEquals(BackgroundChoice.ASK, consent.background)
        assertFalse(consent.relay)
        consent.decide(keepOn = false, relay = true)
        val reopened = NetworkConsent(app)
        reopened.decide(keepOn = true, relay = true)
        assertEquals(BackgroundChoice.APP_ONLY, reopened.background)
        assertFalse(reopened.shouldRequestBatteryExemption())
        assertTrue(reopened.relay)
        reopened.setRelay(false)
        assertFalse(consent.relay)
    }
}
