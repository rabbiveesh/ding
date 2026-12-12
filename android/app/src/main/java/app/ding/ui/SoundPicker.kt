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
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.media3.common.C
import androidx.media3.common.MediaItem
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
import app.ding.sounds.ringtoneTitle
import app.ding.sounds.title
import app.ding.sounds.uri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
    var importProblem by remember { mutableStateOf<String?>(null) }
    var clipping by remember { mutableStateOf<ClipSource?>(null) }
    var imports by remember { mutableIntStateOf(0) }
    val imported = remember(imports) {
        try {
            context.soundBook()?.sounds().orEmpty()
        } catch (_: DingException) {
            emptyList()
        }
    }
    val readFailed = stringResource(R.string.import_failed)
    // A file, or a ringtone from the phone (imported too, so it rings the same on every phone:
    // a sound only one phone has can't be saved at all). Compressing starts at once, in the
    // background, while the user chooses the part to ring.
    val startImport = { uri: Uri, name: String? ->
        preview.stop()
        importProblem = null
        scope.launch {
            val source = startImporting(context, scope, uri, name) { imports++ }
            if (source == null) importProblem = readFailed else clipping = source
        }
        Unit
    }
    val importFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { startImport(it, null) }
    }
    val pickFromPhone = rememberLauncherForActivityResult(PickRingtone) { uri ->
        uri?.let { startImport(it, ringtoneTitle(context, it)) }
    }
    val options = buildList {
        if (inheritLabel != null) add(null to inheritLabel)
        add(Sound.PhoneAlarm to Sound.PhoneAlarm.title(context))
        BundledSound.entries.forEach { add(it.sound() to stringResource(it.title)) }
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
                TextButton(onClick = { pickFromPhone.launch(null) }) {
                    Text(stringResource(R.string.sound_from_phone))
                }
                if (imported.isNotEmpty()) {
                    Text(stringResource(R.string.your_sounds), style = MaterialTheme.typography.titleSmall)
                }
                imported.forEach { sound ->
                    TextButton(onClick = {
                        preview.stop()
                        clipping = ClipSource.Saved(sound)
                    }) {
                        Text(if (sound.here) sound.name else stringResource(R.string.sound_not_here, sound.name))
                    }
                }
                TextButton(onClick = { importFile.launch(arrayOf("audio/*")) }) {
                    Text(stringResource(R.string.import_sound))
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
    clipping?.let { source ->
        ClipEditor(
            source,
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

/** What the clip editor chooses a part of: a sound already imported, or one being imported. */
private sealed interface ClipSource {
    val name: String
    val durationMs: UInt

    /** What a clip from [startMs] to [endMs] plays, to try it. */
    fun playable(context: Context, startMs: UInt, endMs: UInt): MediaItem?

    data class Saved(val sound: ImportedSound) : ClipSource {
        override val name get() = sound.name
        override val durationMs get() = sound.durationMs

        override fun playable(context: Context, startMs: UInt, endMs: UInt) =
            Sound.Imported(sound.hash, startMs, endMs).playable(context)
    }

    /**
     * A file being compressed in the background: tried from the file itself (instant), and
     * kept once [result] is ready, as only then is it known by the hash of its audio.
     */
    class Importing(
        override val name: String,
        override val durationMs: UInt,
        val uri: Uri,
        val result: Deferred<Imported>,
        val progress: State<Int>
    ) : ClipSource {
        override fun playable(context: Context, startMs: UInt, endMs: UInt) =
            playable(uri, startMs.toLong() until endMs.toLong())
    }
}

/** What importing a file came to. */
private sealed interface Imported {
    data class Done(val sound: ImportedSound) : Imported

    data class Failed(val message: String) : Imported
}

/**
 * Starts importing [uri] (named [name], else after the file) in [scope]: compressing in the
 * background, then keeping it as an imported sound and calling [onKept]. None if the phone
 * can't read it as a sound at all.
 */
private suspend fun startImporting(
    context: Context,
    scope: CoroutineScope,
    uri: Uri,
    name: String?,
    onKept: () -> Unit
): ClipSource.Importing? {
    val durationMs = SoundImport.durationMs(context, uri) ?: return null
    val named = name ?: withContext(Dispatchers.IO) {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
    }
        ?.substringBeforeLast('.')
        ?.takeIf { it.isNotBlank() }
        ?: context.getString(R.string.your_sounds)
    val progress = mutableIntStateOf(0)
    val result = scope.async {
        val failed = Imported.Failed(context.getString(R.string.import_failed))
        val book = context.soundBook() ?: return@async failed
        val compressed = SoundImport.compress(context, uri) { progress.intValue = it } ?: return@async failed
        try {
            Imported.Done(
                book.import(
                    compressed.audio,
                    named,
                    compressed.durationMs.toUInt(),
                    System.currentTimeMillis().toDouble()
                )
            ).also { onKept() }
        } catch (e: DingException) {
            Imported.Failed(e.userMessage)
        }
    }
    return ClipSource.Importing(named, durationMs.toUInt(), uri, result, progress)
}

/** Chooses the stretch of [source] to ring with, playing it to try. */
@Composable
private fun ClipEditor(source: ClipSource, current: Sound.Imported?, onPick: (Sound) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val preview = rememberPreview()
    val scope = rememberCoroutineScope()
    val length = source.durationMs.toFloat().coerceAtLeast(1f)
    val saved = (source as? ClipSource.Saved)?.sound
    val same = current?.takeIf { saved != null && it.hash == saved.hash }
    var range by remember {
        mutableStateOf(
            (same?.startMs?.toFloat() ?: 0f)..(same?.endMs?.toFloat() ?: minOf(length, 30_000f))
        )
    }
    var waiting by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    val start = { range.start.toUInt() }
    val end = { range.endInclusive.toUInt().coerceAtLeast(range.start.toUInt() + 1u) }
    val here = saved?.here ?: true
    AlertDialog(
        onDismissRequest = {
            preview.stop()
            onDismiss()
        },
        title = { Text(stringResource(R.string.choose_clip)) },
        text = {
            Column {
                Text(source.name, style = MaterialTheme.typography.titleMedium)
                RangeSlider(value = range, onValueChange = { range = it }, valueRange = 0f..length)
                Text(stringResource(R.string.clip_range, formatClipTime(start()), formatClipTime(end())))
                TextButton(onClick = {
                    preview.play(context, source.playable(context, start(), end()))
                }, enabled = here) {
                    Text(stringResource(R.string.play_clip))
                }
                (source as? ClipSource.Importing)?.let {
                    if (!it.result.isCompleted) {
                        Text(
                            stringResource(R.string.compressing_sound, it.progress.value),
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
                problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    preview.stop()
                    when (source) {
                        is ClipSource.Saved -> onPick(Sound.Imported(source.sound.hash, start(), end()))
                        is ClipSource.Importing -> scope.launch {
                            waiting = true
                            when (val result = source.result.await()) {
                                is Imported.Done -> onPick(Sound.Imported(result.sound.hash, start(), end()))
                                is Imported.Failed -> problem = result.message
                            }
                            waiting = false
                        }
                    }
                },
                enabled = !waiting
            ) { Text(stringResource(if (waiting) R.string.finishing_import else R.string.done)) }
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

    fun play(context: Context, sound: Sound?) = play(context, sound?.playable(context))

    fun play(context: Context, item: MediaItem?) {
        stop()
        if (item == null) return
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
