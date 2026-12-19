package app.ding.running

import android.content.Context
import app.ding.core.AlarmBook
import app.ding.core.RingingAlarm
import app.ding.core.RunBook
import app.ding.core.RunningTimer
import app.ding.core.UpcomingAlarm
import app.ding.widget.DingWidgets
import java.util.TimeZone
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update

/** What is going on this phone now: timers running (some may be ringing), and alarms ringing. */
data class Going(val timers: List<RunningTimer>, val alarms: List<RingingAlarm>) {
    val isEmpty get() = timers.isEmpty() && alarms.isEmpty()
    val anyRinging get() = alarms.isNotEmpty() || timers.any { it.ringing }
}

/**
 * Keeps the phone in step with the core's timers and alarms: one exact alarm-clock alarm
 * for the next ring of either, and the service that shows countdowns and rings. The rules
 * (what runs, what rings, when next) are all the core's.
 */
class Rings(private val context: Context, private val runs: RunBook, private val alarms: AlarmBook) {
    private val changes = MutableStateFlow(0L)

    fun now(): Going = going(clock())

    /** What is going, again after every change and whenever something starts ringing. */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun updates(): Flow<Going> = changes.flatMapLatest {
        flow {
            while (true) {
                val now = clock()
                emit(going(now))
                val next = nextRingMs(now) ?: awaitCancellation()
                delay((next - now).toLong().coerceAtLeast(0))
            }
        }
    }

    /** Brings the phone in step: the next ring's alarm, the service, the upcoming-alarm notice and the widget. Call after every change. */
    fun refresh() {
        val now = clock()
        RingAlarm.set(context, nextRingMs(now))
        RingService.refresh(context, anyGoing = !going(now).isEmpty)
        changes.update { it + 1 }
        UpcomingAlarmNotice.refresh(context, alarms.upcoming(now, phoneTimeZone()), now)
        DingWidgets.update(context)
    }

    /** The next alarm to ring here, with when its "Upcoming alarm" notification is due. */
    fun upcoming(): UpcomingAlarm? = alarms.upcoming(clock(), phoneTimeZone())

    /** At start-up: alarm rings missed while the phone was off are skipped, not rung hours late. */
    fun skipMissed() = alarms.skipMissed(clock(), phoneTimeZone())

    private fun going(now: Double) = Going(runs.running(now), alarms.ringing(now, phoneTimeZone()))

    private fun nextRingMs(now: Double): Double? =
        listOfNotNull(runs.nextRingMs(now), alarms.nextRingMs(now, phoneTimeZone())).minOrNull()

    private fun clock() = System.currentTimeMillis().toDouble()
}

/** The phone's time zone, by name, as the core takes it. */
fun phoneTimeZone(): String = TimeZone.getDefault().id
