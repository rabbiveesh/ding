package app.ding

import android.app.Application
import android.content.Context
import app.ding.core.DingException
import app.ding.core.RecentBook
import app.ding.core.RunBook
import app.ding.core.SetBook
import app.ding.core.TimerBook
import app.ding.data.FileChangeStore
import app.ding.data.deviceId
import app.ding.running.RunningTimers
import app.ding.running.TimerNotifications
import java.io.File

/** This phone's saved timers and runs, opened from their change logs, or why they couldn't be. */
sealed interface OpenedBooks {
    data class Ready(val timers: TimerBook, val sets: SetBook, val running: RunningTimers, val recents: RecentBook) :
        OpenedBooks

    data class Failed(val error: DingException) : OpenedBooks
}

class DingApp : Application() {
    /** Opened once, the first time it's needed. */
    val books: OpenedBooks by lazy {
        try {
            val store = FileChangeStore(File(filesDir, "changes"))
            val device = deviceId(this)
            val timers = TimerBook.open(store, device)
            val runs = RunBook.open(store, device)
            OpenedBooks.Ready(
                timers,
                SetBook.open(store, device, timers),
                RunningTimers(this, runs),
                RecentBook.open(store, device, runs, timers)
            )
        } catch (e: DingException) {
            OpenedBooks.Failed(e)
        }
    }

    override fun onCreate() {
        super.onCreate()
        TimerNotifications.createChannels(this)
    }
}

/** The running timers, unless this phone's data couldn't be opened at all. */
fun Context.runningTimers(): RunningTimers? = ((applicationContext as DingApp).books as? OpenedBooks.Ready)?.running
