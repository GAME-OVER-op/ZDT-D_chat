package com.zdtd.chat.service

import android.content.Context

internal enum class BackgroundChoice { ASK, APP_ONLY, KEEP_ON }

internal class NetworkConsent(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences("chat_network_consent", Context.MODE_PRIVATE)

    val background: BackgroundChoice
        get() = when (preferences.getString("background", null)) {
            "approved" -> BackgroundChoice.KEEP_ON
            "declined" -> BackgroundChoice.APP_ONLY
            else -> BackgroundChoice.ASK
        }
    val relay: Boolean get() = preferences.getBoolean("relay_encrypted_text", false)

    @Synchronized
    fun decide(keepOn: Boolean, relay: Boolean) {
        if (background != BackgroundChoice.ASK) return
        preferences.edit().putString("background", if (keepOn) "approved" else "declined")
            .putBoolean("relay_encrypted_text", relay).commit()
    }

    fun setRelay(enabled: Boolean) { preferences.edit().putBoolean("relay_encrypted_text", enabled).apply() }
}
