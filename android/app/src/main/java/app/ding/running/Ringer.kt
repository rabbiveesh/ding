package app.ding.running

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.RingtoneManager
import android.media.ToneGenerator
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import app.ding.core.Ring
import app.ding.core.vibrationPattern
import app.ding.sounds.BundledSound
import app.ding.sounds.playable
import app.ding.sounds.uri

/**
 * Rings: a sound (or a clip of one) on a loop at alarm volume, and a vibration, until
 * stopped. It never goes silent: if the sound isn't on this phone or won't play, it falls
 * back to the phone's own sounds, then to one that comes with the app, then to a generated
 * tone. Used from the main thread.
 */
class Ringer(private val context: Context) {
    private var player: ExoPlayer? = null
    private var tone: ToneGenerator? = null
    private val vibrator: Vibrator =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(VibratorManager::class.java).defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Vibrator::class.java)
        }

    private var ringing: Ring? = null

    /** Rings with [ring]; already ringing with it, it carries on undisturbed. */
    fun start(ring: Ring) {
        if (ring == ringing) return
        stop()
        ringing = ring
        playFirst(listOfNotNull(ring.sound.playable(context)) + defaultSounds().map { playable(it, null) })
        vibrate(vibrationPattern(ring.vibration))
    }

    fun stop() {
        ringing = null
        stopSound()
        tone?.release()
        tone = null
        vibrator.cancel()
    }

    /** Plays the first of [sounds] that will play, on a loop; the tone if none will. */
    private fun playFirst(sounds: List<MediaItem>) {
        val sound = sounds.firstOrNull() ?: return playTone()
        val player = ExoPlayer.Builder(context)
            .setAudioAttributes(ALARM_PLAYBACK, false)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
        player.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                if (this@Ringer.player !== player) return
                stopSound()
                playFirst(sounds.drop(1))
            }
        })
        player.setMediaItem(sound)
        player.repeatMode = Player.REPEAT_MODE_ONE
        player.prepare()
        player.play()
        this.player = player
    }

    /**
     * The phone's alarm sound, its ringtone, its notification sound, then a sound that comes
     * with the app (always there, even before the phone is first unlocked after a reboot,
     * when the phone's own sounds may not be readable yet).
     */
    private fun defaultSounds() = listOf(
        RingtoneManager.TYPE_ALARM,
        RingtoneManager.TYPE_RINGTONE,
        RingtoneManager.TYPE_NOTIFICATION
    ).mapNotNull { RingtoneManager.getActualDefaultRingtoneUri(context, it) } +
        BundledSound.BELL.uri(context)

    private fun stopSound() {
        player?.release()
        player = null
    }

    private fun playTone() {
        tone = ToneGenerator(AudioManager.STREAM_ALARM, ToneGenerator.MAX_VOLUME).also {
            it.startTone(ToneGenerator.TONE_SUP_RINGTONE)
        }
    }

    private fun vibrate(timings: List<ULong>) {
        if (timings.none { it > 0u }) return
        val pattern = VibrationEffect.createWaveform(timings.map { it.toLong() }.toLongArray(), 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            vibrator.vibrate(pattern, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM))
        } else {
            @Suppress("DEPRECATION")
            vibrator.vibrate(pattern, ALARM_AUDIO)
        }
    }

    private companion object {
        val ALARM_PLAYBACK: androidx.media3.common.AudioAttributes = androidx.media3.common.AudioAttributes.Builder()
            .setUsage(C.USAGE_ALARM)
            .setContentType(C.AUDIO_CONTENT_TYPE_SONIFICATION)
            .build()

        val ALARM_AUDIO: AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
    }
}
