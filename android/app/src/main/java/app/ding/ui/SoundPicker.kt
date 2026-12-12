package app.ding.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.RingtoneManager
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.core.content.IntentCompat
import androidx.core.net.toUri
import androidx.media3.common.C
import androidx.media3.exoplayer.ExoPlayer
import app.ding.R
import app.ding.core.DingException
import app.ding.core.ImportedSound
import app.ding.core.Sound
import app.ding.soundBook
import app.ding.sounds.BundledSound
import app.ding.sounds.SoundImport
import app.ding.sounds.formatClipTime
import app.ding.sounds.playable
import app.ding.sounds.title
import app.ding.sounds.uri
import kotlinx.coroutines.launch

/**
 * Picks a sound: the phone's alarm sound, one that comes with the app, or any ringtone on
 * the phone (through the phone's own picker). With [inheritLabel], "none" is offered too,
 * meaning "use the set's sound". Each choice plays a preview.
 */
@Composable
fun SoundPicker(current: Sound?, inheritLabel: String?, onPick: (Sound?) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var chosen by remember { mutableStateOf(current) }
    val preview = rememberPreview()
    val scope = rememberCoroutineScope()
    var importing by remember { mutableStateOf(false) }
    var importProblem by remember { mutableStateOf<String?>(null) }
    var clipping by remember { mutableStateOf<ImportedSound?>(null) }
    val imported = remember(importing) {
        try {
            context.soundBook()?.sounds().orEmpty()
        } catch (_: DingException) {
            emptyList()
        }
    }
    val importFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            importing = true
            importProblem = null
            importProblem = when (val result = importSound(context, uri)) {
                is Imported.Done -> {
                    clipping = result.sound
                    null
                }
                is Imported.Failed -> result.message
            }
            importing = false
        }
    }
    val staysHere = stringResource(R.string.ringtone_stays_here)
    // A ringtone from the phone is imported, so it rings on the other phones too. If it
    // can't be read, it stays a ringtone of this phone (which the others ring as the default).
    val pickFromPhone = rememberLauncherForActivityResult(PickRingtone) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        preview.stop()
        scope.launch {
            importing = true
            importProblem = null
            when (val result = importSound(context, uri, Sound.Phone(uri.toString()).title(context))) {
                is Imported.Done -> onPick(Sound.Imported(result.sound.hash, 0u, result.sound.durationMs))
                is Imported.Failed -> {
                    // Still choosable for this phone, with why it won't travel.
                    chosen = Sound.Phone(uri.toString())
                    importProblem = staysHere
                }
            }
            importing = false
        }
    }
    val options = buildList {
        if (inheritLabel != null) add(null to inheritLabel)
        add(Sound.PhoneAlarm to Sound.PhoneAlarm.title(context))
        BundledSound.entries.forEach { add(it.sound() to stringResource(it.title)) }
        (current as? Sound.Phone)?.let { add(it to it.title(context)) }
        (chosen as? Sound.Phone)?.takeIf { it != current }?.let { add(it to it.title(context)) }
        (current as? Sound.Imported)?.let { add(it to it.title(context)) }
    }
    AlertDialog(
        onDismissRequest = {
            preview.stop()
            onDismiss()
        },
        title = { Text(stringResource(R.string.choose_sound)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                options.forEach { (sound, label) ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .selectable(selected = sound == chosen, role = Role.RadioButton) {
                                chosen = sound
                                preview.play(context, sound)
                            },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = sound == chosen, onClick = null)
                        Text(label)
                    }
                }
                TextButton(onClick = { pickFromPhone.launch((chosen as? Sound.Phone)?.uri?.toUri()) }) {
                    Text(stringResource(R.string.sound_from_phone))
                }
                if (imported.isNotEmpty()) {
                    Text(stringResource(R.string.your_sounds), style = MaterialTheme.typography.titleSmall)
                }
                imported.forEach { sound ->
                    TextButton(onClick = {
                        preview.stop()
                        clipping = sound
                    }) {
                        Text(if (sound.here) sound.name else stringResource(R.string.sound_not_here, sound.name))
                    }
                }
                TextButton(onClick = { importFile.launch(arrayOf("audio/*")) }, enabled = !importing) {
                    Text(stringResource(if (importing) R.string.importing_sound else R.string.import_sound))
                }
                importProblem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                preview.stop()
                onPick(chosen)
            }) { Text(stringResource(R.string.done)) }
        },
        dismissButton = {
            TextButton(onClick = {
                preview.stop()
                onDismiss()
            }) { Text(stringResource(R.string.cancel)) }
        }
    )
    clipping?.let { sound ->
        ClipEditor(
            sound,
            current as? Sound.Imported,
            onPick = {
                preview.stop()
                clipping = null
                onPick(it)
            },
            onDismiss = { clipping = null }
        )
    }
}

/** What importing a file came to. */
private sealed interface Imported {
    data class Done(val sound: ImportedSound) : Imported

    data class Failed(val message: String) : Imported
}

/** Compresses the file at [uri] and keeps it as an imported sound, named after the file. */
private suspend fun importSound(context: Context, uri: Uri, name: String? = null): Imported {
    val failed = Imported.Failed(context.getString(R.string.import_failed))
    val book = context.soundBook() ?: return failed
    val compressed = SoundImport.compress(context, uri) ?: return failed
    val named = name ?: context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
        ?.use { if (it.moveToFirst()) it.getString(0) else null }
        ?.substringBeforeLast('.')
        ?.takeIf { it.isNotBlank() }
        ?: context.getString(R.string.your_sounds)
    return try {
        Imported.Done(
            book.import(
                compressed.audio,
                named,
                compressed.durationMs.toUInt(),
                System.currentTimeMillis().toDouble()
            )
        )
    } catch (e: DingException) {
        Imported.Failed(e.userMessage)
    }
}

/** Chooses the stretch of [sound] to ring with, playing it to try. */
@Composable
private fun ClipEditor(sound: ImportedSound, current: Sound.Imported?, onPick: (Sound) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val preview = rememberPreview()
    val length = sound.durationMs.toFloat()
    val start0 = current?.takeIf { it.hash == sound.hash }?.startMs?.toFloat() ?: 0f
    val end0 = current?.takeIf { it.hash == sound.hash }?.endMs?.toFloat() ?: minOf(length, 30_000f)
    var range by remember { mutableStateOf(start0..end0) }
    val clip = {
        Sound.Imported(
            sound.hash,
            range.start.toUInt(),
            range.endInclusive.toUInt().coerceAtLeast(
                range.start.toUInt() + 1u
            )
        )
    }
    AlertDialog(
        onDismissRequest = {
            preview.stop()
            onDismiss()
        },
        title = { Text(stringResource(R.string.choose_clip)) },
        text = {
            Column {
                Text(sound.name, style = MaterialTheme.typography.titleMedium)
                RangeSlider(value = range, onValueChange = { range = it }, valueRange = 0f..length)
                Text(
                    stringResource(
                        R.string.clip_range,
                        formatClipTime(range.start.toUInt()),
                        formatClipTime(range.endInclusive.toUInt())
                    )
                )
                TextButton(onClick = { preview.play(context, clip()) }, enabled = sound.here) {
                    Text(stringResource(R.string.play_clip))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                preview.stop()
                onPick(clip())
            }) { Text(stringResource(R.string.done)) }
        },
        dismissButton = {
            TextButton(onClick = {
                preview.stop()
                onDismiss()
            }) { Text(stringResource(R.string.cancel)) }
        }
    )
}

/** Plays one sound (or clip) at a time, as a choice is made; stops when the picker goes. */
class Preview {
    private var playing: ExoPlayer? = null

    fun play(context: Context, sound: Sound?) {
        stop()
        val item = sound?.playable(context) ?: return
        playing = ExoPlayer.Builder(context).build().apply {
            setAudioAttributes(
                androidx.media3.common.AudioAttributes.Builder().setUsage(C.USAGE_ALARM).build(),
                false
            )
            setMediaItem(item)
            prepare()
            play()
        }
    }

    fun stop() {
        playing?.release()
        playing = null
    }
}

@Composable
fun rememberPreview(): Preview {
    val preview = remember { Preview() }
    DisposableEffect(preview) { onDispose { preview.stop() } }
    return preview
}

/** The phone's own ringtone picker. */
private object PickRingtone : ActivityResultContract<Uri?, Uri?>() {
    override fun createIntent(context: Context, input: Uri?) = Intent(RingtoneManager.ACTION_RINGTONE_PICKER)
        .putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALL)
        .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, false)
        .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, false)
        .putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, input)

    override fun parseResult(resultCode: Int, intent: Intent?): Uri? = intent
        ?.takeIf { resultCode == Activity.RESULT_OK }
        ?.let { IntentCompat.getParcelableExtra(it, RingtoneManager.EXTRA_RINGTONE_PICKED_URI, Uri::class.java) }
}
