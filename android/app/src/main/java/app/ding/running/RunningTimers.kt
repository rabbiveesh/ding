package app.ding.running

import android.content.Context
import app.ding.core.RunBook
import app.ding.core.RunningTimer
import app.ding.core.Timer
import java.util.TimeZone
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update

/**
 * The timers going on this phone. The rules (what is running, what is ringing, when the
 * next one rings) are the core's [RunBook]; this keeps the phone in step with it after
 * every change: the exact alarm for the next ring, and the service that shows the
 * countdowns and rings.
 */
class RunningTimers(private val context: Context, private val book: RunBook) {
    private val changes = MutableStateFlow(0L)

    /** How many stored saves of run history couldn't be read. */
    val unreadableSaves: UInt = book.unreadableSaves()

    fun running(): List<RunningTimer> = book.running(now())

    /**
     * The running timers, again after every change and whenever one starts ringing. The
     * countdowns themselves are left to whoever shows them.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun updates(): Flow<List<RunningTimer>> = changes.flatMapLatest {
        flow {
            while (true) {
                val now = now()
                emit(book.running(now))
                val next = book.nextRingMs(now) ?: awaitCancellation()
                delay((next - now).toLong().coerceAtLeast(0))
            }
        }
    }

    /** Starts a one-off timer right away; a blank name means none. */
    fun startOneOff(name: String?, durationSecs: UInt): RunningTimer = changing {
        val now = now()
        book.startOneOff(name, durationSecs, now, utcOffsetMins(now))
    }

    /** Starts a saved timer right away. */
    fun start(timer: Timer): RunningTimer = changing {
        val now = now()
        book.startTimer(timer, now, utcOffsetMins(now))
    }

    fun addTime(runId: String, secs: UInt): RunningTimer = changing { book.addTime(runId, secs, now()) }

    /** Stops a running timer, or dismisses a ringing one. */
    fun stop(runId: String) = changing { book.stop(runId, now()) }

    /** Brings the phone in step with the runs: the next ring's alarm, and the service. */
    fun refresh() {
        val now = now()
        RingAlarm.set(context, book.nextRingMs(now))
        RunningTimersService.refresh(context, anyRunning = book.running(now).isNotEmpty())
        changes.update { it + 1 }
    }

    private fun <T> changing(block: () -> T): T = block().also { refresh() }

    private fun now() = System.currentTimeMillis().toDouble()

    private fun utcOffsetMins(now: Double) = TimeZone.getDefault().getOffset(now.toLong()) / 60_000
}
