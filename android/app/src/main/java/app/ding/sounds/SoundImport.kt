package app.ding.sounds

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.ChannelMixingAudioProcessor
import androidx.media3.common.audio.ChannelMixingMatrix
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.AudioEncoderSettings
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.InAppMp4Muxer
import androidx.media3.transformer.Transformer
import app.ding.core.maxSoundMs
import app.ding.core.soundBitRate
import java.io.File
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/** A sound compressed for keeping and syncing: its bytes, and how long it plays. */
class CompressedSound(val audio: ByteArray, val durationMs: Long)

/**
 * Compresses any audio file the phone can read into mono Opus (in an MP4 container) at the
 * core's bit rate, cut at the core's longest sound, with Media3 Transformer.
 */
@OptIn(UnstableApi::class)
object SoundImport {
    /** The compressed sound, or none if the phone couldn't read or compress the file. */
    suspend fun compress(context: Context, source: Uri): CompressedSound? = withContext(Dispatchers.Main) {
        val output = File.createTempFile("import", ".mp4", context.cacheDir)
        try {
            val result = export(context, source, output) ?: return@withContext null
            CompressedSound(withContext(Dispatchers.IO) { output.readBytes() }, result.durationMs)
        } finally {
            output.delete()
        }
    }

    private suspend fun export(context: Context, source: Uri, output: File): ExportResult? =
        suspendCancellableCoroutine { done ->
            val transformer = Transformer.Builder(context)
                .setAudioMimeType(MimeTypes.AUDIO_OPUS)
                // A file for keeping, not streaming: no space set aside up front, which would
                // be most of a short sound's bytes.
                .setMuxerFactory(InAppMp4Muxer.Factory().setAttemptStreamableOutputEnabled(false))
                .setEncoderFactory(
                    DefaultEncoderFactory.Builder(context)
                        .setRequestedAudioEncoderSettings(
                            AudioEncoderSettings.Builder().setBitrate(soundBitRate().toInt()).build()
                        )
                        .build()
                )
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        done.resume(exportResult)
                    }

                    override fun onError(
                        composition: Composition,
                        exportResult: ExportResult,
                        exportException: ExportException
                    ) {
                        done.resume(null)
                    }
                })
                .build()
            val item = MediaItem.Builder()
                .setUri(source)
                .setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder().setEndPositionMs(maxSoundMs().toLong()).build()
                )
                .build()
            // Down to one channel: Media3's own mix for mono and stereo, the average of all
            // channels for more (it has no default for those).
            val mono = ChannelMixingAudioProcessor().apply {
                for (channels in 1..2) putChannelMixingMatrix(ChannelMixingMatrix.createForConstantGain(channels, 1))
                for (channels in 3..8) {
                    putChannelMixingMatrix(ChannelMixingMatrix(channels, 1, FloatArray(channels) { 1f / channels }))
                }
            }
            // Opus encodes at 48 kHz.
            val resample = SonicAudioProcessor().apply { setOutputSampleRateHz(48_000) }
            val edited = EditedMediaItem.Builder(item)
                .setRemoveVideo(true)
                .setEffects(Effects(listOf(mono, resample), emptyList()))
                .build()
            transformer.start(edited, output.path)
            done.invokeOnCancellation { transformer.cancel() }
        }
}
