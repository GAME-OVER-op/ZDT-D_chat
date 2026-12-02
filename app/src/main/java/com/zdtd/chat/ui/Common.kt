package com.zdtd.chat.ui

import android.graphics.BitmapFactory
import android.util.Base64
import android.util.LruCache
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.zdtd.chat.ui.theme.ZdtPalette
import com.zdtd.chat.core.MediaGuard
import com.zdtd.chat.core.AttachmentKind
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private data class BitmapKey(val source: String, val avatar: Boolean)
private data class CachedBitmap(val bitmap: ImageBitmap?)

private val imageDecodeLocks = Array(16) { Mutex() }
private val imageCache = object : LruCache<BitmapKey, CachedBitmap>(12 * 1024 * 1024) {
    override fun sizeOf(key: BitmapKey, value: CachedBitmap): Int =
        ((value.bitmap?.asAndroidBitmap()?.allocationByteCount ?: 0) + key.source.length * 2).coerceAtLeast(64 * 1024)
}

@Composable
fun rememberAvatarBitmap(base64: String): ImageBitmap? = cachedBitmap(base64, avatar = true) {
    runCatching {
        val bytes = Base64.decode(base64.substringAfter("base64,", base64).trim(), Base64.DEFAULT)
        val type = MediaGuard.inspect(bytes)?.takeIf { it.kind == AttachmentKind.IMAGE } ?: return@runCatching null
        BitmapFactory.decodeByteArray(
            bytes, 0, bytes.size,
            BitmapFactory.Options().apply { inSampleSize = previewSampleSize(type, 256) },
        )?.asImageBitmap()
    }.getOrNull()
}

/** Декодирование сохранённого вложения с уменьшением больших изображений. */
@Composable
fun rememberAttachmentBitmap(localPath: String): ImageBitmap? = cachedBitmap(localPath, avatar = false) {
    runCatching {
        val type = inspectLocalMedia(localPath)?.takeIf { it.kind == AttachmentKind.IMAGE } ?: return@runCatching null
        BitmapFactory.decodeFile(
            localPath,
            BitmapFactory.Options().apply { inSampleSize = previewSampleSize(type, 1024) },
        )?.asImageBitmap()
    }.getOrNull()
}

private fun previewSampleSize(type: MediaGuard.Type, maxSide: Int): Int {
    val side = maxOf(type.width, type.height)
    var sample = 1
    while (side > maxSide * sample) sample *= 2
    return sample
}

/** Поменявшийся ключ не показывает старый bitmap ни на один кадр. */
@Composable
private fun cachedBitmap(source: String, avatar: Boolean, decode: () -> ImageBitmap?): ImageBitmap? {
    if (source.isBlank()) return null
    val cacheKey = remember(source, avatar) { BitmapKey(source, avatar) }
    return key(cacheKey) {
        val initial = remember { imageCache.get(cacheKey) }
        val result by produceState(initial) {
            if (initial == null) {
                value = withContext(chatMediaInspectionDispatcher) {
                    imageDecodeLocks[cacheKey.hashCode() and (imageDecodeLocks.size - 1)].withLock {
                        imageCache.get(cacheKey) ?: CachedBitmap(decode()).also {
                            currentCoroutineContext().ensureActive()
                            // Файл вложения может ещё прибывать: не закрепляем неудачную загрузку по пути.
                            if (it.bitmap != null || avatar) imageCache.put(cacheKey, it)
                        }
                    }
                }
            }
        }
        result?.bitmap
    }
}

/** Инициалы из имени; для crypto_id берём первые видимые символы. */
internal fun avatarInitials(name: String): String {
    val value = name.trim().removePrefix("crypto_id:").trim()
    val words = value.split(Regex("\\s+")).filter { it.isNotEmpty() }
    return when {
        words.size >= 2 -> "${words[0].first()}${words[1].first()}".uppercase()
        value.length >= 2 -> value.take(2).uppercase()
        value.isNotEmpty() -> value.first().uppercaseChar().toString()
        else -> "ZDT"
    }
}

/**
 * Круглый аватар: bitmap из профиля или тональный круг с инициалами.
 * Аватары показывают статичную точку присутствия, чтобы длинные списки не анимировались непрерывно.
 */
@Composable
fun Avatar(
    base64: String = "",
    name: String = "",
    accent: Color = ZdtPalette.BrandRed,
    size: Dp = 44.dp,
    online: Boolean = false,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    /** В списках имя уже есть рядом: ещё одна озвучка «Аватар» только мешает. */
    decorative: Boolean = false,
) {
    val bitmap = rememberAvatarBitmap(base64)
    val surface = MaterialTheme.colorScheme.surface
    val onSurface = MaterialTheme.colorScheme.onSurface
    val placeholder = remember(accent, surface) { accent.copy(alpha = 0.16f).compositeOver(surface) }
    val initialsColor = remember(accent, placeholder, onSurface) {
        val a = accent.luminance() + 0.05f
        val b = placeholder.luminance() + 0.05f
        if (maxOf(a, b) / minOf(a, b) >= 4.5f) accent else onSurface
    }
    val root = if (onClick != null) modifier.clickable(onClick = onClick) else modifier

    Box(root.size(size), contentAlignment = Alignment.Center) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = if (decorative) null else name.ifEmpty { "Аватар" },
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .matchParentSize()
                    .clip(CircleShape)
                    .then(if (online) Modifier.border(1.5.dp, accent, CircleShape) else Modifier),
            )
        } else {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .clip(CircleShape)
                    .background(placeholder),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = remember(name) { avatarInitials(name) },
                    modifier = if (decorative) Modifier.clearAndSetSemantics {} else Modifier,
                    color = initialsColor,
                    fontSize = (size.value * 0.32f).sp,
                    maxLines = 1,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
        if (online) {
            OnlineDot(
                modifier = Modifier
                    .size((size.value * 0.24f).dp)
                    .align(Alignment.BottomEnd)
                    .border(1.5.dp, ZdtPalette.Surface, CircleShape)
                    .semantics { contentDescription = "В сети" },
                color = ZdtPalette.Green,
            )
        }
    }
}

/** Пульсирующая точка присутствия. */
@Composable
fun OnlineDot(modifier: Modifier = Modifier, color: Color = ZdtPalette.Green, animated: Boolean = false) {
    if (!animated) {
        Box(modifier.clip(CircleShape).background(color))
        return
    }
    val infinite = rememberInfiniteTransition(label = "presence")
    val pulse by infinite.animateFloat(
        initialValue = 0.82f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 950),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "presence-pulse",
    )
    Box(
        modifier
            .graphicsLayer { scaleX = pulse; scaleY = pulse }
            .clip(CircleShape)
            .background(color),
    )
}

/** Цветная плашка роли; цвет приходит из макета через ChatRole.color(). */
@Composable
fun RoleChip(
    label: String,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    Text(
        text = label.uppercase(),
        color = accent,
        fontSize = 10.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 0.6.sp,
        modifier = modifier
            .background(accent.copy(alpha = 0.14f), RoundedCornerShape(6.dp))
            .padding(horizontal = 7.dp, vertical = 3.dp),
    )
}

internal fun formatBytes(sizeBytes: Long): String {
    if (sizeBytes <= 0L) return "0 Б"
    val units = arrayOf("Б", "КБ", "МБ", "ГБ")
    var value = sizeBytes.toDouble()
    var unit = 0
    while (value >= 1024.0 && unit < units.lastIndex) {
        value /= 1024.0
        unit++
    }
    val formatted = if (value >= 10.0 || unit == 0) "%.0f".format(Locale.getDefault(), value)
    else "%.1f".format(Locale.getDefault(), value)
    return "$formatted ${units[unit]}"
}

internal fun formatTime(timestampMs: Long): String =
    try {
        SimpleDateFormat("HH:mm", Locale.getDefault()).format(java.util.Date(timestampMs))
    } catch (_: Throwable) {
        ""
    }

internal fun chatDay(timestampMs: Long): LocalDate =
    Instant.ofEpochMilli(timestampMs).atZone(ZoneId.systemDefault()).toLocalDate()

internal fun dayLabel(day: LocalDate, today: LocalDate = LocalDate.now()): String = when (day) {
    today -> "Сегодня"
    today.minusDays(1) -> "Вчера"
    else -> day.format(DateTimeFormatter.ofPattern(if (day.year == today.year) "d MMMM" else "d MMMM yyyy", Locale.forLanguageTag("ru")))
}

internal fun chatListTime(timestampMs: Long): String {
    val day = chatDay(timestampMs)
    val today = LocalDate.now()
    return when (day) {
        today -> formatTime(timestampMs)
        today.minusDays(1) -> "Вчера"
        else -> day.format(DateTimeFormatter.ofPattern(if (day.year == today.year) "dd.MM" else "dd.MM.yy"))
    }
}


/** Compose 1.12 убрал animateColorAsState: анимируем четыре компонентыканал и alpha. */
@Composable
fun rememberAnimatedColor(
    targetValue: Color,
    animationSpec: androidx.compose.animation.core.AnimationSpec<Float> = spring(stiffness = 320f, dampingRatio = 0.8f),
    label: String = "color",
): androidx.compose.runtime.State<Color> {
    val a by animateFloatAsState(targetValue.alpha, animationSpec, label = "$label-alpha")
    val r by animateFloatAsState(targetValue.red, animationSpec, label = "$label-red")
    val g by animateFloatAsState(targetValue.green, animationSpec, label = "$label-green")
    val b by animateFloatAsState(targetValue.blue, animationSpec, label = "$label-blue")
    return androidx.compose.runtime.remember(targetValue) {
        androidx.compose.runtime.derivedStateOf { Color(r, g, b, a) }
    }
}
