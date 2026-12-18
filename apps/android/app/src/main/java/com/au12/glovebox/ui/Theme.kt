package com.au12.glovebox.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.au12.glovebox.R
import com.au12.glovebox.data.DueStatus

/**
 * Glovebox's look, the same as the web pages (wwwroot/css/glovebox.css): the instrument cluster. Monochrome
 * chrome, colour kept for the telltales (overdue red, urgent orange, due soon amber, fine green, heads-up
 * blue), and Barlow, the road-sign typeface, throughout.
 */
@Immutable
data class GbColors(
    val dark: Boolean,
    val bg: Color, val surface: Color, val raised: Color, val sunken: Color,
    val line: Color, val lineStrong: Color,
    val text: Color, val text2: Color, val text3: Color,
    val ink: Color, val onInk: Color,
    val red: Color, val redText: Color, val redSoft: Color,
    val orange: Color, val orangeText: Color, val orangeSoft: Color,
    val amber: Color, val amberText: Color, val amberSoft: Color,
    val green: Color, val greenText: Color, val greenSoft: Color,
    val blue: Color, val blueText: Color, val blueSoft: Color,
    val drumEdge: Color, val drumFace: Color, val drumText: Color, val drumWell: Color, val drumWellLine: Color,
)

private val LightGb = GbColors(
    dark = false,
    bg = Color(0xFFF1F3F6), surface = Color(0xFFFFFFFF), raised = Color(0xFFFFFFFF), sunken = Color(0xFFE9EDF2),
    line = Color(0xFFDCE2EA), lineStrong = Color(0xFFC3CDD9),
    text = Color(0xFF121A24), text2 = Color(0xFF4A5869), text3 = Color(0xFF7B8899),
    ink = Color(0xFF121A24), onInk = Color(0xFFFFFFFF),
    red = Color(0xFFE5483B), redText = Color(0xFFC0352A), redSoft = Color(0x1CE5483B),
    orange = Color(0xFFF08A24), orangeText = Color(0xFFB45A08), orangeSoft = Color(0x21F08A24),
    amber = Color(0xFFF2BE2C), amberText = Color(0xFF8E6A00), amberSoft = Color(0x2EF2BE2C),
    green = Color(0xFF22A565), greenText = Color(0xFF157A49), greenSoft = Color(0x1C22A565),
    blue = Color(0xFF2F7FE0), blueText = Color(0xFF1E64BA), blueSoft = Color(0x1C2F7FE0),
    drumEdge = Color(0xFF2A3646), drumFace = Color(0xFF121A24), drumText = Color(0xFFF4F7FB),
    drumWell = Color(0xFFE9EDF2), drumWellLine = Color(0xFFDCE2EA),
)

private val DarkGb = GbColors(
    dark = true,
    bg = Color(0xFF0F1620), surface = Color(0xFF151E29), raised = Color(0xFF1B2533), sunken = Color(0xFF0C121A),
    line = Color(0xFF243142), lineStrong = Color(0xFF33445A),
    text = Color(0xFFE8EDF3), text2 = Color(0xFFA2AFBF), text3 = Color(0xFF6F7D90),
    ink = Color(0xFFE8EDF3), onInk = Color(0xFF0F1620),
    red = Color(0xFFFF6457), redText = Color(0xFFFF8278), redSoft = Color(0x24FF6457),
    orange = Color(0xFFFF9A42), orangeText = Color(0xFFFFAA62), orangeSoft = Color(0x24FF9A42),
    amber = Color(0xFFF4C542), amberText = Color(0xFFF6CF5E), amberSoft = Color(0x24F4C542),
    green = Color(0xFF4CCF89), greenText = Color(0xFF63D99A), greenSoft = Color(0x1F4CCF89),
    blue = Color(0xFF5AAEFF), blueText = Color(0xFF7DBFFF), blueSoft = Color(0x215AAEFF),
    drumEdge = Color(0xFF2C3A4C), drumFace = Color(0xFF0B1118), drumText = Color(0xFFF1F5FA),
    drumWell = Color(0xFF070B10), drumWellLine = Color(0xFF1E2937),
)

val LocalGb = staticCompositionLocalOf { LightGb }

/** The Glovebox palette: `gb.red`, `gb.line`, … */
val gb: GbColors
    @Composable @ReadOnlyComposable get() = LocalGb.current

private fun scheme(c: GbColors) = if (c.dark) darkColorScheme(
    primary = c.ink, onPrimary = c.onInk,
    primaryContainer = c.raised, onPrimaryContainer = c.text,
    secondary = c.text2, onSecondary = c.bg,
    secondaryContainer = c.raised, onSecondaryContainer = c.text,
    tertiary = c.blue, onTertiary = c.bg,
    tertiaryContainer = Color(0xFF33290A), onTertiaryContainer = c.amberText,
    error = c.red, onError = c.bg, errorContainer = Color(0xFF3A1512), onErrorContainer = c.redText,
    background = c.bg, onBackground = c.text,
    surface = c.bg, onSurface = c.text,
    surfaceVariant = c.raised, onSurfaceVariant = c.text2,
    outline = c.lineStrong, outlineVariant = c.line,
    surfaceContainerLowest = c.sunken, surfaceContainerLow = c.surface, surfaceContainer = c.surface,
    surfaceContainerHigh = c.raised, surfaceContainerHighest = c.raised,
    surfaceBright = c.raised, surfaceDim = c.sunken, surfaceTint = Color.Transparent,
    inverseSurface = c.text, inverseOnSurface = c.bg, inversePrimary = c.onInk, scrim = Color(0xFF04080C),
) else lightColorScheme(
    primary = c.ink, onPrimary = c.onInk,
    primaryContainer = c.sunken, onPrimaryContainer = c.text,
    secondary = c.text2, onSecondary = Color.White,
    secondaryContainer = c.sunken, onSecondaryContainer = c.text,
    tertiary = c.blue, onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFCEFD2), onTertiaryContainer = Color(0xFF5E4600),
    error = c.red, onError = Color.White, errorContainer = Color(0xFFFBE3E0), onErrorContainer = Color(0xFF8C1F17),
    background = c.bg, onBackground = c.text,
    surface = c.bg, onSurface = c.text,
    surfaceVariant = c.sunken, onSurfaceVariant = c.text2,
    outline = c.lineStrong, outlineVariant = c.line,
    surfaceContainerLowest = c.surface, surfaceContainerLow = c.surface, surfaceContainer = c.surface,
    surfaceContainerHigh = c.surface, surfaceContainerHighest = c.sunken,
    surfaceBright = c.surface, surfaceDim = c.sunken, surfaceTint = Color.Transparent,
    inverseSurface = c.text, inverseOnSurface = c.bg, inversePrimary = c.onInk, scrim = Color(0xFF0C121A),
)

/** Barlow for reading, Barlow Semi Condensed for titles, Barlow Condensed for the odometer drums. */
val Barlow = FontFamily(
    Font(R.font.barlow_regular, FontWeight.Normal),
    Font(R.font.barlow_italic, FontWeight.Normal, FontStyle.Italic),
    Font(R.font.barlow_medium, FontWeight.Medium),
    Font(R.font.barlow_semibold, FontWeight.SemiBold),
    Font(R.font.barlow_bold, FontWeight.Bold),
)
val BarlowDisplay = FontFamily(
    Font(R.font.barlow_semicondensed_semibold, FontWeight.SemiBold),
    Font(R.font.barlow_semicondensed_bold, FontWeight.Bold),
)
val BarlowDrum = FontFamily(Font(R.font.barlow_condensed_semibold, FontWeight.SemiBold))

private val AppTypography = Typography().let { base ->
    fun body(size: Int, line: Int, weight: FontWeight = FontWeight.Normal) =
        TextStyle(fontFamily = Barlow, fontSize = size.sp, lineHeight = line.sp, fontWeight = weight)
    fun display(size: Int, line: Int, weight: FontWeight = FontWeight.Bold) =
        TextStyle(fontFamily = BarlowDisplay, fontSize = size.sp, lineHeight = line.sp, fontWeight = weight)
    base.copy(
        displayLarge = display(44, 48), displayMedium = display(38, 42), displaySmall = display(32, 36),
        headlineLarge = display(30, 34), headlineMedium = display(26, 30), headlineSmall = display(23, 27),
        titleLarge = display(22, 26), titleMedium = body(17, 22, FontWeight.SemiBold), titleSmall = body(15, 20, FontWeight.SemiBold),
        bodyLarge = body(17, 24), bodyMedium = body(15, 21), bodySmall = body(13, 18),
        labelLarge = body(15, 20, FontWeight.SemiBold), labelMedium = body(13, 16, FontWeight.SemiBold), labelSmall = body(12, 15, FontWeight.SemiBold),
    )
}

private val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(22.dp),
)

/** The plain figures of the Drive tab's reading; the drums are in Odometer.kt. */
val OdometerStyle = TextStyle(
    fontFamily = BarlowDisplay, fontSize = 56.sp, lineHeight = 60.sp, fontWeight = FontWeight.Bold,
    fontFeatureSettings = "tnum", letterSpacing = (-1).sp,
)

@Composable
fun GloveboxTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val colors = if (dark) DarkGb else LightGb
    CompositionLocalProvider(LocalGb provides colors) {
        MaterialTheme(colorScheme = scheme(colors), typography = AppTypography, shapes = AppShapes, content = content)
    }
}

enum class Tone { GOOD, BUSY, BAD, IDLE }

@Composable
@ReadOnlyComposable
fun toneColor(tone: Tone): Color = when (tone) {
    Tone.GOOD -> gb.green
    Tone.BUSY -> gb.amber
    Tone.BAD -> gb.red
    Tone.IDLE -> gb.text3
}

/** A telltale's three colours: the lamp, readable text in that colour, and a soft wash behind it. */
data class StatusColors(val fill: Color, val text: Color, val soft: Color)

@Composable
@ReadOnlyComposable
fun statusColors(status: DueStatus): StatusColors = gb.let { c ->
    when (status) {
        DueStatus.OVERDUE -> StatusColors(c.red, c.redText, c.redSoft)
        DueStatus.URGENT -> StatusColors(c.orange, c.orangeText, c.orangeSoft)
        DueStatus.SOON -> StatusColors(c.amber, c.amberText, c.amberSoft)
        DueStatus.INFO -> StatusColors(c.blue, c.blueText, c.blueSoft)
        DueStatus.OK -> StatusColors(c.green, c.greenText, c.greenSoft)
    }
}
