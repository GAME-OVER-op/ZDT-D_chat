package com.zdtd.chat.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.zdtd.chat.core.AttachmentKind
import com.zdtd.chat.core.ChatMessage
import com.zdtd.chat.ui.theme.ZdtPalette
import kotlin.math.abs

internal data class ChatQuote(val author: String, val text: String)

internal val GroupAvatarGutter = 38.dp

internal fun ChatMessage.quote(author: String): ChatQuote = ChatQuote(author, when {
    deleted -> "Сообщение удалено"
    text.isNotBlank() -> text.take(160)
    else -> attachment?.let {
        when (it.kind) {
            AttachmentKind.IMAGE -> "Фото"
            AttachmentKind.VIDEO -> "Видео"
            AttachmentKind.FILE -> if (it.isChatVoice()) "Голосовое сообщение" else it.name.ifBlank { "Файл" }
        }
    } ?: "Сообщение"
})

@Composable
internal fun ChatQuoteBlock(quote: ChatQuote, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier.clip(MaterialTheme.shapes.extraSmall)
            .background(ZdtPalette.QuoteBackground)
            .drawBehind {
                val bar = 3.dp.toPx().coerceAtMost(size.width)
                val x = if (layoutDirection == LayoutDirection.Ltr) 0f else size.width - bar
                drawRect(colors.primary, Offset(x, 0f), Size(bar, size.height))
            }
            .then(if (onClick == null) Modifier else Modifier.clickable(onClickLabel = "Перейти к сообщению", onClick = onClick))
            .padding(start = 10.dp, end = 8.dp, top = 3.dp, bottom = 3.dp),
    ) {
        Text(quote.author, style = MaterialTheme.typography.labelMedium, color = ZdtPalette.QuoteAuthor,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(quote.text, style = MaterialTheme.typography.bodySmall, color = colors.onSurface,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun ReplySwipeBubble(
    id: String,
    outgoing: Boolean,
    width: Dp,
    modifier: Modifier,
    onReply: (() -> Unit)?,
    reserveAvatar: Boolean = false,
    avatar: (@Composable () -> Unit)? = null,
    content: @Composable (Modifier) -> Unit,
) {
    val direction = (if (outgoing) -1f else 1f) * (if (LocalLayoutDirection.current == LayoutDirection.Ltr) 1f else -1f)
    val replyAction by rememberUpdatedState(onReply)
    var dragOffset by remember { mutableFloatStateOf(0f) }
    val offset = animateFloatAsState(dragOffset, if (dragOffset == 0f) tween(150) else snap(), label = "reply-swipe")
    val isOffset by remember(offset) { derivedStateOf { offset.value != 0f } }
    Box(modifier.fillMaxWidth(), contentAlignment = if (outgoing) Alignment.BottomEnd else Alignment.BottomStart) {
        // Область профиля привязана к низу ряда. Она не задаёт высоту короткому сообщению.
        if (avatar != null) Box(Modifier.matchParentSize(), contentAlignment = Alignment.BottomStart) { avatar() }
        if (isOffset) Icon(
            Icons.AutoMirrored.Filled.Reply, null,
            Modifier.padding(horizontal = 12.dp).size(22.dp).graphicsLayer { alpha = (abs(offset.value) / 48.dp.toPx()).coerceIn(0f, 1f) },
            tint = MaterialTheme.colorScheme.primary,
        )
        // Приёмник жестов остаётся неподвижным, пока пузырь двигается под пальцем.
        // Отступ относится к группе целиком, даже когда аватар есть лишь у последнего сообщения.
        Box(Modifier.padding(start = if (reserveAvatar) GroupAvatarGutter else 0.dp).widthIn(max = width).testTag("chat-message-$id")
            .then(if (onReply == null) Modifier else Modifier.swipeToReply(direction, { dragOffset = it }) { replyAction?.invoke() })) {
            content(Modifier.graphicsLayer { translationX = offset.value })
        }
    }
}

private fun Modifier.swipeToReply(
    direction: Float,
    onDrag: (Float) -> Unit,
    onReply: () -> Unit,
): Modifier = pointerInput(direction) {
    val trigger = 48.dp.toPx()
    val limit = 62.dp.toPx()
    val slop = viewConfiguration.touchSlop
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        var locked = false
        try {
            while (true) {
                val event = awaitPointerEvent()
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if (change.isConsumed || event.changes.size > 1) break
                val dx = (change.position.x - down.position.x) * direction
                val dy = abs(change.position.y - down.position.y)
                if (!change.pressed) {
                    if (locked) {
                        change.consume()
                        if (dx >= trigger) onReply()
                    }
                    break
                }
                if (!locked) {
                    if ((dy >= slop && dy >= abs(dx)) || (dx <= -slop && -dx >= dy)) break
                    if (dx < slop || dx <= dy) continue
                    locked = true
                }
                change.consume()
                onDrag(dx.coerceIn(0f, limit) * direction)
            }
        } finally {
            if (locked) onDrag(0f)
        }
    }
}
