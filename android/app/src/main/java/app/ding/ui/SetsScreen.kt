package app.ding.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.ding.R
import app.ding.core.DingException
import app.ding.core.Set
import app.ding.core.SetBook
import app.ding.core.SetClash
import app.ding.core.SetVersion
import app.ding.core.Sound
import app.ding.core.Vibration
import app.ding.core.vibrations
import app.ding.sounds.title
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** The sets screen's state. */
class SetsViewModel(private val book: SetBook, tookIn: Flow<Long>) : ViewModel() {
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

    fun add(name: String, sound: Sound, vibration: Vibration) = edit { book.addSet(name, sound, vibration, now()) }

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
        viewModelScope.launch { tookIn.collect { read() } }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SetsScreen(viewModel: SetsViewModel, onBack: () -> Unit) {
    val sets by viewModel.sets.collectAsStateWithLifecycle()
    val error by viewModel.error.collectAsStateWithLifecycle()
    val clashes by viewModel.clashes.collectAsStateWithLifecycle()
    val deletedWhileEdited by viewModel.deletedWhileEdited.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var editing by remember { mutableStateOf<SetEditing?>(null) }
    var picking by remember { mutableStateOf<SetClash?>(null) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.sets)) },
                navigationIcon = { TextButton(onClick = onBack) { Text(stringResource(R.string.back)) } }
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(onClick = { editing = SetEditing.New }) {
                Text(stringResource(R.string.new_set))
            }
        }
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp)) {
            error?.let { item { Text(it, color = MaterialTheme.colorScheme.error) } }
            items(deletedWhileEdited, key = { "deleted/${it.id}" }) { set ->
                DeletedWhileEdited(
                    set.name,
                    onKeepDeleted = { viewModel.keepDeleted(set) },
                    onRestore = { viewModel.restore(set) }
                )
            }
            if (sets.isEmpty()) item { Text(stringResource(R.string.no_sets_yet), Modifier.padding(vertical = 16.dp)) }
            items(sets, key = { it.id }) { set ->
                ListItem(
                    modifier = Modifier.clickable { editing = SetEditing.Existing(set) },
                    headlineContent = { Text(set.name, style = MaterialTheme.typography.titleLarge) },
                    supportingContent = {
                        Column {
                            Text(
                                stringResource(
                                    R.string.sound_and_vibration,
                                    set.sound.title(context),
                                    stringResource(set.vibration.title())
                                )
                            )
                            clashes.firstOrNull { it.setId == set.id }?.let { clash ->
                                VersionsMarker { picking = clash }
                            }
                        }
                    }
                )
            }
        }
    }
    picking?.let { clash ->
        VersionsDialog(
            clash.versions,
            record = { it.set },
            describe = { set ->
                listOf(set.name, set.sound.title(context), stringResource(set.vibration.title()))
                    .joinToString(stringResource(R.string.list_separator))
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
        SetEditing.New -> SetEditor(
            existing = null,
            onSave = { name, sound, vibration ->
                viewModel.add(name, sound, vibration)
                editing = null
            },
            onDelete = null,
            onDismiss = { editing = null }
        )
        is SetEditing.Existing -> SetEditor(
            existing = what.set,
            onSave = { name, sound, vibration ->
                viewModel.save(what.set.copy(name = name, sound = sound, vibration = vibration))
                editing = null
            },
            onDelete = {
                viewModel.delete(what.set)
                editing = null
            },
            onDismiss = { editing = null }
        )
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
    onSave: (String, Sound, Vibration) -> Unit,
    onDelete: (() -> Unit)?,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var name by rememberSaveable { mutableStateOf(existing?.name.orEmpty()) }
    var sound by remember { mutableStateOf(existing?.sound ?: Sound.PhoneAlarm) }
    var vibration by rememberSaveable { mutableStateOf(existing?.vibration ?: Vibration.STANDARD) }
    var pickingSound by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (existing == null) R.string.new_set else R.string.edit_set)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.timer_name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                ListItem(
                    modifier = Modifier.clickable { pickingSound = true },
                    headlineContent = { Text(stringResource(R.string.sound)) },
                    supportingContent = { Text(sound.title(context)) }
                )
                Text(stringResource(R.string.vibration), style = MaterialTheme.typography.titleSmall)
                vibrations().forEach { option ->
                    ListItem(
                        modifier = Modifier.clickable { vibration = option },
                        leadingContent = { RadioButton(selected = option == vibration, onClick = null) },
                        headlineContent = { Text(stringResource(option.title())) }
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
            TextButton(onClick = { onSave(name, sound, vibration) }) {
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
