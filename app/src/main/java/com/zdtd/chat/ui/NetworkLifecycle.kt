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
import androidx.compose.runtime.*
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.zdtd.chat.ChatViewModel
import com.zdtd.chat.ZdtChatApp
import com.zdtd.chat.service.ChatForegroundService
import com.zdtd.chat.service.ChatNotifications
import com.zdtd.chat.service.ChatSettings
import com.zdtd.chat.service.NetworkConsent
import com.zdtd.chat.service.PeerStatusNotification
import com.zdtd.chat.transport.LanMeshTransport
import com.zdtd.chat.transport.MqttRendezvousTransport
import com.zdtd.chat.transport.YggMeshTransport
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

@Composable
internal fun MaintainChatNetwork(activity: ComponentActivity, app: ZdtChatApp, vm: ChatViewModel) {
    val consent = remember(app) { NetworkConsent(app) }
    val settings = remember(app) { ChatSettings(app) }
    val preferences by settings.state.collectAsState()
    val lifecycle = activity.lifecycle
    val stage by lifecycle.currentStateFlow.collectAsState()
    val serviceActive by ChatForegroundService.status.collectAsState()
    var permissionRequestRunning by remember { mutableStateOf(false) }
    val batteryRequest = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        permissionRequestRunning = false
        settings.refreshPermissions()
    }
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        permissionRequestRunning = false
        settings.refreshPermissions()
    }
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
                Lifecycle.Event.ON_RESUME -> settings.refreshPermissions()
                Lifecycle.Event.ON_STOP -> if (!activity.isChangingConfigurations) {
                    app.chatVisible = false
                    PeerStatusNotification.hideVisible(app)
                    if (!consent.backgroundAllowed || !ChatForegroundService.active) vm.attachTransports(emptyList())
                }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            PeerStatusNotification.hideVisible(app)
        }
    }

    LaunchedEffect(vm, stage.isAtLeast(Lifecycle.State.STARTED), serviceActive, preferences.refresh) {
        if (!stage.isAtLeast(Lifecycle.State.STARTED) || serviceActive) {
            PeerStatusNotification.hideVisible(app)
            return@LaunchedEffect
        }
        vm.uiState.map { it.onlineCount to it.pollingPeers }.distinctUntilChanged().collect { (count, polling) ->
            if (app.chatVisible && !ChatForegroundService.active) PeerStatusNotification.showWhileVisible(app, count, polling)
        }
    }

    LaunchedEffect(stage, permissionRequestRunning, preferences.background, preferences.messages, preferences.refresh) {
        if (stage != Lifecycle.State.RESUMED || permissionRequestRunning) return@LaunchedEffect
        ChatNotifications.ensureChannel(activity)
        // Разрешение нужно только для уведомлений о сообщениях и фонового счётчика пиров.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            (preferences.messages || preferences.background) &&
            ContextCompat.checkSelfPermission(activity, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            consent.shouldRequestNotifications()) {
            permissionRequestRunning = true
            runCatching { notifications.launch(Manifest.permission.POST_NOTIFICATIONS) }
                .onFailure { permissionRequestRunning = false }
            return@LaunchedEffect
        }
        if (consent.shouldRequestBatteryExemption()) {
            permissionRequestRunning = true
            runCatching {
                batteryRequest.launch(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.fromParts("package", activity.packageName, null)))
            }.onFailure { permissionRequestRunning = false }
            return@LaunchedEffect
        }
        if (!consent.backgroundAllowed) {
            ChatForegroundService.stop(activity)
            return@LaunchedEffect
        }
        if (!ChatForegroundService.active) ChatForegroundService.start(activity)
    }
}
