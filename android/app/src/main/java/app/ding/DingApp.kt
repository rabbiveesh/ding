package app.ding

import android.app.Application
import app.ding.core.TimerBook
import app.ding.core.TimerBookException
import app.ding.data.FileChangeStore
import app.ding.data.deviceId
import java.io.File

/** This phone's saved timers, opened from its change log, or why they couldn't be. */
sealed interface OpenedTimerBook {
    data class Ready(
        val book: TimerBook,
    ) : OpenedTimerBook

    data class Failed(
        val error: TimerBookException,
    ) : OpenedTimerBook
}

class DingApp : Application() {
    /** Opened once, the first time it's needed. */
    val timerBook: OpenedTimerBook by lazy {
        try {
            OpenedTimerBook.Ready(TimerBook.open(FileChangeStore(File(filesDir, "changes")), deviceId(this)))
        } catch (e: TimerBookException) {
            OpenedTimerBook.Failed(e)
        }
    }
}
