package com.dashwise.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Day/night switch. Snapshot state, so every composable that reads a [Palette] colour
 * recomposes when night mode changes.
 */
object NightState {
    var isNight by mutableStateOf(false)
}

/** One set of colours. */
private class Colors(
    val background: Color, val surface: Color, val card: Color, val cardHigh: Color, val outline: Color,
    val text: Color, val textDim: Color, val textFaint: Color, val accent: Color, val onAccent: Color,
    val ok: Color, val warn: Color, val alarm: Color, val guess: Color,
)

private val DayColors = Colors(
    background = Color(0xFF0B0F14), surface = Color(0xFF111821), card = Color(0xFF161F2A),
    cardHigh = Color(0xFF1D2835), outline = Color(0xFF2A3747), text = Color(0xFFE8EEF5),
    textDim = Color(0xFF8D9BAD), textFaint = Color(0xFF5B6878), accent = Color(0xFF3CC8FF),
    onAccent = Color(0xFF00151F), ok = Color(0xFF34D399), warn = Color(0xFFFF9F43),
    alarm = Color(0xFFFF5A5F), guess = Color(0xFFFFC857),
)

/** Night: pure black, warm amber accent, dimmer text – less glare in a dark cabin. */
private val NightColors = Colors(
    background = Color(0xFF000000), surface = Color(0xFF050608), card = Color(0xFF0A0C0F),
    cardHigh = Color(0xFF101317), outline = Color(0xFF1B1F25), text = Color(0xFFD8C7AE),
    textDim = Color(0xFF8C7C67), textFaint = Color(0xFF574C3F), accent = Color(0xFFFF9A3C),
    onAccent = Color(0xFF1A0B00), ok = Color(0xFF5FAE6C), warn = Color(0xFFFFB04A),
    alarm = Color(0xFFFF4A4A), guess = Color(0xFFE8B850),
)

/** Design tokens shared by every screen; switch with [NightState]. */
object Palette {
    private val c: Colors get() = if (NightState.isNight) NightColors else DayColors
    val Background: Color get() = c.background
    val Surface: Color get() = c.surface
    val Card: Color get() = c.card
    val CardHigh: Color get() = c.cardHigh
    val Outline: Color get() = c.outline
    val Text: Color get() = c.text
    val TextDim: Color get() = c.textDim
    val TextFaint: Color get() = c.textFaint

    /** The one strong accent colour. */
    val Accent: Color get() = c.accent
    val OnAccent: Color get() = c.onAccent

    val Ok: Color get() = c.ok
    val Warn: Color get() = c.warn
    val Alarm: Color get() = c.alarm
    val Guess: Color get() = c.guess
}

object Dimens {
    val CardRadius = 24.dp
    val SmallRadius = 14.dp
    val Gap = 16.dp
    val GapSmall = 8.dp
    val Touch = 56.dp
    val ScreenPadding = 20.dp
}

/** green → orange → red for severity 0 … 0.5 … 1. */
fun severityColor(severity: Float): Color =
    if (severity <= 0.5f) lerp(Palette.Ok, Palette.Warn, severity / 0.5f)
    else lerp(Palette.Warn, Palette.Alarm, (severity - 0.5f) / 0.5f)

/** Material colour scheme built from the current [Palette] (day or night). */
private fun scheme() = darkColorScheme(
    primary = Palette.Accent,
    onPrimary = Palette.OnAccent,
    primaryContainer = Color(0xFF0E3A4D),
    onPrimaryContainer = Palette.Accent,
    secondary = Palette.Accent,
    onSecondary = Palette.OnAccent,
    secondaryContainer = Color(0xFF14324A),
    onSecondaryContainer = Palette.Text,
    background = Palette.Background,
    onBackground = Palette.Text,
    surface = Palette.Surface,
    onSurface = Palette.Text,
    surfaceVariant = Palette.Card,
    onSurfaceVariant = Palette.TextDim,
    surfaceContainerLowest = Palette.Background,
    surfaceContainerLow = Palette.Surface,
    surfaceContainer = Palette.Card,
    surfaceContainerHigh = Palette.CardHigh,
    surfaceContainerHighest = Color(0xFF243142),
    outline = Palette.Outline,
    outlineVariant = Color(0xFF223040),
    error = Palette.Alarm,
    onError = Color.Black,
)

private val Type = Typography(
    displayLarge = TextStyle(fontSize = 64.sp, fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum", letterSpacing = (-1).sp),
    displayMedium = TextStyle(fontSize = 48.sp, fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum", letterSpacing = (-0.5).sp),
    displaySmall = TextStyle(fontSize = 36.sp, fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum"),
    headlineMedium = TextStyle(fontSize = 28.sp, fontWeight = FontWeight.SemiBold),
    headlineSmall = TextStyle(fontSize = 24.sp, fontWeight = FontWeight.SemiBold),
    titleLarge = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.SemiBold),
    titleMedium = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.SemiBold),
    titleSmall = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.2.sp),
    bodyLarge = TextStyle(fontSize = 17.sp, lineHeight = 24.sp),
    bodyMedium = TextStyle(fontSize = 15.sp, lineHeight = 21.sp),
    bodySmall = TextStyle(fontSize = 13.sp, lineHeight = 18.sp),
    labelLarge = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.3.sp),
    labelMedium = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.5.sp),
    labelSmall = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.6.sp),
)

private val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(Dimens.CardRadius),
    extraLarge = RoundedCornerShape(28.dp),
)

@Composable
fun DashWiseTheme(content: @Composable () -> Unit) {
    val night = NightState.isNight
    val colors = remember(night) { scheme() }
    MaterialTheme(colorScheme = colors, typography = Type, shapes = AppShapes, content = content)
}
