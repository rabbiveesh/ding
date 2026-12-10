package app.ding.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.Ringtone
import android.media.RingtoneManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.core.content.IntentCompat
import androidx.core.net.toUri
import app.ding.R
import app.ding.core.Sound
import app.ding.sounds.BundledSound
import app.ding.sounds.title
import app.ding.sounds.uri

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
    val pickFromPhone = rememberLauncherForActivityResult(PickRingtone) { uri ->
        if (uri != null) {
            preview.stop()
            onPick(Sound.Phone(uri.toString()))
        }
    }
    val options = buildList {
        if (inheritLabel != null) add(null to inheritLabel)
        add(Sound.PhoneAlarm to Sound.PhoneAlarm.title(context))
        BundledSound.entries.forEach { add(it.sound() to stringResource(it.title)) }
        (current as? Sound.Phone)?.let { add(it to it.title(context)) }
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
}

/** Plays one sound at a time, briefly, as a choice is made; stops when the picker goes. */
private class Preview {
    private var playing: Ringtone? = null

    fun play(context: Context, sound: Sound?) {
        stop()
        playing = sound?.uri(context)?.let { RingtoneManager.getRingtone(context, it) }?.apply {
            audioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build()
            play()
        }
    }

    fun stop() {
        playing?.stop()
        playing = null
    }
}

@Composable
private fun rememberPreview(): Preview {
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
