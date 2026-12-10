package app.ding.sounds

import android.content.ContentResolver
import android.content.Context
import android.media.RingtoneManager
import android.net.Uri
import androidx.annotation.RawRes
import androidx.annotation.StringRes
import androidx.core.net.toUri
import app.ding.R
import app.ding.core.Sound
import app.ding.core.Vibration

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
}

/** Where a bundled sound plays from: inside the app, so always there. */
fun BundledSound.uri(context: Context): Uri = rawUri(context, raw)

/** The sound's name, as the user knows it. */
fun Sound.title(context: Context): String = when (this) {
    Sound.PhoneAlarm -> context.getString(R.string.sound_phone_alarm)
    is Sound.Phone ->
        RingtoneManager.getRingtone(context, uri.toUri())?.getTitle(context)
            ?: context.getString(R.string.sound_missing)
    is Sound.Bundled -> BundledSound.of(id)?.let { context.getString(it.title) }
        ?: context.getString(R.string.sound_missing)
}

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
