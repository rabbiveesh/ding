package app.ding.ui

import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.ding.R
import app.ding.core.Alarm
import app.ding.core.AlarmClash
import app.ding.core.AlarmOnPhone
import app.ding.core.AlarmTime
import app.ding.core.AlarmVersion
import app.ding.core.DingException
import app.ding.core.Kind
import app.ding.core.SaidAlarm
import app.ding.core.Set
import app.ding.core.SetBook
import app.ding.core.Sharing
import app.ding.core.Sound
import app.ding.core.Weekday
import app.ding.running.PhoneAlarms
import app.ding.sounds.title
import java.time.DayOfWeek
import java.time.format.TextStyle
import java.util.Locale
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** The alarms' state, shown inside their sets. */
class AlarmsViewModel(
    private val alarms: PhoneAlarms,
    private val setBook: SetBook,
    private val sharing: Sharing,
    tookIn: Flow<Long>
) : ViewModel() {
    private val _list = MutableStateFlow(alarms.alarms())

    /** Every alarm, with whether and when it rings on this phone. */
    val list: StateFlow<List<AlarmOnPhone>> = _list.asStateFlow()

    private val _learnedTimes = MutableStateFlow(alarms.learnedTimes())

    /** The times alarms were set for most often lately: one-tap picks on the pad. */
    val learnedTimes: StateFlow<List<AlarmTime>> = _learnedTimes.asStateFlow()

    private val _sets = MutableStateFlow(setBook.sets())
    val sets: StateFlow<List<Set>> = _sets.asStateFlow()

    private val _news = MutableStateFlow(emptySet<String>())

    /** What the other person added or changed since the user last looked. */
    val news: StateFlow<kotlin.collections.Set<String>> = _news.asStateFlow()

    /** The user is looking: what's new is marked, and counts as seen. */
    fun lookedAt() {
        try {
            _news.value += sharing.takeNews(Kind.ALARMS)
        } catch (_: DingException) {
            // Only the marks are lost.
        }
    }

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    private val _clashes = MutableStateFlow(alarms.clashes())

    /** Alarms changed in the same way on two phones at once: the versions to pick from. */
    val clashes: StateFlow<List<AlarmClash>> = _clashes.asStateFlow()

    private val _deletedWhileEdited = MutableStateFlow(alarms.deletedWhileEdited())

    /** Alarms deleted on one phone while another was changing them. */
    val deletedWhileEdited: StateFlow<List<Alarm>> = _deletedWhileEdited.asStateFlow()

    /** Reads again: next rings move on as time passes, and sets change on their screen. */
    fun refresh() {
        _list.value = alarms.alarms()
        _learnedTimes.value = alarms.learnedTimes()
        _sets.value = setBook.sets()
        _clashes.value = alarms.clashes()
        _deletedWhileEdited.value = alarms.deletedWhileEdited()
    }

    fun settle(version: AlarmVersion) = edit { alarms.settle(version.changeId) }

    fun restore(alarm: Alarm) = edit { alarms.restore(alarm.id) }

    fun keepDeleted(alarm: Alarm) = delete(alarm)

    fun add(draft: AlarmDraft) = edit {
        alarms.add(draft.name, draft.minuteOfDay, draft.weekdays, draft.setId, draft.sound)
    }

    fun save(alarm: Alarm, draft: AlarmDraft) = edit {
        alarms.edit(
            alarm.copy(
                name = draft.name,
                minuteOfDay = draft.minuteOfDay,
                weekdays = draft.weekdays,
                setId = draft.setId,
                sound = draft.sound
            )
        )
    }

    fun delete(alarm: Alarm) = edit { alarms.delete(alarm.id) }

    fun setRingHere(alarm: Alarm, on: Boolean) = edit { alarms.setRingHere(alarm.id, on) }

    /** Skips the alarm's next ring, or undoes that if it is skipped. */
    fun toggleSkip(onPhone: AlarmOnPhone) = edit {
        if (onPhone.skippedRingMs != null) alarms.undoSkip(onPhone.alarm.id) else alarms.skipOnce(onPhone.alarm.id)
    }

    private val _justSet = MutableStateFlow<String?>(null)

    /** The alarm just set from the pad, for its "Alarm set" card (while it still exists). */
    val justSet: StateFlow<AlarmOnPhone?> = combine(_justSet, _list) { id, list -> list.find { it.alarm.id == id } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Sets a one-time alarm, in no set, at a time picked on the pad, named [name] if not blank. */
    fun setFromPad(time: AlarmTime, name: String) = edit {
        _justSet.value = alarms.add(name.ifBlank { null }, time.minuteOfDay, emptyList(), null, null).id
    }

    /** Names the alarm just set (a blank name: none). */
    fun nameJustSet(name: String) = changeJustSet { it.copy(name = name.trim().ifBlank { null }) }

    /** Sets an alarm as understood from what the user said (and changed), shown as just set. */
    fun setSaid(said: SaidAlarm) = edit {
        _justSet.value = alarms.add(said.name, said.minuteOfDay, said.weekdays, said.setId, null, said.onDay).id
    }

    /** Takes back the alarm just set. */
    fun undoJustSet() {
        val id = _justSet.value ?: return
        _justSet.value = null
        edit { alarms.delete(id) }
    }

    /** Makes the alarm just set repeat on [weekdays] (none: once). */
    fun repeatJustSet(weekdays: List<Weekday>) = changeJustSet { it.copy(weekdays = weekdays) }

    /** Puts the alarm just set in the set [setId] (none: in no set). */
    fun keepJustSetIn(setId: String?) = changeJustSet { it.copy(setId = setId) }

    /** Done with the "Alarm set" card. */
    fun closeJustSet() {
        _justSet.value = null
    }

    private fun changeJustSet(change: (Alarm) -> Alarm) {
        val alarm = justSet.value?.alarm ?: return
        edit { alarms.edit(change(alarm)) }
    }

    private fun edit(block: () -> Unit) {
        try {
            block()
            _error.value = null
        } catch (e: DingException) {
            _error.value = e.userMessage
        }
        refresh()
    }

    init {
        viewModelScope.launch {
            tookIn.collect { refresh() }
        }
    }
}

/** What the alarm editor collects. */
data class AlarmDraft(
    val name: String?,
    val minuteOfDay: UShort,
    val weekdays: List<Weekday>,
    val setId: String?,
    val sound: Sound?
)

/** Which alarm the editor is open for: a new one (in a set, or in none), or one that exists. */
sealed interface AlarmEditing {
    data class New(val setId: String?) : AlarmEditing

    data class Existing(val alarm: Alarm) : AlarmEditing
}

/** "Mon, Wed, Fri", "Every day", or "Once". */
@Composable
fun days(weekdays: List<Weekday>): String = when (weekdays.size) {
    0 -> stringResource(R.string.once)
    7 -> stringResource(R.string.every_day)
    else -> weekdays.joinToString(stringResource(R.string.list_separator)) { dayName(it) }
}

/** A weekday's short name in the phone's language: "Mon". */
fun shortDayName(day: Weekday): String = dayName(day)

private fun dayName(day: Weekday): String =
    DayOfWeek.of(day.ordinal + 1).getDisplayName(TextStyle.SHORT, Locale.getDefault())

/** Edits an alarm: an [existing] one, or a new one in the set [newSetId]. */
@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun AlarmEditor(
    existing: Alarm?,
    newSetId: String?,
    sets: List<Set>,
    onSave: (AlarmDraft) -> Unit,
    onDelete: (() -> Unit)?,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val start = existing?.minuteOfDay?.toInt() ?: (7 * 60)
    val time = rememberTimePickerState(start / 60, start % 60, DateFormat.is24HourFormat(context))
    var name by rememberSaveable { mutableStateOf(existing?.name.orEmpty()) }
    var weekdays by remember { mutableStateOf(existing?.weekdays.orEmpty().toSet()) }
    var setId by rememberSaveable { mutableStateOf(existing?.setId ?: newSetId) }
    var sound by remember { mutableStateOf(existing?.sound) }
    var pickingSound by remember { mutableStateOf(false) }
    DingDialog(
        onDismissRequest = onDismiss,
        title = stringResource(if (existing == null) R.string.new_alarm else R.string.edit_alarm),
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TimePicker(time)
                Text(stringResource(R.string.repeat_on), style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Weekday.entries.forEach { day ->
                        FilterChip(
                            selected = day in weekdays,
                            onClick = { weekdays = if (day in weekdays) weekdays - day else weekdays + day },
                            label = { Text(dayName(day)) }
                        )
                    }
                }
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.timer_name_optional)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Text(stringResource(R.string.set), style = MaterialTheme.typography.titleSmall)
                (listOf(null) + sets).forEach { set ->
                    ChoiceRow(
                        headline = set?.name ?: stringResource(R.string.no_set),
                        onClick = { setId = set?.id },
                        leading = { RadioButton(selected = set?.id == setId, onClick = null) }
                    )
                }
                ChoiceRow(
                    headline = stringResource(R.string.sound),
                    onClick = { pickingSound = true },
                    supporting = sound?.title(context) ?: stringResource(R.string.sound_of_set)
                )
                if (onDelete != null) {
                    TextButton(onClick = onDelete, modifier = Modifier.align(Alignment.End)) {
                        Text(stringResource(R.string.delete_alarm), color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onSave(
                    AlarmDraft(
                        name = name,
                        minuteOfDay = (time.hour * 60 + time.minute).toUShort(),
                        weekdays = weekdays.sortedBy { it.ordinal },
                        setId = setId,
                        sound = sound
                    )
                )
            }) { Text(stringResource(R.string.save_timer)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } }
    )
    if (pickingSound) {
        SoundPicker(
            current = sound,
            inheritLabel = stringResource(R.string.sound_of_set),
            onPick = {
                sound = it
                pickingSound = false
            },
            onDismiss = { pickingSound = false }
        )
    }
}
