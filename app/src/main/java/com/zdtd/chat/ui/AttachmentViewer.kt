package com.zdtd.chat.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.ZoomIn
import androidx.compose.material.icons.filled.ZoomOut
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.zdtd.chat.core.ChatAttachment
import com.zdtd.chat.core.AttachmentKind
import com.zdtd.chat.core.MediaGuard
import kotlinx.coroutines.withContext

/** Управление вынесено за границы кадра: ни фото, ни видео не перекрываются надписями. */
@Composable
fun AttachmentViewer(
    attachment: ChatAttachment,
    onDismiss: () -> Unit,
    onOpenExternal: () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnBackPress = true),
    ) {
        val path = attachment.localPath
        val video = attachment.kind == AttachmentKind.VIDEO || MediaGuard.declaredKind(attachment.mime, attachment.name) == AttachmentKind.VIDEO
        val photo = key(path, attachment.warning, video) {
            val canLoad = path.isNotBlank() && attachment.warning.isBlank() && !video
            produceState<PhotoLoad>(if (canLoad) PhotoLoad.Loading else PhotoLoad.Waiting) {
                if (canLoad) value = withContext(chatMediaInspectionDispatcher) {
                    decodeViewerBitmap(path)?.let { PhotoLoad.Ready(it) } ?: PhotoLoad.Failed
                }
            }.value
        }
        val bitmap = (photo as? PhotoLoad.Ready)?.bitmap
        var scale by remember(path) { mutableFloatStateOf(1f) }
        val zoomed by remember(path) { derivedStateOf { scale > 1f } }
        var translation by remember(path) { mutableStateOf(Offset.Zero) }
        var viewport by remember { mutableStateOf(IntSize.Zero) }
        val transform = rememberTransformableState { _, zoomChange, panChange, _ ->
            val next = (scale * zoomChange).coerceIn(1f, 4f)
            if (bitmap != null) translation = clampPhotoOffset(translation + panChange, viewport, IntSize(bitmap.width, bitmap.height), next)
            scale = next
        }
        val toggleZoom: () -> Unit = {
            scale = if (scale > 1f) 1f else 2.5f
            translation = Offset.Zero
        }

        val colors = MaterialTheme.colorScheme
        Column(Modifier.fillMaxSize().background(colors.surface).windowInsetsPadding(WindowInsets.safeDrawing)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onDismiss, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "Закрыть", tint = colors.onSurface)
                }
                Column(Modifier.weight(1f).padding(horizontal = 4.dp, vertical = 2.dp)) {
                    Text(attachment.name, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleSmall, color = colors.onSurface)
                    Text("${if (video) "Видео" else "Фото"} · ${formatBytes(attachment.sizeBytes)}",
                        maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                }
                if (bitmap != null) IconButton(onClick = toggleZoom, modifier = Modifier.size(48.dp)) {
                    if (zoomed) Icon(Icons.Filled.ZoomOut, "Сбросить масштаб", tint = colors.secondary)
                    else Icon(Icons.Filled.ZoomIn, "Увеличить", tint = colors.onSurfaceVariant)
                }
                if (bitmap != null && attachment.warning.isBlank()) IconButton(onClick = onOpenExternal, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.AutoMirrored.Filled.OpenInNew, "Открыть внешним приложением", tint = colors.onSurfaceVariant)
                }
            }
            Box(Modifier.fillMaxWidth().weight(1f).clipToBounds()
                .background(if (bitmap != null) colors.scrim else colors.surfaceContainerLow), contentAlignment = Alignment.Center) {
                if (attachment.warning.isNotBlank()) {
                    MediaWarning(attachment.warning)
                } else if (video && path.isNotBlank()) {
                    VideoPlayback(path, Modifier.fillMaxSize())
                } else if (video) {
                    PhotoPlaceholder(PhotoLoad.Waiting, attachment, video = true)
                } else if (photo == PhotoLoad.Failed) {
                    MediaWarning("Изображение заблокировано: файл повреждён или не прошёл проверку формата.")
                } else if (bitmap == null) {
                    PhotoPlaceholder(photo, attachment)
                } else {
                    Box(
                        Modifier.fillMaxSize()
                            .onSizeChanged { size ->
                                viewport = size
                                translation = clampPhotoOffset(translation, size, IntSize(bitmap.width, bitmap.height), scale)
                            }
                            .transformable(transform)
                            .pointerInput(path) { detectTapGestures(onDoubleTap = { toggleZoom() }) },
                    ) {
                        Image(
                            bitmap, attachment.name, contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize().graphicsLayer {
                                scaleX = scale
                                scaleY = scale
                                translationX = translation.x
                                translationY = translation.y
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PhotoPlaceholder(photo: PhotoLoad, attachment: ChatAttachment, video: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.widthIn(max = 320.dp).verticalScroll(rememberScrollState()).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Surface(shape = CircleShape, color = colors.secondaryContainer, contentColor = colors.onSecondaryContainer) {
            Icon(if (video) Icons.Filled.Videocam else Icons.Filled.Image, null, Modifier.padding(12.dp).size(24.dp))
        }
        val title = when (photo) {
            PhotoLoad.Failed -> "Не удалось показать изображение"
            PhotoLoad.Loading -> "Открываем изображение…"
            else -> if (video) "Видео ещё загружается" else "Изображение ещё загружается"
        }
        Text(title, color = colors.onSurface, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        if (photo == PhotoLoad.Loading) {
            CircularProgressIndicator(Modifier.size(22.dp), color = colors.secondary, strokeWidth = 2.dp)
        } else if (photo == PhotoLoad.Waiting && attachment.chunksTotal > 0) {
            val progress = (attachment.chunksReceived.toFloat() / attachment.chunksTotal).coerceIn(0f, 1f)
            LinearProgressIndicator(progress = { progress }, color = colors.secondary, modifier = Modifier.fillMaxWidth())
            Text("Получено ${attachment.chunksReceived} из ${attachment.chunksTotal}", color = colors.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
        }
    }
}

private sealed interface PhotoLoad {
    data object Waiting : PhotoLoad
    data object Loading : PhotoLoad
    data object Failed : PhotoLoad
    data class Ready(val bitmap: ImageBitmap) : PhotoLoad
}

private fun decodeViewerBitmap(path: String): ImageBitmap? = runCatching {
    if (inspectLocalMedia(path)?.kind != AttachmentKind.IMAGE) return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, bounds)
    val side = maxOf(bounds.outWidth, bounds.outHeight)
    if (side <= 0) return null
    var sample = 1
    while (side / sample > 2_560) sample *= 2
    BitmapFactory.decodeFile(path, BitmapFactory.Options().apply {
        inSampleSize = sample
        // Фото без альфы: RGB_565 вдвое меньше держит в памяти при полном экране.
        inPreferredConfig = Bitmap.Config.RGB_565
    })?.asImageBitmap()
}.getOrNull()

internal fun clampPhotoOffset(offset: Offset, viewport: IntSize, image: IntSize, scale: Float): Offset {
    if (viewport.width <= 0 || viewport.height <= 0 || image.width <= 0 || image.height <= 0) return Offset.Zero
    val fit = minOf(viewport.width.toFloat() / image.width, viewport.height.toFloat() / image.height)
    val limitX = ((image.width * fit * scale - viewport.width) / 2f).coerceAtLeast(0f)
    val limitY = ((image.height * fit * scale - viewport.height) / 2f).coerceAtLeast(0f)
    fun clampAxis(value: Float, limit: Float): Float = if (limit == 0f) 0f else value.coerceIn(-limit, limit)
    return Offset(clampAxis(offset.x, limitX), clampAxis(offset.y, limitY))
}
