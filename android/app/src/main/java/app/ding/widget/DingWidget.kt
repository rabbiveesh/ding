package app.ding.widget

import android.content.Context
import android.os.SystemClock
import android.widget.RemoteViews
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.Button
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.action.clickable
import androidx.glance.appwidget.AndroidRemoteViews
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.padding
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import app.ding.DingApp
import app.ding.OpenedBooks
import app.ding.R
import app.ding.core.DingException
import app.ding.core.RunningTimer
import app.ding.core.Timer
import app.ding.core.Widget
import app.ding.ui.displayName
import app.ding.ui.formatDuration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * The home screen widget: saved timers to start with one tap, quick-start durations learned
 * from history, and running timers with their countdown, +1 min and Stop. What it shows is
 * the core's ([app.ding.core.RunBook.widget]); it is redrawn after every change.
 */
class DingWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val books = books(context)
        // While the widget's session lives, it follows every change and every ring.
        val widgets = books?.rings?.updates()?.map { books.running.widget(books.timers.timers()) }
        val first = books?.running?.widget(books.timers.timers())
        provideContent {
            GlanceTheme {
                val widget = widgets?.collectAsState(first)?.value
                if (widget == null) {
                    Text(context.getString(R.string.widget_cant_open), GlanceModifier.padding(12.dp))
                } else {
                    Content(context, widget)
                }
            }
        }
    }

    companion object {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        /** Redraws every Ding widget on the home screen; call after anything changes. */
        fun update(context: Context) {
            val app = context.applicationContext
            scope.launch { DingWidget().updateAll(app) }
        }
    }
}

class DingWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget = DingWidget()
}

@Composable
private fun Content(context: Context, widget: Widget) {
    LazyColumn(
        GlanceModifier.fillMaxSize().background(GlanceTheme.colors.widgetBackground).cornerRadius(16.dp).padding(8.dp)
    ) {
        widget.running.forEach { timer -> item { RunningRow(context, timer) } }
        item {
            Row(GlanceModifier.fillMaxWidth().padding(vertical = 4.dp)) {
                widget.quickStartsSecs.forEach { secs ->
                    Button(
                        formatDuration(secs),
                        actionRunCallback<QuickStart>(actionParametersOf(SECS to secs.toInt())),
                        GlanceModifier.defaultWeight().padding(horizontal = 2.dp)
                    )
                }
            }
        }
        widget.timers.chunked(2).forEach { pair ->
            item {
                Row(GlanceModifier.fillMaxWidth().padding(vertical = 2.dp)) {
                    pair.forEach { timer -> SavedTimer(timer, GlanceModifier.defaultWeight()) }
                    if (pair.size == 1) Spacer(GlanceModifier.defaultWeight())
                }
            }
        }
    }
}

@Composable
private fun RunningRow(context: Context, timer: RunningTimer) {
    Row(
        GlanceModifier.fillMaxWidth().padding(4.dp).background(GlanceTheme.colors.primaryContainer).cornerRadius(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(GlanceModifier.defaultWeight().padding(start = 8.dp)) {
            Text(displayName(timer), style = TextStyle(color = GlanceTheme.colors.onPrimaryContainer))
            if (timer.ringing) {
                Text(
                    context.getString(R.string.times_up),
                    style = TextStyle(
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold,
                        color = GlanceTheme.colors.onPrimaryContainer
                    )
                )
            } else {
                AndroidRemoteViews(countdown(context, timer))
            }
        }
        Button(
            context.getString(R.string.add_minute),
            actionRunCallback<AddMinute>(actionParametersOf(RUN to timer.runId))
        )
        Spacer(GlanceModifier.width(4.dp))
        Button(
            context.getString(if (timer.ringing) R.string.dismiss_timer else R.string.stop_timer),
            actionRunCallback<Stop>(actionParametersOf(RUN to timer.runId))
        )
    }
}

/** The system chronometer, counting down to the timer's end. */
private fun countdown(context: Context, timer: RunningTimer) =
    RemoteViews(context.packageName, R.layout.widget_countdown).apply {
        val left = timer.endsAtMs.toLong() - System.currentTimeMillis()
        setChronometer(R.id.countdown, SystemClock.elapsedRealtime() + left, null, true)
        setChronometerCountDown(R.id.countdown, true)
    }

@Composable
private fun SavedTimer(timer: Timer, modifier: GlanceModifier) {
    Column(
        modifier
            .padding(2.dp)
            .background(GlanceTheme.colors.secondaryContainer)
            .cornerRadius(12.dp)
            .padding(8.dp)
            .clickable(actionRunCallback<StartTimer>(actionParametersOf(TIMER to timer.id)))
    ) {
        Text(
            timer.name,
            style = TextStyle(fontWeight = FontWeight.Bold, color = GlanceTheme.colors.onSecondaryContainer),
            maxLines = 1
        )
        Text(formatDuration(timer.durationSecs), style = TextStyle(color = GlanceTheme.colors.onSecondaryContainer))
    }
}

private val SECS = ActionParameters.Key<Int>("secs")
private val RUN = ActionParameters.Key<String>("run")
private val TIMER = ActionParameters.Key<String>("timer")

private fun books(context: Context) = (context.applicationContext as DingApp).books as? OpenedBooks.Ready

/** Runs a widget button's action; a failure (already stopped, say) shows as a fresh widget. */
private fun act(context: Context, block: OpenedBooks.Ready.() -> Unit) {
    val books = books(context) ?: return
    try {
        books.block()
    } catch (_: DingException) {
        DingWidget.update(context)
    }
}

class QuickStart : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) =
        act(context) { running.startOneOff(null, parameters[SECS]!!.toUInt()) }
}

class StartTimer : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) =
        act(context) { timers.timers().find { it.id == parameters[TIMER] }?.let { running.start(it) } }
}

class AddMinute : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) =
        act(context) { running.addTime(parameters[RUN]!!, 60u) }
}

class Stop : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) =
        act(context) { running.stop(parameters[RUN]!!) }
}
