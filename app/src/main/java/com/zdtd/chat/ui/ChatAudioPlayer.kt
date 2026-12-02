package com.zdtd.chat.ui

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.util.LruCache
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.zdtd.chat.core.AttachmentKind
import com.zdtd.chat.core.ChatAttachment
import com.zdtd.chat.core.MediaGuard
import java.io.File
import java.io.RandomAccessFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class ChatAudioSession(private val context: Context) {
    private val scope = CoroutineScope(Dispatchers.Main.immediate)
    private var approval: Job? = null
    private var request: Playback? = null
    private var enabled = false
    var path by mutableStateOf<String?>(null)
        private set
    private var state by mutableStateOf(AudioState())
    val playRequested get() = state.playRequested
    val loading get() = state.loading
    val error get() = state.error
    val position get() = state.position
    val duration get() = state.duration

    fun setEnabled(enabled: Boolean) {
        this.enabled = enabled
        if (!enabled) stop()
    }

    fun toggle(target: String) {
        if (!enabled) return
        if (path == target) {
            // Ошибку можно повторить из того же пузырька, а не молча игнорировать нажатие.
            if (error) open(target) else if (!loading) request?.toggle()
            return
        }
        stop()
        open(target)
    }

    /** Перемотка по доле известной длительности; до получения длительности ничего не делает. */
    fun seek(fraction: Float) {
        if (enabled) request?.seek(fraction)
    }

    private fun open(target: String) {
        stop()
        val next = Playback(target)
        request = next
        path = target
        state = AudioState(loading = true)
        approval = scope.launch {
            val approved = checkChatTracks(target, AttachmentKind.FILE, ::hasChatAudioTrack)
            if (request !== next) return@launch
            if (approved) next.open() else state = AudioState(error = true)
        }
    }

    fun stop() {
        approval?.cancel()
        approval = null
        request?.close()
        request = null
        path = null
        state = AudioState()
    }

    private data class AudioState(
        val playRequested: Boolean = false,
        val loading: Boolean = false,
        val error: Boolean = false,
        val position: Long = 0L,
        val duration: Long = 0L,
    )

    // Все вызовы ExoPlayer, включая создание и синхронное освобождение, идут на одном лупере владельца.
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private inner class Playback(private val target: String) {
        @Volatile private var closed = false
        private var workerStarted = false // Доступ только из потока интерфейса.
        private var player: ExoPlayer? = null
        private var lastPublished: AudioState? = null
        private val refresh = Runnable { update() }

        fun open() {
            workerStarted = true
            chatAudioWorker.post {
                if (closed) return@post
                try {
                    val created = ExoPlayer.Builder(context).setLooper(chatAudioWorker.looper)
                        .setAudioAttributes(AudioAttributes.DEFAULT, true).setHandleAudioBecomingNoisy(true)
                        .build().also { player = it }
                    if (closed) {
                        release()
                        return@post
                    }
                    created.addListener(object : Player.Listener {
                        override fun onEvents(source: Player, events: Player.Events) {
                            if (player === source) update()
                        }
                    })
                    created.setMediaItem(MediaItem.fromUri(Uri.fromFile(File(target))))
                    created.prepare()
                    created.play()
                } catch (_: Exception) {
                    publish(AudioState(error = true))
                    release()
                }
            }
        }

        fun toggle() {
            chatAudioWorker.post {
                val current = player?.takeUnless { closed || it.playerError != null } ?: return@post
                if (current.playWhenReady && current.playbackState != Player.STATE_ENDED) current.pause() else {
                    if (current.playbackState == Player.STATE_ENDED) current.seekTo(0)
                    current.play()
                }
            }
        }

        fun seek(fraction: Float) {
            chatAudioWorker.post {
                val current = player?.takeUnless { closed || it.playerError != null } ?: return@post
                val total = current.duration
                if (total > 0L) current.seekTo((total.toFloat() * fraction.coerceIn(0f, 1f)).toLong().coerceIn(0L, total))
            }
        }

        fun close() {
            closed = true
            if (workerStarted) chatAudioWorker.post { release() }
        }

        private fun update() {
            chatAudioWorker.removeCallbacks(refresh)
            val current = player?.takeUnless { closed } ?: return
            if (current.playerError != null) {
                publish(AudioState(error = true))
                // Не освобождаем плеер повторно из слушателя Player.Listener.
                chatAudioWorker.post { release() }
                return
            }
            publish(AudioState(
                playRequested = current.playWhenReady && current.playbackState != Player.STATE_ENDED,
                loading = current.playbackState == Player.STATE_BUFFERING,
                position = current.currentPosition.coerceAtLeast(0L) / 1_000 * 1_000,
                duration = current.duration.coerceAtLeast(0L),
            ))
            if (current.isPlaying) chatAudioWorker.postDelayed(refresh, 300)
        }

        private fun publish(snapshot: AudioState) {
            if (snapshot == lastPublished) return
            lastPublished = snapshot
            chatMediaMainHandler.post { if (request === this) state = snapshot }
        }

        private fun release() {
            chatAudioWorker.removeCallbacks(refresh)
            val old = player
            player = null
            if (old != null) runCatching { old.release() }
        }
    }
}

@Composable
internal fun rememberChatAudioSession(conversationId: String, interactive: Boolean): ChatAudioSession {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val session = remember(conversationId, context) { ChatAudioSession(context) }
    DisposableEffect(session, lifecycle, interactive) {
        session.setEnabled(interactive && lifecycle.currentState == Lifecycle.State.RESUMED)
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) session.setEnabled(interactive)
            if (event == Lifecycle.Event.ON_PAUSE) session.setEnabled(false)
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            session.setEnabled(false)
        }
    }
    return session
}

internal fun ChatAttachment.isChatVoice(): Boolean = kind == AttachmentKind.FILE && !previewDisabled &&
    sizeBytes in 1L..MediaGuard.MAX_BYTES.toLong() && mime.equals("audio/mp4", ignoreCase = true) && MediaGuard.isM4a(name, mime)

private fun hasChatAudioTrack(file: File): Boolean {
    val extractor = MediaExtractor()
    try {
        return file.inputStream().use { input ->
            extractor.setDataSource(input.fd)
            extractor.trackCount == 1 && extractor.getTrackFormat(0).getString(MediaFormat.KEY_MIME) == "audio/mp4a-latm"
        }
    } finally { extractor.release() }
}

private const val VoiceWaveformBars = 28
private val voiceWaveformCache = LruCache<String, List<Float>>(48)

/** Дешёвая детерминированная форма записи: по одному байту из равных участков файла, без декодирования AAC. */
internal fun voiceWaveform(path: String, bars: Int = VoiceWaveformBars): List<Float> {
    if (bars <= 0 || path.isBlank()) return emptyList()
    val file = File(path)
    val length = file.length()
    if (length <= 0L) return List(bars) { 0.18f }
    val key = "$path@$length@$bars"
    voiceWaveformCache.get(key)?.let { return it }
    val step = length / bars
    val levels = ArrayList<Float>(bars)
    runCatching {
        RandomAccessFile(file, "r").use { input ->
            repeat(bars) { index ->
                input.seek((index * step + step / 2).coerceAtMost(length - 1))
                val sample = input.read() and 0xFF
                levels.add(0.18f + sample / 255f * 0.82f)
            }
        }
    }
    val result = if (levels.size == bars) levels else List(bars) { 0.18f }
    voiceWaveformCache.put(key, result)
    return result
}

@Composable
private fun rememberVoiceWaveform(path: String): List<Float> {
    val levels by produceState(emptyList<Float>(), path) {
        value = withContext(chatMediaInspectionDispatcher) { voiceWaveform(path) }
    }
    return levels
}

@Composable
private fun VoiceWaveform(levels: List<Float>, progress: Float, active: Boolean, modifier: Modifier, onSeek: (Float) -> Unit) {
    val played = MaterialTheme.colorScheme.primary
    val rest = LocalContentColor.current.copy(alpha = 0.50f)
    Canvas(modifier
        .semantics(mergeDescendants = true) { contentDescription = "Форма голосового сообщения" }
        .then(if (active) Modifier.pointerInput(Unit) {
            detectTapGestures { tap ->
                if (size.width > 0f) onSeek((tap.x / size.width).coerceIn(0f, 1f))
            }
        } else Modifier),
    ) {
        if (levels.isEmpty() || size.width <= 0f || size.height <= 0f) return@Canvas
        val slot = size.width / levels.size
        val barWidth = minOf(slot * 0.62f, 4.dp.toPx())
        val center = 14.dp.toPx()
        levels.forEachIndexed { index, level ->
            val half = level.coerceIn(0.18f, 1f) * 10.dp.toPx()
            val x = index * slot + (slot - barWidth) / 2f
            drawRoundRect(
                color = if (active && (index + 1).toFloat() / levels.size <= progress + 0.001f) played else rest,
                topLeft = Offset(x, center - half),
                size = Size(barWidth, half * 2f),
                cornerRadius = CornerRadius(barWidth / 2f),
            )
        }
    }
}

@Composable
internal fun InlineChatAudio(path: String, session: ChatAudioSession, onPlay: () -> Unit) {
    val selected = session.path == path
    InlineChatAudioContent(levels = rememberVoiceWaveform(path), playing = selected && session.playRequested,
        failed = selected && session.error, loading = selected && session.loading,
        position = if (selected) session.position else 0L, duration = if (selected) session.duration else 0L,
        onPlay = onPlay, onSeek = session::seek)
}

@Composable
internal fun InlineChatAudioContent(levels: List<Float>, playing: Boolean, failed: Boolean, loading: Boolean,
    position: Long, duration: Long, onPlay: () -> Unit, onSeek: (Float) -> Unit) {
    val progress = if (duration > 0L) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
    Row(Modifier.widthIn(min = 176.dp, max = 256.dp).padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        VoiceActionButton(onClick = onPlay, enabled = !loading) {
            when {
                loading -> CircularProgressIndicator(Modifier.size(20.dp), color = MaterialTheme.colorScheme.secondary, strokeWidth = 2.dp)
                failed -> Icon(Icons.Filled.Refresh, "Повторить воспроизведение", Modifier.size(20.dp))
                playing -> Icon(Icons.Filled.Pause, "Приостановить голосовое сообщение", Modifier.size(20.dp))
                else -> Icon(Icons.Filled.PlayArrow, "Воспроизвести голосовое сообщение", Modifier.size(20.dp))
            }
        }
        Box(Modifier.weight(1f).heightIn(min = 48.dp)) {
            // Визуально форма компактна, а перемотка доступна по всей высоте, включая строку времени.
            VoiceWaveform(levels, progress, duration > 0L, Modifier.matchParentSize(), onSeek)
            Column {
                Spacer(Modifier.height(26.dp))
                Text(when {
                    failed -> "Ошибка воспроизведения"
                    loading -> "Открываем запись…"
                    duration > 0L -> "${chatAudioTime(position)} / ${chatAudioTime(duration)}"
                    else -> "Голосовое сообщение"
                }, style = MaterialTheme.typography.labelMedium,
                    color = if (failed) MaterialTheme.colorScheme.error else LocalContentColor.current)
            }
        }
    }
}
