package com.zdtd.chat.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp

/** Фон напоминает точечную бумагу: без картинок и контуров, похожих на сообщение или статус доставки. */
@Composable
internal fun Modifier.conversationBackdrop(): Modifier {
    val colors = MaterialTheme.colorScheme
    return drawWithCache {
        val step = 32.dp.toPx()
        val radius = 0.85.dp.toPx()
        val dots = Path()
        var y = step / 2
        var row = 0
        while (y < size.height) {
            var x = if (row % 2 == 0) step / 2 else step
            while (x < size.width) {
                dots.addOval(Rect(Offset(x, y), radius))
                x += step
            }
            row++
            y += step
        }
        onDrawBehind {
            drawRect(colors.background)
            drawPath(dots, colors.onSurface.copy(alpha = 0.09f))
        }
    }
}

/** Статичная сетка и дорожки в духе рут-экрана ZDT-D, без покадрового пересчёта геометрии. */
@Composable
internal fun Modifier.circuitBackdrop(emphasis: Boolean = false): Modifier {
    val colors = MaterialTheme.colorScheme
    val accent = if (emphasis) colors.primary else colors.secondary
    return drawWithCache {
        val spacing = 26.dp.toPx()
        val grid = Path().apply {
            var x = spacing / 2f
            while (x < size.width) {
                moveTo(x, 0f)
                lineTo(x, size.height)
                x += spacing
            }
            var y = spacing / 2f
            while (y < size.height) {
                moveTo(0f, y)
                lineTo(size.width, y)
                y += spacing
            }
        }
        val trace = Path().apply {
            val a = size.height * 0.25f
            moveTo(0f, a)
            lineTo(size.width * 0.12f, a)
            lineTo(size.width * 0.18f, a + spacing)
            lineTo(size.width * 0.27f, a + spacing)
            val b = size.height * 0.78f
            moveTo(size.width, b)
            lineTo(size.width * 0.87f, b)
            lineTo(size.width * 0.80f, b - spacing)
            lineTo(size.width * 0.72f, b - spacing)
        }
        val glow = Brush.radialGradient(
            listOf(accent.copy(alpha = if (emphasis) 0.13f else 0.045f), Color.Transparent),
            center = Offset(size.width * 0.12f, 0f), radius = size.maxDimension.coerceAtLeast(1f) * 0.83f,
        )
        val line = Stroke(0.75.dp.toPx())
        val gridColor = colors.onSurface.copy(alpha = if (emphasis) 0.045f else 0.032f)
        val traceColor = accent.copy(alpha = if (emphasis) 0.15f else 0.075f)
        onDrawBehind {
            drawRect(glow)
            drawPath(grid, gridColor, style = line)
            drawPath(trace, traceColor, style = line)
        }
    }
}
