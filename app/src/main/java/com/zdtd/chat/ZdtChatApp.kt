package com.zdtd.chat

import android.app.Application
import android.content.Context
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import com.zdtd.chat.core.ChatTransport
import com.zdtd.chat.service.ChatForegroundService
import kotlinx.coroutines.flow.StateFlow

/**
 * Процесс приложения живёт дольше экрана: соединение чата не обрывается при повороте
 * устройства или временном уходе с главного экрана.
 */
class ZdtChatApp : Application(), ViewModelStoreOwner {
    override val viewModelStore: ViewModelStore = ViewModelStore()

    /** Транспорты переживают пересоздание Activity: ядро не перезапускается при повороте. */
    @Volatile
    var chatTransports: List<ChatTransport>? = null
    @Volatile var chatVisible: Boolean = false
    var pauseNetwork: (() -> Unit)? = null
    var networkState: StateFlow<ChatUiState>? = null

    companion object {
        /** Освободить transports и хранилище, не дожидаясь убийства процесса. */
        fun clearChatRuntime(context: Context) {
            val app = context.applicationContext as? ZdtChatApp ?: return
            app.viewModelStore.clear() // VM останавливает transports в onCleared
            app.chatTransports = null
            app.pauseNetwork = null
            app.networkState = null
        }

        fun pauseBackgroundRuntime(context: Context) {
            val app = context.applicationContext as? ZdtChatApp ?: return
            if (!app.chatVisible) app.pauseNetwork?.invoke()
        }

        fun stopChat(context: Context) {
            clearChatRuntime(context)
            ChatForegroundService.stop(context)
        }
    }
}
