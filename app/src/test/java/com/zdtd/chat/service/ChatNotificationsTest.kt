package com.zdtd.chat.service

import android.app.Notification
import android.app.NotificationChannel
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

    @Test fun livePeerCountWorksWithoutBackgroundAndDoesNotRemoveOtherNotifications() {
        val app = RuntimeEnvironment.getApplication()
        val manager = app.getSystemService(NotificationManager::class.java)
        shadowOf(manager).setNotificationsEnabled(true)
        ChatSettings(app).setBackground(false)
        PeerStatusNotification.showWhileVisible(app, 0, polling = true)
        val first = manager.activeNotifications.single().notification
        assertEquals(PeerStatusNotification.CHANNEL_ID, first.channelId)
        assertEquals("Подключённые пиры: 0 · Поиск", first.extras.getCharSequence(Notification.EXTRA_TEXT))
        PeerStatusNotification.showWhileVisible(app, 3, polling = false)
        val updated = manager.activeNotifications.single().notification
        assertEquals("Подключённые пиры: 3", updated.extras.getCharSequence(Notification.EXTRA_TEXT))
        manager.notify(PeerStatusNotification.SERVICE_ID, PeerStatusNotification.build(app, 3, false, background = true))
        PeerStatusNotification.hideVisible(app)
        assertEquals(PeerStatusNotification.SERVICE_ID, manager.activeNotifications.single().id)
    }

    @Test fun livePeerCountRespectsAndroidNotificationChannelSettings() {
        val app = RuntimeEnvironment.getApplication()
        val manager = app.getSystemService(NotificationManager::class.java)
        shadowOf(manager).setNotificationsEnabled(true)
        manager.createNotificationChannel(NotificationChannel(PeerStatusNotification.CHANNEL_ID, "Muted", NotificationManager.IMPORTANCE_NONE))
        PeerStatusNotification.showWhileVisible(app, 5, polling = false)
        assertEquals(NotificationManager.IMPORTANCE_NONE, manager.getNotificationChannel(PeerStatusNotification.CHANNEL_ID).importance)
        assertTrue(manager.activeNotifications.isEmpty())
    }
}
