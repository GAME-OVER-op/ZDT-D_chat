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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val imageDecode = Dispatchers.IO.limitedParallelism(2)
private val imageCache = object : LruCache<String, ImageBitmap>(12 * 1024 * 1024) {
    override fun sizeOf(key: String, value: ImageBitmap): Int = value.width * value.height * 4 + key.length * 2
}

@Composable
fun rememberAvatarBitmap(base64: String): ImageBitmap? = cachedBitmap(base64, "avatar") {
    runCatching {
        val bytes = Base64.decode(base64.substringAfter("base64,", base64).trim(), Base64.DEFAULT)
        if (MediaGuard.inspect(bytes)?.kind != AttachmentKind.IMAGE) return@runCatching null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val sample = previewSampleSize(bounds, 256) ?: return@runCatching null
        BitmapFactory.decodeByteArray(
            bytes, 0, bytes.size,
            BitmapFactory.Options().apply { inSampleSize = sample },
        )?.asImageBitmap()
    }.getOrNull()
}

/** Декодирование сохранённого вложения с уменьшением больших изображений. */
@Composable
fun rememberAttachmentBitmap(localPath: String): ImageBitmap? = cachedBitmap(localPath, "attachment") {
    runCatching {
        if (inspectLocalMedia(localPath)?.kind != AttachmentKind.IMAGE) return@runCatching null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(localPath, bounds)
        val sample = previewSampleSize(bounds, 1024) ?: return@runCatching null
        BitmapFactory.decodeFile(
            localPath,
            BitmapFactory.Options().apply { inSampleSize = sample },
        )?.asImageBitmap()
    }.getOrNull()
}

private fun previewSampleSize(bounds: BitmapFactory.Options, maxSide: Int): Int? {
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    val side = maxOf(bounds.outWidth, bounds.outHeight)
    var sample = 1
    while (side / sample > maxSide) sample *= 2
    return sample
}

/** Поменявшийся ключ не показывает старый bitmap ни на один кадр. */
@Composable
private fun cachedBitmap(source: String, type: String, decode: () -> ImageBitmap?): ImageBitmap? {
    if (source.isBlank()) return null
    val cacheKey = remember(source, type) { "$type:$source" }
    return key(cacheKey) {
        val initial = remember { imageCache.get(cacheKey) }
        val bitmap by produceState(initial) {
            if (initial == null) {
                value = withContext(imageDecode) {
                    imageCache.get(cacheKey) ?: decode()?.also { imageCache.put(cacheKey, it) }
                }
            }
        }
        bitmap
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
 * Круглый аватар: bitmap из профиля или градиент с инициалами.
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
) {
    val bitmap = rememberAvatarBitmap(base64)
    val placeholder = remember(accent) { Brush.linearGradient(listOf(accent, accent.copy(alpha = 0.32f))) }
    val root = if (onClick != null) modifier.clickable(onClick = onClick) else modifier

    Box(root.size(size), contentAlignment = Alignment.Center) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = name.ifEmpty { "Аватар" },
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
                    text = avatarInitials(name),
                    color = ZdtPalette.TextPrimary,
                    fontSize = (size.value * 0.32f).sp,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
        if (online) {
            OnlineDot(
                modifier = Modifier
                    .size((size.value * 0.24f).dp)
                    .align(Alignment.BottomEnd)
                    .border(1.5.dp, ZdtPalette.Surface, CircleShape),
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
    val animated by rememberAnimatedColor(
        targetValue = accent,
        animationSpec = spring(stiffness = 340f, dampingRatio = 0.76f),
    )
    Text(
        text = label.uppercase(),
        color = animated,
        fontSize = 10.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 0.6.sp,
        modifier = modifier
            .background(animated.copy(alpha = 0.14f), RoundedCornerShape(6.dp))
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
