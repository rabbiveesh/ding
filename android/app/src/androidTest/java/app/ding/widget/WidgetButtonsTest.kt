package app.ding.widget

import android.graphics.Outline
import android.graphics.Rect
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.appwidget.ExperimentalGlanceRemoteViewsApi
import androidx.glance.appwidget.GlanceRemoteViews
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.ding.R
import app.ding.core.AlarmsWidget
import app.ding.core.RunningTimer
import app.ding.core.TimerKey
import app.ding.core.TimerStrip
import app.ding.core.TimersWidget
import kotlin.math.hypot
import kotlin.math.sqrt
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The timers widget's action keys as the home screen lays them out: drawn by the system from
 * what the app sends, then measured. Keys side by side are the same width, whatever their labels.
 */
@OptIn(ExperimentalGlanceRemoteViewsApi::class)
@RunWith(AndroidJUnit4::class)
class WidgetButtonsTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    private fun strip(ringing: Boolean): TimerStrip {
        val now = System.currentTimeMillis().toDouble()
        val endsAt = if (ringing) now else now + 360_000
        val timer = RunningTimer("run", null, "Eggs", 420u, now - 60_000, endsAt, ringing, false, endsAt - now)
        return TimerStrip(timer, null)
    }

    /** The widget drawn at [size]: each label's key (the clickable view holding it) and its width in pixels. */
    private fun keyWidths(size: DpSize, content: @Composable () -> Unit): Map<String, Int> =
        keys(size, content).mapValues { it.value.at.width() }

    /** A key as drawn: where it sits in the widget, and how round its corners are, in pixels. */
    private data class DrawnKey(val at: Rect, val radius: Float)

    /** The widget drawn at [size]: each label's key (the clickable view holding it). */
    private fun keys(size: DpSize, content: @Composable () -> Unit): Map<String, DrawnKey> {
        val views = runBlocking { GlanceRemoteViews().compose(context, size) { content() }.remoteViews }
        val keys = mutableMapOf<String, DrawnKey>()
        instrumentation.runOnMainSync {
            val density = context.resources.displayMetrics.density
            val w = (size.width.value * density).toInt()
            val h = (size.height.value * density).toInt()
            val parent = FrameLayout(context)
            parent.addView(views.apply(context, parent), FrameLayout.LayoutParams(w, h))
            parent.measure(
                View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
            )
            parent.layout(0, 0, w, h)
            fun walk(view: View) {
                if (view is TextView) {
                    var key: View? = view
                    while (key != null && !key.hasOnClickListeners()) key = key.parent as? View
                    key?.let {
                        // Where it sits in the widget: its offsets summed up to the widget (the views
                        // aren't in a window, so the window can't say).
                        var left = 0
                        var top = 0
                        var v: View? = it
                        while (v != null && v !== parent) {
                            left += v.left
                            top += v.top
                            v = v.parent as? View
                        }
                        val outline = Outline().also { o -> it.outlineProvider?.getOutline(it, o) }
                        keys[view.text.toString()] =
                            DrawnKey(Rect(left, top, left + it.width, top + it.height), outline.radius)
                    }
                }
                if (view is ViewGroup) (0 until view.childCount).forEach { walk(view.getChildAt(it)) }
            }
            walk(parent)
        }
        return keys
    }

    private fun assertSameWidth(widths: Map<String, Int>, vararg labels: String) {
        val found = labels.map { label -> widths[label] ?: throw AssertionError("no key \"$label\" in $widths") }
        assertTrue("keys have a width: $widths", found.all { it > 0 })
        assertEquals("${labels.toList()} side by side: $widths", 1, found.toSet().size)
    }

    @Test
    fun pause_plus_one_and_stop_are_the_same_width_on_a_running_timer() {
        val widths = keyWidths(DpSize(320.dp, 64.dp)) { TimersContent(TimersWidget.Counting(listOf(strip(false)))) }
        assertSameWidth(
            widths,
            context.getString(R.string.pause_timer),
            context.getString(R.string.plus_one),
            context.getString(R.string.stop_timer)
        )
    }

    @Test
    fun the_idle_plus_is_as_wide_as_stop_on_a_running_timer() {
        val idle = TimersWidget.Keys(listOf(TimerKey(null, null, 300u, null)))
        val plus = keyWidths(DpSize(320.dp, 64.dp)) { TimersContent(idle) }
        val running = keyWidths(DpSize(320.dp, 64.dp)) { TimersContent(TimersWidget.Counting(listOf(strip(false)))) }
        val stop = context.getString(R.string.stop_timer)
        assertTrue("a \"+\" key: $plus", (plus[context.getString(R.string.plus)] ?: 0) > 0)
        assertEquals(running[stop], plus[context.getString(R.string.plus)])
    }

    /**
     * Whether a key at [key] (its own corners rounded by [keyRadius]) lies wholly inside a widget
     * of [width]×[height] whose corners the launcher rounds by [outer]: its rounded corners sit
     * inside the widget's, not under them.
     */
    private fun insideCurve(key: Rect, keyRadius: Float, width: Int, height: Int, outer: Float): Boolean {
        if (key.left < 0 || key.top < 0 || key.right > width || key.bottom > height) return false
        val bulge = keyRadius * (1 - 1 / sqrt(2f))
        return listOf(
            key.left + bulge to key.top + bulge,
            key.right - bulge to key.top + bulge,
            key.left + bulge to key.bottom - bulge,
            key.right - bulge to key.bottom - bulge
        ).all { (x, y) ->
            // Only within a corner's square does the curve matter.
            val cx = x.coerceIn(outer, width - outer)
            val cy = y.coerceIn(outer, height - outer)
            hypot(x - cx, y - cy) <= outer + 0.5f
        }
    }

    @Test
    fun the_launchers_rounded_corners_cut_off_no_key_on_either_widget() {
        assumeTrue("launchers round widgets from Android 12", Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
        val res = context.resources
        val outer = res.getDimension(android.R.dimen.system_app_widget_background_radius)
        val idle = TimersWidget.Keys(listOf(TimerKey("t", "Coffee", 360u, null), TimerKey(null, null, 300u, null)))
        val alarms = AlarmsWidget(null, null, null)
        val drawn = listOf(
            DpSize(320.dp, 64.dp) to @Composable { TimersContent(idle) },
            DpSize(130.dp, 64.dp) to @Composable { TimersContent(idle) },
            DpSize(320.dp, 64.dp) to @Composable { TimersContent(TimersWidget.Counting(listOf(strip(false)))) },
            DpSize(320.dp, 64.dp) to @Composable { TimersContent(TimersWidget.Ringing(strip(true))) },
            DpSize(320.dp, 140.dp) to @Composable { AlarmsContent(alarms, System.currentTimeMillis().toDouble()) }
        )
        drawn.forEach { (size, content) ->
            val width = (size.width.value * res.displayMetrics.density).toInt()
            val height = (size.height.value * res.displayMetrics.density).toInt()
            val found = keys(size, content)
            assertTrue("keys drawn at $size", found.isNotEmpty())
            found.forEach { (label, key) ->
                assertTrue(
                    "\"$label\" at ${key.at}, corners ${key.radius} px, is inside a $width×$height widget " +
                        "rounded $outer px",
                    insideCurve(key.at, key.radius, width, height, outer)
                )
            }
        }
    }

    @Test
    fun plus_one_is_as_wide_as_dismiss_when_times_up() {
        val widths = keyWidths(DpSize(300.dp, 64.dp)) { TimersContent(TimersWidget.Ringing(strip(true))) }
        assertSameWidth(widths, context.getString(R.string.plus_one), context.getString(R.string.dismiss_timer))
    }

    @Test
    fun at_the_narrowest_size_dismiss_is_as_wide_as_on_the_full_size_widget() {
        val dismiss = context.getString(R.string.dismiss_timer)
        val narrow = keyWidths(DpSize(130.dp, 64.dp)) { TimersContent(TimersWidget.Ringing(strip(true))) }
        val wide = keyWidths(DpSize(300.dp, 64.dp)) { TimersContent(TimersWidget.Ringing(strip(true))) }
        assertEquals(wide[dismiss], narrow[dismiss])
    }
}
