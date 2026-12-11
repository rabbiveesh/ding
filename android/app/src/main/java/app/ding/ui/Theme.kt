package app.ding.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.ding.R

/*
 * The kitchen-dial look: dark, one amber accent, huge monospace numbers, square-ish corners.
 * Fonts are bundled (not downloaded) so the ring screen looks right before the first unlock.
 */

private val Words = FontFamily(
    Font(R.font.space_grotesk_regular, FontWeight.Normal),
    Font(R.font.space_grotesk_medium, FontWeight.Medium),
    Font(R.font.space_grotesk_bold, FontWeight.Bold)
)

/** Numbers: countdowns, durations, times of day. Monospace so they don't jiggle as they tick. */
val Numbers = FontFamily(
    Font(R.font.jetbrains_mono_regular, FontWeight.Normal),
    Font(R.font.jetbrains_mono_semibold, FontWeight.SemiBold),
    Font(R.font.jetbrains_mono_bold, FontWeight.Bold)
)

private val Amber = Color(0xFFFFB020)
private val Ink = Color(0xFF111214)
private val Paper = Color(0xFFF2EFE8)
private val Muted = Color(0xFFB8B4AA)

private val colors = darkColorScheme(
    primary = Amber,
    onPrimary = Ink,
    primaryContainer = Color(0xFF3A2C10),
    onPrimaryContainer = Amber,
    secondary = Paper,
    onSecondary = Ink,
    secondaryContainer = Color(0xFF2A2B2F),
    onSecondaryContainer = Paper,
    tertiary = Color(0xFF7CC6FF),
    onTertiary = Ink,
    tertiaryContainer = Color(0xFF1D1E22),
    onTertiaryContainer = Paper,
    background = Ink,
    onBackground = Paper,
    surface = Ink,
    onSurface = Paper,
    surfaceVariant = Color(0xFF1D1E22),
    onSurfaceVariant = Muted,
    surfaceContainerLowest = Color(0xFF000000),
    surfaceContainerLow = Color(0xFF17181B),
    surfaceContainer = Color(0xFF1D1E22),
    surfaceContainerHigh = Color(0xFF232428),
    surfaceContainerHighest = Color(0xFF2A2B2F),
    outline = Color(0xFF4A4B50),
    outlineVariant = Color(0xFF2A2B2F),
    error = Color(0xFFFF8A7A),
    onError = Ink,
    errorContainer = Color(0xFF5C1D14),
    onErrorContainer = Color(0xFFFFDAD4)
)

private fun numbers(size: Int, weight: FontWeight = FontWeight.SemiBold) =
    TextStyle(fontFamily = Numbers, fontWeight = weight, fontSize = size.sp, lineHeight = (size * 1.05).sp)

private val type = Typography().let { base ->
    Typography(
        displayLarge = numbers(96, FontWeight.Bold),
        displayMedium = numbers(56, FontWeight.Bold),
        displaySmall = numbers(40),
        headlineLarge = base.headlineLarge.copy(fontFamily = Words, fontWeight = FontWeight.Bold),
        headlineMedium = base.headlineMedium.copy(fontFamily = Words, fontWeight = FontWeight.Bold),
        headlineSmall = base.headlineSmall.copy(fontFamily = Words, fontWeight = FontWeight.Bold),
        titleLarge = base.titleLarge.copy(fontFamily = Words, fontWeight = FontWeight.Bold),
        titleMedium = base.titleMedium.copy(fontFamily = Words, fontWeight = FontWeight.Medium),
        titleSmall = base.titleSmall.copy(fontFamily = Words, fontWeight = FontWeight.Medium),
        bodyLarge = base.bodyLarge.copy(fontFamily = Words),
        bodyMedium = base.bodyMedium.copy(fontFamily = Words),
        bodySmall = base.bodySmall.copy(fontFamily = Words),
        // Labels are the small capitals: tabs, set summaries, "10 MIN".
        labelLarge = base.labelLarge.copy(fontFamily = Numbers, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp),
        labelMedium = base.labelMedium.copy(fontFamily = Numbers, letterSpacing = 1.sp),
        labelSmall = base.labelSmall.copy(fontFamily = Numbers, letterSpacing = 1.sp)
    )
}

private val shapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(6.dp),
    medium = RoundedCornerShape(6.dp),
    large = RoundedCornerShape(8.dp),
    extraLarge = RoundedCornerShape(12.dp)
)

/** Ding's look, the same in light and dark mode: it is a dark look by design. */
@Composable
fun DingTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = colors, typography = type, shapes = shapes, content = content)
}

/** Each set's own colour, so sets are told apart at a glance; the same on every phone. */
private val setColors = listOf(
    Amber,
    Color(0xFF7CC6FF),
    Color(0xFFC3A6FF),
    Color(0xFF7FE0A8),
    Color(0xFFFF8FA3),
    Color(0xFFFFE26E)
)

/** The colour of the set with [setId]; things in no set are grey. */
fun setColor(setId: String?): Color =
    setId?.let { setColors[Math.floorMod(it.hashCode(), setColors.size)] } ?: Color(0xFF8A877F)
