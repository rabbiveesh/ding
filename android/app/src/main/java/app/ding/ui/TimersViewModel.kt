package app.ding.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.ding.core.DingException
import app.ding.core.RunningTimer
import app.ding.core.Timer
import app.ding.core.TimerBook
import app.ding.running.RunningTimers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn

/** The main screen's state: what the core says, plus what to tell the user. */
class TimersViewModel(private val book: TimerBook, private val runs: RunningTimers) : ViewModel() {
    private val _timers = MutableStateFlow(book.timers())
    val timers: StateFlow<List<Timer>> = _timers.asStateFlow()

    /** The timers going now, soonest to ring first. */
    val running: StateFlow<List<RunningTimer>> =
        runs.updates().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), runs.running())

    private val _error = MutableStateFlow<String?>(null)

    /** The last failure, as the user should read it. */
    val error: StateFlow<String?> = _error.asStateFlow()

    /** How many saved entries this version of the app couldn't read. */
    val unreadableSaves: UInt = book.unreadableSaves() + runs.unreadableSaves

    fun save(name: String, minutes: UInt) = edit { book.addTimer(name, minutes * 60u, now()) }

    fun delete(timer: Timer) = edit { book.deleteTimer(timer.id, now()) }

    /** Starts a one-off timer; the name is optional. */
    fun startOneOff(name: String, minutes: UInt) = edit { runs.startOneOff(name, minutes * 60u) }

    fun start(timer: Timer) = edit { runs.start(timer) }

    fun addMinute(timer: RunningTimer) = edit { runs.addTime(timer.runId, 60u) }

    /** Stops a running timer, or dismisses a ringing one. */
    fun stop(timer: RunningTimer) = edit { runs.stop(timer.runId) }

    private fun edit(block: () -> Unit) {
        try {
            block()
            _error.value = null
        } catch (e: DingException) {
            _error.value = e.userMessage
        }
        _timers.value = book.timers()
    }

    private fun now() = System.currentTimeMillis().toDouble()
}
