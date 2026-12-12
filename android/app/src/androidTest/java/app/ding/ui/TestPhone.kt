package app.ding.ui

import android.content.Context
import app.ding.core.AlarmBook
import app.ding.core.RecentBook
import app.ding.core.RunBook
import app.ding.core.SetBook
import app.ding.core.Sharing
import app.ding.core.TimerBook
import app.ding.data.FileChangeStore
import app.ding.running.PhoneAlarms
import app.ding.running.Rings
import app.ding.running.RunningTimers
import java.io.File
import java.util.UUID
import kotlinx.coroutines.flow.emptyFlow

/** A phone's books in a fresh folder of their own (not the app's), opened the way the app opens its own. */
class TestPhone(context: Context) {
    private val dir = File(context.cacheDir, "test-phone-${UUID.randomUUID()}")
    private val store = FileChangeStore(dir)
    val sharing: Sharing = Sharing.open(store, DEVICE)
    val timers: TimerBook = TimerBook.open(store, DEVICE, sharing)
    private val runBook: RunBook = RunBook.open(store, DEVICE)
    val sets: SetBook = SetBook.open(sharing, timers)
    private val alarmBook: AlarmBook = AlarmBook.open(store, DEVICE, sets)
    private val recents: RecentBook = RecentBook.open(store, DEVICE, runBook, timers)
    private val rings = Rings(context, runBook, alarmBook)
    val running = RunningTimers(runBook, rings)
    val alarms = PhoneAlarms(alarmBook, rings)

    fun timersModel() = TimersViewModel(timers, sets, running, rings, recents, sharing, emptyFlow())

    fun setsModel() = SetsViewModel(sets, sharing, emptyFlow())

    fun alarmsModel() = AlarmsViewModel(alarms, sets, sharing, emptyFlow())

    fun now() = System.currentTimeMillis().toDouble()

    /** Nothing a test started keeps ringing, or keeps an alarm set, after it; and its folder goes. */
    fun callOffEverything() {
        (running.running() + running.waiting()).forEach { running.stop(it.runId) }
        alarms.alarms().forEach { alarms.delete(it.alarm.id) }
        dir.deleteRecursively()
    }

    private companion object {
        const val DEVICE = "test-phone"
    }
}
