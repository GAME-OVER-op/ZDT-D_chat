package com.zdtd.chat.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.isNotDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.zdtd.chat.ChatUiState
import com.zdtd.chat.core.ChatConversation
import com.zdtd.chat.core.ChatPeer
import com.zdtd.chat.core.ChatRole
import com.zdtd.chat.core.ChatType
import com.zdtd.chat.ui.theme.ZDTChatTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ChatListAuditTest {
    @get:Rule val compose = createComposeRule()

    private val self = ChatPeer("a".repeat(64), "a1b2c3", ChatRole.PEER, 1L, "LOCAL", isSelf = true)

    private fun state(
        conversations: List<ChatConversation> = emptyList(),
        onlinePeers: List<ChatPeer> = listOf(self),
        onlineCount: Int = 0,
        connectionLabel: String = "Нет соединения",
    ) = ChatUiState(
        self = self,
        messages = emptyList(),
        onlinePeers = onlinePeers,
        onlineCount = onlineCount,
        transports = emptyList(),
        connectionLabel = connectionLabel,
        sentCount = 0,
        receivedCount = 0,
        uptimeMs = 0,
        statusText = "тест",
        peerCount = 1,
        conversations = conversations,
    )

    private fun show(state: ChatUiState, dark: Boolean = true) {
        compose.setContent {
            ZDTChatTheme(dark = dark) { ChatListScreen(state, {}, {}, {}) }
        }
    }

    @Test
    fun unreadDividerMarksFirstUnreadAndDisappearsWhenRead() {
        val peerKey = "b".repeat(64)
        fun chat(unread: Int) = ChatConversation(
            id = peerKey, type = ChatType.PRIVATE, displayName = "Аня",
            lastText = "Привет", lastTs = 1_000L, unread = unread,
        )
        val uiState = mutableStateOf(state(conversations = listOf(chat(0))))
        compose.setContent {
            ZDTChatTheme(dark = true) { ChatListScreen(uiState.value, {}, {}, {}) }
        }
        compose.onNodeWithTag("chat-unread-divider").assertDoesNotExist()

        compose.runOnIdle { uiState.value = uiState.value.copy(conversations = listOf(chat(2))) }
        compose.waitUntil(5_000) { compose.onNodeWithTag("chat-unread-divider").isDisplayed() }
        compose.onNodeWithText("Новые сообщения").assertIsDisplayed()

        compose.runOnIdle { uiState.value = uiState.value.copy(conversations = listOf(chat(0))) }
        compose.waitUntil(5_000) { compose.onNodeWithTag("chat-unread-divider").isNotDisplayed() }
    }

    @Test
    fun pinnedGeneralKeepsPinIconWhenItHasUnreadMessages() {
        show(state(conversations = listOf(
            ChatConversation("general", ChatType.GENERAL, lastText = "Важная весть", lastTs = 1_000L, unread = 3),
        )), dark = false)

        compose.onNodeWithContentDescription("Закреплено").assertIsDisplayed()
        compose.onNodeWithContentDescription("Непрочитанных: 3").assertIsDisplayed()
        compose.onNodeWithText("Общий чат ZDT-D").assertIsDisplayed()
        compose.onNodeWithText("Важная весть").assertIsDisplayed()
    }

    @Test
    fun emptySearchOffersResetInsteadOfDeadEnd() {
        val dialog = ChatConversation(
            id = "b".repeat(64), type = ChatType.PRIVATE, displayName = "Настоящий диалог",
            lastText = "Исходное сообщение", lastTs = 1_000L,
        )
        show(state(conversations = listOf(dialog)), dark = false)
        compose.onNodeWithContentDescription("Поиск").performClick()
        compose.onNodeWithText("Поиск по чатам").performTextInput("совсем не то")

        compose.onNodeWithText("Ничего не найдено").assertIsDisplayed()
        compose.onNodeWithText("Попробуйте другое имя, ID или слово из последнего сообщения.").assertIsDisplayed()
        compose.onNodeWithText("Настоящий диалог").assertDoesNotExist()
        compose.onNodeWithText("Сбросить поиск").performClick()

        // Сброс возвращает исходное состояние: поиск закрыт, запрос пуст, чат снова в списке.
        compose.onNodeWithContentDescription("Очистить поиск").assertDoesNotExist()
        compose.onNodeWithContentDescription("Поиск").assertIsDisplayed()
        compose.onNodeWithTag("chat-list").performScrollToIndex(0)
        compose.onNodeWithText("Настоящий диалог").assertIsDisplayed()
    }

    @Test
    fun headerShowsRealConnectionStateInsteadOfPlaceholder() {
        val uiState = mutableStateOf(state(connectionLabel = "Нет соединения"))
        compose.setContent {
            ZDTChatTheme(dark = false) { ChatListScreen(uiState.value, {}, {}, {}) }
        }
        compose.onNodeWithText("Нет соединения").assertIsDisplayed()

        compose.runOnIdle { uiState.value = uiState.value.copy(onlineCount = 2, connectionLabel = "В сети") }
        compose.onNodeWithText("В сети: 2").assertIsDisplayed()
        compose.onNodeWithText("Нет соединения").assertDoesNotExist()
    }

    @Test
    fun compactHeaderKeepsToolsAndDrawerNavigationAtLargeTextSize() {
        val room = ChatConversation("room-demo", ChatType.ROOM, displayName = "Команда", lastText = "До завтра", lastTs = 1_000L)
        val uiState = state(conversations = listOf(room))
        var settingsOpened = 0
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 1.8f)) {
                Box(Modifier.widthIn(max = 320.dp)) {
                    ZDTChatTheme(dark = true) {
                        ChatListScreen(uiState, {}, {}, {}, onSettingsClick = { settingsOpened++ })
                    }
                }
            }
        }

        compose.onNodeWithContentDescription("Поиск").assertIsDisplayed()
        compose.onNodeWithContentDescription("QR-контакт").assertIsDisplayed()
        compose.onNodeWithContentDescription("Мой профиль").assertIsDisplayed()
        compose.onNodeWithTag("chat-folders").performScrollToIndex(2)
        compose.onNodeWithText("Группы").performClick()
        compose.onNodeWithContentDescription("Открыть меню").performClick()
        compose.onNodeWithText("Настройки").assertIsDisplayed().performClick()

        compose.runOnIdle { assertEquals(1, settingsOpened) }
        compose.onNodeWithText("Группы").assertIsSelected()
        compose.onNodeWithText("Команда").assertIsDisplayed()
        compose.onNodeWithText("До завтра").assertIsDisplayed()
        compose.onNodeWithText(chatListTime(room.lastTs)).assertIsDisplayed()
    }

    @Test
    fun voicePreviewAndPresenceAreReadableInList() {
        val peerKey = "b".repeat(64)
        val peer = self.copy(publicKeyHex = peerKey, cryptoId = "b2c3d4", displayName = "Аня", isSelf = false)
        show(state(
            conversations = listOf(ChatConversation(
                id = peerKey, type = ChatType.PRIVATE, displayName = "Аня",
                lastText = "voice-7.m4a", lastTs = 1_000L,
            )),
            onlinePeers = listOf(self, peer),
            onlineCount = 1,
        ), dark = false)

        compose.onNodeWithText("Голосовое сообщение").assertIsDisplayed()
        compose.onNodeWithContentDescription("В сети").assertIsDisplayed()
        compose.onNodeWithText("voice-7.m4a").assertDoesNotExist()
    }

    @Test
    fun clearActionIsHiddenWithoutCallback() {
        val peerKey = "b".repeat(64)
        val dialog = ChatConversation(
            id = peerKey, type = ChatType.PRIVATE, displayName = "Аня",
            lastText = "Привет", lastTs = 1_000L,
        )
        val uiState = state(conversations = listOf(dialog))
        val hasCallback = mutableStateOf(false)
        compose.setContent {
            ZDTChatTheme(dark = false) {
                ChatListScreen(uiState, {}, {}, {},
                    onClearChat = if (hasCallback.value) ({ true }) else null)
            }
        }

        compose.onNodeWithText("Аня").performTouchInput { longClick() }
        compose.onNodeWithText("Открыть").assertIsDisplayed()
        compose.onNodeWithText("Очистить у себя").assertDoesNotExist()

        // С колбэком пункт очистки должен появляться без повторного setContent.
        compose.runOnIdle { hasCallback.value = true }
        compose.onNodeWithText("Аня").performTouchInput { longClick() }
        compose.onNodeWithText("Очистить у себя").assertIsDisplayed()
    }

    @Test
    fun infoSheetFromListDoesNotClaimMissingAttachments() {
        val peerKey = "b".repeat(64)
        val dialog = ChatConversation(
            id = peerKey, type = ChatType.PRIVATE, displayName = "Аня",
            lastText = "Привет", lastTs = 1_000L,
        )
        show(state(conversations = listOf(dialog)), dark = false)

        compose.onNodeWithText("Аня").performTouchInput { longClick() }
        compose.onNodeWithText("Информация о чате").performClick()
        compose.onNodeWithText("Тип чата: Личный чат").assertIsDisplayed()

        // Список не знает вложения чата, поэтому секция не должна показываться.
        compose.onNodeWithText("Вложений пока нет").assertDoesNotExist()
        compose.onNodeWithText("Вложения: 0").assertDoesNotExist()
    }
}
