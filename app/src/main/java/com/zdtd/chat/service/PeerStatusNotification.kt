package com.zdtd.chat.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.zdtd.chat.MainActivity
import com.zdtd.chat.R

/** Same Android channel for both modes; separate IDs avoid removing the visible status when the service stops. */
internal object PeerStatusNotification {
    const val CHANNEL_ID = "zdtd_chat_foreground"
    const val SERVICE_ID = 7701
    private const val VISIBLE_ID = 7703

    fun ensureChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, "Подключённые пиры", NotificationManager.IMPORTANCE_LOW))
        }
    }

    fun showWhileVisible(context: Context, count: Int, polling: Boolean) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        ensureChannel(context)
        if (!manager.areNotificationsEnabled() || manager.getNotificationChannel(CHANNEL_ID)?.importance == NotificationManager.IMPORTANCE_NONE) return
        runCatching { manager.notify(VISIBLE_ID, build(context, count, polling, background = false)) }
    }

    fun hideVisible(context: Context) {
        context.getSystemService(NotificationManager::class.java)?.cancel(VISIBLE_ID)
    }

    fun build(context: Context, count: Int, polling: Boolean, background: Boolean): Notification {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), flags)
        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("ZDT Чат")
            .setContentText(if (count == 0 && polling) "Подключённые пиры: 0 · Поиск" else "Подключённые пиры: $count")
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
        if (background) {
            val stop = PendingIntent.getService(context, 1,
                Intent(context, ChatForegroundService::class.java).setAction(ChatForegroundService.ACTION_STOP), flags)
            builder.setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
                .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Выключить фон", stop)
        }
        return builder.build()
    }
}
