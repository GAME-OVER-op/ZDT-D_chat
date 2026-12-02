package com.zdtd.chat.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.VideocamOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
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
    // Не передаём результат разрешения другому звонку, кроме показанного в запросе.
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
        text = { Text(warning) }, confirmButton = {
            TextButton(onClick = { warning = "" }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Понятно") }
        })

    return { chat ->
        if (granted(Manifest.permission.RECORD_AUDIO)) vm.startCall(chat)
        else { pendingRoom = chat; pendingAccept = null; mic.launch(Manifest.permission.RECORD_AUDIO) }
    }
}

@Composable
private fun CallPanel(call: CallUi, calls: RtcCalls, nameFor: (String) -> String, onAccept: () -> Unit, onCamera: () -> Unit) {
    val dismiss = if (call.phase == CallPhase.ENDED) calls::dismiss else calls::hangUp
    val colors = MaterialTheme.colorScheme
    val roster = call.group && call.phase == CallPhase.JOINED
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false)) {
        Surface(Modifier.fillMaxSize(), color = colors.surface) {
            BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing), contentAlignment = Alignment.Center) {
                // На низком окне кнопки прокручиваются вместе с заголовком; иначе они всегда внизу.
                val compact = maxHeight < 420.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
                val pageScroll = rememberScrollState()
                val contentScroll = rememberScrollState()
                Column(Modifier.widthIn(max = 560.dp).fillMaxSize()
                    .then(if (compact) Modifier.verticalScroll(pageScroll).heightIn(min = maxHeight) else Modifier)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = if (compact) Arrangement.SpaceBetween else Arrangement.Top) {
                    Column(Modifier.fillMaxWidth().then(if (compact) Modifier else Modifier.weight(1f).verticalScroll(contentScroll))
                        .padding(vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = if (roster) Arrangement.Top else Arrangement.Center) {
                        CallHeading(call, roster)
                        if (roster) CallRoster(call, nameFor)
                    }
                    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = colors.surfaceContainerLow) {
                        Column(Modifier.padding(horizontal = 8.dp, vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            if (call.phase == CallPhase.JOINED) {
                                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)) {
                                    CallControl("Микрофон", "микрофон", !call.muted, if (call.muted) Icons.Filled.MicOff else Icons.Filled.Mic, calls::toggleMute)
                                    CallControl("Динамик", "громкую связь", call.speaker, if (call.speaker) Icons.Filled.VolumeUp else Icons.Filled.Call, calls::toggleSpeaker)
                                    if (call.group) CallControl("Камера", "камеру", call.localVideo != null,
                                        if (call.localVideo == null) Icons.Filled.VideocamOff else Icons.Filled.Videocam, onCamera)
                                }
                            }
                            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                when (call.phase) {
                                    CallPhase.INCOMING -> {
                                        Button(onClick = onAccept, modifier = Modifier.heightIn(min = 48.dp)) {
                                            Icon(Icons.Filled.Call, null, Modifier.size(18.dp)); Text("Принять", Modifier.padding(start = 6.dp))
                                        }
                                        OutlinedButton(onClick = calls::hangUp, modifier = Modifier.heightIn(min = 48.dp),
                                            colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.error)) {
                                            Icon(Icons.Filled.CallEnd, null, Modifier.size(18.dp)); Text("Отклонить", Modifier.padding(start = 6.dp))
                                        }
                                    }
                                    CallPhase.ENDED -> Button(onClick = calls::dismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text("Закрыть") }
                                    else -> Button(onClick = calls::hangUp, modifier = Modifier.heightIn(min = 48.dp)) {
                                        Icon(Icons.Filled.CallEnd, null, Modifier.size(18.dp))
                                        Text(if (call.group) "Выйти" else "Завершить", Modifier.padding(start = 6.dp))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CallHeading(call: CallUi, roster: Boolean) {
    val colors = MaterialTheme.colorScheme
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
                else -> "Ищем прямое соединение по UDP или TCP…"
            }
        }
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (!roster) Avatar(name = call.title, size = 64.dp, accent = colors.secondary, decorative = true)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Icon(if (call.group) Icons.Filled.Groups else Icons.Filled.Call, null, Modifier.size(16.dp), tint = colors.secondary)
            Text(if (call.group) "Звонок в комнате" else "Личный звонок", style = MaterialTheme.typography.labelMedium, color = colors.secondary)
        }
        Text(call.title, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
        Text(status, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, textAlign = TextAlign.Center)
        if (call.phase == CallPhase.JOINED && call.note.isNotBlank()) Text(call.note, color = colors.error,
            style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
    }
}

@Composable
private fun CallRoster(call: CallUi, nameFor: (String) -> String) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(top = 14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Участники", style = MaterialTheme.typography.titleSmall)
        call.localVideo?.let { track -> call.egl?.let { VideoTile(track, it, "Вы", true) } }
        for (peer in call.participants) key(peer.key) {
            val title = nameFor(peer.key)
            if (peer.video != null && call.egl != null && peer.link == RtcLink.CONNECTED) VideoTile(peer.video, call.egl, title, false)
            else Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.small, color = colors.surfaceContainerLow) {
                Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Icon(Icons.Filled.Person, null, Modifier.background(colors.surfaceContainerHigh, CircleShape).padding(7.dp).size(18.dp),
                        tint = colors.onSurfaceVariant)
                    Column {
                        Text(title, style = MaterialTheme.typography.titleSmall)
                        Text(when (peer.link) {
                            RtcLink.CONNECTED -> "Голос"
                            RtcLink.DISCONNECTED -> "Соединение потеряно"
                            RtcLink.CHECKING -> "Подключение…"
                            RtcLink.FAILED -> "Прямой маршрут недоступен"
                        }, style = MaterialTheme.typography.bodySmall, color = when (peer.link) {
                            RtcLink.FAILED, RtcLink.DISCONNECTED -> colors.error
                            else -> colors.onSurfaceVariant
                        })
                    }
                }
            }
        }
        Text("Ваш телефон подключается максимум к трём собеседникам. Камера по умолчанию выключена.",
            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
    }
}

@Composable
private fun CallControl(label: String, device: String, active: Boolean, icon: ImageVector, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    FilterChip(selected = active, onClick = onClick,
        modifier = Modifier.heightIn(min = 48.dp).semantics {
            contentDescription = if (active) "Выключить $device" else "Включить $device"
            stateDescription = if (active) "Включено" else "Выключено"
        },
        label = { Text(label) }, leadingIcon = { Icon(icon, null, Modifier.size(18.dp)) },
        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = colors.secondaryContainer,
            selectedLabelColor = colors.onSecondaryContainer, selectedLeadingIconColor = colors.onSecondaryContainer))
}

@Composable
private fun VideoTile(track: VideoTrack, egl: EglBase.Context, name: String, mirror: Boolean) {
    key(track) {
        val colors = MaterialTheme.colorScheme
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(colors.scrim)) {
            AndroidView(factory = { context ->
                SurfaceViewRenderer(context).apply {
                    init(egl, null)
                    setMirror(mirror)
                    setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FIT)
                    runCatching { track.addSink(this) }
                }
            }, modifier = Modifier.fillMaxSize(), onRelease = { view -> runCatching { track.removeSink(view) }; view.release() })
            Text(name, modifier = Modifier.align(Alignment.BottomStart).padding(6.dp)
                .background(colors.surface, MaterialTheme.shapes.small).padding(horizontal = 8.dp, vertical = 2.dp),
                style = MaterialTheme.typography.labelMedium, color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
