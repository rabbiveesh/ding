package app.ding.sounds

import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.RingtoneManager
import androidx.core.net.toUri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Importing a sound: any audio the phone reads becomes small mono Opus. */
@RunWith(AndroidJUnit4::class)
class SoundImportTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun aStereoWavBecomesMonoOpusFarSmallerAndJustAsLong() = runBlocking {
        val wav = sineWav(seconds = 3, sampleRate = 44_100, channels = 2)

        val compressed = SoundImport.compress(context, wav.toUri())
        assertNotNull(compressed)
        compressed!!

        val out = File(context.cacheDir, "out.mp4").apply { writeBytes(compressed.audio) }
        val format = MediaExtractor().run {
            setDataSource(out.path)
            getTrackFormat(0)
        }
        assertEquals(MediaFormat.MIMETYPE_AUDIO_OPUS, format.getString(MediaFormat.KEY_MIME))
        assertEquals(1, format.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
        assertTrue("about 3 s, was ${compressed.durationMs}", abs(compressed.durationMs - 3000) < 200)
        assertTrue(
            "far smaller than ${wav.length()}, was ${compressed.audio.size}",
            compressed.audio.size < wav.length() / 10
        )
    }

    @Test
    fun aRingtoneOfThePhoneCanBeImportedSoItTravels() = runBlocking {
        val ringtones = RingtoneManager(context).apply { setType(RingtoneManager.TYPE_ALARM) }
        ringtones.cursor
        val ringtone = ringtones.getRingtoneUri(0)
        assertNotNull("the phone has an alarm sound", ringtone)

        val compressed = SoundImport.compress(context, ringtone!!)

        assertNotNull(compressed)
        assertTrue(compressed!!.durationMs > 0)
    }

    @Test
    fun aSongsLengthIsKnownAtOnceAndItsCompressingReportsProgress() = runBlocking {
        val song = sineWav(seconds = 180, sampleRate = 44_100, channels = 2)
        val length = SoundImport.durationMs(context, song.toUri())
        assertTrue("about 3 minutes, was $length", abs(length!! - 180_000) < 500)

        val progress = mutableListOf<Int>()
        val started = System.nanoTime()
        val compressed = SoundImport.compress(context, song.toUri()) { progress += it }
        val ms = (System.nanoTime() - started) / 1_000_000
        android.util.Log.i("SoundImportTest", "3 min song compressed in $ms ms to ${compressed?.audio?.size} bytes")

        assertNotNull(compressed)
        assertTrue(
            "progress was reported: $progress",
            progress.isNotEmpty() && progress.zipWithNext().all { (a, b) -> a <= b }
        )
    }

    @Test
    fun aFileThatIsntSoundIsRefused() = runBlocking {
        val junk = File(context.cacheDir, "junk.wav").apply { writeText("not a sound") }
        assertNull(SoundImport.durationMs(context, junk.toUri()))
        assertNull(SoundImport.compress(context, junk.toUri()))
    }

    /** A WAV file of a 440 Hz tone. */
    private fun sineWav(seconds: Int, sampleRate: Int, channels: Int): File {
        val frames = seconds * sampleRate
        val data = ByteBuffer.allocate(frames * channels * 2).order(ByteOrder.LITTLE_ENDIAN)
        repeat(frames) { n ->
            val sample = (sin(2 * PI * 440 * n / sampleRate) * 12_000).toInt().toShort()
            repeat(channels) { data.putShort(sample) }
        }
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()).putInt(36 + data.capacity()).put("WAVE".toByteArray())
            put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(channels.toShort())
            putInt(sampleRate).putInt(sampleRate * channels * 2).putShort((channels * 2).toShort()).putShort(16)
            put("data".toByteArray()).putInt(data.capacity())
        }
        return File(context.cacheDir, "tone.wav").apply { writeBytes(header.array() + data.array()) }
    }
}
