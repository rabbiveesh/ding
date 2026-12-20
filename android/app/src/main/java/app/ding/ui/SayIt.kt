package app.ding.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.text.format.DateFormat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.ding.R
import app.ding.core.Said
import app.ding.core.SaidAlarm
import app.ding.core.SaidTimer
import app.ding.core.Set
import app.ding.core.Weekday
import app.ding.core.ringDayOn
import app.ding.core.understand
import app.ding.running.phoneTimeZone

/**
 * "Say it": listens at once with the phone's own speech recognition (no AI, nothing paid), or
 * takes a typed sentence, and shows what was understood as pieces to tap and change: the time,
 * the days, the name and the set of an alarm, or the length and name of a timer. Reading the
 * sentence is the core's ([understand]).
 */
@Composable
fun SayItScreen(timers: TimersViewModel, alarms: AlarmsViewModel, onDone: () -> Unit) {
    val context = LocalContext.current
    val sets by alarms.sets.collectAsStateWithLifecycle()
    var text by rememberSaveable { mutableStateOf("") }
    var listening by remember { mutableStateOf(false) }
    var canListen by remember { mutableStateOf(SpeechRecognizer.isRecognitionAvailable(context)) }
    val recognizer = remember { if (canListen) SpeechRecognizer.createSpeechRecognizer(context) else null }
    DisposableEffect(recognizer) { onDispose { recognizer?.destroy() } }
    val listen = {
        recognizer?.let {
            listening = true
            it.setRecognitionListener(Listener(onHeard = { heard -> text = heard }, onEnd = { listening = false }))
            it.startListening(recognizeIntent())
        }
        Unit
    }
    val askForMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) listen() else canListen = false
    }
    val startListening = {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            listen()
        } else {
            askForMic.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
    // It listens as soon as it opens.
    LaunchedEffect(Unit) { if (canListen) startListening() }

    val said = remember(text, sets) {
        understand(
            text,
            System.currentTimeMillis().toDouble(),
            phoneTimeZone(),
            sets
        )
    }
    // The pieces as the user changed them, until the sentence changes.
    var alarm by remember(said) { mutableStateOf((said as? Said.Alarm)?.alarm) }
    var timer by remember(said) { mutableStateOf((said as? Said.Timer)?.timer) }

    // Off the tabs, so it keeps clear of the navigation bar itself (and of the keyboard).
    Column(
        Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars).only(WindowInsetsSides.Bottom))
    ) {
        Header(stringResource(R.string.say_it).uppercase()) {
            TextButton(onClick = onDone) { Text(stringResource(R.string.cancel)) }
        }
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text(stringResource(R.string.say_or_type)) },
                    modifier = Modifier.weight(1f)
                )
                if (canListen) {
                    FilledIconButton(onClick = startListening, enabled = !listening) {
                        Icon(painterResource(R.drawable.ic_mic), contentDescription = stringResource(R.string.listen))
                    }
                }
            }
            if (listening) {
                Text(stringResource(R.string.listening), color = MaterialTheme.colorScheme.primary)
            }
            alarm?.let { AlarmPieces(it, sets) { changed -> alarm = changed } }
            timer?.let { TimerPieces(it) { changed -> timer = changed } }
            if (alarm == null && timer == null) {
                Text(
                    stringResource(R.string.say_it_example),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        val current = alarm
        val currentTimer = timer
        Button(
            shape = MaterialTheme.shapes.small,
            onClick = {
                if (current != null) {
                    alarms.setSaid(current)
                } else if (currentTimer != null) {
                    timers.startSaid(currentTimer)
                }
                onDone()
            },
            enabled = current != null || currentTimer != null,
            modifier = Modifier.fillMaxWidth().padding(16.dp).heightIn(min = 64.dp)
        ) {
            Text(
                stringResource(if (currentTimer != null) R.string.start_timer else R.string.set_alarm),
                style = MaterialTheme.typography.titleLarge
            )
        }
    }
}

/** An alarm's pieces as understood, each tappable to change: time, days, name, set. */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun AlarmPieces(alarm: SaidAlarm, sets: List<Set>, onChange: (SaidAlarm) -> Unit) {
    val context = LocalContext.current
    var pickingTime by remember { mutableStateOf(false) }
    var pickingDays by remember { mutableStateOf(false) }
    var naming by remember { mutableStateOf(false) }
    var pickingSet by remember { mutableStateOf(false) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        AssistChip(onClick = { pickingTime = true }, label = { Text(formatTimeOfDay(alarm.minuteOfDay)) })
        val day = alarm.onDay?.takeIf { alarm.weekdays.isEmpty() }
        val daysLabel = day?.let {
            dayWord(context, ringDayOn(it, alarm.minuteOfDay, System.currentTimeMillis().toDouble(), phoneTimeZone()))
        } ?: days(alarm.weekdays)
        AssistChip(onClick = { pickingDays = !pickingDays }, label = { Text(daysLabel) })
        AssistChip(onClick = { naming = true }, label = { Text(alarm.name ?: stringResource(R.string.add_name)) })
        Box {
            AssistChip(
                onClick = { pickingSet = true },
                label = { Text(sets.find { it.id == alarm.setId }?.name ?: stringResource(R.string.no_set)) }
            )
            DropdownMenu(expanded = pickingSet, onDismissRequest = { pickingSet = false }) {
                (listOf(null) + sets).forEach { set ->
                    DropdownMenuItem(
                        text = { Text(set?.name ?: stringResource(R.string.no_set)) },
                        onClick = {
                            onChange(alarm.copy(setId = set?.id))
                            pickingSet = false
                        }
                    )
                }
            }
        }
    }
    if (pickingDays) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Weekday.entries.forEach { day ->
                val on = day in alarm.weekdays
                FilterChip(
                    selected = on,
                    onClick = {
                        val changed = if (on) alarm.weekdays - day else alarm.weekdays + day
                        onChange(
                            alarm.copy(
                                weekdays = changed.sortedBy {
                                    it.ordinal
                                },
                                onDay = if (changed.isEmpty()) alarm.onDay else null
                            )
                        )
                    },
                    label = { Text(shortDayName(day)) }
                )
            }
        }
    }
    if (pickingTime) {
        val minute = alarm.minuteOfDay.toInt()
        val state = rememberTimePickerState(minute / 60, minute % 60, DateFormat.is24HourFormat(context))
        DingDialog(
            onDismissRequest = { pickingTime = false },
            title = stringResource(R.string.time),
            content = { TimePicker(state) },
            confirmButton = {
                TextButton(onClick = {
                    onChange(alarm.copy(minuteOfDay = (state.hour * 60 + state.minute).toUShort()))
                    pickingTime = false
                }) { Text(stringResource(R.string.done)) }
            },
            dismissButton = { TextButton(onClick = { pickingTime = false }) { Text(stringResource(R.string.cancel)) } }
        )
    }
    if (naming) {
        NameEditor(alarm.name, onDone = { name ->
            onChange(alarm.copy(name = name))
            naming = false
        }, onDismiss = { naming = false })
    }
}

/** A timer's pieces as understood, each tappable to change: its length and its name. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TimerPieces(timer: SaidTimer, onChange: (SaidTimer) -> Unit) {
    var timing by remember { mutableStateOf(false) }
    var naming by remember { mutableStateOf(false) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        AssistChip(onClick = { timing = true }, label = { Text(formatDuration(timer.secs)) })
        AssistChip(onClick = { naming = true }, label = { Text(timer.name ?: stringResource(R.string.add_name)) })
    }
    if (timing) {
        var minutes by rememberSaveable { mutableStateOf((timer.secs / 60u).toString()) }
        DingDialog(
            onDismissRequest = { timing = false },
            title = stringResource(R.string.length_minutes),
            content = {
                OutlinedTextField(
                    value = minutes,
                    onValueChange = { typed -> minutes = typed.filter(Char::isDigit).take(3) },
                    singleLine = true
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        minutes.toUIntOrNull()?.takeIf { it > 0u }?.let { onChange(timer.copy(secs = it * 60u)) }
                        timing = false
                    }
                ) { Text(stringResource(R.string.done)) }
            },
            dismissButton = { TextButton(onClick = { timing = false }) { Text(stringResource(R.string.cancel)) } }
        )
    }
    if (naming) {
        NameEditor(timer.name, onDone = { name ->
            onChange(timer.copy(name = name))
            naming = false
        }, onDismiss = { naming = false })
    }
}

@Composable
private fun NameEditor(name: String?, onDone: (String?) -> Unit, onDismiss: () -> Unit) {
    var typed by rememberSaveable { mutableStateOf(name.orEmpty()) }
    DingDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.timer_name_optional),
        content = { OutlinedTextField(value = typed, onValueChange = { typed = it }, singleLine = true) },
        confirmButton = {
            TextButton(onClick = { onDone(typed.trim().ifBlank { null }) }) { Text(stringResource(R.string.done)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } }
    )
}

/** The phone's own recognizer, free-form English-or-the-phone's-language, showing words as they come. */
private fun recognizeIntent() = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
    .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)

/** Hands what the recognizer heard (partly, then in the end) to [onHeard]; [onEnd] when it stops. */
private class Listener(private val onHeard: (String) -> Unit, private val onEnd: () -> Unit) : RecognitionListener {
    private fun heard(results: Bundle?) {
        results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let(onHeard)
    }

    override fun onPartialResults(partialResults: Bundle?) = heard(partialResults)

    override fun onResults(results: Bundle?) {
        heard(results)
        onEnd()
    }

    override fun onError(error: Int) = onEnd()

    override fun onReadyForSpeech(params: Bundle?) = Unit

    override fun onBeginningOfSpeech() = Unit

    override fun onRmsChanged(rmsdB: Float) = Unit

    override fun onBufferReceived(buffer: ByteArray?) = Unit

    override fun onEndOfSpeech() = Unit

    override fun onEvent(eventType: Int, params: Bundle?) = Unit
}
