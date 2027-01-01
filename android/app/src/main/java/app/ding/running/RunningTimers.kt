package app.ding.running

import app.ding.core.RunBook
import app.ding.core.RunningTimer
import app.ding.core.SentTimer
import app.ding.core.Timer
import app.ding.core.TimersWidget
import java.util.TimeZone

/** Starting and changing timers on this phone. The rules are the core's [RunBook]. */
class RunningTimers(private val book: RunBook, private val rings: Rings) {
    /** How many stored saves of run history couldn't be read. */
    val unreadableSaves: UInt = book.unreadableSaves()

    fun running(): List<RunningTimer> = book.running(now())

    /** The steps of series waiting their turn, first to start first. */
    fun waiting(): List<RunningTimer> = book.waiting(now())

    /** What the timers widget shows, given the saved timers. */
    fun widget(saved: List<Timer>): TimersWidget = book.timersWidget(saved, now())

    /** The durations to offer as one tap, in seconds, shortest first. */
    fun quickStarts(): List<UInt> = book.quickStarts(now())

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

    /** Runs [timers] as a series: the first now, each of the rest when the one before it ends. */
    fun startSeries(timers: List<Timer>) = changing {
        val now = now()
        book.startSeries(timers, now, utcOffsetMins(now))
    }

    fun addTime(runId: String, secs: UInt): RunningTimer = changing { book.addTime(runId, secs, now()) }

    /** Pauses a running timer: its time stops and it doesn't ring until resumed. */
    fun pause(runId: String): RunningTimer = changing { book.pause(runId, now()) }

    /** Resumes a paused timer from what it had left. */
    fun resume(runId: String): RunningTimer = changing { book.resume(runId, now()) }

    /** Stops a running timer, or dismisses a ringing one. */
    fun stop(runId: String) = changing { book.stop(runId, now()) }

    /** The offer of the running timer [runId] to the household, from [from] (their name as it shows). */
    fun send(runId: String, from: String): SentTimer = book.send(runId, from, now())

    /**
     * Takes a timer sent by the household: it carries on here from where its countdown is.
     * [seen] is the saved timer it is a run of, if this phone can see it.
     */
    fun take(sent: SentTimer, seen: Timer?): RunningTimer = changing {
        val now = now()
        book.take(sent, seen, now, utcOffsetMins(now))
    }

    private fun <T> changing(block: () -> T): T = block().also { rings.refresh() }

    private fun now() = System.currentTimeMillis().toDouble()

    private fun utcOffsetMins(now: Double) = TimeZone.getDefault().getOffset(now.toLong()) / 60_000
}
