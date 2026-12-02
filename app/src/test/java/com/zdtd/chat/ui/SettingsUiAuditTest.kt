package com.zdtd.chat.ui

import android.app.NotificationManager
import android.os.PowerManager
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.zdtd.chat.ChatUiState
import com.zdtd.chat.ProfileData
import com.zdtd.chat.core.ChatConversation
import com.zdtd.chat.core.ChatPeer
import com.zdtd.chat.core.ChatRole
import com.zdtd.chat.core.ChatType
import com.zdtd.chat.core.ConversationSecurity
import com.zdtd.chat.core.TransportStatus
import com.zdtd.chat.service.ChatSettings
import com.zdtd.chat.service.ChatThemeMode
import com.zdtd.chat.ui.theme.ZDTChatTheme
import com.zdtd.chat.ui.theme.incomingBubbleTokens
import com.zdtd.chat.ui.theme.semanticTokens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SettingsUiAuditTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun semanticTokensStayReadableInBothThemes() {
        for (dark in listOf(true, false)) {
            val tokens = semanticTokens(dark)
            val surface = incomingBubbleTokens(dark).background
            assertTrue("muted text", contrast(tokens.muted, surface) >= 4.5)
            assertTrue("green accent", contrast(tokens.green, surface) >= 4.5)
            assertTrue("teal accent", contrast(tokens.teal, surface) >= 4.5)
        }
    }

    @Test
    fun peerCounterShowsItsActualPermissionState() {
        assertEquals("Включено", peerNotificationLabel(true, null))
        assertEquals("Включено", peerNotificationLabel(true, NotificationManager.IMPORTANCE_LOW))
        assertEquals("Канал выключен в Android", peerNotificationLabel(true, NotificationManager.IMPORTANCE_NONE))
        assertEquals("Уведомления отключены в Android", peerNotificationLabel(false, NotificationManager.IMPORTANCE_NONE))
    }

    @Test
    fun settingsToggleHasComfortableTouchTarget() {
        compose.setContent {
            ZDTChatTheme(dark = false) {
                Toggle("Общий чат ZDT-D", "Описание переключателя", true, {}, tag = "settings-toggle")
            }
        }
        val heightPx = compose.onNodeWithTag("settings-toggle").fetchSemanticsNode().size.height
        val minPx = with(compose.density) { 48.dp.toPx() }
        assertTrue("height=$heightPx, minimum=$minPx", heightPx >= minPx)
        compose.onNodeWithText("Общий чат ZDT-D").assertIsDisplayed()
    }

    @Test
    fun switchedOffToggleStaysClickableAndTurnsOn() {
        val changes = mutableListOf<Boolean>()
        compose.setContent {
            ZDTChatTheme(dark = false) {
                Toggle("Фоновая активность", "Описание", checked = false,
                    onChanged = { changes.add(it) }, tag = "off-toggle")
            }
        }
        // Регрессия: раньше выключенный тумблер получал enabled=false и не включался.
        compose.onNodeWithTag("off-toggle").assertIsEnabled().assertIsOff().performClick()
        compose.waitForIdle()
        assertEquals(listOf(true), changes)
    }

    @Test
    fun communityToggleStaysAvailableAfterLeaving() {
        val changes = mutableListOf<Boolean>()
        val joined = mutableStateOf(false)
        // После выхода тумблер остаётся нажимаемым и выключенным: повторное нажатие возвращает в общий чат.
        compose.setContent {
            ZDTChatTheme(dark = false) {
                Toggle("Общий чат ZDT-D", "Описание", enabled = true, checked = joined.value,
                    onChanged = { changes.add(it) }, tag = "community-toggle")
            }
        }
        compose.onNodeWithTag("community-toggle").assertIsEnabled().assertIsOff().performClick()
        compose.waitForIdle()
        assertEquals(listOf(true), changes)

        // Пока в сообществе, нажатие сообщает о выходе и запускает подтверждение.
        compose.runOnIdle { joined.value = true }
        compose.onNodeWithTag("community-toggle").assertIsEnabled().assertIsOn().performClick()
        compose.waitForIdle()
        assertEquals(listOf(true, false), changes)
    }

    @Test
    @Config(qualifiers = "w320dp-h568dp-mdpi")
    fun androidRestrictionsAndAppSwitchesAreIndependentOnTheSettingsScreen() {
        val app = RuntimeEnvironment.getApplication()
        val notifications = shadowOf(app.getSystemService(NotificationManager::class.java))
        val power = shadowOf(app.getSystemService(PowerManager::class.java))
        notifications.setNotificationsEnabled(false)
        power.setIgnoringBatteryOptimizations(app.packageName, false)
        val settings = ChatSettings(app)
        settings.setMessages(true)
        settings.setBackground(false)
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 1.6f)) {
                ZDTChatTheme(dark = false) { SettingsScreen(onCloseConversation = {}, onBack = {}, onTransfer = {}) }
            }
        }

        val button = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
        val peerSettings = hasText("Настроить счётчик пиров в Android") and button
        val allowNotifications = hasText("Разрешить уведомления в Android") and button
        val allowBackground = hasText("Разрешить фоновую работу в Android") and button
        val messages = compose.onNodeWithText("Новые сообщения")
        messages.performScrollTo().assertIsOn().performClick()
        messages.assertIsOff().assertIsEnabled()
        compose.onNode(allowNotifications).performScrollTo().assertIsDisplayed().assertHasClickAction()
        compose.onNode(peerSettings and hasText("Уведомления отключены в Android")).performScrollTo().assertIsDisplayed()
        compose.onNode(allowBackground).assertDoesNotExist()
        compose.onNodeWithText("Фоновая активность").performScrollTo().assertIsOff().performClick()
        compose.onNode(allowBackground).performScrollTo().assertIsDisplayed().assertHasClickAction()

        // Так же обновляется экран после возврата из системной Activity.
        compose.runOnIdle {
            notifications.setNotificationsEnabled(true)
            power.setIgnoringBatteryOptimizations(app.packageName, true)
            settings.refreshPermissions()
        }
        compose.onNode(peerSettings and hasText("Включено")).performScrollTo().assertIsDisplayed()
        compose.onNode(allowNotifications).assertDoesNotExist()
        compose.onNode(allowBackground).assertDoesNotExist()
        messages.assertIsOff()
        compose.onNodeWithText("Фоновая активность").assertIsOn()
        compose.runOnIdle {
            assertEquals(false, settings.state.value.messages)
            assertEquals(true, settings.state.value.background)
        }
    }

    @Test
    fun relayLimitAndThemeSurviveLeavingAndReopeningSettings() {
        val settings = ChatSettings(RuntimeEnvironment.getApplication())
        settings.setRelay(true)
        settings.setRelayCache(ChatSettings.MIN_CACHE)
        settings.setTheme(ChatThemeMode.SYSTEM)
        val visible = mutableStateOf(true)
        var transfers = 0
        compose.setContent {
            ZDTChatTheme(mode = settings.state.collectAsState().value.theme) {
                if (visible.value) SettingsScreen(onCloseConversation = {}, onBack = {}, onTransfer = { transfers++; visible.value = false })
            }
        }
        val limit = compose.onNodeWithContentDescription("Лимит кэша")
        val relay = compose.onNodeWithText("Помогать пользователям")
        val dark = compose.onNodeWithText("Тёмная")
        limit.performScrollTo().assertIsEnabled().performSemanticsAction(SemanticsActions.SetProgress) { it(512f) }
        compose.onNodeWithText("Лимит кэша: 512 МБ").performScrollTo().assertIsDisplayed()
        compose.runOnIdle { assertEquals(512, settings.state.value.relayCacheMiB) }
        relay.performScrollTo().assertIsOn().performClick()
        limit.assertIsNotEnabled()
        relay.assertIsOff().assertIsEnabled()

        compose.onNodeWithText("Как в системе").performScrollTo().assertIsSelected()
        dark.performScrollTo().assertIsNotSelected().performClick()
        dark.assertIsSelected()
        compose.onNodeWithText("Перенести аккаунт на другое устройство").performScrollTo().performClick()
        compose.onNodeWithText("Настройки").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(1, transfers)
            assertEquals(ChatThemeMode.DARK, settings.state.value.theme)
            visible.value = true
        }
        dark.performScrollTo().assertIsSelected()
        compose.onNodeWithText("Лимит кэша: 512 МБ").performScrollTo().assertIsDisplayed()
        limit.assertIsNotEnabled()
        relay.performScrollTo().assertIsOff().performClick()
        limit.assertIsEnabled()
    }

    @Test
    fun leavingCommunityNeedsConfirmationAndRejoiningDoesNotCloseAConversation() {
        val settings = ChatSettings(RuntimeEnvironment.getApplication())
        settings.setCommunity(true)
        var closed = 0
        compose.setContent { ZDTChatTheme { SettingsScreen(onCloseConversation = { closed++ }, onBack = {}, onTransfer = {}) } }
        val community = compose.onNodeWithText("Общий чат ZDT-D")
        community.performScrollTo().assertIsOn().performClick()
        compose.onNodeWithText("Выйти из общего чата?").assertIsDisplayed()
        compose.onNodeWithText("Отмена").performClick()
        community.assertIsOn()
        compose.runOnIdle { assertEquals(0, closed); assertEquals(true, settings.state.value.communityJoined) }

        community.performClick()
        compose.onNodeWithText("Выйти").performClick()
        community.assertIsOff().assertIsEnabled()
        compose.runOnIdle { assertEquals(1, closed); assertEquals(false, settings.state.value.communityJoined) }
        community.performClick()
        community.assertIsOn()
        compose.runOnIdle { assertEquals(1, closed); assertEquals(true, settings.state.value.communityJoined) }
    }

    @Test
    fun conversationKeyDialogDoesNotInheritThePreviousError() {
        val peer = ChatPeer("b".repeat(64), "peer1", ChatRole.PEER, 0L, "LAN")
        val conversation = ChatConversation(
            id = peer.publicKeyHex, type = ChatType.PRIVATE, peerKeyHex = peer.publicKeyHex,
            displayName = "Собеседник", cryptoId = "peer1", security = ConversationSecurity.NO_KEY,
        )
        val state = ChatUiState(
            self = peer.copy(isSelf = true, publicKeyHex = "a".repeat(64), cryptoId = "self1"),
            messages = emptyList(), onlinePeers = listOf(peer), onlineCount = 1,
            transports = emptyList<TransportStatus>(), connectionLabel = "В сети",
            sentCount = 0, receivedCount = 0, uptimeMs = 0L, statusText = "", peerCount = 1,
            conversations = listOf(conversation),
        )
        val error = "Ключ не принят. Проверьте строку целиком и доступность хранилища."
        compose.setContent {
            ZDTChatTheme(dark = true) {
                ConversationsScreen(state, onConversationClick = {}, onSaveKey = { _, _ -> false }, onCopyKey = { false })
            }
        }

        compose.onNodeWithText("Ключ шифрования").performClick()
        compose.onNodeWithText("Ключ (base64)").performTextInput("bad-key")
        compose.onNodeWithText("Сохранить").performClick()
        compose.onNodeWithText(error).assertIsDisplayed()
        compose.onNodeWithText("Отмена").performClick()
        compose.waitForIdle()

        compose.onNodeWithText("Ключ шифрования").performClick()
        compose.onNodeWithText(error).assertDoesNotExist()
    }

    @Test
    fun profileShowsEditableFieldsAndReadOnlyIdentity() {
        val self = ChatPeer("a".repeat(64), "self1", ChatRole.PEER, 0L, "LAN", isSelf = true)
        val state = ChatUiState(
            self = self, messages = emptyList(), onlinePeers = listOf(self), onlineCount = 1,
            transports = emptyList(), connectionLabel = "В сети", sentCount = 0, receivedCount = 0,
            uptimeMs = 0L, statusText = "", peerCount = 1,
            me = ProfileData("Анна", "На связи"),
        )
        var picked = 0
        val saves = mutableListOf<Triple<String, String, String>>()
        compose.setContent {
            ZDTChatTheme(dark = false) {
                ProfileScreen(state, onSave = { name, status, avatar -> saves.add(Triple(name, status, avatar)) }, onPickAvatar = { picked++ })
            }
        }
        compose.onNodeWithText("Сохранить профиль").assertIsNotEnabled()
        compose.onNodeWithText("Статус").assertIsDisplayed()

        // Блок «Сетевая личность» находится внизу прокручиваемого профиля: сначала делаем его видимым.
        compose.onNodeWithTag("profile-identity").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Сетевая личность").assertIsDisplayed()
        compose.onNodeWithText(cryptoLabel("self1")).assertIsDisplayed()
        compose.onNodeWithText("Публичный ключ: ${shortHex(self.publicKeyHex)}").assertIsDisplayed()

        compose.onNodeWithText("Выбрать аватар").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(1, picked); assertTrue(saves.isEmpty()) }
        compose.onNodeWithText("Статус").performScrollTo().performTextReplacement("  В дороге  ")
        compose.onNodeWithText("Сохранить профиль").performScrollTo().assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(listOf(Triple("Анна", "В дороге", state.me.avatarBase64)), saves) }
    }

    private fun contrast(first: Color, second: Color): Double {
        val light = max(luminance(first), luminance(second))
        val dark = min(luminance(first), luminance(second))
        return (light + 0.05) / (dark + 0.05)
    }

    private fun luminance(color: Color): Double {
        fun channel(value: Float): Double {
            val valueD = value.toDouble()
            return if (valueD <= 0.04045) valueD / 12.92 else ((valueD + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(color.red) + 0.7152 * channel(color.green) + 0.0722 * channel(color.blue)
    }
}
