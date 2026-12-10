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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.ding.R
import app.ding.core.RunningTimer
import app.ding.core.Timer
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TimersScreen(viewModel: TimersViewModel) {
    val timers by viewModel.timers.collectAsStateWithLifecycle()
    val running by viewModel.running.collectAsStateWithLifecycle()
    val error by viewModel.error.collectAsStateWithLifecycle()
    Scaffold(topBar = { TopAppBar(title = { Text(stringResource(R.string.app_name)) }) }) { padding ->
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
            items(running, key = { it.runId }) { timer ->
                Running(timer, onAddMinute = { viewModel.addMinute(timer) }, onStop = { viewModel.stop(timer) })
            }
            items(timers, key = { it.id }) { timer ->
                SavedTimer(timer, onStart = { viewModel.start(timer) }, onDelete = { viewModel.delete(timer) })
            }
        }
    }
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
private fun SavedTimer(timer: Timer, onStart: () -> Unit, onDelete: () -> Unit) {
    ListItem(
        modifier = Modifier.clickable(onClick = onStart),
        supportingContent = { Text(formatDuration(timer.durationSecs)) },
        trailingContent = { TextButton(onClick = onDelete) { Text(stringResource(R.string.delete_timer)) } }
    ) { Text(timer.name, style = MaterialTheme.typography.titleLarge) }
}
