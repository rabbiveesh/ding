package app.ding.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.ding.R
import app.ding.core.Set
import app.ding.core.Timer
import app.ding.sounds.title

/** Which timer the editor is open for: a new one (in a set, or in none), or a saved one. */
sealed interface TimerEditing {
    data class New(val setId: String?) : TimerEditing

    data class Existing(val timer: Timer) : TimerEditing
}

/**
 * Edits a saved timer (name, minutes, its set, its own sound or its set's, and the widget pin),
 * or makes a new one: then only its name and minutes, in the set it was started from.
 */
@Composable
fun TimerEditor(
    editing: TimerEditing,
    sets: List<Set>,
    onAdd: (name: String, minutes: UInt, setId: String?) -> Unit,
    onSave: (Timer) -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit
) {
    val timer = (editing as? TimerEditing.Existing)?.timer
    val context = LocalContext.current
    var name by rememberSaveable { mutableStateOf(timer?.name.orEmpty()) }
    var minutes by rememberSaveable { mutableStateOf(timer?.let { (it.durationSecs / 60u).toString() }.orEmpty()) }
    var setId by rememberSaveable { mutableStateOf(timer?.setId ?: (editing as? TimerEditing.New)?.setId) }
    var sound by remember { mutableStateOf(timer?.sound) }
    var pinned by rememberSaveable { mutableStateOf(timer?.pinned ?: false) }
    var pickingSound by remember { mutableStateOf(false) }
    val parsedMinutes = minutes.toUIntOrNull()?.takeIf { it > 0u }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (timer == null) R.string.new_timer else R.string.edit_timer)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.timer_name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = minutes,
                    onValueChange = { minutes = it.filter(Char::isDigit) },
                    label = { Text(stringResource(R.string.timer_minutes)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth()
                )
                if (timer != null) {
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
                    ListItem(
                        modifier = Modifier.clickable { pinned = !pinned },
                        headlineContent = { Text(stringResource(R.string.pin_to_widget)) },
                        trailingContent = { Switch(checked = pinned, onCheckedChange = null) }
                    )
                    TextButton(onClick = onDelete, modifier = Modifier.align(Alignment.End)) {
                        Text(stringResource(R.string.delete_timer), color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val length = parsedMinutes ?: return@TextButton
                    if (timer == null) {
                        onAdd(name.trim(), length, setId)
                    } else {
                        onSave(
                            timer.copy(
                                name = name.trim(),
                                durationSecs = length * 60u,
                                setId = setId,
                                sound = sound,
                                pinned = pinned
                            )
                        )
                    }
                },
                enabled = parsedMinutes != null && name.isNotBlank()
            ) { Text(stringResource(R.string.save_timer)) }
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
