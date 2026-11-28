package com.zdtd.chat.service

import android.content.Context
import android.os.PowerManager

internal class NetworkConsent(context: Context) {
    private val app = context.applicationContext
    private val preferences = context.applicationContext.getSharedPreferences("chat_network_consent", Context.MODE_PRIVATE)

    val batteryExempt: Boolean
        get() = app.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(app.packageName) == true

    val backgroundAllowed: Boolean get() = ChatSettings(app).state.value.background && batteryExempt

    private fun markOnce(key: String): Boolean = synchronized(NetworkConsent::class.java) {
        !preferences.getBoolean(key, false) && preferences.edit().putBoolean(key, true).commit()
    }

    fun shouldRequestBatteryExemption(): Boolean =
        ChatSettings(app).state.value.background && !batteryExempt && markOnce("system_battery_prompt_shown")

    fun shouldRequestNotifications(): Boolean = markOnce("notification_prompt_shown")
}
