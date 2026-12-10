package app.ding.ui

import androidx.lifecycle.ViewModel
import app.ding.core.Timer
import app.ding.core.TimerBook
import app.ding.core.TimerBookException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The saved-timers screen's state: what the core says, plus what to tell the user. */
class TimersViewModel(
    private val book: TimerBook,
) : ViewModel() {
    private val _timers = MutableStateFlow(book.timers())
    val timers: StateFlow<List<Timer>> = _timers.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)

    /** The last failure, as the user should read it. */
    val error: StateFlow<String?> = _error.asStateFlow()

    /** A standing notice about saved entries that couldn't be read. */
    val unreadableNotice: String? = unreadableSavesMessage(book.unreadableSaves())

    fun add(
        name: String,
        minutes: UInt,
    ) = edit { book.addTimer(name, minutes * 60u, now()) }

    fun delete(timer: Timer) = edit { book.deleteTimer(timer.id, now()) }

    private fun edit(block: () -> Unit) {
        try {
            block()
            _error.value = null
        } catch (e: TimerBookException) {
            _error.value = e.userMessage()
        }
        _timers.value = book.timers()
    }

    private fun now() = System.currentTimeMillis().toDouble()
}
