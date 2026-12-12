package dev.player.tv.ui

import android.content.Context
import android.os.Handler
import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector

/**
 * MKV doesn't record the largest audio frame, so ExoPlayer falls back to the decoder's default
 * input buffer (32 KB on many devices). Hi-res FLAC and some PCM tracks have bigger frames, which
 * fails playback with "Buffer too small". Ask the decoder for room when the size is unknown.
 */
@OptIn(UnstableApi::class)
class PlayerRenderersFactory(context: Context) : DefaultRenderersFactory(context) {
    /** Set once the player is built. */
    var nightSink: NightModeSink? = null
        private set

    override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink =
        NightModeSink(
            DefaultAudioSink.Builder(context)
                .setEnableFloatOutput(enableFloatOutput)
                .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                .setAudioProcessors(arrayOf(NightModeProcessor()))
                .build()
        ).also { nightSink = it }

    override fun buildAudioRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        audioSink: AudioSink,
        eventHandler: Handler,
        eventListener: AudioRendererEventListener,
        out: ArrayList<Renderer>,
    ) {
        val built = ArrayList<Renderer>()
        super.buildAudioRenderers(context, extensionRendererMode, mediaCodecSelector, enableDecoderFallback,
            audioSink, eventHandler, eventListener, built)
        built.mapTo(out) {
            if (it is MediaCodecAudioRenderer) {
                RoomyAudioRenderer(context, mediaCodecSelector, enableDecoderFallback, eventHandler, eventListener, audioSink)
            } else it
        }
    }
}

@OptIn(UnstableApi::class)
private class RoomyAudioRenderer(
    context: Context,
    selector: MediaCodecSelector,
    enableDecoderFallback: Boolean,
    handler: Handler,
    listener: AudioRendererEventListener,
    sink: AudioSink,
) : MediaCodecAudioRenderer(context, selector, enableDecoderFallback, handler, listener, sink) {
    override fun getCodecMaxInputSize(codecInfo: MediaCodecInfo, format: Format, streamFormats: Array<out Format>): Int {
        val size = super.getCodecMaxInputSize(codecInfo, format, streamFormats)
        val declared = streamFormats.maxOfOrNull { it.maxInputSize } ?: Format.NO_VALUE
        return if (declared == Format.NO_VALUE) maxOf(size, 256 * 1024) else size
    }
}
