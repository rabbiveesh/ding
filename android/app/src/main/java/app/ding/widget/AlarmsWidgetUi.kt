package app.ding.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.text.format.DateUtils
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.datastore.preferences.core.Preferences
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.Action
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.provideContent
import androidx.glance.currentState
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.width
import androidx.glance.text.Text
import app.ding.MainActivity
import app.ding.R
import app.ding.core.AlarmsWidget
import app.ding.core.DayRun
import app.ding.core.NextAlarm
import app.ding.core.Until
import app.ding.ui.dayWord
import app.ding.ui.formatTimeOfDay
import app.ding.ui.shortDayName

/**
 * The alarms widget (4×2 by default, 2×2 at its smallest): the next alarm's time, huge, with
 * which day, its days and how long until it rings; "Skip once" and "+ Alarm"; and the ring
 * after it. A skipped next ring shows greyed with "Undo skip". What it shows is the core's
 * ([app.ding.core.AlarmBook.alarmsWidget]), read fresh on every draw.
 */
class AlarmsWidgetUi : GlanceAppWidget() {
    override val sizeMode = SizeMode.Responsive(setOf(SMALL, WIDE))

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        provideContent {
            drawingOf(currentState<Preferences>())
            val books = books(context)
            val shown = books?.alarms?.widget()
            if (shown == null) CantOpen() else AlarmsContent(shown, System.currentTimeMillis().toDouble())
        }
    }

    companion object {
        val SMALL = DpSize(110.dp, 110.dp)
        val WIDE = DpSize(250.dp, 110.dp)
    }
}

class AlarmsWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget = AlarmsWidgetUi()

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        super.onUpdate(context, appWidgetManager, appWidgetIds)
        DingWidgets.update(context)
    }
}

@Composable
fun AlarmsContent(shown: AlarmsWidget, nowMs: Double) {
    val context = LocalContext.current
    val wide = LocalSize.current.width >= AlarmsWidgetUi.WIDE.width
    val newAlarm = actionStartActivity(Intent(context, MainActivity::class.java).setAction(MainActivity.NEW_ALARM))
    WidgetCard(atLeast = 10.dp) { AlarmsColumn(shown, nowMs, wide, newAlarm) }
}

@Composable
private fun AlarmsColumn(shown: AlarmsWidget, nowMs: Double, wide: Boolean, newAlarm: Action) {
    val context = LocalContext.current
    Column(GlanceModifier.fillMaxSize()) {
        val next = shown.next
        if (next == null) {
            Text(
                context.getString(R.string.no_alarms),
                style = text(Muted, 16.sp),
                modifier = GlanceModifier.defaultWeight()
            )
        } else {
            val ink = if (next.skipped) Muted else Paper
            Column(GlanceModifier.defaultWeight().fillMaxWidth().clickable(actionStartActivity<MainActivity>())) {
                Text(
                    formatTimeOfDay(context, next.alarm.alarm.minuteOfDay),
                    style = text(ink, if (wide) 44.sp else 24.sp, bold = true, mono = true),
                    maxLines = 1
                )
                Text(
                    nextLine(context, next, nowMs, wide),
                    style = text(if (next.skipped) Muted else Amber, 13.sp),
                    maxLines = 1
                )
            }
        }
        Row(GlanceModifier.fillMaxWidth().height(40.dp), verticalAlignment = Alignment.CenterVertically) {
            if (next != null && next.alarm.canSkip) {
                Key(
                    context.getString(if (next.skipped) R.string.undo_skip else R.string.skip_once),
                    actionRunCallback<ToggleSkip>(
                        actionParametersOf(ALARM to next.alarm.alarm.id, SKIPPED to next.skipped)
                    ),
                    filled = next.skipped
                )
                Spacer(GlanceModifier.width(6.dp))
            }
            Key(context.getString(if (wide) R.string.add_alarm else R.string.plus), newAlarm)
            if (wide) {
                shown.then?.let { then ->
                    Box(GlanceModifier.defaultWeight(), contentAlignment = Alignment.CenterEnd) {
                        Text(
                            context.getString(
                                R.string.then_ring,
                                formatTimeOfDay(context, then.minuteOfDay),
                                dayWord(context, then.day)
                            ),
                            style = text(Muted, 12.sp),
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}

/** "Tomorrow · Sun–Thu · in 9 h", or for a skipped ring "Skipped Sun · rings next Mon". */
private fun nextLine(context: Context, next: NextAlarm, nowMs: Double, wide: Boolean): String {
    val separator = context.getString(R.string.list_separator_dot)
    if (next.skipped) {
        val skippedDay = shortDay(context, next.ringMs)
        val ringsNext = next.alarm.nextRingMs
        return if (ringsNext != null && wide) {
            context.getString(R.string.skipped_rings_next, skippedDay, shortDay(context, ringsNext))
        } else {
            context.getString(R.string.skipped, skippedDay)
        }
    }
    val parts = listOfNotNull(
        dayWord(context, next.day),
        if (wide) runsText(context, next.dayRuns) else null,
        context.getString(R.string.in_time, untilText(context, next.until))
    )
    return parts.joinToString(separator)
}

/** "45 min" or "9 h": how long until the ring, as the core rounds it. */
private fun untilText(context: Context, until: Until): String = when (until) {
    is Until.Minutes -> context.resources.getQuantityString(
        R.plurals.minutes_rough,
        until.count.toInt(),
        until.count.toInt()
    )
    is Until.Hours -> context.resources.getQuantityString(
        R.plurals.hours_rough,
        until.count.toInt(),
        until.count.toInt()
    )
}

private fun shortDay(context: Context, ms: Double) =
    DateUtils.formatDateTime(context, ms.toLong(), DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_ABBREV_WEEKDAY)

/** "Sun–Thu", "Mon, Wed", or "Every day"; nothing for an alarm that rings once. */
private fun runsText(context: Context, runs: List<DayRun>): String? {
    if (runs.isEmpty()) return null
    val one = runs.singleOrNull()
    if (one != null && (one.last.ordinal - one.first.ordinal + 7) % 7 == 6) return context.getString(R.string.every_day)
    return runs.joinToString(context.getString(R.string.list_separator)) { run ->
        val length = (run.last.ordinal - run.first.ordinal + 7) % 7 + 1
        when (length) {
            1 -> shortDayName(run.first)
            2 -> shortDayName(run.first) + context.getString(R.string.list_separator) + shortDayName(run.last)
            else -> context.getString(R.string.day_run, shortDayName(run.first), shortDayName(run.last))
        }
    }
}

private val ALARM = ActionParameters.Key<String>("alarm")
private val SKIPPED = ActionParameters.Key<Boolean>("skipped")

class ToggleSkip :
    WidgetAction({ p ->
        val id = p[ALARM]!!
        if (p[SKIPPED] == true) alarms.undoSkip(id) else alarms.skipOnce(id)
    })
