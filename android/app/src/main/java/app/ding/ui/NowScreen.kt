package app.ding.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.ding.R
import app.ding.core.AlarmTime
import app.ding.core.Recent
import app.ding.core.RunningTimer
import app.ding.core.SaveSuggestion
import app.ding.core.Set
import app.ding.core.TimerTyped
import app.ding.core.alarmTimeDigits
import app.ding.core.alarmTimes
import app.ding.core.keptDigits
import app.ding.core.typeTimerDigit
import app.ding.running.phoneTimeZone
import kotlinx.coroutines.delay

/**
 * The app was opened to make something new (a widget's "+"): the pad opens in Alarm mode if
 * [alarm], else Timer mode. [times] counts the asks, so asking again (the same way) opens it again.
 */
data class PadAsk(val alarm: Boolean, val times: Int)

/** How long the note on a send stays up. */
private const val SEND_NOTE_MS = 5_000L

/**
 * The Now tab: one-tap starts, what is running, whether to keep what was run lately, and the
 * number pad, where typing a number and Start runs a one-off timer.
 */
@Composable
fun NowScreen(
    viewModel: TimersViewModel,
    alarms: AlarmsViewModel,
    onOpenSync: () -> Unit,
    onSayIt: () -> Unit = {},
    padAsked: PadAsk? = null
) {
    val running by viewModel.running.collectAsStateWithLifecycle()
    val waiting by viewModel.waiting.collectAsStateWithLifecycle()
    val recents by viewModel.recents.collectAsStateWithLifecycle()
    val sets by viewModel.sets.collectAsStateWithLifecycle()
    val oneTaps by viewModel.oneTaps.collectAsStateWithLifecycle()
    val error by viewModel.error.collectAsStateWithLifecycle()
    val canSend by viewModel.canSend.collectAsStateWithLifecycle()
    val sendNote by viewModel.sendNote.collectAsStateWithLifecycle()
    var naming by remember { mutableStateOf<Pair<Recent, String?>?>(null) }
    var padTapped by rememberSaveable { mutableStateOf(false) }
    var alarmMode by rememberSaveable { mutableStateOf(false) }
    val justSet by alarms.justSet.collectAsStateWithLifecycle()
    val learnedTimes by alarms.learnedTimes.collectAsStateWithLifecycle()
    val alarmError by alarms.error.collectAsStateWithLifecycle()
    // Opened from a widget's "+" to make a new timer or alarm: the pad, open, in that mode.
    LaunchedEffect(padAsked) {
        padAsked?.let {
            alarmMode = it.alarm
            padTapped = true
        }
    }
    LifecycleResumeEffect(Unit) {
        viewModel.refreshSets()
        viewModel.checkNews()
        onPauseOrDispose { }
    }
    Column(Modifier.fillMaxSize().imePadding()) {
        Header(stringResource(R.string.app_name).uppercase()) {
            IconButton(onClick = onOpenSync) {
                Icon(painterResource(R.drawable.ic_account), contentDescription = stringResource(R.string.sync))
            }
        }
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // One row of one-tap starts, on top: what ran lately, then the usual lengths. Sized to
            // their labels and scrolled sideways, so a long one never squeezes or wraps.
            if (oneTaps.isNotEmpty()) {
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    oneTaps.forEach { tap -> Chip(nameAndLength(tap.name, tap.durationSecs)) { viewModel.start(tap) } }
                }
            }
            AlertPermissions()
            viewModel.unreadableSaves.takeIf { it > 0u }?.toInt()?.let {
                Text(pluralStringResource(R.plurals.unreadable_saves, it, it))
            }
            (error ?: alarmError)?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            sendNote?.let { note ->
                Text(stringResource(note))
                // Said once, then it goes.
                LaunchedEffect(note) {
                    delay(SEND_NOTE_MS)
                    viewModel.sendNoteSeen()
                }
            }
            justSet?.let { set ->
                AlarmSetCard(
                    set,
                    sets,
                    onUndo = alarms::undoJustSet,
                    onRepeat = alarms::repeatJustSet,
                    onKeepIn = alarms::keepJustSetIn,
                    onName = alarms::nameJustSet,
                    onClose = alarms::closeJustSet
                )
            }
            running.forEach { timer ->
                Running(
                    timer,
                    onAddMinute = { viewModel.addMinute(timer) },
                    onPause = { viewModel.togglePause(timer) },
                    onStop = { viewModel.stop(timer) },
                    onSend = { viewModel.send(timer) }.takeIf { canSend && !timer.ringing }
                )
            }
            if (waiting.isNotEmpty()) UpNext(waiting, onCallOff = viewModel::callOffWaiting)
            recents.filter { it.saveSuggestion != SaveSuggestion.NONE }.forEach { recent ->
                KeepSuggestion(
                    recent,
                    sets,
                    onKeep = { setId ->
                        val name = recent.name
                        if (name != null) viewModel.save(recent, name, setId) else naming = recent to setId
                    },
                    onDecline = { viewModel.decline(recent) }
                )
            }
        }
        // The pad folds away so what's going has the room, unless there's nothing else to show. The
        // usual lengths are always in the one-tap row, so only recents count as something else.
        NumberPad(
            open = padTapped || (running.isEmpty() && waiting.isEmpty() && recents.isEmpty() && justSet == null),
            alarmMode = alarmMode,
            onAlarmMode = { alarmMode = it },
            learnedTimes = learnedTimes,
            onOpen = { padTapped = true },
            onClose = { padTapped = false }.takeIf { padTapped },
            onStart = { name, minutes ->
                viewModel.startOneOff(name, minutes)
                padTapped = false
            },
            onSetAlarm = { time, name ->
                alarms.setFromPad(time, name)
                padTapped = false
            },
            onSayIt = onSayIt
        )
    }
    naming?.let { (recent, setId) ->
        NameDialog(
            onSave = { name ->
                viewModel.save(recent, name, setId)
                naming = null
            },
            onDismiss = { naming = null }
        )
    }
}

/** A tab's title bar: its name in small capitals, and what goes at its end. */
@Composable
fun Header(title: String, actions: @Composable () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.statusBars)
            .height(56.dp)
            .padding(start = 20.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(title, style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
        actions()
    }
}

/** A small rounded button for one tap: a recent, or a usual duration. */
@Composable
private fun Chip(label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(50),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onSurface)
    ) { Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false) }
}

/** "Eggs 7 min", or just "7 min" for one that ran without a name. */
private fun nameAndLength(name: String?, secs: UInt): String =
    listOfNotNull(name, formatDuration(secs)).joinToString(" ")

/**
 * A running (or ringing) timer: its name and countdown across the card, and its buttons in a row
 * under them, each half the width, so neither squeezes the countdown on a narrow phone.
 */
@Composable
private fun Running(
    timer: RunningTimer,
    onAddMinute: () -> Unit,
    onPause: () -> Unit,
    onStop: () -> Unit,
    onSend: (() -> Unit)? = null
) {
    val ringing = timer.ringing
    val colors = MaterialTheme.colorScheme
    val ink = if (ringing) colors.onPrimary else colors.onSurface
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, colors.primary, MaterialTheme.shapes.small)
            .background(if (ringing) colors.primary else colors.surface, MaterialTheme.shapes.small)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                displayName(timer),
                style = MaterialTheme.typography.titleMedium,
                color = ink,
                modifier = Modifier.weight(1f)
            )
            // To the household: it carries on on their phone too, if they take it.
            onSend?.let {
                IconButton(onClick = it) {
                    Icon(
                        painterResource(R.drawable.ic_send),
                        contentDescription = stringResource(R.string.send_timer, displayName(timer)),
                        tint = ink
                    )
                }
            }
        }
        if (ringing) {
            Text(
                stringResource(R.string.times_up).uppercase(),
                style = MaterialTheme.typography.titleLarge,
                color = ink
            )
        } else {
            val left = if (timer.paused) colors.onSurfaceVariant else colors.primary
            BigNumber(timeLeft(timer), BigNumbers.countdown, left)
            if (timer.paused) {
                Text(
                    stringResource(R.string.paused).uppercase(),
                    style = MaterialTheme.typography.labelLarge,
                    color = ink
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!ringing) {
                OutlinedButton(
                    shape = MaterialTheme.shapes.small,
                    onClick = onPause,
                    modifier = Modifier.weight(1f).heightIn(min = 52.dp),
                    border = BorderStroke(1.dp, colors.outline),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = ink)
                ) { Text(stringResource(if (timer.paused) R.string.resume_timer else R.string.pause_timer)) }
            }
            OutlinedButton(
                shape = MaterialTheme.shapes.small,
                onClick = onAddMinute,
                modifier = Modifier.weight(1f).heightIn(min = 52.dp),
                border = BorderStroke(1.dp, if (ringing) colors.onPrimary else colors.outline),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = ink)
            ) { Text(stringResource(R.string.add_minute)) }
            Button(
                shape = MaterialTheme.shapes.small,
                onClick = onStop,
                modifier = Modifier.weight(1f).heightIn(min = 52.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (ringing) colors.onPrimary else colors.primary,
                    contentColor = if (ringing) colors.primary else colors.onPrimary
                )
            ) { Text(stringResource(if (ringing) R.string.dismiss_timer else R.string.stop_timer)) }
        }
    }
}

/** The next steps of a series, each with how long until it starts; and calling off the rest. */
@Composable
private fun UpNext(waiting: List<RunningTimer>, onCallOff: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier
            .fillMaxWidth()
            .background(colors.surfaceContainer, MaterialTheme.shapes.small)
            .padding(start = 14.dp, end = 4.dp, top = 10.dp, bottom = 4.dp)
    ) {
        Text(
            stringResource(R.string.up_next).uppercase(),
            style = MaterialTheme.typography.labelMedium,
            color = colors.onSurfaceVariant
        )
        waiting.forEach { step ->
            Row(Modifier.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(displayName(step), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Text(
                    stringResource(R.string.starts_in, countdown(step.startsAtMs)),
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.primary,
                    modifier = Modifier.padding(end = 10.dp)
                )
            }
        }
        TextButton(onClick = onCallOff, modifier = Modifier.align(Alignment.End)) {
            Text(stringResource(R.string.call_off_the_rest), color = colors.onSurfaceVariant)
        }
    }
}

/** After a one-off ran to its end: keep it, straight into one of the sets, or not now. */
@Composable
private fun KeepSuggestion(recent: Recent, sets: List<Set>, onKeep: (setId: String?) -> Unit, onDecline: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val prominent = recent.saveSuggestion == SaveSuggestion.PROMINENT
    Box(
        Modifier
            .fillMaxWidth()
            .background(colors.surfaceContainer, MaterialTheme.shapes.small)
            .then(if (prominent) Modifier.border(1.dp, colors.primary, MaterialTheme.shapes.small) else Modifier)
    ) {
        Column(Modifier.padding(vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val runs = recent.runs.toInt()
            // Clear of the X in the corner.
            Column(Modifier.padding(start = 14.dp, end = 48.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    stringResource(
                        R.string.length_and_times_run,
                        nameAndLength(recent.name, recent.durationSecs),
                        pluralStringResource(R.plurals.times_run, runs, runs)
                    ),
                    style = MaterialTheme.typography.titleMedium
                )
                Text(
                    stringResource(if (prominent) R.string.save_this_timer_often else R.string.keep_it_in),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant
                )
            }
            // One row however many sets there are: it scrolls sideways rather than growing the card.
            Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                sets.forEach { set ->
                    OutlinedButton(
                        shape = MaterialTheme.shapes.small,
                        onClick = { onKeep(set.id) },
                        border = BorderStroke(1.dp, setColor(set.id)),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.onSurface)
                    ) { Text(set.name, maxLines = 1, softWrap = false) }
                }
                OutlinedButton(
                    shape = MaterialTheme.shapes.small,
                    onClick = { onKeep(null) },
                    border = BorderStroke(1.dp, colors.outline),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.onSurface)
                ) { Text(stringResource(R.string.no_set), maxLines = 1, softWrap = false) }
            }
        }
        IconButton(onClick = onDecline, modifier = Modifier.align(Alignment.TopEnd)) {
            Icon(
                painterResource(R.drawable.ic_close),
                contentDescription = stringResource(R.string.not_now),
                tint = colors.onSurfaceVariant
            )
        }
    }
}

/**
 * The kitchen-dial number pad: the minutes field, which is the big number itself. Folded, the
 * field waits at "0 min"; tapping it (or [open]) slides up the keys and Start under it. A name is optional, behind "+ name". [onClose] (back) folds it again when
 * it was opened by a tap.
 */
@Composable
private fun NumberPad(
    open: Boolean,
    alarmMode: Boolean,
    onAlarmMode: (Boolean) -> Unit,
    learnedTimes: List<AlarmTime>,
    onOpen: () -> Unit,
    onClose: (() -> Unit)?,
    onStart: (name: String, minutes: UInt) -> Unit,
    onSetAlarm: (AlarmTime, name: String) -> Unit,
    onSayIt: () -> Unit
) {
    var digits by rememberSaveable { mutableStateOf("") }
    // Whichever way the mode changes (the switch, or a widget's "+"), what was typed stays:
    // 730 minutes reads 7:30 as a time, and back.
    LaunchedEffect(alarmMode) { digits = keptDigits(digits, alarmMode) }
    val context = LocalContext.current
    // A digit typed. In Timer mode the core says what it makes: a fourth that makes a time of day
    // ("1230") switches the pad to Alarm mode with it.
    val type = { digit: Int ->
        if (!alarmMode) {
            when (val typed = typeTimerDigit(digits, digit.toUByte())) {
                is TimerTyped.Minutes -> digits = typed.digits

                is TimerTyped.Time -> {
                    digits = typed.digits
                    onAlarmMode(true)
                }

                TimerTyped.Refused -> {}
            }
        } else if (digits.length < alarmTimeDigits().toInt()) {
            digits += digit
        }
    }
    val alarmTimes = if (alarmMode && digits.isNotEmpty()) {
        alarmTimes(digits, System.currentTimeMillis().toDouble(), phoneTimeZone())
    } else {
        emptyList()
    }
    var name by rememberSaveable { mutableStateOf("") }
    var naming by rememberSaveable { mutableStateOf(false) }
    val minutes = digits.toUIntOrNull()?.takeIf { it > 0u }
    val colors = MaterialTheme.colorScheme
    val start = { length: UInt ->
        onStart(name.trim(), length)
        digits = ""
        name = ""
        naming = false
    }
    BackHandler(enabled = open && onClose != null) { onClose?.invoke() }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        AnimatedVisibility(open) {
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                listOf(false, true).forEachIndexed { i, alarm ->
                    SegmentedButton(
                        selected = alarmMode == alarm,
                        onClick = { onAlarmMode(alarm) },
                        shape = SegmentedButtonDefaults.itemShape(i, 2),
                        label = { Text(stringResource(if (alarm) R.string.mode_alarm else R.string.mode_timer)) }
                    )
                }
            }
        }
        MinutesField(
            if (alarmMode) typedTime(digits) else digits.ifEmpty { "0" },
            empty = digits.isEmpty(),
            unit = if (alarmMode) null else stringResource(R.string.minutes_short),
            clickLabel = stringResource(if (alarmMode) R.string.type_time else R.string.type_minutes),
            focused = open,
            onClick = onOpen
        ) {
            if (open && !naming) {
                TextButton(onClick = { naming = true }) { Text(stringResource(R.string.add_name)) }
            }
            IconButton(onClick = onSayIt) {
                Icon(painterResource(R.drawable.ic_mic), contentDescription = stringResource(R.string.say_it))
            }
        }
        AnimatedVisibility(open) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (naming) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text(stringResource(R.string.timer_name_optional)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9")).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        row.forEach { digit ->
                            Key(Modifier.weight(1f), onClick = { type(digit.toInt()) }) {
                                Text(digit, style = MaterialTheme.typography.headlineMedium.copy(fontFamily = Numbers))
                            }
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Key(Modifier.weight(1f), onClick = { digits = "" }) {
                        Text(
                            stringResource(R.string.clear),
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.onSurfaceVariant,
                            maxLines = 1
                        )
                    }
                    // Minutes never start with "0"; a time of day can ("030" is half past midnight).
                    Key(Modifier.weight(1f), onClick = { type(0) }) {
                        Text("0", style = MaterialTheme.typography.headlineMedium.copy(fontFamily = Numbers))
                    }
                    Key(Modifier.weight(1f), onClick = { digits = digits.dropLast(1) }) {
                        Icon(
                            painterResource(R.drawable.ic_backspace),
                            contentDescription = stringResource(R.string.delete_digit),
                            tint = colors.onSurfaceVariant
                        )
                    }
                }
                // Times set often lately, one tap each, until a time is typed.
                if (alarmMode && digits.isEmpty() && learnedTimes.isNotEmpty()) {
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        learnedTimes.forEach { time ->
                            Chip(formatTimeOfDay(time.minuteOfDay)) {
                                onSetAlarm(time, name.trim())
                                name = ""
                                naming = false
                            }
                        }
                    }
                }
                if (alarmMode) {
                    AlarmTimeButtons(alarmTimes) { time ->
                        onSetAlarm(time, name.trim())
                        digits = ""
                        name = ""
                        naming = false
                    }
                } else {
                    Button(
                        shape = MaterialTheme.shapes.small,
                        onClick = { minutes?.let(start) },
                        enabled = minutes != null,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp)
                    ) {
                        Text(
                            minutes?.let { pluralStringResource(R.plurals.start_minutes, it.toInt(), it.toInt()) }
                                ?: stringResource(R.string.start_timer),
                            style = MaterialTheme.typography.titleLarge
                        )
                    }
                }
            }
        }
    }
}

/**
 * The minutes typed so far, as a field: the big number and "min" in a box with an input's border,
 * amber while the keys are up. Tapping it brings the keys up. [end] goes at its right-hand side.
 */
@Composable
private fun MinutesField(
    shown: String,
    empty: Boolean,
    unit: String?,
    clickLabel: String,
    focused: Boolean,
    onClick: () -> Unit,
    end: @Composable () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .border(2.dp, if (focused) colors.primary else colors.outline, MaterialTheme.shapes.small)
            .background(colors.surfaceContainerLow, MaterialTheme.shapes.small)
            .clickable(onClickLabel = clickLabel, onClick = onClick)
            .padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        BigNumber(shown, BigNumbers.typed, if (empty) colors.outline else colors.onSurface)
        if (unit != null) {
            Text(
                unit,
                style = MaterialTheme.typography.titleLarge,
                color = colors.onSurfaceVariant,
                modifier = Modifier.padding(start = 8.dp).weight(1f)
            )
        } else {
            Spacer(Modifier.weight(1f))
        }
        end()
    }
}

/** One key of the number pad. */
@Composable
private fun Key(modifier: Modifier, onClick: () -> Unit, content: @Composable () -> Unit) {
    Button(
        shape = MaterialTheme.shapes.small,
        onClick = onClick,
        modifier = modifier.heightIn(min = 54.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
            contentColor = MaterialTheme.colorScheme.onSurface
        )
    ) { content() }
}

/** Shown instead of the tabs when this phone's saved data can't be opened at all. */
@Composable
fun CantOpenScreen(message: String) {
    Column(Modifier.fillMaxSize()) {
        Header(stringResource(R.string.app_name).uppercase()) {}
        Text(message, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(16.dp))
    }
}

/** The time a running timer has left: ticking, or frozen while it is paused. */
@Composable
internal fun timeLeft(timer: RunningTimer): String =
    if (timer.paused) formatLeft(timer.leftMs) else countdown(timer.endsAtMs)

/** The time left until [endsAtMs], ticking once a second. */
@Composable
internal fun countdown(endsAtMs: Double): String {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(endsAtMs) {
        while (true) {
            now = System.currentTimeMillis()
            // Wake when the shown second changes, not on the wall clock's second.
            delay(((endsAtMs.toLong() - now) % 1000).let { if (it <= 0) 1000 else it })
        }
    }
    return formatCountdown(endsAtMs, now)
}

/** Asks for a name when keeping a recent that ran without one. */
@Composable
private fun NameDialog(onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    DingDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.name_this_timer),
        content = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text(stringResource(R.string.timer_name)) },
                singleLine = true
            )
        },
        confirmButton = {
            TextButton(onClick = { onSave(name.trim()) }, enabled = name.isNotBlank()) {
                Text(stringResource(R.string.save_timer))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } }
    )
}
