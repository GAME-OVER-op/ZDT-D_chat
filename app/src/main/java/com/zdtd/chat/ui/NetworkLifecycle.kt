package com.zdtd.chat.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.zdtd.chat.ChatViewModel
import com.zdtd.chat.ZdtChatApp
import com.zdtd.chat.service.ChatForegroundService
import com.zdtd.chat.service.NetworkConsent
import com.zdtd.chat.transport.LanMeshTransport
import com.zdtd.chat.transport.MqttRendezvousTransport
import com.zdtd.chat.transport.YggMeshTransport

@Composable
internal fun MaintainChatNetwork(activity: ComponentActivity, app: ZdtChatApp, vm: ChatViewModel) {
    val consent = remember(app) { NetworkConsent(app) }
    val lifecycle = activity.lifecycle
    val stage by lifecycle.currentStateFlow.collectAsState()
    var batteryRequestRunning by remember { mutableStateOf(false) }
    val batteryRequest = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        batteryRequestRunning = false
    }
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    DisposableEffect(lifecycle, vm) {
        fun startNetwork() {
            app.chatVisible = true
            app.pauseNetwork = { vm.attachTransports(emptyList()) }
            app.networkState = vm.uiState
            val transports = app.chatTransports ?: listOf(
                MqttRendezvousTransport(), YggMeshTransport(vm.currentMnemonic(), app.filesDir), LanMeshTransport(app),
            ).also { app.chatTransports = it }
            vm.attachTransports(transports)
        }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> startNetwork()
                Lifecycle.Event.ON_STOP -> if (!activity.isChangingConfigurations) {
                    app.chatVisible = false
                    if (!consent.backgroundAllowed || !ChatForegroundService.active) vm.attachTransports(emptyList())
                }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(stage, batteryRequestRunning) {
        if (stage != Lifecycle.State.RESUMED || batteryRequestRunning) return@LaunchedEffect
        if (consent.shouldRequestBatteryExemption()) {
            batteryRequestRunning = true
            runCatching {
                batteryRequest.launch(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.fromParts("package", activity.packageName, null)))
            }.onFailure { batteryRequestRunning = false }
            return@LaunchedEffect
        }
        if (!consent.backgroundAllowed) {
            ChatForegroundService.stop(activity)
            return@LaunchedEffect
        }
        if (!ChatForegroundService.active) ChatForegroundService.start(activity)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(activity, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            consent.shouldRequestNotifications()) {
            notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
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
