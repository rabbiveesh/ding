package app.ding.ui

import android.text.format.DateFormat
import android.text.format.DateUtils
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TopAppBar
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
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.ding.R
import app.ding.core.Alarm
import app.ding.core.AlarmClash
import app.ding.core.AlarmOnPhone
import app.ding.core.AlarmVersion
import app.ding.core.DingException
import app.ding.core.Kind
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
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** The alarms screen's state. */
class AlarmsViewModel(
    private val alarms: PhoneAlarms,
    private val setBook: SetBook,
    private val sharing: Sharing,
    tookIn: Flow<Long>
) : ViewModel() {
    private val _list = MutableStateFlow(alarms.alarms())

    /** Every alarm, with whether and when it rings on this phone. */
    val list: StateFlow<List<AlarmOnPhone>> = _list.asStateFlow()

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
            tookIn.collect {
                refresh()
                lookedAt()
            }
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AlarmsScreen(viewModel: AlarmsViewModel, onBack: () -> Unit) {
    val alarms by viewModel.list.collectAsStateWithLifecycle()
    val sets by viewModel.sets.collectAsStateWithLifecycle()
    val error by viewModel.error.collectAsStateWithLifecycle()
    val clashes by viewModel.clashes.collectAsStateWithLifecycle()
    val deletedWhileEdited by viewModel.deletedWhileEdited.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf<AlarmEditing?>(null) }
    var picking by remember { mutableStateOf<AlarmClash?>(null) }
    val news by viewModel.news.collectAsStateWithLifecycle()
    LifecycleResumeEffect(Unit) {
        viewModel.refresh()
        viewModel.lookedAt()
        onPauseOrDispose { }
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.alarms)) },
                navigationIcon = { TextButton(onClick = onBack) { Text(stringResource(R.string.back)) } }
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(onClick = {
                editing = AlarmEditing.New
            }) { Text(stringResource(R.string.new_alarm)) }
        }
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp)) {
            error?.let { item { Text(it, color = MaterialTheme.colorScheme.error) } }
            items(deletedWhileEdited, key = { "deleted/${it.id}" }) { alarm ->
                DeletedWhileEdited(
                    alarmTitle(alarm.name, alarm.minuteOfDay),
                    onKeepDeleted = { viewModel.keepDeleted(alarm) },
                    onRestore = { viewModel.restore(alarm) }
                )
            }
            if (alarms.isEmpty()) {
                item {
                    Text(stringResource(R.string.no_alarms_yet), Modifier.padding(vertical = 16.dp))
                }
            }
            items(alarms, key = { it.alarm.id }) { onPhone ->
                AlarmRow(
                    onPhone,
                    sets,
                    clash = clashes.firstOrNull { it.alarmId == onPhone.alarm.id },
                    isNew = onPhone.alarm.id in news,
                    onPickVersion = { picking = it },
                    onEdit = { editing = AlarmEditing.Existing(onPhone.alarm) },
                    onRingHere = { viewModel.setRingHere(onPhone.alarm, it) }
                )
            }
        }
    }
    picking?.let { clash ->
        VersionsDialog(
            clash.versions,
            record = { it.alarm },
            describe = { alarm ->
                listOfNotNull(
                    formatTimeOfDay(alarm.minuteOfDay),
                    alarm.name,
                    days(alarm.weekdays),
                    sets.find { it.id == alarm.setId }?.name
                ).joinToString(stringResource(R.string.list_separator))
            },
            onPick = {
                viewModel.settle(it)
                picking = null
            },
            onDismiss = { picking = null }
        )
    }
    when (val what = editing) {
        null -> Unit
        AlarmEditing.New -> AlarmEditor(
            existing = null,
            sets = sets,
            onSave = {
                viewModel.add(it)
                editing = null
            },
            onDelete = null,
            onDismiss = { editing = null }
        )
        is AlarmEditing.Existing -> AlarmEditor(
            existing = what.alarm,
            sets = sets,
            onSave = {
                viewModel.save(what.alarm, it)
                editing = null
            },
            onDelete = {
                viewModel.delete(what.alarm)
                editing = null
            },
            onDismiss = { editing = null }
        )
    }
}

private sealed interface AlarmEditing {
    data object New : AlarmEditing

    data class Existing(val alarm: Alarm) : AlarmEditing
}

@Composable
private fun AlarmRow(
    onPhone: AlarmOnPhone,
    sets: List<Set>,
    clash: AlarmClash?,
    isNew: Boolean,
    onPickVersion: (AlarmClash) -> Unit,
    onEdit: () -> Unit,
    onRingHere: (Boolean) -> Unit
) {
    val context = LocalContext.current
    val alarm = onPhone.alarm
    val details = listOfNotNull(
        alarm.name,
        days(alarm.weekdays),
        sets.find { it.id == alarm.setId }?.name,
        onPhone.nextRingMs?.let {
            stringResource(
                R.string.next_ring,
                DateUtils.formatDateTime(
                    context,
                    it.toLong(),
                    DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_ABBREV_WEEKDAY or DateUtils.FORMAT_SHOW_TIME
                )
            )
        }
    )
    ListItem(
        modifier = Modifier.clickable(onClick = onEdit),
        headlineContent = { Text(formatTimeOfDay(alarm.minuteOfDay), style = MaterialTheme.typography.displaySmall) },
        supportingContent = {
            Column {
                details.forEach { Text(it) }
                clash?.let { VersionsMarker { onPickVersion(it) } }
                if (isNew) NewMark()
                Text(stringResource(R.string.ring_on_this_phone), style = MaterialTheme.typography.labelMedium)
            }
        },
        trailingContent = { Switch(checked = onPhone.ringHere, onCheckedChange = onRingHere) }
    )
}

/** "Mon, Wed, Fri", "Every day", or "Once". */
@Composable
private fun days(weekdays: List<Weekday>): String = when (weekdays.size) {
    0 -> stringResource(R.string.once)
    7 -> stringResource(R.string.every_day)
    else -> weekdays.joinToString(stringResource(R.string.list_separator)) { dayName(it) }
}

private fun dayName(day: Weekday): String =
    DayOfWeek.of(day.ordinal + 1).getDisplayName(TextStyle.SHORT, Locale.getDefault())

/** Edits an alarm: an [existing] one, or a new one. */
@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun AlarmEditor(
    existing: Alarm?,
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
    var setId by rememberSaveable { mutableStateOf(existing?.setId) }
    var sound by remember { mutableStateOf(existing?.sound) }
    var pickingSound by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (existing == null) R.string.new_alarm else R.string.edit_alarm)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
                    ListItem(
                        modifier = Modifier.clickable { setId = set?.id },
                        leadingContent = { RadioButton(selected = set?.id == setId, onClick = null) },
                        headlineContent = { Text(set?.name ?: stringResource(R.string.no_set)) }
                    )
                }
                ListItem(
                    modifier = Modifier.clickable { pickingSound = true },
                    headlineContent = { Text(stringResource(R.string.sound)) },
                    supportingContent = { Text(sound?.title(context) ?: stringResource(R.string.sound_of_set)) }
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
