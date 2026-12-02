package com.zdtd.chat.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.isNotDisplayed
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityOptionsCompat
import com.zdtd.chat.ChatUiState
import com.zdtd.chat.core.AttachmentKind
import com.zdtd.chat.core.ChatAttachment
import com.zdtd.chat.core.ChatConversation
import com.zdtd.chat.core.ChatMessage
import com.zdtd.chat.core.ChatPeer
import com.zdtd.chat.core.ChatReaction
import com.zdtd.chat.core.ChatRole
import com.zdtd.chat.core.ChatType
import com.zdtd.chat.core.ConversationSecurity
import com.zdtd.chat.core.MediaGuard
import com.zdtd.chat.core.TransportStatus
import com.zdtd.chat.core.replyReference
import com.zdtd.chat.ui.theme.ZDTChatTheme
import com.zdtd.chat.ui.theme.incomingBubbleTokens
import kotlin.math.pow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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
    fun homeScreenShowsParticipantRoleInTheGroupAndIdInTheirProfile() {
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
        composeRule.onNodeWithText("Сообщение...").assertIsDisplayed()
        composeRule.onNodeWithText("g7h8i9").performClick()
        composeRule.onNodeWithText("crypto_id: g7h8i9").assertIsDisplayed()
    }

    @Test
    fun adjacentGroupMessagesShareSenderNameAndAvatar() {
        val author = self.copy(publicKeyHex = "b".repeat(64), displayName = "Автор", isSelf = false)
        val posts = (1..3).map { index -> message(index).copy(authorKeyHex = author.publicKeyHex, outgoing = false) }
        val state = chatState(posts + message(4).copy(delivery = "DELIVERED")).copy(knownPeers = listOf(self, author))
        composeRule.setContent { ZDTChatTheme { ChatHomeScreen(state, {}, {}) } }
        composeRule.onAllNodesWithText("Автор").assertCountEquals(1)
        composeRule.onAllNodesWithText("АВ").assertCountEquals(1)
        composeRule.onNodeWithContentDescription("Доставлено").assertIsDisplayed()
    }

    @Test
    fun timeUsesTheFreeEndOfTheLastLineOfAMultilineMessage() {
        val text = "Обсудим расписание и согласуем подходящее время встречи.\nДа"
        composeRule.setContent {
            ZDTChatTheme {
                Box(Modifier.width(232.dp)) { MessageCard(message(1).copy(text = text, delivery = "DELIVERED")) }
            }
        }

        val body = composeRule.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val clock = composeRule.onNodeWithContentDescription("Время:", substring = true, useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot
        assertTrue("Часы $clock должны поместиться рядом с «Да» в конце текста $body", clock.center.y < body.bottom)
        assertTrue("Часы $clock должны стоять в конце последней строки", clock.center.y > body.center.y)
    }

    @Test
    fun shortReplyUsesTheTrailingEdgeOfItsWiderQuoteForDelivery() {
        val post = message(1).copy(text = "Да", delivery = "DELIVERED")
        composeRule.setContent {
            ZDTChatTheme {
                Box(Modifier.width(228.dp)) {
                    MessageCard(post, replyQuote = ChatQuote("Участник", "Подробное сообщение с повесткой встречи. ".repeat(3)))
                }
            }
        }

        val quote = composeRule.onNodeWithTag("chat-quote-${post.id}", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val delivery = composeRule.onNodeWithContentDescription("Доставлено", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertEquals("Статус должен стоять у правого края содержимого пузыря", quote.right, delivery.right, 1f)
    }

    @Test
    fun compactMessageWrapsOnlyTheClockWhenTheWindowBecomesTooNarrow() {
        val width = mutableStateOf(232.dp)
        val post = message(1).copy(text = "Принято", delivery = "DELIVERED")
        composeRule.setContent {
            ZDTChatTheme { Box(Modifier.width(width.value).testTag("window")) { MessageCard(post) } }
        }
        fun body() = composeRule.onNodeWithText(post.text, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        fun time() = composeRule.onNodeWithContentDescription("Время:", substring = true, useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot
        val bubble = composeRule.onNodeWithTag("chat-message-${post.id}").fetchSemanticsNode().boundsInRoot
        val window = composeRule.onNodeWithTag("window").fetchSemanticsNode().boundsInRoot
        assertTrue("Короткий пузырь $bubble должен быть уже окна $window", bubble.width < window.width)
        val firstBody = body()
        val firstClock = time()
        assertTrue("Время $firstClock должно стоять рядом с текстом $firstBody",
            firstClock.left >= firstBody.right && firstClock.center.y < firstBody.bottom)

        // Порог зависит от метрик фактического шрифта. Даём ровно на 4 dp меньше,
        // чем только что заняли текст, промежуток и статус вместе.
        val narrowWidth = with(composeRule.density) { bubble.width.toDp() } - 4.dp
        composeRule.runOnIdle { width.value = narrowWidth }
        val narrowBody = body()
        val narrowClock = time()
        assertEquals("Само слово по-прежнему помещается", firstBody.height, narrowBody.height, 1f)
        assertTrue("Часы $narrowClock не должны перекрывать заполненную строку $narrowBody", narrowClock.top >= narrowBody.bottom)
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
    fun replyKeepsDraftOnFailureAndSendsOriginalLocalId() {
        var acceptReply = false
        val attempts = mutableListOf<Pair<String, String>>()
        val plainTexts = mutableListOf<String>()
        composeRule.setContent {
            ZDTChatTheme {
                ChatHomeScreen(chatState(listOf(message(1))), plainTexts::add, {}, onSendReply = { text, localId ->
                    attempts += text to localId
                    acceptReply
                })
            }
        }
        composeRule.onNodeWithText("msg-1").performClick()
        composeRule.onNodeWithText("Ответить").performClick()
        composeRule.onNodeWithTag("chat-reply-draft").assertIsDisplayed()
        composeRule.onNodeWithText("Сообщение...").performTextInput("мой ответ")
        composeRule.onNodeWithContentDescription("Отправить").performClick()
        composeRule.onNodeWithTag("chat-reply-draft").assertIsDisplayed()
        composeRule.onNodeWithText("мой ответ").assertIsDisplayed()
        composeRule.runOnIdle { acceptReply = true }
        composeRule.onNodeWithContentDescription("Отправить").performClick()
        composeRule.onNodeWithTag("chat-reply-draft").assertDoesNotExist()
        composeRule.onNodeWithText("Сообщение...").performTextInput("отдельное сообщение")
        composeRule.onNodeWithContentDescription("Отправить").performClick()
        composeRule.runOnIdle {
            assertEquals(listOf("мой ответ" to "scroll-1", "мой ответ" to "scroll-1"), attempts)
            assertEquals(listOf("отдельное сообщение"), plainTexts)
        }
    }

    @Test
    fun quoteFindsOldAttachmentBySharedReferenceAndMissingQuoteIsExplained() {
        val partId = "a".repeat(32)
        val oldPhoto = message(3).copy(id = "file-$partId", text = "", attachment = ChatAttachment(
            partId, "Архивное фото.jpg", "image/jpeg", sizeBytes = 247, chunksTotal = 1, kind = AttachmentKind.IMAGE,
        ))
        val unknownReply = message(119).copy(replyToId = "missing")
        val photoReply = message(120).copy(replyToId = oldPhoto.replyReference())
        val history = (0..120).map {
            when (it) { 3 -> oldPhoto; 119 -> unknownReply; 120 -> photoReply; else -> message(it) }
        }
        composeRule.setContent { ZDTChatTheme { ChatHomeScreen(chatState(history), {}, {}) } }
        composeRule.onNodeWithText("Сообщение недоступно").assertIsDisplayed()
        composeRule.onNodeWithTag("chat-message-${oldPhoto.id}").assertDoesNotExist()
        composeRule.onNodeWithTag("chat-quote-${photoReply.id}").performClick()
        composeRule.onNodeWithTag("chat-message-${oldPhoto.id}").assertIsDisplayed()
    }

    @Test
    fun inwardSwipeOffersReplyWithoutOpeningMessageActions() {
        val post = message(1).copy(text = "Длинное сообщение для жеста ответа")
        composeRule.setContent { ZDTChatTheme { ChatHomeScreen(chatState(listOf(post)), {}, {}, onSendReply = { _, _ -> true }) } }
        composeRule.onNodeWithTag("chat-message-${post.id}").performTouchInput { swipeLeft() }
        composeRule.onNodeWithTag("chat-reply-draft").assertIsDisplayed()
        composeRule.onNodeWithText("Действия с сообщением").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Отменить ответ").performClick()
        composeRule.onNodeWithTag("chat-reply-draft").assertDoesNotExist()
    }

    @Test
    fun openingAttachmentSheetDoesNotRequestPermissionsAndPickerResultNeverChangesRecipient() {
        val state = mutableStateOf(chatState())
        val requested = mutableStateOf<String?>(null)
        val peerId = "b".repeat(64)
        val chosen = Uri.parse("content://test/file")
        var pickerRequest: Int? = null
        var otherRequests = 0
        val sent = mutableListOf<Uri>()
        val registry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                if (contract is ActivityResultContracts.OpenDocument) pickerRequest = requestCode else otherRequests++
            }
        }
        val owner = object : ActivityResultRegistryOwner { override val activityResultRegistry = registry }
        composeRule.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                ZDTChatTheme {
                    MessengerApp(state.value, {}, {}, { sent += it }, { _, _ -> }, { _, _, _ -> },
                        requestedConversationId = requested.value, onConversationRequestHandled = { requested.value = null })
                }
            }
        }
        composeRule.onNodeWithText("Общий чат ZDT-D").performClick()
        composeRule.onNodeWithContentDescription("Прикрепить файл").performClick()
        composeRule.onNodeWithText("Вложения").assertIsDisplayed()
        composeRule.runOnIdle { assertEquals(0, otherRequests); assertEquals(null, pickerRequest) }
        composeRule.onNodeWithText("Файл").performClick()
        composeRule.runOnIdle { registry.dispatchResult(checkNotNull(pickerRequest), Activity.RESULT_OK, Intent().setData(chosen)) }
        composeRule.runOnIdle { assertEquals(listOf(chosen), sent) }

        composeRule.onNodeWithContentDescription("Прикрепить файл").performClick()
        composeRule.onNodeWithText("Файл").performClick()
        composeRule.runOnIdle {
            state.value = state.value.copy(activeConversationId = peerId,
                conversations = listOf(ChatConversation(peerId, ChatType.PRIVATE, displayName = "Новый чат")))
            requested.value = peerId
        }
        composeRule.onNodeWithText("Новый чат").assertIsDisplayed()
        composeRule.runOnIdle { registry.dispatchResult(checkNotNull(pickerRequest), Activity.RESULT_OK, Intent().setData(chosen)) }
        composeRule.runOnIdle { assertEquals(listOf(chosen), sent) }
    }

    @Test
    fun oversizedMediaOnlyOffersGenericFileAction() {
        val large = ChatAttachment("video", "Большое видео.mp4", "video/mp4",
            sizeBytes = MediaGuard.MAX_BYTES.toLong() + 1, chunksTotal = 1, localPath = "payload",
            kind = AttachmentKind.VIDEO)
        var opened: ChatAttachment? = null
        composeRule.setContent {
            ZDTChatTheme {
                MessengerApp(chatState(listOf(message(1).copy(attachment = large))), {}, {}, {}, { _, _ -> }, { _, _, _ -> },
                    onOpenAttachment = { opened = it })
            }
        }
        composeRule.onNodeWithText("Общий чат ZDT-D").performClick()
        composeRule.onNodeWithContentDescription("Смотреть видео в чате").assertDoesNotExist()
        composeRule.onNodeWithText("Большое видео.mp4").performClick()
        composeRule.runOnIdle { assertEquals(large.copy(mime = "application/octet-stream"), opened) }
        composeRule.onNodeWithContentDescription("Закрыть").assertDoesNotExist()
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
    fun verifiedPrivateChatKeepsKeyAndCallActionsInTheNewHeader() {
        val peer = "b".repeat(64)
        val conversation = ChatConversation(peer, ChatType.PRIVATE, peerKeyHex = peer,
            displayName = "Собеседник", security = ConversationSecurity.VERIFIED)
        composeRule.setContent {
            ZDTChatTheme(dark = true) {
                ChatHomeScreen(chatState().copy(conversations = listOf(conversation)), {}, {}, conversationId = peer, onStartCall = {})
            }
        }
        composeRule.onNodeWithContentDescription("Голосовой вызов").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Меню чата").performClick()
        composeRule.onNodeWithText("Ключ шифрования").performClick()
        composeRule.onNodeWithText("Скопировать мой ключ").assertIsDisplayed()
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
        composeRule.onNodeWithContentDescription("Поиск").performClick()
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

    @Test
    fun chatFoldersSeparateGroupsAndUnreadDialogs() {
        val chats = listOf(
            ChatConversation("general", ChatType.GENERAL),
            ChatConversation("b".repeat(64), ChatType.PRIVATE, displayName = "Новый диалог", unread = 2),
            ChatConversation("room-demo", ChatType.ROOM, displayName = "Команда"),
        )
        composeRule.setContent {
            ZDTChatTheme(dark = false) {
                ChatListScreen(chatState().copy(conversations = chats), {}, {}, {})
            }
        }
        composeRule.onNodeWithText("Группы").performClick()
        composeRule.onNodeWithText("Группы").assertIsSelected()
        composeRule.onNodeWithText("Команда").assertIsDisplayed()
        composeRule.onNodeWithText("Новый диалог").assertDoesNotExist()
        composeRule.onNodeWithTag("chat-folders").performScrollToIndex(3)
        composeRule.onNodeWithText("Непрочитанные").performClick()
        composeRule.onNodeWithText("Новый диалог").assertIsDisplayed()
        composeRule.onNodeWithText("Команда").assertDoesNotExist()
    }

    @Test
    fun searchFiltersLoadedHistoryAndHighlightsJumpedMessages() {
        val posts = listOf(
            message(1).copy(text = "нужное сообщение"),
            message(2).copy(text = "совсем другое"),
            message(3).copy(text = "НУЖНОЕ ещё раз"),
        )
        composeRule.setContent { ZDTChatTheme { ChatHomeScreen(chatState(posts), {}, {}) } }

        composeRule.onNodeWithContentDescription("Поиск по сообщениям").performClick()
        composeRule.onNodeWithTag("chat-search-input").performTextInput("нужное")
        composeRule.onNodeWithText("Найдено: 2").assertIsDisplayed()
        composeRule.onNodeWithTag("chat-search-count").assertIsDisplayed()
        composeRule.onNodeWithText("Дальше").assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithText("Дальше").performClick()
        composeRule.onNodeWithTag("chat-highlight-scroll-1").assertIsDisplayed()
        composeRule.onNodeWithText("Дальше").performClick()
        composeRule.onNodeWithTag("chat-highlight-scroll-3").assertIsDisplayed()
        composeRule.onNodeWithText("Раньше").performClick()
        composeRule.onNodeWithTag("chat-highlight-scroll-1").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Закрыть поиск по сообщениям").performClick()
        composeRule.onNodeWithTag("chat-highlight-scroll-1").assertDoesNotExist()
    }

    @Test
    fun incomingBubbleTokensStayContrastyInBothThemes() {
        fun channel(value: Float): Double {
            val linear = value.toDouble()
            return if (linear <= 0.04045) linear / 12.92 else ((linear + 0.055) / 1.055).pow(2.4)
        }
        fun luminance(color: Color): Double =
            0.2126 * channel(color.red) + 0.7152 * channel(color.green) + 0.0722 * channel(color.blue)
        fun contrast(a: Color, b: Color): Double {
            val first = luminance(a)
            val second = luminance(b)
            return (maxOf(first, second) + 0.05) / (minOf(first, second) + 0.05)
        }

        val dark = incomingBubbleTokens(true)
        val light = incomingBubbleTokens(false)
        assertTrue(contrast(dark.text, dark.background) >= 4.5)
        assertTrue(contrast(light.text, light.background) >= 4.5)
        assertEquals(1f, dark.background.alpha, 0.001f)
        assertEquals(1f, light.background.alpha, 0.001f)
        assertTrue(dark.background != light.background)
        assertTrue(contrast(dark.border, dark.background) >= 1.2)
        assertTrue(contrast(light.border, light.background) >= 1.2)
        assertTrue(contrast(dark.quoteBackground, dark.background) >= 1.05)
        assertTrue(contrast(light.quoteBackground, light.background) >= 1.05)
    }

    @Test
    fun chatInfoSheetShowsMetadataAttachmentsParticipantsAndOpensRoomSettings() {
        val peer = self.copy(publicKeyHex = "b".repeat(64), cryptoId = "b2c3d4", displayName = "Участник", isSelf = false)
        val room = ChatConversation("room-demo", ChatType.ROOM, displayName = "Команда", security = ConversationSecurity.VERIFIED)
        val document = ChatAttachment("doc-1", "Документ.pdf", "application/pdf", sizeBytes = 1024, chunksTotal = 1)
        val post = message(1).copy(conversationId = "room-demo", outgoing = false, authorKeyHex = peer.publicKeyHex, attachment = document)
        var settingsOpened = 0
        composeRule.setContent {
            ZDTChatTheme {
                ChatHomeScreen(
                    chatState(listOf(post)).copy(conversations = listOf(room), knownPeers = listOf(self, peer)),
                    {}, {}, conversationId = "room-demo", onRoomSettings = { settingsOpened++ },
                )
            }
        }

        composeRule.onNodeWithContentDescription("Информация о чате").performClick()
        composeRule.onNodeWithText("Информация о чате").assertIsDisplayed()
        composeRule.onNodeWithText("Тип чата: Закрытый чат").assertIsDisplayed()
        composeRule.onNodeWithText("Шифрование: Ключ комнаты · Сквозное шифрование").assertIsDisplayed()
        // Имя видно и в шапке пузыря, и в списке участников шторки.
        composeRule.onAllNodesWithText("Участник").assertCountEquals(2)
        composeRule.onNodeWithText("Вложения: 1").assertIsDisplayed()
        // Имя вложения видно и в пузырьке, и в шторке сведений.
        composeRule.onAllNodesWithText("Документ.pdf", substring = true).assertCountEquals(2)
        composeRule.onNodeWithText("Настройки закрытого чата").performClick()
        composeRule.runOnIdle { assertEquals(1, settingsOpened) }
    }

    @Test
    fun generalChatInfoSheetOpensParticipantsAndPrivateChatOpensPeerProfile() {
        var peersOpened = 0
        val state = mutableStateOf(chatState())
        composeRule.setContent {
            ZDTChatTheme {
                ChatHomeScreen(state = state.value, onSend = {}, conversationId = state.value.activeConversationId,
                    onPeersClick = { peersOpened++ })
            }
        }
        composeRule.onNodeWithContentDescription("Информация о чате").performClick()
        composeRule.onNodeWithText("Тип чата: Общий чат").assertIsDisplayed()
        composeRule.onNodeWithText("Участники общего чата").performClick()
        composeRule.runOnIdle { assertEquals(1, peersOpened) }

        val peerKey = "b".repeat(64)
        val privateChat = ChatConversation(peerKey, ChatType.PRIVATE, peerKeyHex = peerKey,
            displayName = "Собеседник", security = ConversationSecurity.VERIFIED, cryptoId = "b2c3d4")
        composeRule.runOnIdle {
            state.value = state.value.copy(conversations = listOf(privateChat), activeConversationId = peerKey)
        }
        composeRule.onNodeWithContentDescription("Информация о чате").performClick()
        composeRule.onNodeWithText("Тип чата: Личный чат").assertIsDisplayed()
        composeRule.onNodeWithText("Идентификатор: crypto_id: b2c3d4").assertIsDisplayed()
        composeRule.onNodeWithText("Профиль собеседника").performClick()
        composeRule.onNodeWithText("crypto_id: b2c3d4").assertIsDisplayed()
    }

    @Test
    fun longPressOnChatRowOpensActionsInsteadOfClearingImmediately() {
        val peerKey = "b".repeat(64)
        val chat = ChatConversation(peerKey, ChatType.PRIVATE, peerKeyHex = peerKey, displayName = "Собеседник",
            unread = 3, cryptoId = "b2c3d4", security = ConversationSecurity.VERIFIED)
        val state = chatState().copy(conversations = listOf(chat),
            knownPeers = listOf(self, self.copy(publicKeyHex = peerKey, displayName = "Собеседник", isSelf = false)))
        var cleared = ""
        var opened = ""
        composeRule.setContent {
            ZDTChatTheme { ChatListScreen(state, { opened = it }, {}, {}, onClearChat = { cleared = it; true }) }
        }

        composeRule.onNodeWithText("Собеседник").performTouchInput { longClick() }
        composeRule.onNodeWithText("Очистить чат у себя?").assertDoesNotExist()
        composeRule.onNodeWithText("Открыть").assertIsDisplayed()
        composeRule.onNodeWithText("Информация о чате").assertIsDisplayed()
        composeRule.onNodeWithText("Очистить у себя").assertIsDisplayed()
        composeRule.onNodeWithText("Информация о чате").performClick()
        composeRule.onNodeWithText("Тип чата: Личный чат").assertIsDisplayed()
        composeRule.onNodeWithText("Идентификатор: crypto_id: b2c3d4").assertIsDisplayed()
        composeRule.onNodeWithText("Закрыть").performClick()

        composeRule.onNodeWithText("Собеседник").performTouchInput { longClick() }
        composeRule.onNodeWithText("Очистить у себя").performClick()
        composeRule.onNodeWithText("Очистить чат у себя?").assertIsDisplayed()
        composeRule.onNodeWithText("Очистить").performClick()
        composeRule.runOnIdle { assertEquals(peerKey, cleared) }

        composeRule.onNodeWithText("Собеседник").performTouchInput { longClick() }
        composeRule.onNodeWithText("Открыть").performClick()
        composeRule.runOnIdle { assertEquals(peerKey, opened) }
    }

    @Test
    fun doubleTapQuickReactKeepsLongClickAndSwipeReplyWorking() {
        val reacted = mutableListOf<Pair<String, String>>()
        val post = message(1).copy(text = "реакция")
        val other = message(2).copy(text = "другое")
        val state = mutableStateOf(chatState(listOf(post, other)))
        composeRule.setContent {
            ZDTChatTheme {
                ChatHomeScreen(state.value, {}, {}, conversationId = state.value.activeConversationId,
                    onReact = { id, emoji -> reacted += id to emoji }, onSendReply = { _, _ -> true })
            }
        }

        composeRule.onNodeWithText("другое").performTouchInput { swipeLeft() }
        composeRule.onNodeWithTag("chat-reply-draft").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Отменить ответ").performClick()

        composeRule.onNodeWithText("реакция").performTouchInput { doubleClick() }
        composeRule.runOnIdle { assertEquals(listOf("scroll-1" to "❤️"), reacted) }
        composeRule.onNodeWithText("Действия с сообщением").assertDoesNotExist()

        composeRule.onNodeWithText("реакция").performTouchInput { longClick() }
        composeRule.onNodeWithText("Действия с сообщением").assertIsDisplayed()

        val room = ChatConversation("room-demo", ChatType.ROOM, displayName = "Команда")
        composeRule.runOnIdle {
            state.value = chatState(listOf(post.copy(conversationId = "room-demo")))
                .copy(conversations = listOf(room), activeConversationId = "room-demo")
        }
        composeRule.onNodeWithText("реакция").performTouchInput { doubleClick() }
        composeRule.runOnIdle { assertEquals(1, reacted.size) }
    }

    @Test
    fun messagesArrivingAfterOpeningGetDividerAndCounterUntilJumpToLatest() {
        fun makeState(unread: Int, messages: List<ChatMessage>) = chatState(messages).copy(
            conversations = listOf(ChatConversation("general", ChatType.GENERAL, unread = unread)),
        )
        val initial = (0..20).map(::message)
        val state = mutableStateOf(makeState(0, initial))
        var markReadCalls = 0
        composeRule.setContent {
            ZDTChatTheme {
                ChatHomeScreen(state.value, {}, {}, onMarkRead = {
                    markReadCalls++
                    state.value = makeState(0, state.value.messages)
                })
            }
        }
        composeRule.onNodeWithTag("chat-new-messages-divider").assertDoesNotExist()

        composeRule.runOnIdle { state.value = makeState(1, initial + message(21)) }
        composeRule.onNodeWithTag("chat-new-messages-divider").assertIsDisplayed()
        composeRule.onNodeWithText("Новые сообщения").assertIsDisplayed()

        // Счётчик живёт в кнопке возврата к последним сообщениям, а она появляется,
        // только когда пользователь ушёл от низа: внизу чат продолжает лить новые кадры сам.
        // Прокрутка только меняет состояние: узел FAB с бейджем входит в дерево после
        // рекомпозиции и старта AnimatedVisibility, поэтому ждём видимости, а не «сразу».
        composeRule.onNodeWithTag("chat-history").performScrollToIndex(10)
        // Material3 объединяет семантику дочерних элементов FAB, поэтому отдельный узел
        // бейджа с testTag недоступен; проверяем счётчик по его тексту.
        composeRule.waitUntil(5_000) { composeRule.onNodeWithText("1").isDisplayed() }
        composeRule.onNodeWithTag("chat-latest-fab").assertIsDisplayed()
        composeRule.onNodeWithText("1").assertIsDisplayed()
        composeRule.onNodeWithTag("chat-latest-fab").performClick()
        composeRule.runOnIdle { assertEquals(1, markReadCalls) }
        // На выходе AnimatedVisibility ещё держит кнопку в дереве во время затухания.
        composeRule.waitUntil(5_000) { composeRule.onNodeWithText("1").isNotDisplayed() }
        composeRule.onNodeWithTag("chat-new-messages-divider").assertDoesNotExist()
    }

    @Test
    fun unreadCounterComesFromConversationNotFromScrollPosition() {
        val posts = (0..12).map(::message)
        val state = chatState(posts).copy(
            conversations = listOf(ChatConversation("general", ChatType.GENERAL, unread = 3)),
        )
        composeRule.setContent { ZDTChatTheme { ChatHomeScreen(state, {}, {}) } }

        // Разделитель виден без новых кадров: счётчик целиком берётся из модели беседы.
        composeRule.onNodeWithTag("chat-new-messages-divider").assertIsDisplayed()
        composeRule.onNodeWithTag("chat-history").performScrollToIndex(5)
        composeRule.waitUntil(5_000) { composeRule.onNodeWithText("3").isDisplayed() }
        composeRule.onNodeWithTag("chat-latest-fab").performClick()
        composeRule.waitUntil(5_000) { composeRule.onNodeWithTag("chat-latest-fab").isNotDisplayed() }
        // Прокрутка сама по себе не снимает счётчик — его меняет только модель.
        composeRule.onNodeWithTag("chat-new-messages-divider").assertIsDisplayed()
    }

    @Test
    fun unreadDividerAndBadgeFollowConversationUpdates() {
        val posts = (0..12).map(::message)
        fun makeState(unread: Int) = chatState(posts).copy(
            conversations = listOf(ChatConversation("general", ChatType.GENERAL, unread = unread)),
        )
        val state = mutableStateOf(makeState(0))
        composeRule.setContent { ZDTChatTheme { ChatHomeScreen(state.value, {}, {}) } }
        composeRule.onNodeWithTag("chat-new-messages-divider").assertDoesNotExist()

        composeRule.runOnIdle { state.value = makeState(4) }
        composeRule.onNodeWithTag("chat-new-messages-divider").assertIsDisplayed()
        composeRule.onNodeWithTag("chat-history").performScrollToIndex(5)
        composeRule.waitUntil(5_000) { composeRule.onNodeWithText("4").isDisplayed() }

        composeRule.runOnIdle { state.value = makeState(0) }
        composeRule.waitUntil(5_000) { composeRule.onNodeWithText("4").isNotDisplayed() }
        composeRule.onNodeWithTag("chat-new-messages-divider").assertDoesNotExist()
    }

    @Test
    fun unreadBadgeUsesActiveConversationModel() {
        val peerKey = "b".repeat(64)
        val posts = (0..12).map { message(it).copy(conversationId = peerKey) }
        val state = chatState(posts).copy(
            activeConversationId = peerKey,
            conversations = listOf(
                ChatConversation("general", ChatType.GENERAL, unread = 100),
                ChatConversation(peerKey, ChatType.PRIVATE, peerKeyHex = peerKey, unread = 2),
            ),
        )
        composeRule.setContent {
            ZDTChatTheme { ChatHomeScreen(state, {}, {}, conversationId = peerKey) }
        }
        // Разделитель находится рядом с верхним краем списка; проверяем его до прокрутки.
        composeRule.onNodeWithTag("chat-new-messages-divider").assertIsDisplayed()
        composeRule.onNodeWithTag("chat-history").performScrollToIndex(5)
        composeRule.waitUntil(5_000) { composeRule.onNodeWithText("2").isDisplayed() }
        composeRule.onNodeWithText("99+").assertDoesNotExist()
    }

    @Test
    fun singleClickStillOpensActionsWhileDoubleTapOnlyReacts() {
        val reacted = mutableListOf<Pair<String, String>>()
        val first = message(1).copy(text = "первое сообщение")
        val second = message(2).copy(text = "второе сообщение")
        composeRule.setContent {
            ZDTChatTheme {
                ChatHomeScreen(chatState(listOf(first, second)), {}, {},
                    onReact = { id, emoji -> reacted += id to emoji }, onSendReply = { _, _ -> true })
            }
        }

        composeRule.onNodeWithText("второе сообщение").performTouchInput { doubleClick() }
        composeRule.runOnIdle { assertEquals(listOf("scroll-2" to "❤️"), reacted) }
        composeRule.onNodeWithText("Действия с сообщением").assertDoesNotExist()

        // Одиночный семантический тап открывает действия, двойной жест — только реакцию.
        composeRule.onNodeWithText("первое сообщение").performClick()
        // Шторка появляется с анимацией: сразу после клика её заголовок ещё за пределами вьюпорта.
        composeRule.waitUntil(5_000) { composeRule.onNodeWithText("Действия с сообщением").isDisplayed() }
        composeRule.onNodeWithText("Действия с сообщением").assertIsDisplayed()
    }

    @Test
    fun inactiveChatLayerIgnoresQuickReactionsAndLongPress() {
        val reacted = mutableListOf<Pair<String, String>>()
        val post = message(1).copy(text = "фоновое сообщение")
        composeRule.setContent {
            ZDTChatTheme {
                ChatHomeScreen(chatState(listOf(post)), {}, {}, interactive = false,
                    onReact = { id, emoji -> reacted += id to emoji })
            }
        }

        composeRule.onNodeWithText("фоновое сообщение").performTouchInput { doubleClick() }
        composeRule.onNodeWithText("фоновое сообщение").performTouchInput { longClick() }
        composeRule.runOnIdle { assertTrue(reacted.isEmpty()) }
        composeRule.onNodeWithText("Действия с сообщением").assertDoesNotExist()
    }

    @Test
    fun reactionChipsKeepFullTouchHeightAndQuotesStayCompact() {
        val quoted = message(1).copy(text = "оригинал для цитаты")
        val post = message(2).copy(
            text = "ответ с реакциями",
            replyToId = quoted.id,
            reactions = listOf(
                ChatReaction("👍", self.publicKeyHex),
                ChatReaction("👍", "b".repeat(64)),
                ChatReaction("🔥", self.publicKeyHex),
                ChatReaction("❤️", "c".repeat(64)),
            ),
        )
        composeRule.setContent {
            ZDTChatTheme { ChatHomeScreen(chatState(listOf(quoted, post)), {}, {}, onReact = { _, _ -> }) }
        }

        composeRule.onNodeWithTag("chat-reaction-${post.id}-👍").assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("chat-reaction-${post.id}-🔥").assertHeightIsAtLeast(48.dp)
        // Цитата остаётся компактной: прежний размер пузырька важнее увеличенной области нажатия.
        composeRule.onNodeWithTag("chat-quote-${post.id}").assertIsDisplayed()
    }

    @Test
    fun loadOlderButtonHasFullTouchHeightAndRevealsHistory() {
        val history = (0..119).map(::message)
        composeRule.setContent { ZDTChatTheme { ChatHomeScreen(chatState(history), {}, {}) } }

        // reverseLayout: кнопка загрузки стоит последним элементом, то есть вверху списка.
        composeRule.onNodeWithTag("chat-history").performScrollToIndex(80)
        composeRule.onNodeWithText("Показать ранее (40)").assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithText("Показать ранее (40)").performClick()
        composeRule.onNodeWithText("Показать ранее", substring = true).assertDoesNotExist()
    }

    @Test
    fun systemBackClosesSearchAndClearsQueryWithoutLeavingChat() {
        val post = message(1).copy(text = "нужное сообщение")
        var backCalls = 0
        var activity: ComponentActivity? = null
        composeRule.setContent {
            activity = LocalContext.current.findComponentActivity()
            ZDTChatTheme { ChatHomeScreen(chatState(listOf(post)), {}, {}, onBack = { backCalls++ }) }
        }
        val host = checkNotNull(activity)

        composeRule.onNodeWithContentDescription("Поиск по сообщениям").performClick()
        composeRule.onNodeWithTag("chat-search-input").performTextInput("нужное")
        composeRule.onNodeWithText("Найдено: 1").assertIsDisplayed()

        pressSystemBack(host)
        composeRule.onNodeWithTag("chat-search-input").assertDoesNotExist()
        composeRule.onNodeWithText("нужное сообщение").assertIsDisplayed()
        composeRule.runOnIdle { assertEquals(0, backCalls) }

        // Запрос стёрт, а не просто спрятан вместе с полем поиска.
        composeRule.onNodeWithContentDescription("Поиск по сообщениям").performClick()
        composeRule.onNodeWithText("Найдено: 0").assertIsDisplayed()
    }

    @Test
    fun systemBackCancelsReplyDraftBeforeClosingSearchAndKeepsChatOpen() {
        val first = message(1).copy(text = "первое сообщение")
        val second = message(2).copy(text = "второе сообщение")
        var backCalls = 0
        var activity: ComponentActivity? = null
        composeRule.setContent {
            activity = LocalContext.current.findComponentActivity()
            ZDTChatTheme {
                ChatHomeScreen(chatState(listOf(first, second)), {}, {}, onBack = { backCalls++ },
                    onSendReply = { _, _ -> true })
            }
        }
        val host = checkNotNull(activity)

        composeRule.onNodeWithText("второе сообщение").performClick()
        composeRule.onNodeWithText("Ответить").performClick()
        composeRule.waitUntil(5_000) { composeRule.onNodeWithTag("chat-reply-draft").isDisplayed() }
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithText("Действия с сообщением").fetchSemanticsNodes().isEmpty()
        }
        composeRule.onNodeWithText("Сообщение...").performTextInput("черновик ответа")
        composeRule.onNodeWithContentDescription("Поиск по сообщениям").performClick()
        composeRule.onNodeWithTag("chat-search-input").assertIsDisplayed()

        // Сначала снимается черновик ответа, поиск остаётся открытым.
        pressSystemBack(host)
        composeRule.onNodeWithTag("chat-reply-draft").assertDoesNotExist()
        composeRule.onNodeWithText("черновик ответа").assertIsDisplayed()
        composeRule.onNodeWithTag("chat-search-input").assertIsDisplayed()

        pressSystemBack(host)
        composeRule.onNodeWithTag("chat-search-input").assertDoesNotExist()
        composeRule.onNodeWithText("второе сообщение").assertIsDisplayed()
        composeRule.runOnIdle { assertEquals(0, backCalls) }
    }

    @Test
    fun chatInfoSheetHidesAttachmentsSectionWhenDataIsUnavailable() {
        val attachments = mutableStateOf<List<ChatAttachment>?>(null)
        composeRule.setContent {
            ZDTChatTheme {
                ChatInfoSheet(conversation = null, isPrivate = false, isRoom = false,
                    participants = emptyList(), attachments = attachments.value, onClose = {})
            }
        }
        composeRule.onNodeWithText("Вложения", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("Вложений пока нет").assertDoesNotExist()

        // Пустой, но загруженный список — это другое состояние: секция должна появиться.
        composeRule.runOnIdle { attachments.value = emptyList() }
        composeRule.onNodeWithText("Вложения: 0").assertIsDisplayed()
        composeRule.onNodeWithText("Вложений пока нет").assertIsDisplayed()
        composeRule.onNodeWithText("Закрыть").assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun reactionChipHasFullTouchHeight() {
        val post = message(1).copy(text = "реакция для шторки")
        composeRule.setContent {
            ZDTChatTheme { ChatHomeScreen(chatState(listOf(post)), {}, {}, onReact = { _, _ -> }) }
        }
        composeRule.onNodeWithText("реакция для шторки").performClick()
        composeRule.waitUntil(5_000) { composeRule.onNodeWithText("👍").isDisplayed() }
        composeRule.onNodeWithText("👍").assertHeightIsAtLeast(48.dp)
    }

    private fun Context.findComponentActivity(): ComponentActivity? {
        var current: Context = this
        while (true) {
            if (current is ComponentActivity) return current
            val base = (current as? android.content.ContextWrapper)?.baseContext ?: return null
            if (base === current) return null
            current = base
        }
    }

    private fun pressSystemBack(activity: ComponentActivity) {
        composeRule.runOnIdle { activity.onBackPressedDispatcher.onBackPressed() }
        composeRule.waitForIdle()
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
