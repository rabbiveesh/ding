package app.ding.ui

import android.text.format.DateUtils
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.ding.R
import app.ding.core.AlarmClash
import app.ding.core.AlarmOnPhone
import app.ding.core.Day
import app.ding.core.DingException
import app.ding.core.Kind
import app.ding.core.RunningTimer
import app.ding.core.Set
import app.ding.core.SetBook
import app.ding.core.SetClash
import app.ding.core.SetGroup
import app.ding.core.SetVersion
import app.ding.core.Sharing
import app.ding.core.Sound
import app.ding.core.Timer
import app.ding.core.TimerClash
import app.ding.core.Vibration
import app.ding.core.groupBySet
import app.ding.core.vibrations
import app.ding.sounds.title
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import sh.calvin.reorderable.ReorderableColumn

/** The sets' state. */
class SetsViewModel(private val book: SetBook, private val sharing: Sharing, tookIn: Flow<Long>) : ViewModel() {
    private val _sets = MutableStateFlow(book.sets())
    val sets: StateFlow<List<Set>> = _sets.asStateFlow()

    private val _clashes = MutableStateFlow(book.clashes())

    /** Sets changed in the same way on two phones at once: the versions to pick from. */
    val clashes: StateFlow<List<SetClash>> = _clashes.asStateFlow()

    private val _deletedWhileEdited = MutableStateFlow(book.deletedWhileEdited())

    /** Sets deleted on one phone while another was changing them. */
    val deletedWhileEdited: StateFlow<List<Set>> = _deletedWhileEdited.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    /** The household sets can be shared with, if the user is in one. */
    val household: String? get() = sharing.households().firstOrNull()

    private val _news = MutableStateFlow(emptySet<String>())

    /** Sets the other person added or changed since the user last looked. */
    val news: StateFlow<kotlin.collections.Set<String>> = _news.asStateFlow()

    /** The user is looking: what's new is marked, and counts as seen. */
    fun lookedAt() {
        try {
            _news.value += sharing.takeNews(Kind.SETS)
        } catch (_: DingException) {
            // Only the marks are lost.
        }
    }

    fun add(name: String, sound: Sound, vibration: Vibration, shared: Boolean) = edit {
        val set = book.addSet(name, sound, vibration, now())
        if (shared) book.share(set.id, household, now())
    }

    fun save(set: Set) = edit { book.editSet(set, now()) }

    fun delete(set: Set) = edit { book.deleteSet(set.id, now()) }

    fun settle(version: SetVersion) = edit { book.settle(version.changeId, now()) }

    fun restore(set: Set) = edit { book.restore(set.id, now()) }

    fun keepDeleted(set: Set) = delete(set)

    private fun read() {
        _sets.value = book.sets()
        _clashes.value = book.clashes()
        _deletedWhileEdited.value = book.deletedWhileEdited()
    }

    private fun edit(block: () -> Unit) {
        try {
            block()
            _error.value = null
        } catch (e: DingException) {
            _error.value = e.userMessage
        }
        read()
    }

    private fun now() = System.currentTimeMillis().toDouble()

    init {
        viewModelScope.launch {
            tookIn.collect { read() }
        }
    }
}

/**
 * The Sets tab: every set as an accordion holding its timers and alarms together, then what is
 * in no set. Opening a set is where its timers start and where new timers and alarms are made.
 * Starting one says so at the foot of the screen, with [onShowNow] one tap away, and marks its
 * row as running.
 */
@Composable
fun SetsScreen(
    setsModel: SetsViewModel,
    timersModel: TimersViewModel,
    alarmsModel: AlarmsViewModel,
    onShowNow: () -> Unit
) {
    val sets by setsModel.sets.collectAsStateWithLifecycle()
    val timers by timersModel.timers.collectAsStateWithLifecycle()
    val running by timersModel.running.collectAsStateWithLifecycle()
    val waiting by timersModel.waiting.collectAsStateWithLifecycle()
    val alarms by alarmsModel.list.collectAsStateWithLifecycle()
    val errors = listOfNotNull(
        setsModel.error.collectAsStateWithLifecycle().value,
        timersModel.error.collectAsStateWithLifecycle().value,
        alarmsModel.error.collectAsStateWithLifecycle().value
    )
    val setClashes by setsModel.clashes.collectAsStateWithLifecycle()
    val timerClashes by timersModel.clashes.collectAsStateWithLifecycle()
    val alarmClashes by alarmsModel.clashes.collectAsStateWithLifecycle()
    val setsDeleted by setsModel.deletedWhileEdited.collectAsStateWithLifecycle()
    val timersDeleted by timersModel.deletedWhileEdited.collectAsStateWithLifecycle()
    val alarmsDeleted by alarmsModel.deletedWhileEdited.collectAsStateWithLifecycle()
    val news = setsModel.news.collectAsStateWithLifecycle().value +
        timersModel.news.collectAsStateWithLifecycle().value +
        alarmsModel.news.collectAsStateWithLifecycle().value
    val lookedAt = {
        setsModel.lookedAt()
        timersModel.lookedAt()
        alarmsModel.lookedAt()
    }
    LifecycleResumeEffect(Unit) {
        alarmsModel.refresh()
        lookedAt()
        onPauseOrDispose { }
    }
    // What arrives from the other phone while the user is looking counts as seen.
    LaunchedEffect(sets, timers, alarms) { lookedAt() }
    val groups = remember(sets, timers, alarms) { groupBySet(sets, timers, alarms) }
    var open by rememberSaveable { mutableStateOf(groups.firstOrNull()?.let(::groupKey)) }
    var editingSet by remember { mutableStateOf<SetEditing?>(null) }
    var editingTimer by remember { mutableStateOf<TimerEditing?>(null) }
    var editingAlarm by remember { mutableStateOf<AlarmEditing?>(null) }
    var pickingSet by remember { mutableStateOf<SetClash?>(null) }
    var pickingTimer by remember { mutableStateOf<TimerClash?>(null) }
    var pickingAlarm by remember { mutableStateOf<AlarmClash?>(null) }
    val context = LocalContext.current
    val started = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    // Says what just started, with the way to it: the Sets tab shows no countdowns of its own.
    val showNow = stringResource(R.string.show_now)
    // Read when a start is tapped, with the timer's name, so not up front like the rest.
    val resources = LocalResources.current
    val sayStarted = { message: String ->
        scope.launch {
            started.currentSnackbarData?.dismiss()
            val result = started.showSnackbar(message, actionLabel = showNow)
            if (result == SnackbarResult.ActionPerformed) onShowNow()
        }
        Unit
    }
    val noSet = stringResource(R.string.no_set)
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            Header(stringResource(R.string.sets).uppercase()) {
                OutlinedButton(shape = MaterialTheme.shapes.small, onClick = {
                    editingSet = SetEditing.New
                }) { Text(stringResource(R.string.new_set)) }
            }
            HorizontalDivider()
            LazyColumn(Modifier.fillMaxSize()) {
                items(errors) { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(16.dp)) }
                items(setsDeleted, key = { "deleted-set/${it.id}" }) { set ->
                    Box(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                        DeletedWhileEdited(set.name, { setsModel.keepDeleted(set) }, { setsModel.restore(set) })
                    }
                }
                items(timersDeleted, key = { "deleted-timer/${it.id}" }) { timer ->
                    Box(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                        DeletedWhileEdited(
                            timer.name,
                            { timersModel.keepDeleted(timer) },
                            { timersModel.restore(timer) }
                        )
                    }
                }
                items(alarmsDeleted, key = { "deleted-alarm/${it.id}" }) { alarm ->
                    Box(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                        DeletedWhileEdited(
                            alarmTitle(LocalContext.current, alarm.name, alarm.minuteOfDay),
                            { alarmsModel.keepDeleted(alarm) },
                            { alarmsModel.restore(alarm) }
                        )
                    }
                }
                if (groups.isEmpty()) {
                    item { Text(stringResource(R.string.no_sets_yet), Modifier.padding(20.dp)) }
                }
                items(groups, key = ::groupKey) { group ->
                    val key = groupKey(group)
                    val setId = group.set?.id
                    SetSection(
                        group,
                        isOpen = open == key,
                        hasNews = (listOfNotNull(setId) + group.timers.map { it.id } + group.alarms.map { it.alarm.id })
                            .any { it in news },
                        clash = setClashes.firstOrNull { it.setId == setId },
                        onToggle = { open = if (open == key) null else key },
                        onPickVersion = { pickingSet = it },
                        onEditSet = { group.set?.let { editingSet = SetEditing.Existing(it) } },
                        onAddTimer = { editingTimer = TimerEditing.New(setId) },
                        onRunInOrder = {
                            timersModel.startSeries(group.timers)
                            sayStarted(resources.getString(R.string.running_in_order, group.set?.name ?: noSet))
                        },
                        onAddAlarm = { editingAlarm = AlarmEditing.New(setId) }
                    ) {
                        group.alarms.forEach { onPhone ->
                            AlarmRow(
                                onPhone,
                                clash = alarmClashes.firstOrNull { it.alarmId == onPhone.alarm.id },
                                isNew = onPhone.alarm.id in news,
                                onPickVersion = { pickingAlarm = it },
                                onEdit = { editingAlarm = AlarmEditing.Existing(onPhone.alarm) },
                                onRingHere = { alarmsModel.setRingHere(onPhone.alarm, it) },
                                onSkip = { alarmsModel.toggleSkip(onPhone) }
                            )
                        }
                        // Shown in the order they run in; the drag handle (or, with TalkBack, the row's
                        // move up and move down actions) moves one, and the new order is saved at once.
                        var order by remember(group.timers) { mutableStateOf(group.timers) }
                        val move = { from: Int, to: Int ->
                            order = order.toMutableList().apply { add(to, removeAt(from)) }
                            timersModel.reorder(order.map { it.id })
                        }
                        ReorderableColumn(list = order, onSettle = move) { index, timer, isDragging ->
                            key(timer.id) {
                                ReorderableItem {
                                    TimerRow(
                                        timer,
                                        clash = timerClashes.firstOrNull { it.timerId == timer.id },
                                        isNew = timer.id in news,
                                        isDragging = isDragging,
                                        handle = Modifier.draggableHandle(),
                                        onMoveUp = { move(index, index - 1) }.takeIf { index > 0 },
                                        onMoveDown = { move(index, index + 1) }.takeIf { index < order.lastIndex },
                                        onPickVersion = { pickingTimer = it },
                                        onEdit = { editingTimer = TimerEditing.Existing(timer) },
                                        run = running.firstOrNull { it.timerId == timer.id },
                                        isWaiting = waiting.any { it.timerId == timer.id },
                                        onPause = {
                                            running.firstOrNull { it.timerId == timer.id }
                                                ?.let { timersModel.togglePause(it) }
                                        },
                                        onStart = {
                                            timersModel.start(timer)
                                            sayStarted(resources.getString(R.string.started_named, timer.name))
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
                item { Spacer(Modifier.height(24.dp)) }
            }
        }
        SnackbarHost(started, Modifier.align(Alignment.BottomCenter))
    }
    pickingSet?.let { clash ->
        VersionsDialog(
            clash.versions,
            record = { it.set },
            describe = { set ->
                listOf(set.name, set.sound.title(context), stringResource(set.vibration.title()))
                    .joinToString(stringResource(R.string.list_separator))
            },
            onPick = {
                setsModel.settle(it)
                pickingSet = null
            },
            onDismiss = { pickingSet = null }
        )
    }
    pickingTimer?.let { clash ->
        VersionsDialog(
            clash.versions,
            record = { it.timer },
            describe = { timer ->
                listOfNotNull(
                    timer.name,
                    formatDuration(timer.durationSecs),
                    sets.find { it.id == timer.setId }?.name,
                    timer.position?.let { stringResource(R.string.place_in_order, it.toInt() + 1) }
                ).joinToString(stringResource(R.string.list_separator))
            },
            onPick = {
                timersModel.settle(it)
                pickingTimer = null
            },
            onDismiss = { pickingTimer = null }
        )
    }
    pickingAlarm?.let { clash ->
        VersionsDialog(
            clash.versions,
            record = { it.alarm },
            describe = { alarm ->
                listOfNotNull(
                    formatTimeOfDay(alarm.minuteOfDay),
                    alarm.name,
                    days(alarm.weekdays),
                    sets.find { it.id == alarm.setId }?.name,
                    alarm.skippedOn?.let { skippedDay(it) }
                ).joinToString(stringResource(R.string.list_separator))
            },
            onPick = {
                alarmsModel.settle(it)
                pickingAlarm = null
            },
            onDismiss = { pickingAlarm = null }
        )
    }
    editingTimer?.let { editing ->
        TimerEditor(
            editing,
            sets,
            onAdd = { name, minutes, setId ->
                timersModel.add(name, minutes, setId)
                editingTimer = null
            },
            onSave = {
                timersModel.edit(it)
                editingTimer = null
            },
            onDelete = {
                (editing as? TimerEditing.Existing)?.let { timersModel.delete(it.timer) }
                editingTimer = null
            },
            onDismiss = { editingTimer = null }
        )
    }
    editingAlarm?.let { editing ->
        val existing = (editing as? AlarmEditing.Existing)?.alarm
        AlarmEditor(
            existing = existing,
            newSetId = (editing as? AlarmEditing.New)?.setId,
            sets = sets,
            onSave = {
                if (existing == null) alarmsModel.add(it) else alarmsModel.save(existing, it)
                editingAlarm = null
            },
            onDelete = existing?.let {
                {
                    alarmsModel.delete(it)
                    editingAlarm = null
                }
            },
            onDismiss = { editingAlarm = null }
        )
    }
    when (val what = editingSet) {
        null -> Unit

        SetEditing.New -> SetEditor(
            existing = null,
            canShare = setsModel.household != null,
            onSave = { name, sound, vibration, shared ->
                setsModel.add(name, sound, vibration, shared)
                editingSet = null
            },
            onDelete = null,
            onDismiss = { editingSet = null }
        )

        is SetEditing.Existing -> SetEditor(
            existing = what.set,
            canShare = setsModel.household != null || what.set.household != null,
            onSave = { name, sound, vibration, shared ->
                val household = if (shared) what.set.household ?: setsModel.household else null
                setsModel.save(what.set.copy(name = name, sound = sound, vibration = vibration, household = household))
                editingSet = null
            },
            onDelete = {
                setsModel.delete(what.set)
                editingSet = null
            },
            onDismiss = { editingSet = null }
        )
    }
}

/** A group's key: its set's id, or "" for the things in no set (no set has an empty id). */
private fun groupKey(group: SetGroup): String = group.set?.id.orEmpty()

/**
 * One set as an accordion: its colour, name and what it rings with; tap to open it and see its
 * alarms and timers ([content]), with + Timer, + Alarm and its sound settings.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SetSection(
    group: SetGroup,
    isOpen: Boolean,
    hasNews: Boolean,
    clash: SetClash?,
    onToggle: () -> Unit,
    onPickVersion: (SetClash) -> Unit,
    onEditSet: () -> Unit,
    onAddTimer: () -> Unit,
    onRunInOrder: () -> Unit,
    onAddAlarm: () -> Unit,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val set = group.set
    val color = setColor(set?.id)
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 76.dp)
                .clickable(onClick = onToggle)
                .padding(start = 20.dp, end = 16.dp, top = 12.dp, bottom = 12.dp)
                .height(IntrinsicSize.Min),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Box(Modifier.width(4.dp).fillMaxHeight().background(color, MaterialTheme.shapes.extraSmall))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    withNewMark(set?.name ?: stringResource(R.string.no_set), hasNews),
                    style = MaterialTheme.typography.headlineSmall
                )
                Text(
                    listOfNotNull(
                        (set?.sound?.title(context) ?: stringResource(R.string.sound_phone_alarm)),
                        set?.vibration?.let { stringResource(it.title()) },
                        set?.household?.let { stringResource(R.string.shared) }
                    ).joinToString(stringResource(R.string.summary_separator)).uppercase(),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant
                )
                clash?.let { VersionsMarker { onPickVersion(it) } }
            }
            Text(
                stringResource(if (isOpen) R.string.close_mark else R.string.open_mark),
                style = MaterialTheme.typography.displaySmall.copy(fontWeight = FontWeight.Normal),
                color = color
            )
        }
        AnimatedVisibility(isOpen) {
            Column(Modifier.padding(start = 38.dp, end = 16.dp, bottom = 14.dp)) {
                // Steps run in the order shown, which the user sets by dragging.
                if (group.timers.size > 1) {
                    Button(
                        shape = MaterialTheme.shapes.small,
                        onClick = onRunInOrder,
                        modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp)
                    ) {
                        Text(stringResource(R.string.run_in_order))
                    }
                }
                content()
                FlowRow(
                    Modifier.padding(top = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(shape = MaterialTheme.shapes.small, onClick = onAddTimer) {
                        Text(stringResource(R.string.add_timer))
                    }
                    OutlinedButton(shape = MaterialTheme.shapes.small, onClick = onAddAlarm) {
                        Text(stringResource(R.string.add_alarm))
                    }
                    if (set != null) {
                        TextButton(onClick = onEditSet) {
                            Text(stringResource(R.string.edit_set), color = colors.onSurfaceVariant)
                        }
                    }
                }
            }
        }
        HorizontalDivider()
    }
}

/**
 * A saved timer inside its set: tap it to change it, the play button to start it, or drag [handle] to move it
 * up or down the set's order. [onMoveUp] and [onMoveDown] do the same for TalkBack, as the row's
 * actions (null at the top and the bottom). While it runs ([run]), or waits its turn in a series, the row says so.
 */
@Composable
private fun TimerRow(
    timer: Timer,
    clash: TimerClash?,
    isNew: Boolean,
    isDragging: Boolean,
    handle: Modifier,
    onMoveUp: (() -> Unit)?,
    onMoveDown: (() -> Unit)?,
    run: RunningTimer?,
    isWaiting: Boolean,
    onPickVersion: (TimerClash) -> Unit,
    onEdit: () -> Unit,
    onStart: () -> Unit,
    onPause: () -> Unit
) {
    val moveUp = stringResource(R.string.move_up)
    val moveDown = stringResource(R.string.move_down)
    Row(
        Modifier
            .fillMaxWidth()
            .background(if (isDragging) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.surface)
            .heightIn(min = 60.dp)
            .clickable(onClick = onEdit)
            .semantics {
                customActions = listOfNotNull(
                    onMoveUp?.let {
                        CustomAccessibilityAction(moveUp) {
                            it()
                            true
                        }
                    },
                    onMoveDown?.let {
                        CustomAccessibilityAction(moveDown) {
                            it()
                            true
                        }
                    }
                )
            },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(
            painterResource(R.drawable.ic_drag),
            contentDescription = stringResource(R.string.move_named, timer.name),
            modifier = handle.size(32.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
        // The length goes under the name, not beside it, so a long name and a long length never fight for width.
        Column(Modifier.weight(1f)) {
            Text(timer.name, style = MaterialTheme.typography.titleMedium)
            Text(
                formatDuration(timer.durationSecs),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            when {
                run?.ringing == true -> RunMark(stringResource(R.string.times_up))
                run?.paused == true -> RunMark(stringResource(R.string.paused_left, timeLeft(run)))
                run != null -> RunMark(stringResource(R.string.running_left, countdown(run.endsAtMs)))
                isWaiting -> RunMark(stringResource(R.string.up_next))
            }
            clash?.let { VersionsMarker { onPickVersion(it) } }
            if (isNew) NewMark()
        }
        // While it runs, the button pauses it (or resumes it); otherwise it starts it.
        val pausable = run != null && !run.ringing
        FilledIconButton(
            onClick = if (pausable) onPause else onStart,
            modifier = Modifier.size(48.dp),
            shape = MaterialTheme.shapes.small
        ) {
            Icon(
                painterResource(if (pausable && run?.paused == false) R.drawable.ic_pause else R.drawable.ic_play),
                contentDescription = stringResource(
                    when {
                        !pausable -> R.string.start_named
                        run?.paused == true -> R.string.resume_named
                        else -> R.string.pause_named
                    },
                    timer.name
                )
            )
        }
    }
}

/** What a timer in a set is doing right now, in the accent colour so it stands out from its length. */
@Composable
private fun RunMark(text: String) {
    Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
}

/**
 * An alarm inside its set: tap it to change it. "Skip once" skips its next ring (tap again to
 * undo); the switch says whether it rings on this phone. A skipped alarm shows greyed.
 */
@Composable
private fun AlarmRow(
    onPhone: AlarmOnPhone,
    clash: AlarmClash?,
    isNew: Boolean,
    onPickVersion: (AlarmClash) -> Unit,
    onEdit: () -> Unit,
    onRingHere: (Boolean) -> Unit,
    onSkip: () -> Unit
) {
    val ringHereLabel = stringResource(R.string.ring_on_this_phone)
    val alarm = onPhone.alarm
    val skipped = onPhone.skippedRingMs != null
    val details = listOfNotNull(alarm.name, days(alarm.weekdays), whenItRings(onPhone))
    val dim = if (skipped) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable(onClick = onEdit),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(Modifier.weight(1f)) {
            BigNumber(formatTimeOfDay(alarm.minuteOfDay), BigNumbers.clock, dim)
            Text(
                details.joinToString(stringResource(R.string.list_separator)),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            clash?.let { VersionsMarker { onPickVersion(it) } }
            if (isNew) NewMark()
        }
        if (onPhone.canSkip) {
            val label = stringResource(if (skipped) R.string.undo_skip else R.string.skip_once)
            val tint = if (skipped) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
            IconToggleButton(checked = skipped, onCheckedChange = { onSkip() }) {
                Icon(painterResource(R.drawable.ic_skip_next), contentDescription = label, tint = tint)
            }
        }
        Switch(
            checked = onPhone.ringHere,
            onCheckedChange = onRingHere,
            modifier = Modifier.semantics { contentDescription = ringHereLabel }
        )
    }
}

/** "Skipped Sun 20 Dec": the day an alarm's ring was skipped. */
@Composable
private fun skippedDay(day: Day): String = stringResource(
    R.string.skipped,
    LocalDate.of(day.year.toInt(), day.month.toInt(), day.day.toInt())
        .format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))
)

/** "Rings Mon 7:00", or for a skipped alarm, "Skipped Sun · rings next Mon". */
@Composable
fun whenItRings(onPhone: AlarmOnPhone): String? {
    val context = LocalContext.current
    val day = { ms: Double ->
        DateUtils.formatDateTime(
            context,
            ms.toLong(),
            DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_ABBREV_WEEKDAY
        )
    }
    val dayAndTime = { ms: Double ->
        DateUtils.formatDateTime(
            context,
            ms.toLong(),
            DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_ABBREV_WEEKDAY or DateUtils.FORMAT_SHOW_TIME
        )
    }
    val skipped = onPhone.skippedRingMs
    val next = onPhone.nextRingMs
    return when {
        skipped != null && next != null -> stringResource(R.string.skipped_rings_next, day(skipped), day(next))
        skipped != null -> stringResource(R.string.skipped, day(skipped))
        next != null -> stringResource(R.string.next_ring, dayAndTime(next))
        else -> null
    }
}

/** Which set the editor is open for. */
private sealed interface SetEditing {
    data object New : SetEditing

    data class Existing(val set: Set) : SetEditing
}

/** Edits a set's name, sound and vibration: an [existing] one, or a new one. */
@Composable
private fun SetEditor(
    existing: Set?,
    canShare: Boolean,
    onSave: (String, Sound, Vibration, Boolean) -> Unit,
    onDelete: (() -> Unit)?,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var name by rememberSaveable { mutableStateOf(existing?.name.orEmpty()) }
    var sound by remember { mutableStateOf(existing?.sound ?: Sound.PhoneAlarm) }
    var vibration by rememberSaveable { mutableStateOf(existing?.vibration ?: Vibration.STANDARD) }
    var pickingSound by remember { mutableStateOf(false) }
    var shared by rememberSaveable { mutableStateOf(existing?.household != null) }
    DingDialog(
        onDismissRequest = onDismiss,
        title = stringResource(if (existing == null) R.string.new_set else R.string.edit_set),
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.timer_name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                ChoiceRow(
                    headline = stringResource(R.string.sound),
                    onClick = { pickingSound = true },
                    supporting = sound.title(context)
                )
                Text(stringResource(R.string.vibration), style = MaterialTheme.typography.titleSmall)
                vibrations().forEach { option ->
                    ChoiceRow(
                        headline = stringResource(option.title()),
                        onClick = { vibration = option },
                        leading = { RadioButton(selected = option == vibration, onClick = null) }
                    )
                }
                if (canShare) {
                    ChoiceRow(
                        headline = stringResource(R.string.share_set),
                        onClick = { shared = !shared },
                        trailing = { Switch(checked = shared, onCheckedChange = { shared = it }) }
                    )
                }
                if (onDelete != null) {
                    TextButton(onClick = onDelete, modifier = Modifier.align(Alignment.End)) {
                        Text(stringResource(R.string.delete_set), color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(name, sound, vibration, shared) }) {
                Text(stringResource(R.string.save_timer))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } }
    )
    if (pickingSound) {
        SoundPicker(
            current = sound,
            inheritLabel = null,
            onPick = { picked ->
                picked?.let { sound = it }
                pickingSound = false
            },
            onDismiss = { pickingSound = false }
        )
    }
}
