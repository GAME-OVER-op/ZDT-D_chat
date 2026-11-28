package com.zdtd.chat.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.zdtd.chat.MainActivity
import com.zdtd.chat.R

internal object ChatNotifications {
    const val OPEN_CONVERSATION = "com.zdtd.chat.action.OPEN_CONVERSATION"
    const val EXTRA_CHAT = "chat_id"
    const val MESSAGES_CHANNEL = "zdtd_chat_messages"
    private const val MESSAGE_ID = 7702

    fun ensureChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(NotificationChannel(MESSAGES_CHANNEL, "Новые сообщения", NotificationManager.IMPORTANCE_DEFAULT))
    }

    fun post(context: Context, conversation: String, title: String, attachment: Boolean) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (!manager.areNotificationsEnabled()) return
        ensureChannel(context)
        val open = Intent(context, MainActivity::class.java).setAction(OPEN_CONVERSATION)
            .putExtra(EXTRA_CHAT, conversation).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val intent = PendingIntent.getActivity(context, conversation.hashCode(), open,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(context, MESSAGES_CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(if (attachment) "Новое вложение" else "Новое сообщение")
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
            .setContentIntent(intent)
            .build()
        runCatching { manager.notify(conversation, MESSAGE_ID, notification) }
    }

    fun dismiss(context: Context, conversation: String) {
        context.getSystemService(NotificationManager::class.java)?.cancel(conversation, MESSAGE_ID)
    }

    fun dismissMessages(context: Context, conversations: List<String>) {
        conversations.forEach { dismiss(context, it) }
    }
}
