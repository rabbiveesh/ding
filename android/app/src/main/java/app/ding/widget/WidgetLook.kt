package app.ding.widget

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceModifier
import androidx.glance.action.Action
import androidx.glance.action.clickable
import androidx.glance.appwidget.cornerRadius
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.fillMaxHeight
import androidx.glance.layout.padding
import androidx.glance.layout.width
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.text.FontFamily
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider

/*
 * The widgets' kitchen-dial look, as in the app: a dark card, one amber accent, big
 * monospace numbers, square-ish corners, and each set in its own colour. Fixed colours,
 * not the wallpaper's, so the widgets look like Ding.
 */

val Card = Color(0xFF111214)
val Amber = Color(0xFFFFB020)
val Paper = Color(0xFFF2EFE8)
val Muted = Color(0xFFB8B4AA)
val KeyFace = Color(0xFF2A2B2F)

val Corner = 6.dp

/** The width of every action key on a strip (Pause, +1, Stop, Dismiss), so they read as one row of equals. */
val ActionWidth = 68.dp

fun text(color: Color, size: TextUnit = 13.sp, bold: Boolean = false, mono: Boolean = false) = TextStyle(
    color = ColorProvider(color),
    fontSize = size,
    fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal,
    fontFamily = if (mono) FontFamily.Monospace else null
)

/** The widget's card: dark, square-ish corners. */
fun GlanceModifier.card() = background(Card).cornerRadius(Corner)

/** An action key on a strip: always [ActionWidth] wide, whatever its label. */
@Composable
fun ActionKey(label: String, onClick: Action, face: Color = KeyFace, ink: Color = Paper, description: String? = null) =
    Key(label, onClick, GlanceModifier.width(ActionWidth), face = face, ink = ink, description = description)

/**
 * A key: a flat, square-ish button with [label] (big if [number]) and [caption] under it.
 * [filled] keys are amber with dark text, for the one obvious thing to do.
 */
@Composable
fun Key(
    label: String,
    onClick: Action,
    modifier: GlanceModifier = GlanceModifier,
    caption: String? = null,
    number: Boolean = false,
    filled: Boolean = false,
    face: Color = if (filled) Amber else KeyFace,
    ink: Color = if (filled) Card else Paper,
    description: String? = null
) {
    Box(
        modifier
            .fillMaxHeight()
            .background(face)
            .cornerRadius(Corner)
            .clickable(onClick)
            .padding(horizontal = 6.dp, vertical = 4.dp)
            .then(description?.let { d -> GlanceModifier.semantics { contentDescription = d } } ?: GlanceModifier),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                label,
                style = text(ink, if (number) 22.sp else 14.sp, bold = true, mono = number),
                maxLines = 1
            )
            caption?.let { Text(it, style = text(if (filled) Card else Muted, 11.sp), maxLines = 1) }
        }
    }
}
