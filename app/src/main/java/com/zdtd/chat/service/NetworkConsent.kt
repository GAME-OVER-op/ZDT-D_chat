package com.zdtd.chat.service

import android.content.Context
import android.os.PowerManager

internal enum class BackgroundChoice { ASK, APP_ONLY, KEEP_ON }

internal class NetworkConsent(context: Context) {
    private val app = context.applicationContext
    private val preferences = context.applicationContext.getSharedPreferences("chat_network_consent", Context.MODE_PRIVATE)

    val background: BackgroundChoice
        get() = when (preferences.getString("background", null)) {
            "approved" -> BackgroundChoice.KEEP_ON
            "declined" -> BackgroundChoice.APP_ONLY
            else -> BackgroundChoice.ASK
        }
    val relay: Boolean get() = preferences.getBoolean("relay_encrypted_text", false)

    val backgroundAllowed: Boolean
        get() = app.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(app.packageName) == true

    private fun markOnce(key: String): Boolean = synchronized(NetworkConsent::class.java) {
        !preferences.getBoolean(key, false) && preferences.edit().putBoolean(key, true).commit()
    }

    fun shouldRequestBatteryExemption(): Boolean =
        background != BackgroundChoice.APP_ONLY && !backgroundAllowed && markOnce("system_battery_prompt_shown")

    fun shouldRequestNotifications(): Boolean = backgroundAllowed && markOnce("notification_prompt_shown")

    @Synchronized
    fun decide(keepOn: Boolean, relay: Boolean) {
        if (background != BackgroundChoice.ASK) return
        preferences.edit().putString("background", if (keepOn) "approved" else "declined")
            .putBoolean("relay_encrypted_text", relay).commit()
    }

    fun setRelay(enabled: Boolean) { preferences.edit().putBoolean("relay_encrypted_text", enabled).apply() }
}
