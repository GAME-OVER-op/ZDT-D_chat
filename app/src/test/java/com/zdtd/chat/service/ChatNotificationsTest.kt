package com.zdtd.chat.service

import android.app.Notification
import android.app.NotificationManager
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32])
class ChatNotificationsTest {
    @Test fun usesMessageChannelAndReplacesTheNotificationForTheSameChat() {
        val app = RuntimeEnvironment.getApplication()
        val manager = app.getSystemService(NotificationManager::class.java)
        shadowOf(manager).setNotificationsEnabled(true)
        ChatNotifications.post(app, "general", "Сообщество ZDT-D", false)
        ChatNotifications.post(app, "general", "Сообщество ZDT-D", true)
        val posted = manager.activeNotifications.single().notification
        assertEquals(ChatNotifications.MESSAGES_CHANNEL, posted.channelId)
        assertEquals("Новое вложение", posted.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertEquals(Notification.VISIBILITY_PRIVATE, posted.visibility)
        ChatNotifications.dismiss(app, "general")
        assertTrue(manager.activeNotifications.isEmpty())
    }
}
