package app.ding.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.ding.R
import app.ding.core.DingException
import app.ding.core.Kind
import app.ding.core.OneTap
import app.ding.core.Recent
import app.ding.core.RecentBook
import app.ding.core.RunningTimer
import app.ding.core.SaidTimer
import app.ding.core.Set
import app.ding.core.SetBook
import app.ding.core.Sharing
import app.ding.core.Timer
import app.ding.core.TimerBook
import app.ding.core.TimerClash
import app.ding.core.TimerVersion
import app.ding.core.oneTaps as oneTapRow
import app.ding.running.Rings
import app.ding.running.RunningTimers
import app.ding.sync.SentTimers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** The main screen's state: what the core says, plus what to tell the user. */
class TimersViewModel(
    private val book: TimerBook,
    private val setBook: SetBook,
    private val runs: RunningTimers,
    private val rings: Rings,
    private val recentBook: RecentBook,
    private val sharing: Sharing,
    tookIn: Flow<Long>,
    private val household: Household = Household.NONE
) : ViewModel() {
    /** Sending running timers to the household, as the app reaches it. */
    class Household(val canSend: () -> Boolean, val send: suspend (RunningTimer) -> SentTimers.Outcome) {
        companion object {
            val NONE = Household({ false }, { SentTimers.Outcome.NoHousehold })
        }
    }

    private val _timers = MutableStateFlow(book.timers())
    val timers: StateFlow<List<Timer>> = _timers.asStateFlow()

    private val _clashes = MutableStateFlow(book.clashes())

    /** Timers changed in the same way on two phones at once: the versions to pick from. */
    val clashes: StateFlow<List<TimerClash>> = _clashes.asStateFlow()

    private val _deletedWhileEdited = MutableStateFlow(book.deletedWhileEdited())

    /** Timers deleted on one phone while another was changing them: stay deleted, or come back? */
    val deletedWhileEdited: StateFlow<List<Timer>> = _deletedWhileEdited.asStateFlow()

    private val _sets = MutableStateFlow(setBook.sets())

    /** The sets, by name, for grouping and moving timers. They change on the sets screen. */
    val sets: StateFlow<List<Set>> = _sets.asStateFlow()

    fun refreshSets() {
        _sets.value = setBook.sets()
    }

    /** The timers going now, soonest to ring first. */
    val running: StateFlow<List<RunningTimer>> =
        rings.updates().map { it.timers }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), runs.running())

    /** The steps of series waiting their turn, first to start first. */
    val waiting: StateFlow<List<RunningTimer>> =
        rings.updates()
            .map { runs.waiting() }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), runs.waiting())

    private val answers = MutableStateFlow(0)

    /** One-off timers run lately, last first, with whether to suggest saving each. */
    val recents: StateFlow<List<Recent>> =
        combine(running, timers, answers) { _, _, _ -> recentBook.recents(now()) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), recentBook.recents(now()))

    private val _news = MutableStateFlow(emptySet<String>())

    /** Timers the other person added or changed since the user last looked. */
    val news: StateFlow<kotlin.collections.Set<String>> = _news.asStateFlow()

    /** The user is looking at the timers: what's new is marked, and counts as seen. */
    fun lookedAt() {
        try {
            _news.value += sharing.takeNews(Kind.TIMERS)
        } catch (_: DingException) {
            // Only the marks are lost.
        }
        checkNews()
    }

    private val _setsHaveNews = MutableStateFlow(false)

    /** Whether the other person added or changed timers, sets or alarms since the user last looked. */
    val setsHaveNews: StateFlow<Boolean> = _setsHaveNews.asStateFlow()

    /** Reads again whether there is news, for the dot on the Sets tab. */
    fun checkNews() {
        _setsHaveNews.value = try {
            listOf(Kind.TIMERS, Kind.SETS, Kind.ALARMS).any(sharing::hasNews)
        } catch (_: DingException) {
            false
        }
    }

    private val _error = MutableStateFlow<String?>(null)

    /** The last failure, as the user should read it. */
    val error: StateFlow<String?> = _error.asStateFlow()

    /** How many saved entries this version of the app couldn't read. */
    val unreadableSaves: UInt =
        book.unreadableSaves() + setBook.unreadableSaves() + runs.unreadableSaves + recentBook.unreadableSaves()

    /** The durations to offer as one tap: those run most often lately, in seconds, shortest first. */
    val quickStarts: StateFlow<List<UInt>> =
        running.map { runs.quickStarts() }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), runs.quickStarts())

    /** The one row of one-tap starts: the recents, then the usual durations no recent already starts. */
    val oneTaps: StateFlow<List<OneTap>> =
        combine(recents, quickStarts) { recent, usual -> oneTapRow(recent, usual) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), oneTapRow(recents.value, quickStarts.value))

    /** Saves a new timer, in the set [setId] (or in none). */
    fun add(name: String, minutes: UInt, setId: String?) = edit { book.addTimer(name, minutes * 60u, setId, now()) }

    fun edit(timer: Timer) = edit { book.editTimer(timer, now()) }

    fun delete(timer: Timer) = edit { book.deleteTimer(timer.id, now()) }

    /** Starts a one-off timer; the name is optional. */
    fun startOneOff(name: String, minutes: UInt) = edit { runs.startOneOff(name, minutes * 60u) }

    fun start(timer: Timer) = edit { runs.start(timer) }

    /** Starts a timer as understood from what the user said (and changed). */
    fun startSaid(said: SaidTimer) = edit { runs.startOneOff(said.name, said.secs) }

    /** Runs [timers] one after another, each starting when the one before it ends. */
    fun startSeries(timers: List<Timer>) = edit { runs.startSeries(timers) }

    /** Saves [ids] as the order their timers are shown and run in. */
    fun reorder(ids: List<String>) = edit { book.reorder(ids, now()) }

    /** Calls off the steps of series that haven't started yet. */
    fun callOffWaiting() = edit { waiting.value.forEach { runs.stop(it.runId) } }

    /** Runs a one-tap start: again under the same name, for the same length. */
    fun start(tap: OneTap) = edit { runs.startOneOff(tap.name, tap.durationSecs) }

    /** Saves a recent as a timer named [name], in the set [setId] (or in none). */
    fun save(recent: Recent, name: String, setId: String?) = edit {
        recentBook.save(recent, name, setId, now())
        answers.value++
    }

    /** "Not now" to saving a recent. */
    fun decline(recent: Recent) = edit {
        recentBook.decline(recent, now())
        answers.value++
    }

    /** Picks one of two versions of a timer. */
    fun settle(version: TimerVersion) = edit { book.settle(version.changeId, now()) }

    /** Brings back a timer deleted on another phone while it was being changed. */
    fun restore(timer: Timer) = edit { book.restore(timer.id, now()) }

    /** Agrees that a timer deleted while it was being changed stays deleted. */
    fun keepDeleted(timer: Timer) = delete(timer)

    fun addMinute(timer: RunningTimer) = edit { runs.addTime(timer.runId, 60u) }

    /** Pauses a running timer, or resumes a paused one. */
    fun togglePause(timer: RunningTimer) = edit {
        if (timer.paused) runs.resume(timer.runId) else runs.pause(timer.runId)
    }

    private val _canSend = MutableStateFlow(household.canSend())

    /** Whether running timers can be sent to a household (signed in, and in one). */
    val canSend: StateFlow<Boolean> = _canSend.asStateFlow()

    private val _sendNote = MutableStateFlow<Int?>(null)

    /** How the last send went, as a string resource to show; none before one, or once read. */
    val sendNote: StateFlow<Int?> = _sendNote.asStateFlow()

    /** Sends a running timer to the household: it shows on their phones, to take. */
    fun send(timer: RunningTimer) {
        viewModelScope.launch {
            _sendNote.value = when (val outcome = household.send(timer)) {
                is SentTimers.Outcome.Sent -> if (outcome.phones >
                    0
                ) {
                    R.string.timer_sent
                } else {
                    R.string.timer_sent_nowhere
                }

                SentTimers.Outcome.NoHousehold -> R.string.timer_send_no_household

                SentTimers.Outcome.Offline -> R.string.timer_send_offline

                is SentTimers.Outcome.Refused -> {
                    _error.value = outcome.message
                    null
                }
            }
        }
    }

    /** The note on the last send has been seen. */
    fun sendNoteSeen() {
        _sendNote.value = null
    }

    /** Stops a running timer, or dismisses a ringing one. */
    fun stop(timer: RunningTimer) = edit { runs.stop(timer.runId) }

    private fun edit(block: () -> Unit) {
        try {
            block()
            _error.value = null
        } catch (e: DingException) {
            _error.value = e.userMessage
        }
        readTimers()
        // Saved timers changed (or a run did): the widget shows both.
        rings.refresh()
    }

    private fun readTimers() {
        _timers.value = book.timers()
        _clashes.value = book.clashes()
        _deletedWhileEdited.value = book.deletedWhileEdited()
    }

    private fun now() = System.currentTimeMillis().toDouble()

    init {
        // Other phones' saves arrived: read everything again.
        viewModelScope.launch {
            tookIn.collect {
                _canSend.value = household.canSend()
                refreshSets()
                answers.value++
                readTimers()
                checkNews()
            }
        }
    }
}
