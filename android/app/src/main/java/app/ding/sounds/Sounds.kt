package app.ding.sounds

import android.content.ContentResolver
import android.content.Context
import android.media.RingtoneManager
import android.net.Uri
import android.provider.MediaStore
import androidx.annotation.RawRes
import androidx.annotation.StringRes
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import app.ding.R
import app.ding.core.DingException
import app.ding.core.Sound
import app.ding.core.Vibration
import app.ding.core.audioKey
import app.ding.data.FileChangeStore
import app.ding.data.PhoneStorage
import app.ding.soundBook
import java.io.File

/** The sounds that come with the app (made by `sounds/make-sounds.sh`), by their stored id. */
enum class BundledSound(val id: String, @param:RawRes val raw: Int, @param:StringRes val title: Int) {
    CHIME("chime", R.raw.ding_chime, R.string.sound_chime),
    BELL("bell", R.raw.ding_bell, R.string.sound_bell),
    BEEPS("beeps", R.raw.ding_beeps, R.string.sound_beeps);

    fun sound() = Sound.Bundled(id)

    companion object {
        fun of(id: String) = entries.find { it.id == id }
    }
}

/** Where to play the sound from on this phone; none if it isn't here (it then rings with the default). */
fun Sound.uri(context: Context): Uri? = when (this) {
    Sound.PhoneAlarm -> RingtoneManager.getActualDefaultRingtoneUri(context, RingtoneManager.TYPE_ALARM)
    is Sound.Phone -> uri.toUri()
    is Sound.Bundled -> BundledSound.of(id)?.uri(context)
    is Sound.Imported -> audioFile(context, hash)?.toUri()
}

/** The stretch of the sound to play, in milliseconds: all of it, unless it is a clip. */
fun Sound.clip(): LongRange? = (this as? Sound.Imported)?.let { it.startMs.toLong() until it.endMs.toLong() }

/** What to play from [uri]: all of it, or the [clip] (in milliseconds) of it. */
fun playable(uri: Uri, clip: LongRange?): MediaItem {
    val item = MediaItem.Builder().setUri(uri)
    clip?.let {
        item.setClippingConfiguration(
            MediaItem.ClippingConfiguration.Builder()
                .setStartPositionMs(it.first)
                .setEndPositionMs(it.last + 1)
                .build()
        )
    }
    return item.build()
}

/** What to play for the sound on this phone; none if it isn't here. */
fun Sound.playable(context: Context): MediaItem? = uri(context)?.let { playable(it, clip()) }

/** An imported sound's audio on this phone, if it has arrived. */
fun audioFile(context: Context, hash: String): File? =
    FileChangeStore(PhoneStorage.changes(context)).fileFor(audioKey(hash)).takeIf { it.isFile }

/** Where a bundled sound plays from: inside the app, so always there. */
fun BundledSound.uri(context: Context): Uri = rawUri(context, raw)

/** The sound's name, as the user knows it. */
fun Sound.title(context: Context): String = when (this) {
    Sound.PhoneAlarm -> context.getString(R.string.sound_phone_alarm)
    // A ringtone picked on another phone points at a file there: here it has no title.
    is Sound.Phone -> ringtoneTitle(context, uri.toUri()) ?: context.getString(R.string.sound_on_another_phone)
    is Sound.Bundled -> BundledSound.of(id)?.let { context.getString(it.title) }
        ?: context.getString(R.string.sound_missing)
    is Sound.Imported -> {
        val name = try {
            context.soundBook()?.sounds()?.find { it.hash == hash }?.name
        } catch (_: DingException) {
            null
        }
        context.getString(
            R.string.sound_clip,
            name ?: context.getString(R.string.sound_missing),
            formatClipTime(startMs),
            formatClipTime(endMs)
        )
    }
}

/** A ringtone's title, if it is on this phone (and readable). */
private fun ringtoneTitle(context: Context, uri: Uri): String? = try {
    context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.TITLE), null, null, null)
        ?.use { if (it.moveToFirst()) it.getString(0) else null }
        ?.takeIf { it.isNotBlank() }
} catch (_: SecurityException) {
    RingtoneManager.getRingtone(context, uri)?.getTitle(context)
} catch (_: IllegalArgumentException) {
    null
}

/** A time into a sound, "1:05". */
fun formatClipTime(ms: UInt): String = (ms.toLong() / 1000).let { "%d:%02d".format(it / 60, it % 60) }

@StringRes
fun Vibration.title(): Int = when (this) {
    Vibration.NONE -> R.string.vibration_none
    Vibration.STANDARD -> R.string.vibration_standard
    Vibration.SHORT_PULSES -> R.string.vibration_short_pulses
    Vibration.LONG -> R.string.vibration_long
    Vibration.HEARTBEAT -> R.string.vibration_heartbeat
}

private fun rawUri(context: Context, @RawRes raw: Int): Uri = Uri.Builder()
    .scheme(ContentResolver.SCHEME_ANDROID_RESOURCE)
    .authority(context.packageName)
    .appendPath(raw.toString())
    .build()
