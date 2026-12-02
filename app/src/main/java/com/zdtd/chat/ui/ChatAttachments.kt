package com.zdtd.chat.ui

import android.Manifest
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.zdtd.chat.core.MediaGuard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private const val RecentMediaLimit = 36
private val galleryQueryDispatcher = Dispatchers.IO.limitedParallelism(1)
private val galleryThumbnailDispatcher = Dispatchers.IO.limitedParallelism(2)

private data class GalleryAccess(val photos: Boolean, val videos: Boolean, val selected: Boolean) {
    val canBrowse get() = photos || videos || selected
    val full get() = photos && videos
}

private fun Context.hasPermission(permission: String): Boolean =
    ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

private fun Context.galleryAccess(): GalleryAccess = if (Build.VERSION.SDK_INT >= 33) {
    GalleryAccess(hasPermission(Manifest.permission.READ_MEDIA_IMAGES), hasPermission(Manifest.permission.READ_MEDIA_VIDEO),
        Build.VERSION.SDK_INT >= 34 && hasPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED))
} else {
    val granted = hasPermission(Manifest.permission.READ_EXTERNAL_STORAGE)
    GalleryAccess(granted, granted, false)
}

private fun galleryPermissions(): Array<String> = when {
    Build.VERSION.SDK_INT >= 34 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO,
        Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
    Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
    else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
}

private data class GalleryItem(
    val id: Long, val uri: Uri, val name: String, val isVideo: Boolean, val dateAdded: Long, val sizeBytes: Long,
) {
    val oversized get() = sizeBytes > MediaGuard.MAX_BYTES.toLong()
}

/** Подсказка честно указывает, где кнопка разрешения и где системный выбор файла. */
internal fun galleryAccessHint(requested: Boolean): String = if (requested) {
    "Нет доступа к медиатеке. Разрешите доступ кнопкой выше или выберите изображение или видео через системное окно ниже."
} else {
    "Для миниатюр нужен доступ к медиатеке. Системный выбор доступен без разрешения."
}

/** Отправку показываем только для пригодного вложения, без неактивной заглушки. */
internal fun canSendGallerySelection(selected: Boolean, oversized: Boolean, closing: Boolean): Boolean =
    selected && !oversized && !closing

/** Выбранная миниатюра озвучивается скринридером так же, как выглядит. */
internal fun gallerySelectionState(selected: Boolean): String = if (selected) "Выбрано" else "Не выбрано"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChatAttachmentsSheet(
    onDismiss: () -> Unit,
    onPickImage: () -> Unit,
    onPickVideo: () -> Unit,
    onPickFile: () -> Unit,
    onSendMedia: ((Uri, Boolean) -> Boolean)?,
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var galleryOpen by rememberSaveable { mutableStateOf(context.galleryAccess().canBrowse) }
    var access by remember { mutableStateOf(context.galleryAccess()) }
    var resumed by remember(lifecycle) { mutableStateOf(lifecycle.currentState == Lifecycle.State.RESUMED) }
    var refresh by remember { mutableIntStateOf(0) }
    var requested by rememberSaveable { mutableStateOf(false) }
    var selectedUri by remember { mutableStateOf<Uri?>(null) }
    var sendError by remember { mutableStateOf(false) }
    var closing by remember { mutableStateOf(false) }
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val gridState = rememberLazyGridState()
    // Прошлый список держим во время перезапроса: сетка не исчезает и прокрутка не сбрасывается.
    val lastRecent = remember { mutableStateOf<List<GalleryItem>?>(null) }
    fun refreshAccess() {
        access = context.galleryAccess()
        refresh++
    }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        requested = true
        refreshAccess()
    }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) resumed = false
            if (event == Lifecycle.Event.ON_RESUME && !resumed) {
                refreshAccess()
                resumed = true
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val browse = onSendMedia != null && resumed && galleryOpen && access.canBrowse
    // Не переиспользуем миниатюры из прежнего снимка разрешений, в том числе при частичном доступе.
    val thumbnails = remember(access, refresh, browse) { if (browse) GalleryThumbnails() else null }
    val recent = key(context, access, refresh, browse) {
        val result by produceState<List<GalleryItem>?>(if (browse) lastRecent.value else null) {
            if (browse) {
                value = withContext(galleryQueryDispatcher) {
                    withMediaStoreCancellation { recentMedia(context, access, it) }
                }
                lastRecent.value = value
            } else {
                lastRecent.value = null
            }
        }
        result
    }
    val selectedItem = recent?.firstOrNull { it.uri == selectedUri }
    val oversizedSelection = selectedItem?.oversized == true

    fun pick(action: () -> Unit) {
        if (closing) return
        closing = true
        scope.launch {
            sheet.hide()
            onDismiss()
            action()
        }
    }

    val surface = sheetSurfaceMotion(slideDivisor = 24)
    val colors = MaterialTheme.colorScheme
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = colors.surface,
        sheetState = sheet,
    ) {
        AnimatedVisibility(visible = true, enter = surface.enter, exit = surface.exit, label = "attachments-sheet") {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Icon(Icons.Filled.AttachFile, null, Modifier.background(colors.primaryContainer, CircleShape)
                        .padding(8.dp).size(20.dp), tint = colors.onPrimaryContainer)
                    Text("Вложения", style = MaterialTheme.typography.titleLarge)
                }
                if (onSendMedia != null && !galleryOpen) {
                    FilledTonalButton(modifier = Modifier.heightIn(min = 48.dp), onClick = {
                        galleryOpen = true
                        if (!context.galleryAccess().canBrowse) permissions.launch(galleryPermissions())
                        else refreshAccess()
                    }) {
                        Icon(Icons.Filled.Image, null, Modifier.size(18.dp))
                        Text("Открыть медиатеку", Modifier.padding(start = 6.dp))
                    }
                    if (!access.canBrowse) Text(galleryAccessHint(requested), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                } else if (onSendMedia != null) {
                    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(if (access.selected && !access.full) "Выбранные фото и видео" else "Недавние",
                            Modifier.align(Alignment.CenterVertically), style = MaterialTheme.typography.titleSmall)
                        if (!access.full) TextButton(onClick = { permissions.launch(galleryPermissions()) },
                            modifier = Modifier.heightIn(min = 48.dp)) {
                            Text(if (Build.VERSION.SDK_INT >= 34 && access.selected) "Изменить выбор" else "Разрешить доступ")
                        }
                    }
                    when {
                        !access.canBrowse -> Text(galleryAccessHint(requested), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                        recent == null -> CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally).size(24.dp), color = colors.secondary)
                        recent.isEmpty() -> Text("Нет доступных фото JPEG/PNG или видео MP4. Можно открыть системное окно ниже.",
                            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                        thumbnails != null -> {
                            LazyVerticalGrid(
                                columns = GridCells.Adaptive(minSize = 82.dp),
                                modifier = Modifier.fillMaxWidth().heightIn(max = 210.dp)
                                    .bubbleAppearOnce("attachments-grid").testTag("attachments-grid"),
                                state = gridState,
                                verticalArrangement = Arrangement.spacedBy(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                items(recent, key = { it.uri.toString() }) { item ->
                                    GalleryThumbnail(item, selected = item.uri == selectedUri, thumbnails = thumbnails) {
                                        selectedUri = if (item.uri == selectedUri) null else item.uri
                                        sendError = false
                                    }
                                }
                            }
                            if (selectedItem != null) GallerySelection(selectedItem)
                            else Text("Выберите одно фото или видео", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                            if (oversizedSelection) Text(
                                "Файл больше 20 МиБ — отправка недоступна. Выберите другое вложение.",
                                color = colors.error, style = MaterialTheme.typography.bodySmall,
                            )
                            if (canSendGallerySelection(selectedItem != null, oversizedSelection, closing)) {
                                Button(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("attachments-send"),
                                    onClick = {
                                        selectedItem?.let {
                                            if (onSendMedia(it.uri, it.isVideo)) pick {} else sendError = true
                                        }
                                    }) {
                                    Icon(Icons.AutoMirrored.Filled.Send, null, Modifier.size(18.dp))
                                    Text("Отправить вложение", Modifier.padding(start = 8.dp))
                                }
                            }
                            if (sendError) Text("Вложение не отправлено. Попробуйте выбрать его заново.",
                                color = colors.error, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                Surface(Modifier.fillMaxWidth(), color = colors.surfaceContainerLow, shape = MaterialTheme.shapes.medium) {
                    Column(Modifier.padding(horizontal = 6.dp, vertical = 4.dp)) {
                        Text("Системный выбор", Modifier.padding(start = 8.dp, top = 4.dp),
                            style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                        FlowRow {
                            SystemPickerAction("Изображение", Icons.Filled.Image, !closing) { pick(onPickImage) }
                            SystemPickerAction("Видео", Icons.Filled.Videocam, !closing) { pick(onPickVideo) }
                            SystemPickerAction("Файл", Icons.AutoMirrored.Filled.InsertDriveFile, !closing) { pick(onPickFile) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SystemPickerAction(label: String, icon: ImageVector, enabled: Boolean, onClick: () -> Unit) {
    TextButton(onClick = onClick, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp),
        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.secondary),
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) {
        Icon(icon, null, Modifier.size(18.dp))
        Text(label, Modifier.padding(start = 6.dp))
    }
}

@Composable
private fun GallerySelection(item: GalleryItem) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(Icons.Filled.Check, null, Modifier.size(20.dp), tint = colors.primary)
        Column {
            Text(item.name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
            val kind = if (item.isVideo) "Видео" else "Фото"
            Text(if (item.sizeBytes > 0) "Выбрано · $kind · ${formatBytes(item.sizeBytes)}" else "Выбрано · $kind",
                style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
        }
    }
}

@Composable
private fun GalleryThumbnail(item: GalleryItem, selected: Boolean, thumbnails: GalleryThumbnails, onClick: () -> Unit) {
    val context = LocalContext.current
    val image = key(item.uri, thumbnails) {
        val cached = remember { thumbnails[item.uri] }
        val loaded by produceState(cached) {
            if (cached == null) value = withContext(galleryThumbnailDispatcher) {
                thumbnails[item.uri] ?: withMediaStoreCancellation { signal ->
                    val bitmap = galleryRead { context.thumbnail(item, signal) }
                    if (signal.isCanceled) {
                        // Загрузка проиграла гонку с прокруткой/закрытием: не держим никому не нужный bitmap.
                        bitmap?.recycle()
                        signal.throwIfCanceled()
                    }
                    GalleryThumbnailResult(bitmap?.asImageBitmap(), bitmap?.allocationByteCount ?: 0)
                        .also { thumbnails.put(item.uri, it) }
                }
            }
        }
        loaded?.image
    }
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(8.dp)
    Box(Modifier.aspectRatio(1f).clip(shape).background(colors.surfaceContainerHigh)
        .then(if (selected) Modifier.border(2.dp, colors.primary, shape) else Modifier)
        .toggleable(value = selected, role = Role.Checkbox, onValueChange = { onClick() })
        .semantics {
            contentDescription = item.name
            stateDescription = gallerySelectionState(selected)
        }
        .testTag("attachments-thumbnail"), contentAlignment = Alignment.Center) {
        if (image != null) Image(image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Icon(if (item.isVideo) Icons.Filled.Videocam else Icons.Filled.Image, null)
        if (image != null && item.isVideo) Icon(Icons.Filled.Videocam, null, Modifier.align(Alignment.BottomStart).padding(4.dp)
            .background(colors.surface, RoundedCornerShape(4.dp)).padding(3.dp).size(18.dp))
        Box(Modifier.align(Alignment.TopEnd).padding(5.dp).size(20.dp)
            .background(if (selected) colors.primary else colors.surface.copy(alpha = 0.82f), CircleShape)
            .border(1.5.dp, if (selected) colors.onPrimary else colors.onSurfaceVariant, CircleShape),
            contentAlignment = Alignment.Center) {
            if (selected) Icon(Icons.Filled.Check, null, Modifier.size(14.dp), tint = colors.onPrimary)
        }
    }
}

private fun recentMedia(context: Context, access: GalleryAccess, signal: CancellationSignal): List<GalleryItem> {
    val resolver = context.contentResolver
    fun query(isVideo: Boolean): List<GalleryItem> = galleryRead {
        val collection = if (Build.VERSION.SDK_INT >= 29) {
            if (isVideo) MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
            else MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        } else if (isVideo) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val id = MediaStore.MediaColumns._ID
        val name = MediaStore.MediaColumns.DISPLAY_NAME
        val date = MediaStore.MediaColumns.DATE_ADDED
        val mime = MediaStore.MediaColumns.MIME_TYPE
        val accepted = if (isVideo) arrayOf("video/mp4") else arrayOf("image/jpeg", "image/png")
        val columns = arrayOf(id, name, date, MediaStore.MediaColumns.SIZE)
        val selection = "$mime IN (${accepted.joinToString { "?" }})"
        val sort = "$date DESC, $id DESC"
        fun legacyQuery(): Cursor? = resolver.query(collection, columns, selection, accepted, sort, signal)
        val cursor = if (Build.VERSION.SDK_INT >= 30) {
            val args = Bundle().apply {
                putString(ContentResolver.QUERY_ARG_SQL_SELECTION, selection)
                putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, accepted)
                putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, sort)
                putInt(ContentResolver.QUERY_ARG_LIMIT, RecentMediaLimit)
            }
            try {
                resolver.query(collection, columns, args, signal)
            } catch (_: IllegalArgumentException) {
                // Некоторые реализации MediaStore от производителей отвергают структурированный аргумент ограничения.
                legacyQuery()
            }
        } else {
            legacyQuery()
        }
        cursor?.use {
            buildList {
                while (size < RecentMediaLimit && cursor.moveToNext()) {
                    signal.throwIfCanceled()
                    val rowId = cursor.getLong(0)
                    val size = runCatching { cursor.getLong(3) }.getOrDefault(0L)
                    add(GalleryItem(rowId, ContentUris.withAppendedId(collection, rowId),
                        cursor.getString(1).orEmpty().ifBlank { if (isVideo) "Видео" else "Фото" },
                        isVideo, cursor.getLong(2), size))
                }
            }
        }.orEmpty()
    }.orEmpty()

    val photos = if (access.photos || access.selected) query(false) else emptyList()
    val videos = if (access.videos || access.selected) query(true) else emptyList()
    return (photos + videos).sortedByDescending { it.dateAdded }.take(RecentMediaLimit)
}

@Suppress("DEPRECATION")
private fun Context.thumbnail(item: GalleryItem, signal: CancellationSignal): Bitmap? =
    when {
        Build.VERSION.SDK_INT >= 29 -> contentResolver.loadThumbnail(item.uri, Size(180, 180), signal)
        item.isVideo -> MediaStore.Video.Thumbnails.getThumbnail(contentResolver, item.id, MediaStore.Video.Thumbnails.MICRO_KIND, null)
        else -> MediaStore.Images.Thumbnails.getThumbnail(contentResolver, item.id, MediaStore.Images.Thumbnails.MICRO_KIND, null)
    }

private data class GalleryThumbnailResult(val image: ImageBitmap?, val bytes: Int)

private class GalleryThumbnails : LruCache<Uri, GalleryThumbnailResult>(4 * 1024 * 1024) {
    override fun sizeOf(key: Uri, value: GalleryThumbnailResult): Int = value.bytes.coerceAtLeast(1)
}

/** Отмену регистрируем до блокирующего вызова провайдера, а не после возврата из рабочего потока. */
internal suspend fun <T> withMediaStoreCancellation(load: (CancellationSignal) -> T): T =
    suspendCancellableCoroutine { continuation ->
        val signal = CancellationSignal()
        continuation.invokeOnCancellation { signal.cancel() }
        val result = try {
            signal.throwIfCanceled()
            load(signal)
        } catch (e: Exception) {
            continuation.resumeWithException(e)
            return@suspendCancellableCoroutine
        }
        continuation.resume(result)
    }

private inline fun <T> galleryRead(load: () -> T): T? = try {
    load()
} catch (e: OperationCanceledException) {
    throw e
} catch (_: Exception) {
    null
}
