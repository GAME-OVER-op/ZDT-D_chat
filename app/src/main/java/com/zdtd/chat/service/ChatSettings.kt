package com.zdtd.chat.service

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal enum class ChatThemeMode { SYSTEM, LIGHT, DARK }

internal data class ChatPreferences(
    val theme: ChatThemeMode,
    val communityJoined: Boolean,
    val background: Boolean,
    val messages: Boolean,
    val relay: Boolean,
    val relayCacheMiB: Int,
    val refresh: Int,
)

internal class ChatSettings(context: Context) {
    // All consumers in a process share the same preference snapshot.
    private val app = context.applicationContext
    private val store = synchronized(stores) {
        stores.getOrPut(app) { Store(app) }
    }
    val state: StateFlow<ChatPreferences> get() = store.state

    fun setTheme(value: ChatThemeMode) = store.change { putString("theme", value.name) }
    fun setCommunity(value: Boolean) = store.change { putBoolean("community", value) }
    fun setBackground(value: Boolean) = store.change { putBoolean("background_enabled", value) }
    fun setMessages(value: Boolean) = store.change { putBoolean("message_notifications", value) }
    fun setRelay(value: Boolean) = store.change { putBoolean("relay_encrypted_text", value) }
    fun setRelayCache(value: Int) = store.change { putInt("relay_cache_mib", value.coerceIn(MIN_CACHE, MAX_CACHE)) }
    fun refreshPermissions() = store.refresh()

    private class Store(context: Context) {
        private val prefs = context.getSharedPreferences("chat_network_consent", Context.MODE_PRIVATE)
        private var revision = 0
        private val mutable = MutableStateFlow(read())
        val state = mutable.asStateFlow()

        private fun read() = ChatPreferences(
            theme = runCatching { ChatThemeMode.valueOf(prefs.getString("theme", null).orEmpty()) }.getOrDefault(ChatThemeMode.SYSTEM),
            communityJoined = prefs.getBoolean("community", true),
            background = prefs.getBoolean("background_enabled", prefs.getString("background", null) != "declined"),
            messages = prefs.getBoolean("message_notifications", true),
            relay = prefs.getBoolean("relay_encrypted_text", true),
            relayCacheMiB = prefs.getInt("relay_cache_mib", MIN_CACHE).coerceIn(MIN_CACHE, MAX_CACHE),
            refresh = revision,
        )

        @Synchronized fun change(edit: android.content.SharedPreferences.Editor.() -> Unit) {
            prefs.edit().apply(edit).apply()
            mutable.value = read()
        }

        @Synchronized fun refresh() {
            revision++
            mutable.value = read()
        }
    }

    companion object {
        const val MIN_CACHE = 128
        const val MAX_CACHE = 1024
        private val stores = java.util.WeakHashMap<Context, Store>()
    }
}
