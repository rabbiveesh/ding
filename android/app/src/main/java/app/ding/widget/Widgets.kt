package app.ding.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.glance.GlanceId
import androidx.glance.action.ActionParameters
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.state.updateAppWidgetState
import app.ding.DingApp
import app.ding.OpenedBooks
import app.ding.core.DingException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Keeps Ding's home screen widgets in step with the core. Each widget reads what it shows
 * fresh from the core every time it is drawn (never from a copy kept in its session), and
 * after every change each one is told to draw again: its drawing number goes up, which a
 * live widget session sees as new state and redraws for, and a new session reads afresh.
 */
object DingWidgets {
    /** Goes up on every change; the widgets read it, so a change to it redraws them. */
    val DRAWING = longPreferencesKey("drawing")

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val drawing = Mutex()
    private val pending = mutableListOf<Job>()

    private fun widgets(): List<GlanceAppWidget> = listOf(TimersWidgetUi(), AlarmsWidgetUi())

    /** Redraws every Ding widget on the home screen; call after anything changes. */
    fun update(context: Context) {
        val app = context.applicationContext
        val job = scope.launch { redraw(app) }
        synchronized(pending) {
            pending.removeAll { it.isCompleted }
            pending += job
        }
        job.invokeOnCompletion { synchronized(pending) { pending.remove(job) } }
    }

    /** Redraws every Ding widget now, and returns once each has been told to. */
    suspend fun redraw(context: Context) = drawing.withLock {
        val manager = GlanceAppWidgetManager(context)
        widgets().forEach { widget ->
            manager.getGlanceIds(widget.javaClass).forEach { id ->
                updateAppWidgetState(context, id) { it[DRAWING] = (it[DRAWING] ?: 0L) + 1 }
                widget.update(context, id)
            }
        }
        val alarmsShown = manager.getGlanceIds(AlarmsWidgetUi::class.java).isNotEmpty()
        WidgetClock.set(context, if (alarmsShown) books(context)?.alarms?.widget()?.redrawAtMs else null)
    }

    /** Waits (a few seconds at most) for redraws already asked for. */
    suspend fun settled() {
        val jobs = synchronized(pending) { pending.toList() }
        withTimeoutOrNull(SETTLE_MS) { jobs.joinAll() }
    }

    /**
     * For a broadcast receiver that changed something: keeps the app awake until the widgets
     * have redrawn. Without this, Android may freeze the app as soon as the receiver returns,
     * before the redraw ran, and the widget keeps showing what was.
     */
    fun BroadcastReceiver.untilWidgetsRedrawn() {
        val result = goAsync()
        scope.launch {
            try {
                settled()
            } finally {
                result.finish()
            }
        }
    }

    private const val SETTLE_MS = 8_000L
}

/**
 * Wakes the widgets when the alarms widget would read differently with nothing changed
 * ("in 45 min" becoming "in 44 min", "Tomorrow" becoming "Today"), as the core says. Only
 * while an alarms widget is on the home screen, and not in deep sleep: nobody is looking then.
 */
object WidgetClock {
    fun set(context: Context, atMs: Double?) {
        val alarms = context.getSystemService(AlarmManager::class.java)
        val wake = PendingIntent.getBroadcast(
            context,
            0,
            Intent(context, WidgetClockReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        if (atMs == null) {
            alarms.cancel(wake)
        } else if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms.canScheduleExactAlarms()) {
            alarms.setExact(AlarmManager.RTC, atMs.toLong(), wake)
        } else {
            alarms.set(AlarmManager.RTC, atMs.toLong(), wake)
        }
    }
}

/** The widgets' clock struck: redraw them. */
class WidgetClockReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        DingWidgets.update(context)
        with(DingWidgets) { untilWidgetsRedrawn() }
    }
}

/** Whether a widget's state says to draw again; reading it makes the widget follow changes. */
fun drawingOf(state: Preferences): Long = state[DingWidgets.DRAWING] ?: 0L

internal fun books(context: Context) = (context.applicationContext as DingApp).books as? OpenedBooks.Ready

/**
 * A widget button: does [block] with the books, then waits until every widget has redrawn,
 * so the tap always shows. A failure (already stopped, say) just redraws.
 */
abstract class WidgetAction(private val block: OpenedBooks.Ready.(ActionParameters) -> Unit) : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        books(context)?.let { books ->
            try {
                books.block(parameters)
            } catch (_: DingException) {
                // Shown as a fresh widget below.
            }
        }
        DingWidgets.redraw(context)
    }
}
