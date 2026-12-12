package app.ding.ui

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.LineHeightStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Text keeps clear of the edges of what holds it: the rules in `Theme.kt`. */
class ThemeTest {
    private fun roles(t: Typography): List<Pair<String, TextStyle>> = listOf(
        "displayLarge" to t.displayLarge, "displayMedium" to t.displayMedium, "displaySmall" to t.displaySmall,
        "headlineLarge" to t.headlineLarge, "headlineMedium" to t.headlineMedium, "headlineSmall" to t.headlineSmall,
        "titleLarge" to t.titleLarge, "titleMedium" to t.titleMedium, "titleSmall" to t.titleSmall,
        "bodyLarge" to t.bodyLarge, "bodyMedium" to t.bodyMedium, "bodySmall" to t.bodySmall,
        "labelLarge" to t.labelLarge, "labelMedium" to t.labelMedium, "labelSmall" to t.labelSmall
    )

    @Test
    fun materials_own_components_get_text_at_the_sizes_they_were_drawn_for() {
        roles(Typography()).zip(roles(dingTypography)).forEach { (material, ding) ->
            assertEquals("${material.first} size", material.second.fontSize, ding.second.fontSize)
            assertEquals("${material.first} line height", material.second.lineHeight, ding.second.lineHeight)
        }
    }

    @Test
    fun big_numbers_have_room_above_and_below_their_tallest_glyphs() {
        BigNumbers.all.forEach { style ->
            assertTrue("line height ${style.lineHeight}", style.lineHeight.isEm && style.lineHeight.value >= 1.2f)
            assertEquals(LineHeightStyle.Trim.None, style.lineHeightStyle?.trim)
        }
    }
}
