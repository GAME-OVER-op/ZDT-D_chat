package com.zdtd.chat.ui

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.core.view.drawToBitmap
import com.zdtd.chat.ChatUiState
import com.zdtd.chat.core.ChatConversation
import com.zdtd.chat.core.ChatMessage
import com.zdtd.chat.core.ChatPeer
import com.zdtd.chat.core.ChatRole
import com.zdtd.chat.core.ChatType
import com.zdtd.chat.core.ConversationSecurity
import com.zdtd.chat.ui.theme.ZDTChatTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.io.File

/** Настоящие экраны, только вымышленные данные. Снимки из тестового рендера — в build/reports/ui-preview/. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w360dp-h720dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MessengerRenderTest {
    @get:Rule val compose = createComposeRule()

    @Test fun decorativeInitialsAreNotReadAlongsideTheContactName() {
        compose.setContent { ZDTChatTheme { Avatar(name = "Маша Котова", decorative = true) } }
        compose.onNodeWithText("МК").assertDoesNotExist()
    }

    private val me = ChatPeer("a".repeat(64), "self", ChatRole.PEER, 0, "", isSelf = true)
    private val peer = me.copy(publicKeyHex = "b".repeat(64), isSelf = false, cryptoId = "peer", displayName = "Маша Котова")
    private val time = 1_780_923_600_000L
    private fun post(n: Int, outgoing: Boolean, text: String, reply: String = ""): ChatMessage {
        val author = if (outgoing) me else peer
        return ChatMessage("demo-$n", author.publicKeyHex, author.cryptoId, author.role, text,
            time + n * 60_000L, outgoing, delivery = "DELIVERED", replyToId = reply)
    }
    private val messages = listOf(
        post(1, false, "Привет!"),
        post(2, false, "Я собрала фотографии с прогулки. Какие возьмём для альбома?"),
        post(3, true, "Давай начнём с набережной. Там был красивый свет.", "demo-2"),
        post(4, false, "Хорошо, пришлю вечером."),
        post(5, true, "Спасибо!"),
    )
    private val state = ChatUiState(self = me, messages = messages, onlinePeers = listOf(me, peer), onlineCount = 1,
        transports = emptyList(), connectionLabel = "В сети", sentCount = 2, receivedCount = 3,
        uptimeMs = 0, statusText = "", peerCount = 1, conversations = listOf(
            ChatConversation("general", ChatType.GENERAL, lastText = "Спасибо!", lastTs = time),
            ChatConversation(peer.publicKeyHex, ChatType.PRIVATE, peer.publicKeyHex, peer.displayName,
                lastText = "Пришлю фотографии вечером", lastTs = time, unread = 2, security = ConversationSecurity.VERIFIED),
            ChatConversation("room-demo", ChatType.ROOM, displayName = "Фотопрогулка", lastText = "Сбор в субботу", lastTs = time - 60_000L),
        ))

    @Test fun chatLight() = render("chat-light", false, "Спасибо!") { conversation() }
    @Test fun chatDark() = render("chat-dark", true, "Спасибо!") { conversation() }
    @Test @Config(qualifiers = "w840dp-h600dp-mdpi")
    fun chatTablet() = render("chat-tablet", false, "Спасибо!") { conversation() }
    @Test fun inboxLight() = render("inbox-light", false, "Маша Котова") { ChatListScreen(state, {}, {}, {}) }
    @Test fun settingsLight() = render("settings-light", false, "Новые сообщения") {
        SettingsScreen(onCloseConversation = {}, onBack = {}, onTransfer = {})
    }
    @Test fun attachmentPickerLight() = render("attachments-light", false, "Системный выбор", dialog = true) {
        ChatAttachmentsSheet(onDismiss = {}, onPickImage = {}, onPickVideo = {}, onPickFile = {}, onSendMedia = { _, _ -> true })
    }
    @Test @Config(qualifiers = "w320dp-h680dp-mdpi")
    fun chatWithLargeSystemText() = render("chat-large-text", false, "Спасибо!") {
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 1.4f)) { conversation() }
    }
    @Test fun welcomeDark() = render("welcome-dark", true, "Создать новый аккаунт") {
        AccountWelcome(creating = false, canRestore = true, onCreate = {}, onRestore = {}, status = {})
    }

    @Composable private fun conversation() {
        ChatHomeScreen(state, {}, {}, onSendReply = { _, _ -> true }, onSendVoice = { true })
    }

    private fun render(name: String, dark: Boolean, visibleText: String, dialog: Boolean = false, content: @Composable () -> Unit) {
        compose.setContent { ZDTChatTheme(dark) { Surface { Box(Modifier.fillMaxSize()) { content() } } } }
        compose.waitForIdle()
        compose.onNodeWithText(visibleText).assertIsDisplayed()
        // В Robolectric captureToImage() может снять Activity *под* диалогом даже для его semantics-узла.
        // Берём именно видимое окно шторки. Под ним намеренно пустой фон, он не пройдёт проверку рендера.
        val source = if (dialog) compose.runOnIdle {
            val sheet = checkNotNull(ShadowDialog.getLatestDialog()).also { check(it.isShowing) }
            checkNotNull(sheet.window).decorView.drawToBitmap()
        } else compose.onRoot().captureToImage().asAndroidBitmap()
        val image = if (source.config == Bitmap.Config.HARDWARE) source.copy(Bitmap.Config.ARGB_8888, false) else source
        val colors = mutableSetOf<Int>()
        for (y in 0 until image.height step 4) for (x in 0 until image.width step 4) colors += image.getPixel(x, y)
        assertTrue("Пустой рендер $name: ${colors.size} цветов", colors.size > 16)
        val file = File("build/reports/ui-preview/$name.png")
        requireNotNull(file.parentFile).mkdirs()
        file.outputStream().use { assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }
}
