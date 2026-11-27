package com.zdtd.chat.ui

import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.util.LruCache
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
import com.zdtd.chat.core.MediaGuard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

internal fun inspectLocalMedia(path: String): MediaGuard.Type? = runCatching {
    val file = File(path)
    if (!file.isFile || file.length() !in 12..MediaGuard.MAX_BYTES.toLong()) return null
    MediaGuard.inspect(file.readBytes())
}.getOrNull()

private fun approvedVideo(path: String): Boolean = runCatching {
    if (inspectLocalMedia(path)?.kind != AttachmentKind.VIDEO) return false
    val extractor = MediaExtractor()
    try {
        File(path).inputStream().use { input ->
            extractor.setDataSource(input.fd)
            if (extractor.trackCount !in 1..2) return false
            val tracks = (0 until extractor.trackCount).map { extractor.getTrackFormat(it) }
            val video = tracks.singleOrNull { it.getString(MediaFormat.KEY_MIME) in setOf("video/avc", "video/hevc") } ?: return false
            val width = video.getInteger(MediaFormat.KEY_WIDTH)
            val height = video.getInteger(MediaFormat.KEY_HEIGHT)
            width in 1..4096 && height in 1..4096 && tracks.all { it === video || it.getString(MediaFormat.KEY_MIME) == "audio/mp4a-latm" }
        }
    } finally { extractor.release() }
}.getOrDefault(false)

private data class MediaFileStamp(val path: String, val length: Long, val modified: Long)
private val checkedVideos = LruCache<MediaFileStamp, Boolean>(32)

private fun cachedVideoApproval(path: String): Boolean {
    val file = File(path)
    val stamp = MediaFileStamp(path, file.length(), file.lastModified())
    return checkedVideos.get(stamp) ?: approvedVideo(path).also { checkedVideos.put(stamp, it) }
}

/** Retained by the dialog, not by a lazy-list item. Scrolling detaches the view but doesn't release the codec. */
internal class InlineVideoSession {
    private var player: ExoPlayer? = null
    fun obtain(context: android.content.Context): ExoPlayer =
        player ?: ExoPlayer.Builder(context.applicationContext).build().also { player = it }

    fun detach(observed: ExoPlayer, path: String) {
        if (player === observed && observed.currentMediaItem?.mediaId == path) observed.pause()
    }

    fun release() {
        val old = player
        player = null
        old?.release()
    }
}

/** One local player per visible active card, created only after the file passes checks. */
@Composable
internal fun VideoPlayback(path: String, modifier: Modifier = Modifier, session: InlineVideoSession? = null) {
    key(path) {
        val approved by produceState<Boolean?>(null) { value = withContext(Dispatchers.IO) { cachedVideoApproval(path) } }
        when (approved) {
            true -> LocalVideoPlayer(path, modifier, session)
            null -> Box(modifier.background(Color.Black), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            false -> Box(modifier, contentAlignment = Alignment.Center) { MediaWarning("Видео не прошло проверку формата или дорожек.") }
        }
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
private fun LocalVideoPlayer(path: String, modifier: Modifier, session: InlineVideoSession?) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var playing by remember { mutableStateOf(false) }
    var playRequested by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var buffering by remember { mutableStateOf(true) }
    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0L) }
    var scrub by remember { mutableStateOf<Float?>(null) }
    val player = remember(path, context, session) { session?.obtain(context) ?: ExoPlayer.Builder(context).build() }

    fun updateFrom(p: Player) {
        playing = p.isPlaying
        playRequested = p.playWhenReady && p.playbackState != Player.STATE_ENDED
        buffering = p.playbackState == Player.STATE_BUFFERING
        position = p.currentPosition.coerceAtLeast(0)
        duration = p.duration.coerceAtLeast(0)
    }

    DisposableEffect(player, lifecycle, path) {
        val listener = object : Player.Listener {
            override fun onEvents(p: Player, events: Player.Events) {
                if (p.currentMediaItem?.mediaId == path) updateFrom(p)
            }
            override fun onPlayerError(error: PlaybackException) { failed = true }
        }
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) player.pause() }
        player.addListener(listener)
        lifecycle.addObserver(observer)
        if (player.currentMediaItem?.mediaId != path || player.playerError != null) {
            player.setMediaItem(MediaItem.Builder().setUri(Uri.fromFile(File(path))).setMediaId(path).build())
            player.playWhenReady = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            player.prepare()
        }
        updateFrom(player)
        onDispose {
            lifecycle.removeObserver(observer)
            player.removeListener(listener)
            if (session == null) player.release()
            else session.detach(player, path)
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
            if (failed) MediaWarning("Не удалось воспроизвести видео на этом устройстве.") else {
                AndroidView(factory = { PlayerView(it).apply { useController = false; this.player = player } },
                    modifier = Modifier.fillMaxSize(), onRelease = { it.player = null })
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
