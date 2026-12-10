package app.ding.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.ding.R
import app.ding.core.Recent
import app.ding.core.RunningTimer
import app.ding.core.SaveSuggestion
import app.ding.core.Set
import app.ding.core.Timer
import app.ding.core.TimerClash
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TimersScreen(viewModel: TimersViewModel, onOpenSets: () -> Unit, onOpenAlarms: () -> Unit, onOpenSync: () -> Unit) {
    val timers by viewModel.timers.collectAsStateWithLifecycle()
    val running by viewModel.running.collectAsStateWithLifecycle()
    val recents by viewModel.recents.collectAsStateWithLifecycle()
    val error by viewModel.error.collectAsStateWithLifecycle()
    val sets by viewModel.sets.collectAsStateWithLifecycle()
    val clashes by viewModel.clashes.collectAsStateWithLifecycle()
    val deletedWhileEdited by viewModel.deletedWhileEdited.collectAsStateWithLifecycle()
    var picking by remember { mutableStateOf<TimerClash?>(null) }
    var naming by remember { mutableStateOf<Recent?>(null) }
    var editing by remember { mutableStateOf<Timer?>(null) }
    val news by viewModel.news.collectAsStateWithLifecycle()
    val elsewhereNews by viewModel.elsewhereNews.collectAsStateWithLifecycle()
    LifecycleResumeEffect(Unit) {
        viewModel.refreshSets()
        viewModel.lookedAt()
        onPauseOrDispose { }
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.app_name)) },
                actions = {
                    TextButton(onClick = onOpenAlarms) {
                        Text(withNewMark(stringResource(R.string.alarms), elsewhereNews.second))
                    }
                    TextButton(onClick = onOpenSets) {
                        Text(withNewMark(stringResource(R.string.sets), elsewhereNews.first))
                    }
                    TextButton(onClick = onOpenSync) { Text(stringResource(R.string.sync)) }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item { QuickStart(onStart = viewModel::startOneOff, onSave = viewModel::save) }
            item { AlertPermissions() }
            viewModel.unreadableSaves.takeIf { it > 0u }?.toInt()?.let {
                item { Text(pluralStringResource(R.plurals.unreadable_saves, it, it)) }
            }
            error?.let { item { Text(it, color = MaterialTheme.colorScheme.error) } }
            items(deletedWhileEdited, key = { "deleted/${it.id}" }) { timer ->
                DeletedWhileEdited(
                    timer.name,
                    onKeepDeleted = { viewModel.keepDeleted(timer) },
                    onRestore = { viewModel.restore(timer) }
                )
            }
            items(running, key = { it.runId }) { timer ->
                Running(timer, onAddMinute = { viewModel.addMinute(timer) }, onStop = { viewModel.stop(timer) })
            }
            if (recents.isNotEmpty()) {
                item { SectionTitle(R.string.recent_header) }
            }
            items(recents, key = { "${it.name}/${it.durationSecs}" }) { recent ->
                RecentTimer(
                    recent,
                    onStart = { viewModel.start(recent) },
                    onSave = {
                        val name = recent.name
                        if (name != null) viewModel.save(recent, name) else naming = recent
                    },
                    onDecline = { viewModel.decline(recent) }
                )
            }
            // Saved timers under their sets, by set name, then those in no set.
            val bySet = timers.groupBy { timer -> sets.find { it.id == timer.setId } }
            val groups: List<Set?> = sets.filter { it in bySet } + if (null in bySet) listOf(null) else emptyList()
            groups.forEach { set ->
                item(key = "set/${set?.id}") {
                    SectionTitle(set?.name ?: stringResource(R.string.saved_header))
                }
                items(bySet.getValue(set), key = { it.id }) { timer ->
                    SavedTimer(
                        timer,
                        clash = clashes.firstOrNull { it.timerId == timer.id },
                        isNew = timer.id in news,
                        onStart = { viewModel.start(timer) },
                        onEdit = { editing = timer },
                        onPickVersion = { picking = it }
                    )
                }
            }
        }
    }
    editing?.let { timer ->
        TimerEditor(
            timer,
            sets,
            onSave = {
                viewModel.edit(it)
                editing = null
            },
            onDelete = {
                viewModel.delete(timer)
                editing = null
            },
            onDismiss = { editing = null }
        )
    }
    picking?.let { clash ->
        VersionsDialog(
            clash.versions,
            record = { it.timer },
            describe = { timer ->
                listOfNotNull(timer.name, formatDuration(timer.durationSecs), sets.find { it.id == timer.setId }?.name)
                    .joinToString(stringResource(R.string.list_separator))
            },
            onPick = {
                viewModel.settle(it)
                picking = null
            },
            onDismiss = { picking = null }
        )
    }
    naming?.let { recent ->
        NameDialog(
            onSave = { name ->
                viewModel.save(recent, name)
                naming = null
            },
            onDismiss = { naming = null }
        )
    }
}

@Composable
private fun SectionTitle(title: Int) = SectionTitle(stringResource(title))

@Composable
private fun SectionTitle(title: String) {
    Text(
        title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 8.dp)
    )
}

/** Shown instead of the timers when this phone's saved data can't be opened at all. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CantOpenScreen(message: String) {
    Scaffold(topBar = { TopAppBar(title = { Text(stringResource(R.string.app_name)) }) }) { padding ->
        Text(
            message,
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(padding).padding(16.dp)
        )
    }
}

/** Type a number of minutes and go. A name is optional, and saving is a separate choice. */
@Composable
private fun QuickStart(onStart: (String, UInt) -> Unit, onSave: (String, UInt) -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    var minutes by rememberSaveable { mutableStateOf("") }
    val parsedMinutes = minutes.toUIntOrNull()?.takeIf { it > 0u }
    val start = {
        parsedMinutes?.let {
            onStart(name, it)
            name = ""
            minutes = ""
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = minutes,
                onValueChange = { minutes = it.filter(Char::isDigit) },
                label = { Text(stringResource(R.string.timer_minutes)) },
                singleLine = true,
                textStyle = MaterialTheme.typography.headlineMedium,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { start() }),
                modifier = Modifier.weight(1f)
            )
            Button(onClick = { start() }, enabled = parsedMinutes != null, modifier = Modifier.height(64.dp)) {
                Text(stringResource(R.string.start_timer), style = MaterialTheme.typography.titleMedium)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text(stringResource(R.string.timer_name_optional)) },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            TextButton(
                onClick = {
                    onSave(name.trim(), parsedMinutes!!)
                    name = ""
                    minutes = ""
                },
                enabled = name.isNotBlank() && parsedMinutes != null
            ) { Text(stringResource(R.string.save_timer)) }
        }
    }
}

@Composable
private fun Running(timer: RunningTimer, onAddMinute: () -> Unit, onStop: () -> Unit) {
    val colors =
        if (timer.ringing) {
            CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
        } else {
            CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
        }
    Card(Modifier.fillMaxWidth(), colors = colors) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(displayName(timer), style = MaterialTheme.typography.titleMedium)
            Text(
                if (timer.ringing) stringResource(R.string.times_up) else countdown(timer.endsAtMs),
                style = MaterialTheme.typography.displayMedium
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onAddMinute) { Text(stringResource(R.string.add_minute)) }
                Button(onClick = onStop) {
                    Text(stringResource(if (timer.ringing) R.string.dismiss_timer else R.string.stop_timer))
                }
            }
        }
    }
}

/** The time left until [endsAtMs], ticking once a second. */
@Composable
private fun countdown(endsAtMs: Double): String {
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

@Composable
private fun SavedTimer(
    timer: Timer,
    clash: TimerClash?,
    isNew: Boolean,
    onStart: () -> Unit,
    onEdit: () -> Unit,
    onPickVersion: (TimerClash) -> Unit
) {
    ListItem(
        modifier = Modifier.clickable(onClick = onStart),
        supportingContent = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(formatDuration(timer.durationSecs))
                clash?.let { VersionsMarker { onPickVersion(it) } }
                if (isNew) NewMark()
            }
        },
        trailingContent = { TextButton(onClick = onEdit) { Text(stringResource(R.string.edit)) } }
    ) { Text(timer.name, style = MaterialTheme.typography.titleLarge) }
}

/** A one-off run lately: tap to run it again. After it finishes, "Save this timer?". */
@Composable
private fun RecentTimer(recent: Recent, onStart: () -> Unit, onSave: () -> Unit, onDecline: () -> Unit) {
    val length = formatDuration(recent.durationSecs)
    Column {
        ListItem(
            modifier = Modifier.clickable(onClick = onStart),
            headlineContent = { Text(recent.name ?: length, style = MaterialTheme.typography.titleMedium) },
            supportingContent = {
                val runs = recent.runs.toInt()
                val times = pluralStringResource(R.plurals.times_run, runs, runs)
                Text(if (recent.name != null) stringResource(R.string.length_and_times_run, length, times) else times)
            }
        )
        when (recent.saveSuggestion) {
            SaveSuggestion.NONE -> Unit
            SaveSuggestion.OFFERED -> Row(
                Modifier.padding(start = 16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                AssistChip(onClick = onSave, label = { Text(stringResource(R.string.save_this_timer)) })
                TextButton(onClick = onDecline) { Text(stringResource(R.string.not_now)) }
            }
            SaveSuggestion.PROMINENT -> Card(
                Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)
            ) {
                Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.save_this_timer_often),
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.weight(1f).padding(start = 8.dp)
                    )
                    TextButton(onClick = onDecline) { Text(stringResource(R.string.not_now)) }
                    Button(onClick = onSave) { Text(stringResource(R.string.save_timer)) }
                }
            }
        }
    }
}

/** Asks for a name when saving a recent that ran without one. */
@Composable
private fun NameDialog(onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.name_this_timer)) },
        text = {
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
