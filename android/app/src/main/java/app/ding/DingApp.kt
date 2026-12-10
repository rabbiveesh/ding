package app.ding

import android.app.Application
import android.content.Context
import app.ding.core.AlarmBook
import app.ding.core.DingException
import app.ding.core.RecentBook
import app.ding.core.RunBook
import app.ding.core.SetBook
import app.ding.core.TimerBook
import app.ding.data.DeviceId
import app.ding.data.FileChangeStore
import app.ding.data.PhoneStorage
import app.ding.running.PhoneAlarms
import app.ding.running.RingNotifications
import app.ding.running.Rings
import app.ding.running.RunningTimers

/** This phone's timers, sets, runs, recents and alarms, opened from their change logs, or why they couldn't be. */
sealed interface OpenedBooks {
    data class Ready(
        val timers: TimerBook,
        val sets: SetBook,
        val running: RunningTimers,
        val recents: RecentBook,
        val alarms: PhoneAlarms,
        val rings: Rings
    ) : OpenedBooks

    data class Failed(val error: DingException) : OpenedBooks
}

class DingApp : Application() {
    /** Opened once, the first time it's needed, from device-protected storage (so also before the first unlock). */
    val books: OpenedBooks by lazy {
        try {
            val store = FileChangeStore(PhoneStorage.changes(this))
            val device = DeviceId.of(this)
            val timers = TimerBook.open(store, device)
            val runs = RunBook.open(store, device)
            val sets = SetBook.open(store, device, timers)
            val alarms = AlarmBook.open(store, device, sets)
            val rings = Rings(this, runs, alarms)
            OpenedBooks.Ready(
                timers,
                sets,
                RunningTimers(runs, rings),
                RecentBook.open(store, device, runs, timers),
                PhoneAlarms(alarms, rings),
                rings
            )
        } catch (e: DingException) {
            OpenedBooks.Failed(e)
        }
    }

    override fun onCreate() {
        super.onCreate()
        // JNA (under the UniFFI bindings) wants a temporary folder; the default one is in
        // credential-protected storage, which isn't there before the first unlock.
        System.setProperty("jna.tmpdir", PhoneStorage.of(this).cacheDir.path)
        PhoneStorage.moveOldData(this)
        RingNotifications.createChannels(this)
    }
}

private fun Context.ready() = (applicationContext as DingApp).books as? OpenedBooks.Ready

/* Each of these is there unless this phone's data couldn't be opened at all. */

fun Context.runningTimers(): RunningTimers? = ready()?.running

fun Context.phoneAlarms(): PhoneAlarms? = ready()?.alarms

fun Context.rings(): Rings? = ready()?.rings

fun Context.sets(): SetBook? = ready()?.sets
