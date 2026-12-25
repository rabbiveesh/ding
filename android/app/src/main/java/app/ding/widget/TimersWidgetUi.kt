package app.ding.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.text.format.DateUtils
import android.widget.RemoteViews
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.datastore.preferences.core.Preferences
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.AndroidRemoteViews
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.currentState
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxHeight
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.padding
import androidx.glance.layout.width
import androidx.glance.text.Text
import app.ding.MainActivity
import app.ding.R
import app.ding.core.TimerKey
import app.ding.core.TimerStrip
import app.ding.core.TimersWidget
import app.ding.ui.displayName
import app.ding.ui.formatLeft
import app.ding.ui.setColor

/**
 * The timers widget (4×1 by default). Idle, a row of one-tap keys: saved timers, then
 * quick-start durations, and an amber "+" to type one in the app. While a timer runs, its countdown with +1 and Stop; several run
 * side by side; a ringing one is a solid amber "Time's up" with +1 and Dismiss. What it shows
 * is the core's ([app.ding.core.RunBook.timersWidget]), read fresh on every draw.
 */
class TimersWidgetUi : GlanceAppWidget() {
    override val sizeMode = SizeMode.Responsive(setOf(NARROW, WIDE))

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        provideContent {
            // Reading the drawing number makes this redraw after every change.
            drawingOf(currentState<Preferences>())
            val books = books(context)
            val shown = books?.running?.widget(books.timers.timers())
            if (shown == null) CantOpen() else TimersContent(shown)
        }
    }

    companion object {
        val NARROW = DpSize(110.dp, 40.dp)
        val WIDE = DpSize(250.dp, 40.dp)
    }
}

/**
 * The timers widget's receiver. Its class name is the one the first (single) widget had, so a
 * widget already on the home screen becomes the timers widget instead of breaking.
 */
class DingWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget = TimersWidgetUi()

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        super.onUpdate(context, appWidgetManager, appWidgetIds)
        DingWidgets.update(context)
    }
}

@Composable
fun TimersContent(shown: TimersWidget) {
    val wide = LocalSize.current.width >= TimersWidgetUi.WIDE.width
    // Time's up turns the whole widget amber.
    WidgetCard(atLeast = 4.dp, face = if (shown is TimersWidget.Ringing) Amber else Card) {
        when (shown) {
            is TimersWidget.Keys -> Keys(shown.keys.take(if (wide) WIDE_KEYS else NARROW_IDLE_KEYS))
            is TimersWidget.Counting ->
                if (shown.timers.size == 1 || !wide) {
                    Counting(shown.timers.first(), buttons = wide)
                } else {
                    Several(shown.timers.take(WIDE_KEYS))
                }
            is TimersWidget.Ringing -> Ringing(shown.timer, buttons = wide)
        }
    }
}

private const val WIDE_KEYS = 4

/** At 2×1 idle: one timer key, beside "+". */
private const val NARROW_IDLE_KEYS = 1

/** Idle: one-tap keys, then an amber "+" that opens the app's pad to type a timer. */
@Composable
private fun Keys(keys: List<TimerKey>) {
    val context = LocalContext.current
    Row(GlanceModifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
        keys.forEach { key ->
            val start = key.timerId?.let { actionRunCallback<StartTimer>(actionParametersOf(TIMER to it)) }
                ?: actionRunCallback<QuickStart>(actionParametersOf(SECS to key.secs.toInt()))
            Key(
                label = keyNumber(key.secs),
                caption = key.name ?: keyUnit(key.secs),
                onClick = start,
                number = true,
                face = KeyFace,
                ink = key.setId?.let { setColor(it) } ?: Paper,
                modifier = GlanceModifier.defaultWeight()
            )
            Spacer(GlanceModifier.width(4.dp))
        }
        Key(
            label = context.getString(R.string.plus),
            onClick = actionStartActivity(
                Intent(context, MainActivity::class.java).setAction(MainActivity.NEW_TIMER)
            ),
            modifier = GlanceModifier.width(ActionWidth),
            number = true,
            filled = true,
            description = context.getString(R.string.new_timer)
        )
    }
}

/** One timer counting down: its set's colour, name, countdown, and (when wide) +1 and Stop. */
@Composable
private fun Counting(strip: TimerStrip, buttons: Boolean) {
    val context = LocalContext.current
    Row(GlanceModifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
        SetBar(strip)
        Column(GlanceModifier.defaultWeight().padding(start = 6.dp).clickable(actionStartActivity<MainActivity>())) {
            Text(
                if (strip.timer.paused) {
                    context.getString(R.string.paused).uppercase() + context.getString(R.string.list_separator_dot) +
                        displayName(strip.timer)
                } else {
                    displayName(strip.timer)
                },
                style = text(Muted, 11.sp),
                maxLines = 1
            )
            TimeLeft(strip)
        }
        if (buttons) {
            ActionKey(
                context.getString(if (strip.timer.paused) R.string.resume_timer else R.string.pause_timer),
                actionRunCallback<TogglePause>(actionParametersOf(RUN to strip.timer.runId))
            )
            Spacer(GlanceModifier.width(4.dp))
            ActionKey(
                context.getString(R.string.plus_one),
                actionRunCallback<AddMinute>(actionParametersOf(RUN to strip.timer.runId)),
                description = context.getString(R.string.add_minute)
            )
            Spacer(GlanceModifier.width(4.dp))
            ActionKey(
                context.getString(R.string.stop_timer),
                actionRunCallback<Stop>(actionParametersOf(RUN to strip.timer.runId))
            )
        }
    }
}

/** Several timers counting down side by side, each in its set's colour; a tap opens Now. */
@Composable
private fun Several(strips: List<TimerStrip>) {
    val context = LocalContext.current
    Row(
        GlanceModifier.fillMaxSize().clickable(actionStartActivity<MainActivity>()),
        verticalAlignment = Alignment.CenterVertically
    ) {
        strips.forEachIndexed { i, strip ->
            if (i > 0) Spacer(GlanceModifier.width(6.dp))
            Row(GlanceModifier.defaultWeight().fillMaxHeight(), verticalAlignment = Alignment.CenterVertically) {
                SetBar(strip)
                Column(GlanceModifier.defaultWeight().padding(start = 4.dp)) {
                    Text(displayName(strip.timer), style = text(Muted, 11.sp), maxLines = 1)
                    TimeLeft(strip, small = true)
                }
            }
        }
    }
}

/** A timer whose time is up: solid amber, "TIME'S UP", +1 and Dismiss. */
@Composable
private fun Ringing(strip: TimerStrip, buttons: Boolean) {
    val context = LocalContext.current
    Row(
        GlanceModifier.fillMaxSize().padding(start = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(GlanceModifier.defaultWeight().clickable(actionStartActivity<MainActivity>())) {
            Text(context.getString(R.string.times_up_shout), style = text(Card, 20.sp, bold = true), maxLines = 1)
            Text(displayName(strip.timer), style = text(Card, 11.sp), maxLines = 1)
        }
        if (buttons) {
            ActionKey(
                context.getString(R.string.plus_one),
                actionRunCallback<AddMinute>(actionParametersOf(RUN to strip.timer.runId)),
                face = Card,
                ink = Amber,
                description = context.getString(R.string.add_minute)
            )
            Spacer(GlanceModifier.width(4.dp))
        }
        ActionKey(
            context.getString(R.string.dismiss_timer),
            actionRunCallback<Stop>(actionParametersOf(RUN to strip.timer.runId)),
            face = Card,
            ink = Amber
        )
    }
}

/** The set's colour, as a bar down the side. */
@Composable
private fun SetBar(strip: TimerStrip) {
    Box(GlanceModifier.width(4.dp).fillMaxHeight().background(setColor(strip.setId)).cornerRadius(2.dp)) {}
}

/** How long the timer has left: the system chronometer ticking down, or frozen text while paused. */
@Composable
private fun TimeLeft(strip: TimerStrip, small: Boolean = false) {
    if (strip.timer.paused) {
        Text(
            formatLeft(strip.timer.leftMs),
            style = text(Muted, if (small) 18.sp else 26.sp, bold = true, mono = true),
            maxLines = 1
        )
    } else {
        AndroidRemoteViews(countdown(LocalContext.current, strip, small))
    }
}

/** The system chronometer, counting down to the timer's end. */
private fun countdown(context: Context, strip: TimerStrip, small: Boolean = false) =
    RemoteViews(context.packageName, R.layout.widget_countdown).apply {
        val left = strip.timer.endsAtMs.toLong() - System.currentTimeMillis()
        setChronometer(R.id.countdown, SystemClock.elapsedRealtime() + left, null, true)
        setChronometerCountDown(R.id.countdown, true)
        if (small) setTextViewTextSize(R.id.countdown, android.util.TypedValue.COMPLEX_UNIT_SP, 18f)
    }

/** A key's big number: whole minutes under an hour as "5", else as a clock reads it ("1:30", "1:05:00"). */
fun keyNumber(secs: UInt): String {
    val s = secs.toLong()
    return if (s < 3600 && s % 60 == 0L) (s / 60).toString() else DateUtils.formatElapsedTime(s).removePrefix("0")
}

/** What a quick-start key's number counts: minutes, or nothing for "1:30"-style lengths. */
@Composable
private fun keyUnit(secs: UInt): String? {
    val s = secs.toInt()
    return if (s < 3600 && s % 60 == 0) LocalContext.current.getString(R.string.minutes_short) else null
}

@Composable
fun CantOpen() {
    val context = LocalContext.current
    WidgetCard(atLeast = 8.dp, contentAlignment = Alignment.Center) {
        Text(context.getString(R.string.widget_cant_open), style = text(Paper))
    }
}

private val SECS = ActionParameters.Key<Int>("secs")
private val RUN = ActionParameters.Key<String>("run")
private val TIMER = ActionParameters.Key<String>("timer")

class QuickStart : WidgetAction({ running.startOneOff(null, it[SECS]!!.toUInt()) })

class StartTimer : WidgetAction({ p -> timers.timers().find { it.id == p[TIMER] }?.let { running.start(it) } })

class AddMinute : WidgetAction({ running.addTime(it[RUN]!!, 60u) })

class TogglePause :
    WidgetAction({ p ->
        val run = running.running().find { it.runId == p[RUN] }
        if (run?.paused == true) running.resume(p[RUN]!!) else running.pause(p[RUN]!!)
    })

class Stop : WidgetAction({ running.stop(it[RUN]!!) })
