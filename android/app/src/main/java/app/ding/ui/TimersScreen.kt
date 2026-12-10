package app.ding.ui

import android.icu.text.MeasureFormat
import android.icu.util.Measure
import android.icu.util.MeasureUnit
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.ding.R
import app.ding.core.Timer
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TimersScreen(viewModel: TimersViewModel) {
    val timers by viewModel.timers.collectAsStateWithLifecycle()
    val error by viewModel.error.collectAsStateWithLifecycle()
    Scaffold(topBar = { TopAppBar(title = { Text(stringResource(R.string.app_name)) }) }) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            NewTimer(onSave = viewModel::add)
            viewModel.unreadableSaves.takeIf { it > 0u }?.toInt()?.let {
                Text(pluralStringResource(R.plurals.unreadable_saves, it, it))
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            LazyColumn(Modifier.fillMaxWidth()) {
                items(timers, key = { it.id }) { timer ->
                    SavedTimer(timer, onDelete = { viewModel.delete(timer) })
                }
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

@Composable
private fun NewTimer(onSave: (String, UInt) -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    var minutes by rememberSaveable { mutableStateOf("") }
    val parsedMinutes = minutes.toUIntOrNull()?.takeIf { it > 0u }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            label = { Text(stringResource(R.string.timer_name)) },
            singleLine = true,
            modifier = Modifier.weight(2f)
        )
        OutlinedTextField(
            value = minutes,
            onValueChange = { minutes = it.filter(Char::isDigit) },
            label = { Text(stringResource(R.string.timer_minutes)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.weight(1f)
        )
    }
    Button(
        onClick = {
            onSave(name.trim(), parsedMinutes!!)
            name = ""
            minutes = ""
        },
        enabled = name.isNotBlank() && parsedMinutes != null,
        modifier = Modifier.fillMaxWidth()
    ) { Text(stringResource(R.string.save_timer)) }
}

@Composable
private fun SavedTimer(timer: Timer, onDelete: () -> Unit) {
    ListItem(
        supportingContent = { Text(formatDuration(timer.durationSecs)) },
        trailingContent = { TextButton(onClick = onDelete) { Text(stringResource(R.string.delete_timer)) } }
    ) { Text(timer.name, style = MaterialTheme.typography.titleLarge) }
}

/** The timer's length as the phone's locale writes it, e.g. "1 hr, 30 min" in English. */
fun formatDuration(secs: UInt): String {
    val parts =
        listOf(
            secs / 3600u to MeasureUnit.HOUR,
            secs % 3600u / 60u to MeasureUnit.MINUTE,
            secs % 60u to MeasureUnit.SECOND
        ).filter { (amount, _) -> amount > 0u }
            .ifEmpty { listOf(0u to MeasureUnit.SECOND) }
            .map { (amount, unit) -> Measure(amount.toInt(), unit) }
    return MeasureFormat
        .getInstance(Locale.getDefault(), MeasureFormat.FormatWidth.SHORT)
        .formatMeasures(*parts.toTypedArray())
}
