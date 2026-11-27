package com.zdtd.chat.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.zdtd.chat.ChatViewModel
import com.zdtd.chat.ZdtChatApp
import com.zdtd.chat.service.BackgroundChoice
import com.zdtd.chat.service.ChatForegroundService
import com.zdtd.chat.service.NetworkConsent
import com.zdtd.chat.transport.LanMeshTransport
import com.zdtd.chat.transport.MqttRendezvousTransport
import com.zdtd.chat.transport.YggMeshTransport

@Composable
internal fun MaintainChatNetwork(activity: ComponentActivity, app: ZdtChatApp, vm: ChatViewModel) {
    val consent = remember(app) { NetworkConsent(app) }
    var choice by remember(consent) { mutableStateOf(consent.background) }
    val lifecycle = activity.lifecycle
    DisposableEffect(lifecycle, vm) {
        fun startNetwork() {
            app.chatVisible = true
            app.pauseNetwork = { vm.attachTransports(emptyList()) }
            val transports = app.chatTransports ?: listOf(
                MqttRendezvousTransport(), YggMeshTransport(vm.currentMnemonic(), app.filesDir), LanMeshTransport(app),
            ).also { app.chatTransports = it }
            vm.attachTransports(transports)
            if (consent.background == BackgroundChoice.KEEP_ON) ChatForegroundService.start(activity)
        }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> startNetwork()
                Lifecycle.Event.ON_STOP -> if (!activity.isChangingConfigurations) {
                    app.chatVisible = false
                    if (consent.background != BackgroundChoice.KEEP_ON || !ChatForegroundService.active) vm.attachTransports(emptyList())
                }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    if (choice == BackgroundChoice.ASK) {
        var forward by remember { mutableStateOf(false) }
        fun decide(keepOn: Boolean) {
            consent.decide(keepOn, forward)
            choice = consent.background
            if (choice == BackgroundChoice.KEEP_ON && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                ChatForegroundService.start(activity)
            }
        }
        AlertDialog(
            onDismissRequest = { decide(false) }, title = { Text("Поддерживать связь в фоне?") },
            text = {
                Column {
                    Text("Если разрешите, после сворачивания чат продолжит доставлять сообщения через фоновую службу. Это расходует заряд и трафик. Если откажетесь, сеть будет работать только в открытом приложении.")
                    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = forward, onCheckedChange = { forward = it })
                        Text("Помогать пирам доставлять зашифрованные личные тексты")
                    }
                }
            },
            confirmButton = { TextButton(onClick = { decide(true) }) { Text("Разрешить") } },
            dismissButton = { TextButton(onClick = { decide(false) }) { Text("Только в приложении") } },
        )
    }
}

@Composable
internal fun NetworkRelaySettings() {
    val context = LocalContext.current
    val consent = remember(context) { NetworkConsent(context) }
    var enabled by remember(consent) { mutableStateOf(consent.relay) }
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f)) {
                Text("Помощь другим пирам", style = MaterialTheme.typography.titleSmall)
                Text("Передавать зашифрованные личные тексты. Звонки и файлы не ретранслируются.", style = MaterialTheme.typography.bodySmall)
            }
            Switch(checked = enabled, onCheckedChange = { enabled = it; consent.setRelay(it) })
        }
    }
}
