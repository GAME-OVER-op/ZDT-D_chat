package com.zdtd.chat.ui

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Looper
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.zdtd.chat.core.AttachmentKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

private val videoBuildDispatcher = Dispatchers.IO.limitedParallelism(1)

private fun hasChatVideoTracks(file: File): Boolean {
    val extractor = MediaExtractor()
    try {
        return file.inputStream().use { input ->
            extractor.setDataSource(input.fd)
            if (extractor.trackCount !in 1..2) return false
            val tracks = (0 until extractor.trackCount).map { extractor.getTrackFormat(it) }
            val video = tracks.singleOrNull { it.getString(MediaFormat.KEY_MIME) in setOf("video/avc", "video/hevc") } ?: return false
            val width = video.getInteger(MediaFormat.KEY_WIDTH)
            val height = video.getInteger(MediaFormat.KEY_HEIGHT)
            width in 1..4096 && height in 1..4096 && tracks.all { it === video || it.getString(MediaFormat.KEY_MIME) == "audio/mp4a-latm" }
        }
    } finally { extractor.release() }
}

/** PlayerView требует плеер с главным лупером; перед освобождением нативного плеера отсоединяем представление. */
@androidx.annotation.OptIn(UnstableApi::class)
internal class ChatVideoHandle(val player: ExoPlayer) {
    private var view: PlayerView? = null
    var released = false
        private set

    fun attach(target: PlayerView) {
        if (released || view === target) return
        view?.let(::detach)
        view = target
        target.player = player
    }

    fun detach(target: PlayerView) {
        if (view !== target) return
        view = null
        target.player = null
    }

    fun release() {
        if (released) return
        released = true
        try { view?.let(::detach) } finally { player.release() }
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
private suspend fun createChatVideoHandle(context: Context): ChatVideoHandle {
    var created: ChatVideoHandle? = null
    try {
        withContext(videoBuildDispatcher) {
            created = ChatVideoHandle(ExoPlayer.Builder(context).setLooper(Looper.getMainLooper()).build())
        }
        return checkNotNull(created).also { created = null }
    } finally {
        // При отмене навигацией withContext может потерять уже созданный результат.
        // Освобождаем на том же лупере, на котором создан плеер, и не даём отмене прервать очистку.
        withContext(NonCancellable + Dispatchers.Main.immediate) { created?.release() }
    }
}

/** Сессия хранится диалогом, а не элементом списка: прокрутка отсоединяет представление, но не освобождает кодек. */
internal class InlineVideoSession {
    private val buildLock = Mutex()
    private var handle: ChatVideoHandle? = null
    private var disposed = false

    suspend fun obtain(context: Context): ChatVideoHandle? = buildLock.withLock {
        if (disposed) return@withLock null
        handle ?: createChatVideoHandle(context).let {
            if (disposed) {
                it.release()
                null
            } else it.also { handle = it }
        }
    }

    fun release() {
        disposed = true
        val old = handle
        handle = null
        old?.release()
    }
}

private sealed interface VideoLoad {
    data object Loading : VideoLoad
    data object Rejected : VideoLoad
    data object Failed : VideoLoad
    data class Ready(val handle: ChatVideoHandle) : VideoLoad
}

/** По одному локальному плееру на видимую активную карточку; создаётся только после проверки файла. */
@Composable
internal fun VideoPlayback(path: String, modifier: Modifier = Modifier, session: InlineVideoSession? = null) {
    val context = LocalContext.current.applicationContext
    key(path, session, context) {
        val load by produceState<VideoLoad>(VideoLoad.Loading) {
            if (!checkChatTracks(path, AttachmentKind.VIDEO, ::hasChatVideoTracks)) {
                value = VideoLoad.Rejected
                return@produceState
            }
            var owned: ChatVideoHandle? = null
            try {
                val handle = if (session != null) session.obtain(context) else {
                    createChatVideoHandle(context).also { owned = it }
                }
                if (handle == null) return@produceState
                value = VideoLoad.Ready(handle)
                awaitCancellation()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                value = VideoLoad.Failed
            } finally {
                owned?.release()
            }
        }
        when (val result = load) {
            is VideoLoad.Ready -> LocalVideoPlayer(path, modifier, result.handle, session != null)
            VideoLoad.Loading -> Box(modifier.background(Color.Black), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            VideoLoad.Rejected -> Box(modifier, contentAlignment = Alignment.Center) { MediaWarning("Видео не прошло проверку формата или дорожек.") }
            VideoLoad.Failed -> Box(modifier, contentAlignment = Alignment.Center) { MediaWarning("Не удалось воспроизвести видео на этом устройстве.") }
        }
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
private fun LocalVideoPlayer(path: String, modifier: Modifier, handle: ChatVideoHandle, retained: Boolean) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var playing by remember { mutableStateOf(false) }
    var playRequested by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var buffering by remember { mutableStateOf(true) }
    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0L) }
    var scrub by remember { mutableStateOf<Float?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    val player = handle.player

    fun updateFrom(p: Player) {
        playing = p.isPlaying
        playRequested = p.playWhenReady && p.playbackState != Player.STATE_ENDED
        buffering = p.playbackState == Player.STATE_BUFFERING
        position = p.currentPosition.coerceAtLeast(0)
        duration = p.duration.coerceAtLeast(0)
    }

    DisposableEffect(player, lifecycle, path, retry) {
        val listener = object : Player.Listener {
            override fun onEvents(p: Player, events: Player.Events) {
                if (p.currentMediaItem?.mediaId == path) updateFrom(p)
            }
            override fun onPlayerError(error: PlaybackException) { failed = true }
        }
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP && !handle.released) player.pause() }
        player.addListener(listener)
        lifecycle.addObserver(observer)
        if (player.currentMediaItem?.mediaId != path || player.playerError != null) {
            // ExoPlayer держит неудачный элемент: очищаем его, чтобы повторный prepare() действительно сработал.
            if (player.playerError != null) player.clearMediaItems()
            player.setMediaItem(MediaItem.Builder().setUri(Uri.fromFile(File(path))).setMediaId(path).build())
            player.playWhenReady = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            player.prepare()
        }
        updateFrom(player)
        onDispose {
            lifecycle.removeObserver(observer)
            if (!handle.released) {
                player.removeListener(listener)
                if (retained && player.currentMediaItem?.mediaId == path) player.pause()
            }
        }
    }
    LaunchedEffect(player, playing) {
        while (playing) {
            position = player.currentPosition.coerceAtLeast(0)
            delay(400)
        }
    }

    Column(modifier.background(MaterialTheme.colorScheme.surfaceContainer), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.fillMaxWidth().weight(1f).background(Color.Black), contentAlignment = Alignment.Center) {
            if (failed) Column(horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                MediaWarning("Не удалось воспроизвести видео на этом устройстве.")
                TextButton(onClick = { failed = false; retry++ }) { Text("Повторить") }
            } else {
                AndroidView(factory = { PlayerView(it).apply { useController = false } },
                    modifier = Modifier.fillMaxSize(), update = handle::attach, onRelease = handle::detach)
                if (buffering) CircularProgressIndicator(Modifier.size(22.dp))
            }
        }
        if (!failed) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(enabled = duration > 0, onClick = { player.seekTo(seekVideoOffset(position, -10_000, duration)) }) {
                    Icon(Icons.Filled.Replay10, "Назад на 10 секунд")
                }
                FilledIconButton(onClick = {
                    if (player.playWhenReady && player.playbackState != Player.STATE_ENDED) player.pause()
                    else {
                        if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
                        player.play()
                    }
                }) { if (playRequested) Icon(Icons.Filled.Pause, "Пауза") else Icon(Icons.Filled.PlayArrow, "Воспроизвести") }
                IconButton(enabled = duration > 0, onClick = { player.seekTo(seekVideoOffset(position, 10_000, duration)) }) {
                    Icon(Icons.Filled.Forward10, "Вперёд на 10 секунд")
                }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(videoTime(scrub?.let { (it * duration).toLong() } ?: position), style = MaterialTheme.typography.labelSmall)
                Slider(
                    value = scrub ?: (position.toFloat() / duration.coerceAtLeast(1)).coerceIn(0f, 1f),
                    onValueChange = { scrub = it }, enabled = duration > 0, modifier = Modifier.weight(1f),
                    onValueChangeFinished = { scrub?.let { player.seekTo((it * duration).toLong()) }; scrub = null },
                )
                Text(videoTime(duration), style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

internal fun seekVideoOffset(position: Long, delta: Long, duration: Long): Long =
    (position + delta).coerceIn(0, duration.coerceAtLeast(0))

private fun videoTime(ms: Long): String = "${ms / 60_000}:${(ms / 1_000 % 60).toString().padStart(2, '0')}"

@Composable
internal fun MediaWarning(text: String) {
    val colors = MaterialTheme.colorScheme
    Surface(shape = MaterialTheme.shapes.medium, color = colors.errorContainer, contentColor = colors.onErrorContainer) {
        Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Filled.WarningAmber, null)
            Text(text, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
internal fun ProfilePhotoViewer(avatarBase64: String, name: String, onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(Color.Black).padding(16.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(name, color = Color.White, modifier = Modifier.weight(1f))
                TextButton(onClick = onDismiss) { Text("Закрыть", color = Color.White) }
            }
            val image = rememberAvatarBitmap(avatarBase64)
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                if (image != null) Image(image, "Фото профиля", Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                else Text("Фото недоступно или не прошло проверку", color = Color.White)
            }
        }
    }
}
