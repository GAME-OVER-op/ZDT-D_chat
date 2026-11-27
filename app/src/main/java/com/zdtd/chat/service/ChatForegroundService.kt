package com.zdtd.chat.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.zdtd.chat.MainActivity
import com.zdtd.chat.R
import com.zdtd.chat.ZdtChatApp

/** Держит процесс чата в памяти, пока приложение свёрнуто. */
class ChatForegroundService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        try {
            startForeground(NOTIFICATION_ID, buildNotification())
            active = true
        } catch (_: Throwable) {
            stopSelf()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (NetworkConsent(this).background != BackgroundChoice.KEEP_ON) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_STOP) {
            ZdtChatApp.stopChat(this)
            return START_NOT_STICKY
        }
        return START_NOT_STICKY
    }

    /** Android 15+: dataSync-сервис обязан остановиться через 6 часов. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        stopSelf()
    }

    override fun onDestroy() {
        if (active) {
            active = false
            ZdtChatApp.pauseBackgroundRuntime(applicationContext)
        }
        super.onDestroy()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "ZDT Чат", NotificationManager.IMPORTANCE_LOW)
        )
    }

    private fun buildNotification(): Notification {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val openIntent = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), flags)
        val stopIntent = PendingIntent.getService(
            this, 1, Intent(this, ChatForegroundService::class.java).setAction(ACTION_STOP), flags
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("ZDT Чат")
            .setContentText("Общий чат подключён автоматически")
            .setContentIntent(openIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Отключиться", stopIntent)
            .setOngoing(true)
            .setSilent(true)
            .build()
    }

    companion object {
        const val ACTION_STOP = "com.zdtd.chat.action.STOP"
        private const val CHANNEL_ID = "zdtd_chat_foreground"
        private const val NOTIFICATION_ID = 7701
        @Volatile var active: Boolean = false
            private set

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
