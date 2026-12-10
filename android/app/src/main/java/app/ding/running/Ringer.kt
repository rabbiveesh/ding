package app.ding.running

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.media.ToneGenerator
import android.os.Build
import android.os.PowerManager
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import app.ding.core.Ring
import app.ding.core.vibrationPattern
import app.ding.sounds.BundledSound
import app.ding.sounds.uri
import java.io.IOException

/**
 * Rings: a sound on a loop at alarm volume, and a vibration, until stopped. It never goes
 * silent: if the sound won't play, it falls back to the phone's own sounds, then to a
 * generated tone.
 */
class Ringer(private val context: Context) {
    private var player: MediaPlayer? = null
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
        player = (listOfNotNull(ring.sound.uri(context)) + defaultSounds()).firstNotNullOfOrNull(::play)
        if (player == null) playTone()
        vibrate(vibrationPattern(ring.vibration))
    }

    fun stop() {
        ringing = null
        player?.release()
        player = null
        tone?.release()
        tone = null
        vibrator.cancel()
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

    private fun play(sound: android.net.Uri): MediaPlayer? {
        val player = MediaPlayer()
        return try {
            player.setAudioAttributes(ALARM_AUDIO)
            player.setDataSource(context, sound)
            player.isLooping = true
            player.setWakeMode(context, PowerManager.PARTIAL_WAKE_LOCK)
            player.setOnErrorListener { _, _, _ ->
                stopSound()
                playTone()
                true
            }
            player.prepare()
            player.start()
            player
        } catch (e: IOException) {
            player.release()
            null
        } catch (e: IllegalStateException) {
            player.release()
            null
        } catch (e: SecurityException) {
            player.release()
            null
        }
    }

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
        val ALARM_AUDIO: AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
    }
}
