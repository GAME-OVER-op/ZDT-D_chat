package com.zdtd.chat.ui

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.zdtd.chat.ChatViewModel
import com.zdtd.chat.service.ChatNotifications
import com.zdtd.chat.service.ChatSettings
import com.zdtd.chat.service.ChatThemeMode
import com.zdtd.chat.service.NetworkConsent
import com.zdtd.chat.service.PeerStatusNotification
import com.zdtd.chat.ui.theme.ZdtPalette
import kotlin.math.roundToInt

@Composable
internal fun SettingsScreen(vm: ChatViewModel, onBack: () -> Unit, onTransfer: () -> Unit) {
    SettingsScreen(onCloseConversation = vm::closeConversation, onBack = onBack, onTransfer = onTransfer)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsScreen(onCloseConversation: () -> Unit, onBack: () -> Unit, onTransfer: () -> Unit) {
    val context = LocalContext.current
    val settings = remember(context) { ChatSettings(context) }
    val consent = remember(context) { NetworkConsent(context) }
    val prefs by settings.state.collectAsState()
    // Статусы разрешений пересчитываются при каждой рекомпозиции: Android-настройки
    // могут измениться, пока активити остаётся в resumed-состоянии.
    val batteryExempt = consent.batteryExempt
    val notificationManager = remember(context) { context.getSystemService(NotificationManager::class.java) }
    val messagesAvailable = notificationManager?.areNotificationsEnabled() == true &&
        notificationManager.getNotificationChannel(ChatNotifications.MESSAGES_CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
    val peerStatusState = peerNotificationLabel(
        notificationsEnabled = notificationManager?.areNotificationsEnabled() == true,
        importance = notificationManager?.getNotificationChannel(PeerStatusNotification.CHANNEL_ID)?.importance,
    )
    var confirmLeave by rememberSaveable { mutableStateOf(false) }
    var cache by remember(prefs.relayCacheMiB) { mutableFloatStateOf(prefs.relayCacheMiB.toFloat()) }
    val latestCache = rememberUpdatedState(cache)
    DisposableEffect(Unit) {
        onDispose { settings.setRelayCache(latestCache.value.roundToInt()) }
    }
    val systemSettings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        settings.refreshPermissions()
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        topBar = {
            Column {
                TopAppBar(
                    title = { Text("Настройки", style = MaterialTheme.typography.titleLarge) },
                    navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Назад") } },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
                )
                HorizontalDivider(color = ZdtPalette.Divider)
            }
        },
    ) { padding ->
        PanelList(Modifier.fillMaxSize().padding(padding)) {
            PanelSection("Уведомления") {
                Toggle("Новые сообщения", "Показывать уведомления без текста сообщения, когда чат свёрнут.",
                    checked = prefs.messages, onChanged = settings::setMessages)
                if (!messagesAvailable) {
                    PanelDivider()
                    PanelAction("Разрешить уведомления в Android", Icons.AutoMirrored.Filled.OpenInNew,
                        detail = "Сейчас Android блокирует уведомления о сообщениях.") {
                        openSystemSetting(context, { systemSettings.launch(it) }, Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    }
                }
                PanelDivider()
                PanelAction("Настроить счётчик пиров в Android", Icons.AutoMirrored.Filled.OpenInNew, detail = peerStatusState) {
                    PeerStatusNotification.ensureChannel(context)
                    openSystemSetting(context, { systemSettings.launch(it) }, Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS, PeerStatusNotification.CHANNEL_ID)
                }
            }
            PanelSection("Подключение") {
                Toggle("Фоновая активность", "Поддерживать соединение и счётчик пиров, пока чат свёрнут.",
                    checked = prefs.background, onChanged = settings::setBackground)
                if (prefs.background && !batteryExempt) {
                    PanelDivider()
                    PanelAction("Разрешить фоновую работу в Android", Icons.AutoMirrored.Filled.OpenInNew,
                        detail = "Сейчас Android ограничивает работу чата в фоне.") {
                        openSystemSetting(context, { systemSettings.launch(it) }, Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                    }
                }
            }
            PanelSection("Сообщество") {
                Toggle("Общий чат ZDT-D", "При выходе общий чат скроется и перестанет получать сообщения. Личные и закрытые чаты останутся.",
                    checked = prefs.communityJoined, onChanged = { joined ->
                        if (joined) settings.setCommunity(true) else confirmLeave = true
                    })
            }
            PanelSection("Ретранслятор") {
                Toggle("Помогать пользователям", "Передавать зашифрованные личные сообщения другим пирам. Файлы и звонки не кэшируются.",
                    checked = prefs.relay, onChanged = settings::setRelay)
                PanelDivider()
                val cacheLabel = if (cache.roundToInt() == 1024) "1 ГБ" else "${cache.roundToInt()} МБ"
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Text("Лимит кэша: $cacheLabel", style = MaterialTheme.typography.titleSmall)
                    Slider(
                        value = cache, onValueChange = { cache = it },
                        onValueChangeFinished = { settings.setRelayCache(cache.roundToInt()) },
                        valueRange = ChatSettings.MIN_CACHE.toFloat()..ChatSettings.MAX_CACHE.toFloat(),
                        steps = 13, enabled = prefs.relay,
                        modifier = Modifier.fillMaxWidth().semantics {
                            contentDescription = "Лимит кэша"
                            stateDescription = cacheLabel
                        },
                    )
                    Text(if (prefs.relay) "От 128 МБ до 1 ГБ. Лимит сохраняется автоматически. Место заранее не резервируется."
                        else "Лимит не используется, пока помощь пирам выключена.",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            PanelSection("Тема приложения") {
                Column(Modifier.selectableGroup()) {
                    for ((theme, label) in listOf(ChatThemeMode.SYSTEM to "Как в системе", ChatThemeMode.LIGHT to "Светлая", ChatThemeMode.DARK to "Тёмная")) {
                        val selected = prefs.theme == theme
                        Row(
                            Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton) { settings.setTheme(theme) }
                                .heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = selected, onClick = null)
                            Text(label, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            }
            PanelSection("Аккаунт") {
                PanelAction("Перенести аккаунт на другое устройство", Icons.AutoMirrored.Filled.ArrowForward, onClick = onTransfer)
            }
        }
    }

    if (confirmLeave) AlertDialog(onDismissRequest = { confirmLeave = false }, title = { Text("Выйти из общего чата?") },
        text = { Text("История останется на устройстве. Вступить снова можно в настройках.") },
        confirmButton = { TextButton(onClick = { settings.setCommunity(false); onCloseConversation(); confirmLeave = false }) { Text("Выйти", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = { confirmLeave = false }) { Text("Отмена") } })
}

private fun openSystemSetting(context: Context, launch: (Intent) -> Unit, action: String, channelId: String? = null) {
    val uri = Uri.fromParts("package", context.packageName, null)
    val intent = when (action) {
        Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS -> Intent(action).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            .putExtra(Settings.EXTRA_CHANNEL_ID, channelId)
        Settings.ACTION_APP_NOTIFICATION_SETTINGS -> Intent(action).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        else -> Intent(action, uri)
    }
    runCatching { launch(intent) }.onFailure { runCatching { launch(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, uri)) } }
}

/** Текст состояния канала счётчика пиров; общий случай — канал ещё не создан, но не отключён. */
internal fun peerNotificationLabel(notificationsEnabled: Boolean, importance: Int?): String = when {
    !notificationsEnabled -> "Уведомления отключены в Android"
    importance == NotificationManager.IMPORTANCE_NONE -> "Канал выключен в Android"
    else -> "Включено"
}

/** Общая колонка профиля и настроек: на планшете строки не растягиваются на весь экран. */
@Composable
internal fun PanelList(modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    Box(modifier, contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 640.dp).fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(16.dp), content = content)
    }
}

@Composable
internal fun PanelHeading(title: String, modifier: Modifier = Modifier) {
    Text(title, modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
}

@Composable
internal fun PanelSection(title: String, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        PanelHeading(title, Modifier.padding(horizontal = 8.dp))
        Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxWidth(), content = content)
        }
    }
}

@Composable
internal fun PanelDivider() = HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = ZdtPalette.Divider)

@Composable
internal fun PanelAction(title: String, icon: ImageVector, detail: String? = null, enabled: Boolean = true, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().clickable(enabled = enabled, role = Role.Button, onClick = onClick).heightIn(min = 48.dp)
        .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = if (enabled) colors.onSurface else colors.onSurfaceVariant)
            if (detail != null) Text(detail, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
        }
        Icon(icon, null, modifier = Modifier.size(20.dp), tint = if (enabled) colors.secondary else colors.outline)
    }
}

// Состояние тумблера и его доступность задаются отдельно: выключенный тумблер остаётся нажимаемым.
@Composable
internal fun Toggle(title: String, description: String, checked: Boolean, onChanged: (Boolean) -> Unit,
    tag: String? = null, enabled: Boolean = true) {
    val testModifier = if (tag == null) Modifier else Modifier.testTag(tag)
    Row(testModifier.fillMaxWidth().toggleable(enabled = enabled, value = checked, role = Role.Switch, onValueChange = onChanged)
        .heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, enabled = enabled, onCheckedChange = null)
    }
}
