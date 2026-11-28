package com.zdtd.chat.ui

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.zdtd.chat.ChatViewModel
import com.zdtd.chat.service.ChatNotifications
import com.zdtd.chat.service.ChatSettings
import com.zdtd.chat.service.ChatThemeMode
import com.zdtd.chat.service.NetworkConsent
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsScreen(vm: ChatViewModel, onBack: () -> Unit, onTransfer: () -> Unit) {
    val context = LocalContext.current
    val settings = remember(context) { ChatSettings(context) }
    val consent = remember(context) { NetworkConsent(context) }
    val prefs by settings.state.collectAsState()
    val batteryExempt = remember(prefs.refresh) { consent.batteryExempt }
    val notificationManager = remember(context) { context.getSystemService(NotificationManager::class.java) }
    val messagesAvailable = remember(prefs.refresh) {
        notificationManager?.areNotificationsEnabled() == true &&
            notificationManager.getNotificationChannel(ChatNotifications.MESSAGES_CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
    }
    var confirmLeave by remember { mutableStateOf(false) }
    var cache by remember(prefs.relayCacheMiB) { mutableFloatStateOf(prefs.relayCacheMiB.toFloat()) }
    val systemSettings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        settings.refreshPermissions()
    }

    Scaffold(topBar = { TopAppBar(title = { Text("Настройки") }, navigationIcon = {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Назад") }
    }) }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Section("Уведомления и сеть")
            Toggle("Новые сообщения", "Уведомлять о сообщениях, когда чат свёрнут. Текст сообщения не показывается.", prefs.messages, settings::setMessages)
            if (!messagesAvailable) TextButton(onClick = {
                openSystemSetting(context, { systemSettings.launch(it) }, Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            }) { Text("Разрешить уведомления в Android") }
            Toggle("Фоновая активность", "Оставлять соединение открытым и показывать счётчик подключённых пиров.", prefs.background, settings::setBackground)
            if (prefs.background && !batteryExempt) TextButton(onClick = {
                openSystemSetting(context, { systemSettings.launch(it) }, Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
            }) { Text("Разрешить фоновую работу в Android") }

            HorizontalDivider()
            Section("Сообщество")
            Toggle("Общий чат ZDT-D", "Выход скрывает общий чат и останавливает получение его сообщений. Личные и закрытые чаты остаются.", prefs.communityJoined) {
                if (it) settings.setCommunity(true) else confirmLeave = true
            }

            HorizontalDivider()
            Section("Ретранслятор")
            Toggle("Помогать пользователям", "Доставлять зашифрованные личные сообщения другим пирам. Файлы и звонки через этот кэш не проходят.", prefs.relay, settings::setRelay)
            Text("Лимит кэша: ${if (cache.roundToInt() == 1024) "1 ГБ" else "${cache.roundToInt()} МБ"}")
            Slider(value = cache, onValueChange = { cache = it },
                onValueChangeFinished = { settings.setRelayCache(cache.roundToInt()) },
                valueRange = ChatSettings.MIN_CACHE.toFloat()..ChatSettings.MAX_CACHE.toFloat(), steps = 13, enabled = prefs.relay)
            Text("От 128 МБ до 1 ГБ. Место заранее не резервируется.", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)

            HorizontalDivider()
            Section("Оформление")
            for ((theme, label) in listOf(ChatThemeMode.SYSTEM to "Как в системе", ChatThemeMode.LIGHT to "Светлая", ChatThemeMode.DARK to "Тёмная")) {
                Row(Modifier.fillMaxWidth().selectable(prefs.theme == theme, role = Role.RadioButton) { settings.setTheme(theme) }
                    .padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = prefs.theme == theme, onClick = null)
                    Text(label)
                }
            }
            HorizontalDivider()
            Section("Аккаунт")
            TextButton(onClick = onTransfer) { Text("Перенести аккаунт на другое устройство") }
        }
    }

    if (confirmLeave) AlertDialog(onDismissRequest = { confirmLeave = false }, title = { Text("Выйти из общего чата?") },
        text = { Text("История останется на устройстве. Вступить снова можно в настройках.") },
        confirmButton = { TextButton(onClick = { settings.setCommunity(false); vm.closeConversation(); confirmLeave = false }) { Text("Выйти") } },
        dismissButton = { TextButton(onClick = { confirmLeave = false }) { Text("Отмена") } })
}

private fun openSystemSetting(context: Context, launch: (Intent) -> Unit, action: String) {
    val uri = Uri.fromParts("package", context.packageName, null)
    val intent = if (action == Settings.ACTION_APP_NOTIFICATION_SETTINGS) Intent(action).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        else Intent(action, uri)
    runCatching { launch(intent) }.onFailure { runCatching { launch(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, uri)) } }
}

@Composable
private fun Section(title: String) {
    Text(title, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
}

@Composable
private fun Toggle(title: String, description: String, enabled: Boolean, onChanged: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(enabled, role = Role.Switch, onValueChange = onChanged).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = enabled, onCheckedChange = null)
    }
}
