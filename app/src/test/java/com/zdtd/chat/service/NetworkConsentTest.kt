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
        assertTrue(consent.shouldRequestNotifications()) // notification permission is independent of the battery exemption
        assertFalse(NetworkConsent(app).shouldRequestNotifications())
        val power = shadowOf(app.getSystemService(PowerManager::class.java))
        power.setIgnoringBatteryOptimizations(app.packageName, true)
        assertTrue(consent.backgroundAllowed)
        assertFalse(consent.shouldRequestNotifications())
        assertTrue(ChatSettings(app).state.value.relay)
        power.setIgnoringBatteryOptimizations(app.packageName, false)
        assertFalse(consent.backgroundAllowed)
        assertFalse(consent.shouldRequestBatteryExemption())
    }

    @Test fun notificationThemeAndCommunitySettingsPersist() {
        val app = RuntimeEnvironment.getApplication()
        val settings = ChatSettings(app)
        val initial = settings.state.value
        assertTrue(initial.messages)
        assertEquals(ChatThemeMode.SYSTEM, initial.theme)
        assertTrue(initial.communityJoined)

        settings.setMessages(false)
        settings.setCommunity(false)
        settings.setTheme(ChatThemeMode.DARK)
        val updated = ChatSettings(app).state.value
        assertFalse(updated.messages)
        assertFalse(updated.communityJoined)
        assertEquals(ChatThemeMode.DARK, updated.theme)

        settings.setMessages(true)
        settings.setCommunity(true)
        settings.setTheme(ChatThemeMode.LIGHT)
        val restored = ChatSettings(app).state.value
        assertTrue(restored.messages)
        assertTrue(restored.communityJoined)
        assertEquals(ChatThemeMode.LIGHT, restored.theme)
    }

    @Test fun backgroundAndRelaySwitchesAreIndependentAndPersist() {
        val app = RuntimeEnvironment.getApplication()
        val consent = NetworkConsent(app)
        val settings = ChatSettings(app)
        assertTrue(settings.state.value.relay)
        settings.setBackground(false)
        assertFalse(consent.shouldRequestBatteryExemption())
        val power = shadowOf(app.getSystemService(PowerManager::class.java))
        power.setIgnoringBatteryOptimizations(app.packageName, true)
        assertFalse(consent.backgroundAllowed)
        settings.setBackground(true)
        assertTrue(consent.backgroundAllowed)
        settings.setRelay(false)
        assertFalse(ChatSettings(app).state.value.relay)
        settings.setRelayCache(1025)
        assertEquals(1024, ChatSettings(app).state.value.relayCacheMiB)
        settings.setRelayCache(100)
        assertEquals(128, ChatSettings(app).state.value.relayCacheMiB)
    }
}
