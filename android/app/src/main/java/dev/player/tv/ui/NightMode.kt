package dev.player.tv.ui

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.pow

/** Night mode: quiet speech comes up and loud scenes come down. One setting for the whole app. */
object NightMode {
    @Volatile var on = false
        private set

    fun load(context: Context) { on = prefs(context).getBoolean(KEY, false) }

    fun set(context: Context, value: Boolean) {
        on = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    private fun prefs(context: Context) = context.getSharedPreferences("night_mode", Context.MODE_PRIVATE)
    private const val KEY = "on"
}

/**
 * The compressor itself, on interleaved 16-bit samples: everything gets [MAKEUP_DB] louder and what is above
 * [THRESHOLD_DB] is pressed down [RATIO] to 1, never past full scale. With 5.1 or 7.1 the centre channel
 * (the dialogue) is raised and the bass channel lowered.
 */
class NightCompressor(sampleRate: Int, private val channels: Int) {
    private val attack = exp(-1.0 / (0.005 * sampleRate)).toFloat()
    private val release = exp(-1.0 / (0.3 * sampleRate)).toFloat()
    private val weights = FloatArray(channels) { i ->
        when {
            channels >= 6 && i == 2 -> 1.6f
            channels >= 6 && i == 3 -> 0.5f
            else -> 1f
        }
    }
    private val frame = FloatArray(channels)
    private var envelope = 0f

    fun process(input: ByteBuffer, output: ByteBuffer) {
        while (input.remaining() >= channels * 2) {
            var peak = 0f
            for (i in 0 until channels) {
                frame[i] = input.short / 32768f * weights[i]
                peak = maxOf(peak, abs(frame[i]))
            }
            val smoothing = if (peak > envelope) attack else release
            envelope = peak + smoothing * (envelope - peak)
            val level = 20f * log10(maxOf(envelope, 1e-5f))
            val pressed = if (level > THRESHOLD_DB) (THRESHOLD_DB - level) * (1f - 1f / RATIO) else 0f
            var gain = 10f.pow((pressed + MAKEUP_DB) / 20f)
            if (peak * gain > CEILING) gain = CEILING / peak
            for (i in 0 until channels) output.putShort((frame[i] * gain * 32767f).toInt().toShort())
        }
    }

    private companion object {
        const val THRESHOLD_DB = -24f
        const val RATIO = 4f
        const val MAKEUP_DB = 9f
        const val CEILING = 0.98f
    }
}

/** Runs the compressor in the player's audio chain; a plain copy while night mode is off. */
@OptIn(UnstableApi::class)
class NightModeProcessor : BaseAudioProcessor() {
    private var compressor: NightCompressor? = null

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat =
        if (inputAudioFormat.encoding == C.ENCODING_PCM_16BIT) inputAudioFormat else AudioProcessor.AudioFormat.NOT_SET

    override fun queueInput(inputBuffer: ByteBuffer) {
        // With nothing in, the "new" output buffer is the empty one that came in, and copying it onto itself throws.
        if (!inputBuffer.hasRemaining()) return
        val output = replaceOutputBuffer(inputBuffer.remaining())
        if (NightMode.on) {
            val c = compressor ?: NightCompressor(inputAudioFormat.sampleRate, inputAudioFormat.channelCount).also { compressor = it }
            c.process(inputBuffer, output)
        } else {
            compressor = null
            output.put(inputBuffer)
        }
        output.flip()
    }

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) { compressor = null }
}

/**
 * Sound sent on undecoded (Dolby or DTS to a soundbar) can't be changed, so night mode has the TV decode it
 * instead, when it can.
 */
@OptIn(UnstableApi::class)
class NightModeSink(sink: AudioSink) : ForwardingAudioSink(sink) {
    /** The current track is being passed through undecoded. */
    var passingThrough = false
        private set

    private fun mustDecode(format: Format): Boolean {
        val mime = format.sampleMimeType ?: return false
        if (!NightMode.on || mime == MimeTypes.AUDIO_RAW) return false
        return runCatching { MediaCodecUtil.getDecoderInfos(mime, false, false).isNotEmpty() }.getOrDefault(false)
    }

    override fun supportsFormat(format: Format): Boolean = !mustDecode(format) && super.supportsFormat(format)

    override fun getFormatSupport(format: Format): Int =
        if (mustDecode(format)) AudioSink.SINK_FORMAT_UNSUPPORTED else super.getFormatSupport(format)

    override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
        passingThrough = inputFormat.sampleMimeType != MimeTypes.AUDIO_RAW
        super.configure(inputFormat, specifiedBufferSize, outputChannels)
    }
}
