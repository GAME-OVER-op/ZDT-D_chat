package com.zdtd.chat.ui

import android.provider.Settings
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics

/**
 * Короткие переходы в духе классического Telegram: 150–250 мс, FastOutSlowIn, никаких пружинных «скачков».
 * Чистые данные вынесены отдельно, чтобы длительности можно было проверить JVM-тестом без Compose.
 */
internal data class MotionTimings(
    val bubble: Int = 200,
    val unreadDivider: Int = 190,
    val fab: Int = 165,
    val sheet: Int = 220,
    val secondaryScreen: Int = 190,
    val recordingPulse: Int = 900,
    val bubbleOffsetDp: Float = 6f,
    val bubbleSlideDivisor: Int = 24,
    val sheetSlideDivisor: Int = 12,
)

internal val motionTimings = MotionTimings()

/** Системный scale 0 означает «убрать анимации» в настройках доступности. */
internal fun scaledMotionDuration(baseMs: Int, scale: Float): Int = when {
    baseMs <= 0 -> 0
    scale <= 0f -> 0
    else -> (baseMs * scale.coerceAtMost(2f)).toInt().coerceAtLeast(1)
}

@Composable
internal fun rememberMotionDuration(baseMs: Int): Int {
    val resolver = LocalContext.current.contentResolver
    val scale = remember(resolver) {
        runCatching { Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) }
            .getOrDefault(1f)
    }
    return scaledMotionDuration(baseMs, scale)
}

/** Пара enter/exit: подходит и для AnimatedVisibility, и для AnimatedContent. */
internal data class EnterExitMotion(val enter: EnterTransition, val exit: ExitTransition) {
    internal fun asContentTransform(): ContentTransform = ContentTransform(enter, exit, sizeTransform = null)
}

/** Пузырь: fade + небольшой сдвиг снизу, без изменения размеров. */
@Composable
internal fun bubbleAppear(
    durationMs: Int = motionTimings.bubble,
    slideDivisor: Int = motionTimings.bubbleSlideDivisor,
): EnterExitMotion {
    val duration = rememberMotionDuration(durationMs)
    val divisor = slideDivisor.coerceAtLeast(2)
    val enter = fadeIn(tween(duration, easing = FastOutSlowInEasing)) +
        slideInVertically(tween(duration, easing = FastOutSlowInEasing)) { it / divisor }
    val exit = fadeOut(tween(duration * 3 / 4, easing = FastOutSlowInEasing)) +
        slideOutVertically(tween(duration * 3 / 4, easing = FastOutSlowInEasing)) { it / (divisor * 2) }
    return EnterExitMotion(enter, exit)
}

/** Разделитель непрочитанных: раскрытие/сворачивание + fade, без SizeTransform, чтобы не дёргать список. */
@Composable
internal fun unreadDividerMotion(): EnterExitMotion {
    val duration = rememberMotionDuration(motionTimings.unreadDivider)
    val enter = fadeIn(tween(duration, easing = FastOutSlowInEasing)) +
        expandVertically(tween(duration, easing = FastOutSlowInEasing), expandFrom = Alignment.Top)
    val exit = fadeOut(tween(duration * 3 / 4, easing = FastOutSlowInEasing)) +
        shrinkVertically(tween(duration * 3 / 4, easing = FastOutSlowInEasing), shrinkTowards = Alignment.Top)
    return EnterExitMotion(enter, exit)
}

/** Маленькая кнопка: scale + fade, ~165 мс. */
@Composable
internal fun fabMotion(): EnterExitMotion {
    val duration = rememberMotionDuration(motionTimings.fab)
    return EnterExitMotion(
        fadeIn(tween(duration, easing = FastOutSlowInEasing)) +
            scaleIn(tween(duration, easing = FastOutSlowInEasing), initialScale = 0.86f),
        fadeOut(tween(duration, easing = FastOutSlowInEasing)) +
            scaleOut(tween(duration, easing = FastOutSlowInEasing), targetScale = 0.9f),
    )
}

/** Поверхность шторки/панели: fade + сдвиг снизу, без масштабирования и без анимации размера. */
@Composable
internal fun sheetSurfaceMotion(slideDivisor: Int = motionTimings.sheetSlideDivisor): EnterExitMotion {
    val duration = rememberMotionDuration(motionTimings.sheet)
    val divisor = slideDivisor.coerceAtLeast(2)
    return EnterExitMotion(
        fadeIn(tween(duration, easing = FastOutSlowInEasing)) +
            slideInVertically(tween(duration, easing = FastOutSlowInEasing)) { it / divisor },
        fadeOut(tween(duration * 3 / 4, easing = FastOutSlowInEasing)) +
            slideOutVertically(tween(duration * 3 / 4, easing = FastOutSlowInEasing)) { it / (divisor * 2) },
    )
}

/** Второстепенный экран: короткий вертикальный сдвиг + fade; рут-вкладки остаются на tabMotion. */
@Composable
internal fun panelMotion(opening: Boolean): ContentTransform {
    val duration = rememberMotionDuration(motionTimings.secondaryScreen)
    val enter = fadeIn(tween(duration, easing = FastOutSlowInEasing)) +
        slideInVertically(tween(duration, easing = FastOutSlowInEasing)) {
            if (opening) it / motionTimings.sheetSlideDivisor else -it / (motionTimings.sheetSlideDivisor * 2)
        }
    val exit = fadeOut(tween(duration * 3 / 4, easing = FastOutSlowInEasing)) +
        slideOutVertically(tween(duration * 3 / 4, easing = FastOutSlowInEasing)) {
            if (opening) -it / (motionTimings.sheetSlideDivisor * 2) else it / motionTimings.sheetSlideDivisor
        }
    return ContentTransform(enter, exit, targetContentZIndex = if (opening) 1f else -1f, sizeTransform = null)
}

/**
 * Одноразовое появление элемента списка: alpha + сдвиг через graphicsLayer.
 * Layout-размер не трогаем, поэтому прокрутка LazyColumn не «прыгает».
 */
@Composable
private fun Modifier.enterOnce(key: Any?, durationMs: Int, offsetDp: Float): Modifier = key(key) {
    val duration = rememberMotionDuration(durationMs)
    val progress by animateFloatAsState(
        targetValue = 1f,
        animationSpec = tween(duration, easing = FastOutSlowInEasing),
        label = "enter-once",
    )
    val offsetPx = with(LocalDensity.current) { (offsetDp * (1f - progress)).dp.toPx() }
    graphicsLayer {
        alpha = progress
        translationY = offsetPx
    }
}

@Composable
internal fun Modifier.bubbleAppearOnce(key: Any?): Modifier =
    enterOnce(key, motionTimings.bubble, motionTimings.bubbleOffsetDp)

@Composable
internal fun Modifier.unreadDividerAppear(key: Any?): Modifier =
    enterOnce(key, motionTimings.unreadDivider, motionTimings.bubbleOffsetDp / 2f)

/**
 * Пульс индикатора записи. Бесконечная анимация существует только пока идёт запись;
 * при выключенных анимациях модификатор сразу возвращает исходный Modifier.
 */
@Composable
internal fun Modifier.recordingPulse(active: Boolean): Modifier {
    if (!active) return this
    val duration = rememberMotionDuration(motionTimings.recordingPulse)
    if (duration <= 0) return this
    val half = (duration / 2).coerceAtLeast(16)
    val infinite = rememberInfiniteTransition(label = "recording-pulse")
    val scale by infinite.animateFloat(
        initialValue = 0.86f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(half, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "recording-scale",
    )
    val alpha by infinite.animateFloat(
        initialValue = 0.7f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(half, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "recording-alpha",
    )
    return graphicsLayer {
        scaleX = scale
        scaleY = scale
        this.alpha = alpha
    }
}

/** Короткий сдвиг как во вкладках рут-версии ZDT-D, без анимации размеров. */
@Composable
internal fun tabMotion(direction: Int): ContentTransform {
    val fade = rememberMotionDuration(160)
    val slide = rememberMotionDuration(220)
    return ContentTransform(
        targetContentEnter = fadeIn(tween(fade)) + slideInHorizontally(tween(slide, easing = FastOutSlowInEasing)) { direction * it / 6 },
        initialContentExit = fadeOut(tween(fade)) + slideOutHorizontally(tween(slide, easing = FastOutSlowInEasing)) { -direction * it / 6 },
        sizeTransform = null,
    )
}

/** Длительности передаёт вызывающий: `transitionSpec` у AnimatedContent не является composable. */
internal fun dialogMotion(
    opening: Boolean, direction: Int,
    fadeInMs: Int, fadeOutMs: Int, slideMs: Int,
): ContentTransform {
    val enter = fadeIn(tween(fadeInMs)) +
        slideInHorizontally(tween(slideMs, easing = FastOutSlowInEasing)) { if (opening) direction * it / 5 else -direction * it / 12 }
    val exit = fadeOut(tween(fadeOutMs)) +
        slideOutHorizontally(tween(slideMs, easing = FastOutSlowInEasing)) { if (opening) -direction * it / 12 else direction * it / 5 }
    return ContentTransform(enter, exit, targetContentZIndex = if (opening) 1f else -1f, sizeTransform = null)
}

/** Длительности передаёт вызывающий по той же причине, что и в [dialogMotion]. */
internal fun controlMotion(fadeInMs: Int, scaleInMs: Int, fadeOutMs: Int, scaleOutMs: Int): ContentTransform = ContentTransform(
    targetContentEnter = fadeIn(tween(fadeInMs)) + scaleIn(tween(scaleInMs, easing = FastOutSlowInEasing), initialScale = 0.94f),
    initialContentExit = fadeOut(tween(fadeOutMs)) + scaleOut(tween(scaleOutMs), targetScale = 0.97f),
    sizeTransform = SizeTransform(clip = false) { _, _ -> tween(scaleInMs, easing = FastOutSlowInEasing) },
)

@Composable
internal fun composerPanelEnter() = fadeIn(tween(rememberMotionDuration(165))) +
    expandVertically(tween(rememberMotionDuration(215), easing = FastOutSlowInEasing), Alignment.Bottom)

@Composable
internal fun composerPanelExit() = fadeOut(tween(rememberMotionDuration(135))) +
    shrinkVertically(tween(rememberMotionDuration(195), easing = FastOutSlowInEasing), Alignment.Bottom)

// Уходящий слой ещё рисуется, но не должен обрабатывать жесты или получать фокус доступности.
internal fun Modifier.navigationInteraction(active: Boolean): Modifier = if (active) this else
    semantics { hideFromAccessibility() }.pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
        }
    }
