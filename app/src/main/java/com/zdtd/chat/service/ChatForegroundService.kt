package com.zdtd.chat.service

import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import com.zdtd.chat.ZdtChatApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Держит процесс чата в памяти, пока приложение свёрнуто. */
class ChatForegroundService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        try {
            PeerStatusNotification.ensureChannel(this)
            val state = (application as ZdtChatApp).networkState
            val manager = getSystemService(NotificationManager::class.java)
            val initial = state?.value
            startForeground(PeerStatusNotification.SERVICE_ID,
                PeerStatusNotification.build(this, initial?.onlineCount ?: 0, initial?.pollingPeers == true, background = true))
            running.value = true
            PeerStatusNotification.hideVisible(this)
            if (state != null && manager != null) scope.launch {
                val starting = (initial?.onlineCount ?: 0) to (initial?.pollingPeers == true)
                state.map { it.onlineCount to it.pollingPeers }.distinctUntilChanged().dropWhile { it == starting }
                    .collect { (count, polling) ->
                        runCatching { manager.notify(PeerStatusNotification.SERVICE_ID,
                            PeerStatusNotification.build(this@ChatForegroundService, count, polling, background = true)) }
                    }
            }
        } catch (_: Throwable) {
            stopSelf()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!NetworkConsent(this).backgroundAllowed) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_STOP) {
            ChatSettings(this).setBackground(false)
            stopSelf()
            return START_NOT_STICKY
        }
        return START_NOT_STICKY
    }

    /** Android 15+: dataSync-сервис обязан остановиться через 6 часов. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        if (active) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            running.value = false
            ZdtChatApp.pauseBackgroundRuntime(applicationContext)
        }
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "com.zdtd.chat.action.STOP"
        private val running = MutableStateFlow(false)
        internal val status = running.asStateFlow()
        val active: Boolean get() = running.value

        fun start(context: Context) {
            val intent = Intent(context, ChatForegroundService::class.java)
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (_: Throwable) {
                // Не блокируем запуск чата, если ОС отказала в фоновой службе.
            }
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, ChatForegroundService::class.java)) }
        }
    }
}
