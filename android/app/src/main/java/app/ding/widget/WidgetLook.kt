package app.ding.widget

import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceModifier
import androidx.glance.LocalContext
import androidx.glance.action.Action
import androidx.glance.action.clickable
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.cornerRadius
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.fillMaxHeight
import androidx.glance.layout.fillMaxSize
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

/**
 * How the launcher rounds a widget, and where things inside sit so its curve never cuts them:
 * the card's corners are [outer], content is inset by [inset], and keys take [inner], the
 * curve that runs parallel to the card's (Android's rule: inner = outer - padding).
 */
data class WidgetShape(val outer: Dp, val inset: Dp) {
    val inner: Dp get() = (outer - inset).coerceAtLeast(0.dp)
}

/** The keys' corners below Android 12, whose launchers don't round widgets. */
private val OldKeyCorner = 6.dp

/**
 * This phone's [WidgetShape], with content inset at least [atLeast]. From Android 12 the
 * launcher sets the radii (system_app_widget_background_radius and _inner_radius); before,
 * the widget keeps its own square-ish corners.
 */
@Composable
fun widgetShape(atLeast: Dp): WidgetShape {
    val resources = LocalContext.current.resources
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return WidgetShape(OldKeyCorner + atLeast, atLeast)
    fun dp(id: Int) = (resources.getDimension(id) / resources.displayMetrics.density).dp
    val outer = dp(android.R.dimen.system_app_widget_background_radius)
    val inner = dp(android.R.dimen.system_app_widget_inner_radius)
    return WidgetShape(outer, maxOf(atLeast, outer - inner))
}

/** The shape of the widget being drawn, set by its [WidgetCard]. */
val LocalWidgetShape = staticCompositionLocalOf { WidgetShape(OldKeyCorner, 0.dp) }

/** The width of every action key on a strip (Pause, +1, Stop, Dismiss), so they read as one row of equals. */
val ActionWidth = 68.dp

fun text(color: Color, size: TextUnit = 13.sp, bold: Boolean = false, mono: Boolean = false) = TextStyle(
    color = ColorProvider(color),
    fontSize = size,
    fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal,
    fontFamily = if (mono) FontFamily.Monospace else null
)

/**
 * The widget's card, filling it: [face] (dark), rounded as the launcher rounds the widget, and
 * marked as the widget's background so the launcher knows what it is clipping. Its content is
 * inset at least [atLeast], and enough to keep clear of the corners.
 */
@Composable
fun WidgetCard(
    atLeast: Dp,
    face: Color = Card,
    contentAlignment: Alignment = Alignment.TopStart,
    content: @Composable () -> Unit
) {
    val shape = widgetShape(atLeast)
    Box(
        GlanceModifier.fillMaxSize().appWidgetBackground().background(face).cornerRadius(shape.outer)
            .padding(shape.inset),
        contentAlignment = contentAlignment
    ) {
        CompositionLocalProvider(LocalWidgetShape provides shape) { content() }
    }
}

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
            .cornerRadius(LocalWidgetShape.current.inner)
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
