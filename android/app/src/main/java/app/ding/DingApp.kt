package app.ding

import android.app.Application
import app.ding.core.TimerBook
import app.ding.data.FileChangeStore
import app.ding.data.deviceId
import java.io.File

class DingApp : Application() {
    /** This phone's saved timers, read from its change log once at startup. */
    val timerBook: TimerBook by lazy {
        TimerBook.open(FileChangeStore(File(filesDir, "changes")), deviceId(this))
    }
}
