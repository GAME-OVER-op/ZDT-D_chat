package com.zdtd.chat.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import kotlinx.coroutines.delay
import java.io.File

private const val MaxVoiceDurationMs = 120_000L

internal class VoiceDraft(private val context: Context) {
    private enum class Phase { IDLE, STARTING, RECORDING, FINISHING, READY }

    private var phase by mutableStateOf(Phase.IDLE)
    private var request: Recording? = null
    private var readyUri: Uri? = null
    var startedAt by mutableStateOf<Long?>(null)
        private set
    var elapsedMs by mutableLongStateOf(0L)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    val ready get() = phase == Phase.READY
    val active get() = phase != Phase.IDLE
    val canStop get() = phase == Phase.RECORDING
    val label get() = when (phase) {
        Phase.STARTING -> "Включаем микрофон…"
        Phase.FINISHING -> "Сохраняем запись…"
        Phase.READY -> "Голосовое сообщение"
        else -> "Запись голоса…"
    }

    fun start() {
        if (active) return
        error = null
        phase = Phase.STARTING
        request = Recording().also { it.start() }
    }

    fun denied() { error = "Для голосового сообщения нужен доступ к микрофону." }
    fun clearError() { error = null }

    fun tick() {
        startedAt?.let { elapsedMs = (SystemClock.elapsedRealtime() - it).coerceAtMost(MaxVoiceDurationMs) / 1_000 * 1_000 }
    }

    fun stop() {
        if (!canStop) return
        tick()
        startedAt = null
        phase = Phase.FINISHING
        request?.stop()
    }

    fun cancelRecording() { if (phase == Phase.STARTING || phase == Phase.RECORDING) discard() }

    fun discard() {
        request?.cancel()
        reset()
    }

    private fun reset() {
        request = null
        readyUri = null
        startedAt = null
        elapsedMs = 0L
        phase = Phase.IDLE
        error = null
    }

    fun send(onSend: (Uri) -> Boolean) {
        val uri = readyUri ?: return
        val recording = request
        readyUri = null // Claim this draft before calling out; a repeated tap cannot hand it off twice.
        val handedOff = runCatching { onSend(uri) }.getOrDefault(false)
        if (request !== recording) return
        if (handedOff) {
            // A successful handoff transfers ownership; the receiving VM deletes the file after processing.
            reset()
        } else {
            readyUri = uri
            error = "Запись не отправлена. Попробуйте ещё раз."
        }
    }

    private inner class Recording {
        @Volatile private var cancelled = false
        private var recorder: MediaRecorder? = null
        private var file: File? = null
        private var beganAt = 0L
        private val autoStop = Runnable { finish() }

        @Suppress("DEPRECATION")
        fun start() {
            chatRecorderWorker.post {
                if (cancelled) return@post
                try {
                    val folder = File(context.cacheDir, "voice-drafts").apply { mkdirs() }
                    val target = File.createTempFile("voice-", ".m4a", folder).also { file = it }
                    val created = (if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else MediaRecorder())
                        .also { recorder = it }
                    created.apply {
                        setAudioSource(MediaRecorder.AudioSource.MIC)
                        setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                        setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                        setAudioChannels(1)
                        setAudioSamplingRate(44_100)
                        setAudioEncodingBitRate(64_000)
                        setOutputFile(target.absolutePath)
                        setOnErrorListener { source, _, _ ->
                            if (recorder === source) fail("Не удалось продолжить запись.")
                        }
                        prepare()
                        if (cancelled) {
                            deleteDraft()
                            return@post
                        }
                        start()
                    }
                    if (cancelled) {
                        deleteDraft()
                        return@post
                    }
                    beganAt = SystemClock.elapsedRealtime()
                    val started = beganAt
                    chatRecorderWorker.postDelayed(autoStop, MaxVoiceDurationMs)
                    publish {
                        startedAt = started
                        phase = Phase.RECORDING
                    }
                } catch (_: Exception) {
                    fail("Не удалось включить микрофон.")
                }
            }
        }

        fun stop() { chatRecorderWorker.post { finish() } }

        fun cancel() {
            cancelled = true
            chatRecorderWorker.post { deleteDraft() }
        }

        private fun finish() {
            val current = recorder?.takeUnless { cancelled } ?: return
            val elapsed = (SystemClock.elapsedRealtime() - beganAt).coerceAtMost(MaxVoiceDurationMs)
            val uri = try {
                try { current.stop() } finally { releaseRecorder() }
                // Отмена может прийти, пока stop() ещё дописывает файл: не публикуем отменённую запись.
                if (cancelled) {
                    deleteDraft()
                    return
                }
                file?.takeIf { it.length() > 0 }?.let {
                    FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", it)
                }
            } catch (_: Exception) {
                null
            }
            if (cancelled) {
                deleteDraft()
                return
            }
            if (uri == null) fail("Запись слишком короткая или не сохранилась. Попробуйте ещё раз.")
            else publish {
                startedAt = null
                elapsedMs = elapsed
                readyUri = uri
                phase = Phase.READY
            }
        }

        private fun publish(change: () -> Unit) {
            chatMediaMainHandler.post { if (!cancelled && request === this) change() }
        }

        private fun fail(message: String) {
            deleteDraft()
            publish { reset(); error = message }
        }

        private fun releaseRecorder() {
            chatRecorderWorker.removeCallbacks(autoStop)
            val current = recorder
            recorder = null
            if (current != null) runCatching { current.release() }
        }

        private fun deleteDraft() {
            releaseRecorder()
            runCatching { file?.delete() }
            file = null
        }
    }
}

@Composable
internal fun voiceRecorderAction(draft: VoiceDraft, enabled: Boolean): () -> Unit {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val lifecycleState by lifecycle.currentStateAsState()
    var startPending by remember(draft) { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (enabled) {
            if (granted) startPending = true else draft.denied()
        }
    }
    DisposableEffect(draft, lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_PAUSE) draft.cancelRecording() }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            draft.discard()
        }
    }
    LaunchedEffect(enabled, lifecycleState, startPending) {
        if (!enabled) {
            startPending = false
            draft.discard()
        } else if (lifecycleState == Lifecycle.State.RESUMED && startPending) {
            startPending = false
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) draft.start()
            else draft.denied()
        }
    }
    LaunchedEffect(draft.startedAt) {
        while (draft.startedAt != null) {
            draft.tick()
            delay(500)
        }
    }
    return {
        if (enabled && lifecycle.currentState == Lifecycle.State.RESUMED) {
            draft.clearError()
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                draft.start()
            } else permission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
}

@Composable
internal fun VoiceDraftBar(draft: VoiceDraft, onSend: (Uri) -> Boolean) {
    val action = fabMotion()
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp),
        shape = MaterialTheme.shapes.large, color = colors.surfaceContainer) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 2.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = draft::discard, modifier = Modifier.size(48.dp)) {
                Icon(Icons.Filled.Close, "Отменить запись", tint = colors.onSurfaceVariant)
            }
            Column(Modifier.weight(1f).padding(horizontal = 4.dp, vertical = 2.dp)) {
                Text(draft.label, style = MaterialTheme.typography.titleSmall, color = colors.onSurface)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    when {
                        draft.ready -> Icon(Icons.Filled.Check, null, Modifier.size(14.dp), tint = colors.secondary)
                        draft.canStop -> Box(Modifier.size(8.dp).recordingPulse(active = true).background(colors.primary, CircleShape))
                        else -> CircularProgressIndicator(Modifier.size(12.dp), color = colors.secondary, strokeWidth = 2.dp)
                    }
                    val elapsed = chatAudioTime(draft.elapsedMs)
                    Text(when {
                        draft.ready -> "$elapsed · готово к отправке"
                        draft.canStop -> "$elapsed / ${chatAudioTime(MaxVoiceDurationMs)}"
                        else -> elapsed
                    }, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                }
            }
            AnimatedContent(targetState = draft.ready, transitionSpec = { action.asContentTransform() }, label = "voice-action") { ready ->
                if (ready) {
                    VoiceActionButton(onClick = { draft.send(onSend) }) {
                        Icon(Icons.AutoMirrored.Filled.Send, "Отправить запись", Modifier.size(20.dp))
                    }
                } else {
                    VoiceActionButton(onClick = draft::stop, enabled = draft.canStop) {
                        Icon(Icons.Filled.Stop, "Остановить запись", Modifier.size(20.dp))
                    }
                }
            }
        }
    }
}

/** Одинаковая основная кнопка в черновике и в пузырьке: видимый круг 36 dp, область нажатия 48 dp. */
@Composable
internal fun VoiceActionButton(onClick: () -> Unit, enabled: Boolean = true, content: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(48.dp),
        colors = IconButtonDefaults.iconButtonColors(contentColor = colors.onPrimary, disabledContentColor = colors.onSurfaceVariant)) {
        Box(Modifier.size(36.dp).background(if (enabled) colors.primary else colors.surfaceContainerHighest, CircleShape),
            contentAlignment = Alignment.Center) { content() }
    }
}

internal fun chatAudioTime(ms: Long): String = "${ms / 60_000}:${(ms / 1_000 % 60).toString().padStart(2, '0')}"
