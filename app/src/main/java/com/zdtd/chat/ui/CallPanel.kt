package com.zdtd.chat.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.VideocamOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.zdtd.chat.ChatViewModel
import com.zdtd.chat.call.CallPhase
import com.zdtd.chat.call.CallUi
import com.zdtd.chat.call.RtcCalls
import com.zdtd.chat.call.RtcLink
import org.webrtc.EglBase
import org.webrtc.RendererCommon
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoTrack

/** Attach runtime permissions and foreground lifetime to the existing activity. */
@Composable
internal fun rememberCallEntry(vm: ChatViewModel): (String) -> Unit {
    val calls = vm.calls
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val state by calls.state.collectAsState()
    // Never grant a permission callback to a different call than the one shown at the prompt.
    var pendingRoom by remember { mutableStateOf<String?>(null) }
    var pendingAccept by remember { mutableStateOf<String?>(null) }
    var pendingVideo by remember { mutableStateOf<String?>(null) }
    var warning by remember { mutableStateOf("") }
    DisposableEffect(calls, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> calls.foreground(true)
                Lifecycle.Event.ON_STOP -> calls.foreground(false)
                else -> Unit
            }
        }
        calls.foreground(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); calls.foreground(false) }
    }
    val mic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            if (pendingAccept != null && calls.state.value?.call == pendingAccept) calls.accept()
            else pendingRoom?.let(vm::startCall)
        } else warning = "Для звонка нужен доступ к микрофону. Разрешите его и попробуйте ещё раз."
        pendingAccept = null; pendingRoom = null
    }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted && pendingVideo != null && calls.state.value?.call == pendingVideo) calls.toggleCamera()
        if (!granted) warning = "Камера недоступна. Можно продолжить звонок с голосом."
        pendingVideo = null
    }
    fun granted(permission: String) = ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    state?.let { call ->
        val people by vm.uiState.collectAsState()
        CallPanel(call, calls, nameFor = { id ->
            people.knownPeers.firstOrNull { it.publicKeyHex == id }?.displayName?.ifBlank { "Участник ${id.take(6)}" }
                ?: "Участник ${id.take(6)}"
        }, onAccept = {
            if (granted(Manifest.permission.RECORD_AUDIO)) calls.accept()
            else { pendingAccept = call.call; pendingRoom = null; mic.launch(Manifest.permission.RECORD_AUDIO) }
        }, onCamera = {
            if (call.localVideo != null || granted(Manifest.permission.CAMERA)) calls.toggleCamera()
            else { pendingVideo = call.call; camera.launch(Manifest.permission.CAMERA) }
        })
    }
    if (warning.isNotEmpty()) AlertDialog(onDismissRequest = { warning = "" }, title = { Text("Разрешение для звонка") },
        text = { Text(warning) }, confirmButton = { TextButton(onClick = { warning = "" }) { Text("Понятно") } })

    return { chat ->
        if (granted(Manifest.permission.RECORD_AUDIO)) vm.startCall(chat)
        else { pendingRoom = chat; pendingAccept = null; mic.launch(Manifest.permission.RECORD_AUDIO) }
    }
}

@Composable
private fun CallPanel(call: CallUi, calls: RtcCalls, nameFor: (String) -> String, onAccept: () -> Unit, onCamera: () -> Unit) {
    val dismiss = if (call.phase == CallPhase.ENDED) calls::dismiss else calls::hangUp
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Text(call.title, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
                Spacer(Modifier.height(8.dp))
                val status = when (call.phase) {
                    CallPhase.INCOMING -> "Входящий голосовой вызов"
                    CallPhase.DIALING -> "Связываемся с собеседником…"
                    CallPhase.RINGING -> "Вызов получен. Ждём ответа…"
                    CallPhase.ENDED -> call.note.ifBlank { "Вызов завершён" }
                    CallPhase.JOINED -> {
                        val connected = call.participants.count { it.link == RtcLink.CONNECTED }
                        when {
                            call.group && connected > 0 -> "В звонке: ${connected + 1} · зашифровано"
                            call.group && call.participants.isEmpty() -> "Ожидаем участников комнаты"
                            !call.group && connected > 0 -> "Зашифрованный голосовой канал"
                            call.participants.any { it.link == RtcLink.DISCONNECTED } -> "Проверяем соединение…"
                            else -> "Ищем прямой маршрут ICE…"
                        }
                    }
                }
                Text(status, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                if (call.phase == CallPhase.JOINED && call.note.isNotBlank()) {
                    Text(call.note, modifier = Modifier.padding(top = 6.dp), color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
                }
                if (call.group && call.phase == CallPhase.JOINED) {
                    Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(top = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        call.localVideo?.let { track -> call.egl?.let { VideoTile(track, it, "Вы", true) } }
                        for (peer in call.participants) {
                            key(peer.key) {
                                val title = nameFor(peer.key)
                                if (peer.video != null && call.egl != null && peer.link == RtcLink.CONNECTED) VideoTile(peer.video, call.egl, title, false)
                                else Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium,
                                    color = MaterialTheme.colorScheme.surfaceContainerLow) {
                                    Text("$title · " + when (peer.link) {
                                        RtcLink.CONNECTED -> "Голос"
                                        RtcLink.DISCONNECTED -> "Соединение потеряно"
                                        RtcLink.CHECKING -> "Подключение…"
                                        RtcLink.FAILED -> "Прямой маршрут недоступен"
                                    }, Modifier.padding(14.dp))
                                }
                            }
                        }
                        Text("Ваш телефон подключается максимум к трём собеседникам. Камера по умолчанию выключена.", style = MaterialTheme.typography.bodySmall)
                    }
                } else Spacer(Modifier.weight(1f))

                if (call.phase == CallPhase.JOINED) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        FilledTonalIconButton(onClick = calls::toggleMute) { Icon(if (call.muted) Icons.Filled.MicOff else Icons.Filled.Mic, if (call.muted) "Включить микрофон" else "Выключить микрофон") }
                        FilledTonalIconButton(onClick = calls::toggleSpeaker) { Icon(Icons.Filled.VolumeUp, if (call.speaker) "Выключить громкую связь" else "Включить громкую связь") }
                        if (call.group) FilledTonalIconButton(onClick = onCamera) { Icon(if (call.localVideo == null) Icons.Filled.VideocamOff else Icons.Filled.Videocam, if (call.localVideo == null) "Включить камеру" else "Выключить камеру") }
                    }
                    Spacer(Modifier.height(12.dp))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (call.phase == CallPhase.INCOMING) Button(onClick = onAccept) { Text("Принять") }
                    if (call.phase == CallPhase.ENDED) Button(onClick = calls::dismiss) { Text("Закрыть") }
                    else Button(onClick = calls::hangUp, colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)) {
                        Icon(Icons.Filled.CallEnd, null); Spacer(Modifier.width(7.dp))
                        Text(if (call.phase == CallPhase.INCOMING) "Отклонить" else if (call.group) "Выйти" else "Завершить")
                    }
                }
            }
        }
    }
}

@Composable
private fun VideoTile(track: VideoTrack, egl: EglBase.Context, name: String, mirror: Boolean) {
    key(track) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(Color.Black)) {
            AndroidView(factory = { context ->
                SurfaceViewRenderer(context).apply {
                    init(egl, null)
                    setMirror(mirror)
                    setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FIT)
                    runCatching { track.addSink(this) }
                }
            }, modifier = Modifier.fillMaxSize(), onRelease = { view -> runCatching { track.removeSink(view) }; view.release() })
            Text(name, modifier = Modifier.align(Alignment.BottomStart).background(Color.Black.copy(alpha = 0.70f)).padding(8.dp), color = Color.White)
        }
    }
}
