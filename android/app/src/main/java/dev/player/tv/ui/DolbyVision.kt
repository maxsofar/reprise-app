package dev.player.tv.ui

import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput

/**
 * Dolby Vision profile 7 (Blu-ray remuxes) has an HDR10 film in its base layer, and no TV decoder
 * takes the profile itself: the player picked that track, found no decoder for it and sat on
 * "Opening stream" for good. Handed over as plain HEVC, the base layer plays, as HDR10 (the Mac
 * does the same).
 */
@UnstableApi
class BaseLayerExtractorsFactory(private val flags: Int = 0) : ExtractorsFactory {
    override fun createExtractors(): Array<Extractor> =
        DefaultExtractorsFactory().setMatroskaExtractorFlags(flags).createExtractors().map { BaseLayerExtractor(it) as Extractor }.toTypedArray()
}

private const val MAX_RESYNC_BYTES = 256L * 1024 * 1024

@UnstableApi
private class BaseLayerExtractor(private val inner: Extractor) : Extractor {
    override fun sniff(input: ExtractorInput) = inner.sniff(input)
    override fun init(output: ExtractorOutput) = inner.init(BaseLayerOutput(output))
    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        try {
            return inner.read(input, seekPosition)
        } catch (e: Exception) {
            if (e is InterruptedException || e is java.util.concurrent.CancellationException) throw e
            // A damaged stretch (a release with a run of zero bytes in the middle of the film): the MKV reader
            // gives up on it, so go on from the next cluster, as ffmpeg does; a few seconds are lost, not the film.
            if (!resync(input)) throw e
            inner.seek(input.position, C.TIME_UNSET)
            return Extractor.RESULT_CONTINUE
        }
    }

    /** Moves [input] to the start of the next cluster after where it is; false if there is none in reach. */
    private fun resync(input: ExtractorInput): Boolean {
        val id = byteArrayOf(0x1F, 0x43, 0xB6.toByte(), 0x75)
        val buffer = ByteArray(64 * 1024)
        // One byte on first, so a cluster the reader already choked on isn't found again.
        try { input.skipFully(1) } catch (e: java.io.IOException) { return false }
        var travelled = 0L
        while (travelled < MAX_RESYNC_BYTES) {
            val n = input.peek(buffer, 0, buffer.size)
            if (n == C.RESULT_END_OF_INPUT || n <= 0) return false
            var i = 0
            while (i + id.size <= n) {
                if (buffer[i] == id[0] && buffer[i + 1] == id[1] && buffer[i + 2] == id[2] && buffer[i + 3] == id[3]) {
                    input.skipFully(i)
                    return true
                }
                i++
            }
            // Keep the last bytes: an id may straddle two reads.
            val advance = maxOf(n - (id.size - 1), 1)
            input.skipFully(advance)
            travelled += advance
        }
        return false
    }
    override fun seek(position: Long, timeUs: Long) = inner.seek(position, timeUs)
    override fun release() = inner.release()
    override fun getUnderlyingImplementation(): Extractor = inner.underlyingImplementation
}

@UnstableApi
private class BaseLayerOutput(private val inner: ExtractorOutput) : ExtractorOutput {
    override fun track(id: Int, type: Int): TrackOutput {
        val track = inner.track(id, type)
        return if (type == C.TRACK_TYPE_VIDEO) BaseLayerTrack(track) else track
    }
    override fun endTracks() = inner.endTracks()
    override fun seekMap(seekMap: SeekMap) = inner.seekMap(seekMap)
}

@UnstableApi
private class BaseLayerTrack(private val inner: TrackOutput) : TrackOutput by inner {
    override fun format(format: Format) {
        val profile7 = format.sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION && format.codecs?.startsWith("dvhe.07") == true
        if (!profile7) return inner.format(format)
        // The base layer is HDR10: say so when the file doesn't, or the TV shows it as dim SDR.
        val colour = format.colorInfo ?: ColorInfo.Builder()
            .setColorSpace(C.COLOR_SPACE_BT2020).setColorTransfer(C.COLOR_TRANSFER_ST2084).setColorRange(C.COLOR_RANGE_LIMITED).build()
        inner.format(format.buildUpon().setSampleMimeType(MimeTypes.VIDEO_H265).setCodecs(null).setColorInfo(colour).build())
    }
}
