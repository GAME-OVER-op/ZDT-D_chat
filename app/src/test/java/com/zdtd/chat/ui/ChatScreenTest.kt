package com.zdtd.chat.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import com.zdtd.chat.ChatUiState
import com.zdtd.chat.core.ChatConversation
import com.zdtd.chat.core.ChatMessage
import com.zdtd.chat.core.ChatPeer
import com.zdtd.chat.core.ChatRole
import com.zdtd.chat.core.ChatType
import com.zdtd.chat.core.ConversationSecurity
import com.zdtd.chat.core.TransportStatus
import com.zdtd.chat.ui.theme.ZDTChatTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ChatScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun inlinePhotoPreservesPortraitAndLandscapeProportionsWithinSizeLimits() {
        val aspect = mutableStateOf(0.5f)
        composeRule.setContent {
            Box(Modifier.width(240.dp)) {
                Box(Modifier.inlinePhotoSize(aspect.value).testTag("inline-photo"))
            }
        }

        val preview = composeRule.onNodeWithTag("inline-photo")
        preview.assertWidthIsEqualTo(150.dp).assertHeightIsEqualTo(300.dp)
        composeRule.runOnIdle { aspect.value = 2f }
        preview.assertWidthIsEqualTo(240.dp).assertHeightIsEqualTo(120.dp)
    }

    @Test
    fun homeScreenShowsHeaderPeerCountAndRoleCards() {
        val self = ChatPeer(
            publicKeyHex = "a".repeat(64),
            cryptoId = "a1b2c3",
            role = ChatRole.PEER,
            lastSeenAtMs = System.currentTimeMillis(),
            transport = "LOCAL",
            isSelf = true
        )
        val admin = ChatPeer(
            publicKeyHex = "b".repeat(64),
            cryptoId = "g7h8i9",
            role = ChatRole.ADMIN,
            lastSeenAtMs = System.currentTimeMillis(),
            transport = "LAN"
        )
        val state = ChatUiState(
            self = self,
            messages = listOf(
                ChatMessage(
                    id = "m1",
                    authorKeyHex = admin.publicKeyHex,
                    authorCryptoId = admin.cryptoId,
                    authorRole = ChatRole.ADMIN,
                    text = "Пожалуйста, соблюдайте правила чата. Спасибо!",
                    timestampMs = System.currentTimeMillis(),
                    outgoing = false
                )
            ),
            onlinePeers = listOf(self, admin),
            onlineCount = 2,
            transports = listOf(TransportStatus("LAN", true, "широковещательная сеть")),
            connectionLabel = "В сети",
            sentCount = 1,
            receivedCount = 1,
            uptimeMs = 1_000L,
            statusText = "Активные транспорты: 1/1",
            peerCount = 2
        )

        composeRule.setContent {
            ZDTChatTheme {
                ChatHomeScreen(state = state, onSend = {}, onPeersClick = {}, onSettingsClick = {})
            }
        }

        composeRule.onNodeWithText("Общий чат").assertIsDisplayed()
        composeRule.onNodeWithText("Пиры: 2").assertIsDisplayed()
        composeRule.onNodeWithText("ADMIN").assertIsDisplayed()
        composeRule.onNodeWithText("crypto_id: g7h8i9").assertIsDisplayed()
        composeRule.onNodeWithText("Сообщение...").assertIsDisplayed()
    }
    @Test
    fun chatOpensAtTheBottomOfHistory() {
        val state = chatState((0..120).map(::message))
        composeRule.setContent {
            ZDTChatTheme {
                ChatHomeScreen(state = state, onSend = {}, onPeersClick = {}, onSettingsClick = {})
            }
        }
        composeRule.waitUntil(5000) {
            composeRule.onAllNodesWithText("msg-120").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("msg-120").assertIsDisplayed()
    }

    @Test
    fun newMessagesFollowOnlyAtBottomAndJumpReturnsToNewest() {
        val state = mutableStateOf(chatState((0..120).map(::message)))
        composeRule.setContent { ZDTChatTheme(dark = true) { ChatHomeScreen(state.value, {}, {}) } }
        composeRule.onNodeWithText("msg-120").assertIsDisplayed()

        composeRule.runOnIdle { state.value = state.value.copy(messages = state.value.messages + message(121)) }
        composeRule.onNodeWithText("msg-121").assertIsDisplayed()

        composeRule.onNodeWithTag("chat-history").performScrollToIndex(20)
        composeRule.onNodeWithText("msg-101").assertIsDisplayed()
        composeRule.runOnIdle { state.value = state.value.copy(messages = state.value.messages + message(122)) }
        composeRule.onNodeWithText("msg-101").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("К последним сообщениям").performClick()
        composeRule.onNodeWithText("msg-122").assertIsDisplayed()
    }

    @Test
    fun privateDialogNamesItsPeerAndOpensTheKeyDialogDirectly() {
        val peer = "b".repeat(64)
        val conversation = ChatConversation(peer, ChatType.PRIVATE, peerKeyHex = peer, displayName = "Собеседник")
        var copiedPeer = ""
        composeRule.setContent {
            ZDTChatTheme(dark = false) {
                ChatHomeScreen(chatState().copy(conversations = listOf(conversation)), {}, {},
                    conversationId = peer, onCopyKey = { copiedPeer = it; true })
            }
        }
        composeRule.onNodeWithText("Собеседник").assertIsDisplayed()
        composeRule.onNodeWithText("Шифрования нет").assertIsDisplayed()
        composeRule.onNodeWithText("Настроить ключ").performClick()
        composeRule.onNodeWithText("Ключ шифрования").assertIsDisplayed()
        composeRule.onNodeWithText("Скопировать мой ключ").performClick()
        composeRule.onNodeWithText("Ключ скопирован в буфер обмена").assertIsDisplayed()
        composeRule.onNodeWithText("Сквозное шифрование").assertDoesNotExist()
        composeRule.runOnIdle { assertEquals(peer, copiedPeer) }
    }

    @Test
    fun authorFromGeneralChatCanOpenAnExplicitPrivateDialogEvenOffline() {
        val author = self.copy(publicKeyHex = "b".repeat(64), cryptoId = "b2c3d4", displayName = "Удалённый участник", isSelf = false)
        val post = message(1).copy(authorKeyHex = author.publicKeyHex, authorCryptoId = author.cryptoId, outgoing = false)
        var opened = ""
        composeRule.setContent {
            ZDTChatTheme {
                ChatHomeScreen(chatState(listOf(post)).copy(knownPeers = listOf(self, author)), {}, {}, onWritePrivate = { opened = it })
            }
        }
        composeRule.onNodeWithText("Удалённый участник").performClick()
        composeRule.onNodeWithText("Написать в личку").performClick()
        composeRule.runOnIdle { assertEquals(author.publicKeyHex, opened) }
    }

    @Test
    fun listShowsRealGeneralPreviewAndUnreadsWithNoSelfDialog() {
        val state = chatState().let {
            it.copy(conversations = listOf(
                ChatConversation("general", ChatType.GENERAL, lastText = "Последнее сообщение общего чата", unread = 7),
                ChatConversation(it.self.publicKeyHex, ChatType.PRIVATE, displayName = "Собственный аккаунт"),
            ))
        }
        var opened = ""
        composeRule.setContent {
            ZDTChatTheme { ChatListScreen(state, { opened = it }, {}, {}) }
        }
        composeRule.onNodeWithText("Последнее сообщение общего чата").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Непрочитанных: 7").assertIsDisplayed()
        composeRule.onNodeWithText("Собственный аккаунт").assertDoesNotExist()
        composeRule.onNodeWithText("Общий чат ZDT-D").performClick()
        composeRule.runOnIdle { assertEquals("general", opened) }
    }

    @Test
    fun qrStaysInTheChatListAndGeneralChatCanOpenOnlinePeers() {
        val peer = self.copy(publicKeyHex = "b".repeat(64), isSelf = false, displayName = "Участник в сети")
        val state = chatState().copy(onlinePeers = listOf(self, peer), onlineCount = 1)
        var opened = ""
        composeRule.setContent {
            ZDTChatTheme {
                MessengerApp(
                    state = state,
                    onSendText = {}, onSendImage = {}, onSendFile = {}, onReact = { _, _ -> },
                    onSaveProfile = { _, _, _ -> }, onOpenConversation = { opened = it },
                )
            }
        }
        composeRule.onNodeWithContentDescription("QR-контакт").assertIsDisplayed()
        composeRule.onNodeWithText("Пиры: 1").assertDoesNotExist()
        composeRule.onNodeWithText("Общий чат ZDT-D").performClick()
        composeRule.onNodeWithContentDescription("QR-контакт").assertDoesNotExist()
        composeRule.onNodeWithText("Пиры: 1").performClick()
        composeRule.onNodeWithText("Онлайн-пиры").assertIsDisplayed()
        composeRule.onNodeWithText("В сети: 1").assertIsDisplayed()
        composeRule.onNodeWithText("Участник в сети").performClick()
        composeRule.runOnIdle { assertEquals(peer.publicKeyHex, opened) }
    }

    @Test
    fun profileOpensFromTheTopAndBackKeepsTheSavedSearchWithoutBottomTabs() {
        val peer = "b".repeat(64)
        val privateChat = ChatConversation(peer, ChatType.PRIVATE, peerKeyHex = peer, displayName = "Собеседник", security = ConversationSecurity.VERIFIED)
        val state = mutableStateOf(chatState().copy(conversations = listOf(privateChat)))
        composeRule.setContent {
            ZDTChatTheme {
                MessengerApp(
                    state = state.value,
                    conversationId = state.value.activeConversationId,
                    onSendText = {}, onSendImage = {}, onSendFile = {}, onReact = { _, _ -> },
                    onSaveProfile = { _, _, _ -> },
                    onOpenConversation = { id ->
                        state.value = state.value.copy(activeConversationId = id,
                            messages = listOf(message(123).copy(conversationId = id, text = "История личного чата")))
                    },
                    onCloseConversation = { state.value = state.value.copy(activeConversationId = "general", messages = emptyList()) },
                )
            }
        }
        val tabs = composeRule.onNodeWithTag("messenger-tab-0")
        tabs.assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Мой профиль").performClick()
        composeRule.onNodeWithText("Сохранить профиль").assertExists()
        composeRule.onNodeWithContentDescription("Назад к чатам").performClick()
        composeRule.onNodeWithText("Поиск по чатам").performTextInput("Собеседник")
        composeRule.onNodeWithText("Общий чат ZDT-D").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Сквозное шифрование").performClick()
        composeRule.onNodeWithText("История личного чата").assertIsDisplayed()
        tabs.assertDoesNotExist()

        composeRule.mainClock.autoAdvance = false
        composeRule.onNodeWithContentDescription("Назад к чатам").performClick()
        composeRule.mainClock.advanceTimeBy(64)
        // Даже когда VM уже очистила историю, уходящий слой ещё содержит свою переписку.
        composeRule.onNodeWithText("История личного чата", useUnmergedTree = true).assertExists()
        composeRule.mainClock.autoAdvance = true
        composeRule.onNodeWithText("История личного чата").assertDoesNotExist()
        composeRule.onNodeWithText("Общий чат ZDT-D").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Очистить поиск").assertIsDisplayed()
        tabs.assertDoesNotExist()
    }

    private val self = ChatPeer("a".repeat(64), "a1b2c3", ChatRole.PEER, 1L, "LOCAL", isSelf = true)

    private fun message(index: Int) = ChatMessage(
        id = "scroll-$index", authorKeyHex = self.publicKeyHex, authorCryptoId = self.cryptoId,
        authorRole = ChatRole.PEER, text = "msg-$index", timestampMs = 1_000L + index, outgoing = true,
    )

    private fun chatState(messages: List<ChatMessage> = emptyList()) = ChatUiState(
        self = self, messages = messages, onlinePeers = listOf(self), onlineCount = 0, transports = emptyList(),
        connectionLabel = "В сети", sentCount = 0, receivedCount = 0, uptimeMs = 0, statusText = "тест", peerCount = 1,
    )
}
