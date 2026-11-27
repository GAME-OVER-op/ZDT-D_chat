package com.zdtd.chat.ui

import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics

/** Короткий сдвиг как во вкладках рут-версии ZDT-D, без анимации размеров. */
internal fun tabMotion(direction: Int): ContentTransform = ContentTransform(
    targetContentEnter = fadeIn(tween(160)) + slideInHorizontally(tween(220, easing = FastOutSlowInEasing)) { direction * it / 6 },
    initialContentExit = fadeOut(tween(160)) + slideOutHorizontally(tween(220, easing = FastOutSlowInEasing)) { -direction * it / 6 },
    sizeTransform = null,
)

internal fun dialogMotion(opening: Boolean, direction: Int): ContentTransform {
    val enter = fadeIn(tween(if (opening) 180 else 155)) +
        slideInHorizontally(tween(260, easing = FastOutSlowInEasing)) { if (opening) direction * it / 5 else -direction * it / 12 }
    val exit = fadeOut(tween(if (opening) 160 else 175)) +
        slideOutHorizontally(tween(260, easing = FastOutSlowInEasing)) { if (opening) -direction * it / 12 else direction * it / 5 }
    return ContentTransform(enter, exit, targetContentZIndex = if (opening) 1f else -1f, sizeTransform = null)
}

// Уходящий слой ещё рисуется, но не должен обрабатывать жесты или получать фокус доступности.
internal fun Modifier.navigationInteraction(active: Boolean): Modifier = if (active) this else
    semantics { hideFromAccessibility() }.pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
        }
    }
