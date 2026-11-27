package com.zdtd.chat.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.ZoomIn
import androidx.compose.material.icons.filled.ZoomOut
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val PhotoBackground = Color(0xFF090B0F)
private val PhotoSecondary = Color(0xFFB8BCC6)

/** Полноэкранный просмотр фото с масштабированием и живым прогрессом загрузки. */
@OptIn(ExperimentalMaterial3Api::class)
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
        val photo by produceState<PhotoLoad>(PhotoLoad.Loading, path, attachment.warning, video) {
            if (attachment.warning.isNotBlank() || video) return@produceState
            value = if (path.isBlank()) PhotoLoad.Waiting else {
                value = PhotoLoad.Loading
                withContext(Dispatchers.IO) { decodeViewerBitmap(path)?.let { PhotoLoad.Ready(it) } ?: PhotoLoad.Failed }
            }
        }
        val bitmap = (photo as? PhotoLoad.Ready)?.bitmap
        var scale by remember(path) { mutableFloatStateOf(1f) }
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

        Column(Modifier.fillMaxSize().background(PhotoBackground)) {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color(0xFF151821),
                    titleContentColor = Color.White,
                    navigationIconContentColor = Color.White,
                    actionIconContentColor = Color.White,
                ),
                navigationIcon = {
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Закрыть")
                    }
                },
                title = {
                    Column {
                        Text(attachment.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                        Text(formatBytes(attachment.sizeBytes), color = PhotoSecondary, style = MaterialTheme.typography.labelMedium)
                    }
                },
                actions = {
                    if (bitmap != null) IconButton(onClick = toggleZoom) {
                        if (scale > 1f) Icon(Icons.Filled.ZoomOut, "Сбросить масштаб")
                        else Icon(Icons.Filled.ZoomIn, "Увеличить")
                    }
                    if (bitmap != null && attachment.warning.isBlank()) IconButton(onClick = onOpenExternal) {
                        Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = "Открыть внешним приложением")
                    }
                },
            )
            Box(Modifier.fillMaxWidth().weight(1f).clipToBounds(), contentAlignment = Alignment.Center) {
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
    Column(
        Modifier.padding(24.dp).widthIn(max = 280.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Surface(shape = CircleShape, color = Color(0xFF232835), contentColor = Color.White) {
            Icon(Icons.Filled.Image, null, modifier = Modifier.padding(18.dp).size(28.dp))
        }
        val title = when (photo) {
            PhotoLoad.Failed -> "Не удалось показать изображение"
            PhotoLoad.Loading -> "Открываем изображение…"
            else -> if (video) "Видео ещё загружается" else "Изображение ещё загружается"
        }
        Text(title, color = Color.White, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        if (photo == PhotoLoad.Loading) {
            CircularProgressIndicator(Modifier.size(24.dp), color = PhotoSecondary, strokeWidth = 2.dp)
        } else if (photo == PhotoLoad.Waiting && attachment.chunksTotal > 0) {
            val progress = (attachment.chunksReceived.toFloat() / attachment.chunksTotal).coerceIn(0f, 1f)
            LinearProgressIndicator(progress = { progress }, color = PhotoSecondary, modifier = Modifier.fillMaxWidth())
            Text("Получено ${attachment.chunksReceived} из ${attachment.chunksTotal}", color = PhotoSecondary)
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
    BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
}.getOrNull()

internal fun clampPhotoOffset(offset: Offset, viewport: IntSize, image: IntSize, scale: Float): Offset {
    if (viewport.width <= 0 || viewport.height <= 0 || image.width <= 0 || image.height <= 0) return Offset.Zero
    val fit = minOf(viewport.width.toFloat() / image.width, viewport.height.toFloat() / image.height)
    val limitX = ((image.width * fit * scale - viewport.width) / 2f).coerceAtLeast(0f)
    val limitY = ((image.height * fit * scale - viewport.height) / 2f).coerceAtLeast(0f)
    fun clampAxis(value: Float, limit: Float): Float = if (limit == 0f) 0f else value.coerceIn(-limit, limit)
    return Offset(clampAxis(offset.x, limitX), clampAxis(offset.y, limitY))
}
