package com.zdtd.chat.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.zdtd.chat.core.ChatRole
import com.zdtd.chat.service.ChatThemeMode

private val LocalChatDark = staticCompositionLocalOf { true }

/** Семантические цвета для существующих экранов; основа — тональные поверхности ZDT-D. */
object ZdtPalette {
    val BrandRed @Composable get() = MaterialTheme.colorScheme.primary
    val BrandRedDeep = Color(0xFFC11623)
    val BrandBlue @Composable get() = MaterialTheme.colorScheme.secondary
    val BrandYellow @Composable get() = MaterialTheme.colorScheme.tertiary
    val Teal @Composable get() = semanticTokens(LocalChatDark.current).teal
    val Green @Composable get() = semanticTokens(LocalChatDark.current).green

    val Background @Composable get() = MaterialTheme.colorScheme.background
    val DeepBackground @Composable get() = MaterialTheme.colorScheme.surfaceContainerLowest
    val Surface @Composable get() = MaterialTheme.colorScheme.surface
    val SurfaceAlt @Composable get() = MaterialTheme.colorScheme.surfaceContainerHigh
    val Border @Composable get() = MaterialTheme.colorScheme.outlineVariant
    val Divider @Composable get() = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
    val NavBackground @Composable get() = MaterialTheme.colorScheme.surfaceContainer
    val NavBorder @Composable get() = Divider

    val TextPrimary @Composable get() = MaterialTheme.colorScheme.onSurface
    val TextSecondary @Composable get() = MaterialTheme.colorScheme.onSurfaceVariant
    val TextMuted @Composable get() = semanticTokens(LocalChatDark.current).muted

    /** Входящие пузырьки: непрозрачный фон, контрастный текст и видимая обводка. */
    val IncomingBubble @Composable get() = incomingBubbleTokens(LocalChatDark.current).background
    val IncomingBubbleText @Composable get() = incomingBubbleTokens(LocalChatDark.current).text
    val IncomingBubbleBorder @Composable get() = incomingBubbleTokens(LocalChatDark.current).border
    val QuoteBackground @Composable get() = incomingBubbleTokens(LocalChatDark.current).quoteBackground
    val QuoteAuthor @Composable get() = MaterialTheme.colorScheme.primary
}

/** Семантические акценты и приглушённый текст; токены чистые, чтобы проверить контраст JVM-тестом. */
internal data class SemanticTokens(
    val green: Color,
    val teal: Color,
    val muted: Color,
)

internal fun semanticTokens(dark: Boolean): SemanticTokens = if (dark) SemanticTokens(
    green = Color(0xFF77DD9C),
    teal = Color(0xFF5EDBC8),
    muted = Color(0xFFA0A6B0),
) else SemanticTokens(
    green = Color(0xFF17683A),
    teal = Color(0xFF006A60),
    muted = Color(0xFF555C66),
)

internal data class IncomingBubbleTokens(
    val background: Color,
    val text: Color,
    val border: Color,
    val quoteBackground: Color,
)

/** Токены вынесены из темы, чтобы контраст можно было проверить без Compose-дерева. */
internal fun incomingBubbleTokens(dark: Boolean): IncomingBubbleTokens = if (dark) IncomingBubbleTokens(
    background = Color(0xFF25313D),
    text = Color(0xFFF1F5F9),
    border = Color(0xFF435364),
    quoteBackground = Color(0xFF303F4D),
) else IncomingBubbleTokens(
    background = Color(0xFFFFFFFF),
    text = Color(0xFF182330),
    border = Color(0xFFCAD5DD),
    quoteBackground = Color(0xFFEBF1F5),
)

@Composable
fun ChatRole.color(): Color = when (this) {
    ChatRole.PEER -> ZdtPalette.BrandBlue
    ChatRole.NODE -> ZdtPalette.BrandYellow
    ChatRole.ADMIN -> ZdtPalette.BrandRed
}

/** Моноширинный стиль для crypto_id и ключей. */
val MonoStyle: TextStyle = TextStyle(fontFamily = FontFamily.Monospace)

private val DarkChatColors = darkColorScheme(
    primary = Color(0xFFFF6471),
    onPrimary = Color(0xFF2A0407),
    primaryContainer = Color(0xFF4B2630),
    onPrimaryContainer = Color(0xFFFFE6EA),
    secondary = Color(0xFF71BCFF),
    onSecondary = Color(0xFF00253D),
    secondaryContainer = Color(0xFF124A73),
    onSecondaryContainer = Color(0xFFCDE7FF),
    tertiary = Color(0xFFFFD12A),
    onTertiary = Color(0xFF3A2E00),
    tertiaryContainer = Color(0xFF5E4A00),
    onTertiaryContainer = Color(0xFFFFE9A6),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF511219),
    onErrorContainer = Color(0xFFFFDAD6),
    background = Color(0xFF10171E),
    onBackground = Color(0xFFE8EEF3),
    surface = Color(0xFF19222B),
    onSurface = Color(0xFFE8EEF3),
    surfaceVariant = Color(0xFF344350),
    onSurfaceVariant = Color(0xFFB6C4D0),
    surfaceContainerLowest = Color(0xFF0D141B),
    surfaceContainerLow = Color(0xFF151E27),
    surfaceContainer = Color(0xFF1D2934),
    surfaceContainerHigh = Color(0xFF283540),
    surfaceContainerHighest = Color(0xFF32414E),
    outline = Color(0xFF8C9199),
    outlineVariant = Color(0xFF42474E),
    scrim = Color(0xFF000000),
)

private val LightChatColors = lightColorScheme(
    primary = Color(0xFFC11623), onPrimary = Color.White,
    primaryContainer = Color(0xFFFFE5E8), onPrimaryContainer = Color(0xFF49222A),
    secondary = Color(0xFF0966AE), onSecondary = Color.White,
    secondaryContainer = Color(0xFFCDE7FF), onSecondaryContainer = Color(0xFF001D32),
    tertiary = Color(0xFF735B00), onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFE08B), onTertiaryContainer = Color(0xFF241A00),
    error = Color(0xFFBA1A1A), onError = Color.White,
    errorContainer = Color(0xFFFFDAD6), onErrorContainer = Color(0xFF410002),
    background = Color(0xFFF0F4F7), onBackground = Color(0xFF182330),
    surface = Color.White, onSurface = Color(0xFF182330),
    surfaceVariant = Color(0xFFDEE7ED), onSurfaceVariant = Color(0xFF4D5C69),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFF4F7F9),
    surfaceContainer = Color(0xFFEDF2F5),
    surfaceContainerHigh = Color(0xFFE6EDF1),
    surfaceContainerHighest = Color(0xFFDEE6EC),
    outline = Color(0xFF72777F), outlineVariant = Color(0xFFC2C7CF),
)

/** Скругления Material 3, единые для карточек, чипов и полей. */
private val ChatShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(26.dp),
)

// Имена и заголовки плотнее, чем текст переписки. Единицы sp сохраняют масштаб шрифта Android.
private val ChatTypography = Typography().let { base ->
    base.copy(
        titleLarge = base.titleLarge.copy(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold),
        titleMedium = base.titleMedium.copy(fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
        bodyLarge = base.bodyLarge.copy(fontSize = 16.sp, lineHeight = 22.sp, letterSpacing = 0.sp),
        bodyMedium = base.bodyMedium.copy(fontSize = 14.sp, lineHeight = 20.sp, letterSpacing = 0.sp),
        labelMedium = base.labelMedium.copy(letterSpacing = 0.1.sp),
        labelSmall = base.labelSmall.copy(letterSpacing = 0.15.sp),
    )
}

@Composable
internal fun ZDTChatTheme(mode: ChatThemeMode, content: @Composable () -> Unit) {
    val dark = when (mode) {
        ChatThemeMode.SYSTEM -> isSystemInDarkTheme()
        ChatThemeMode.LIGHT -> false
        ChatThemeMode.DARK -> true
    }
    ZDTChatTheme(dark = dark, content = content)
}

@Composable
fun ZDTChatTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalChatDark provides dark) {
        MaterialTheme(colorScheme = if (dark) DarkChatColors else LightChatColors, shapes = ChatShapes,
            typography = ChatTypography, content = content)
    }
}
