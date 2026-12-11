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

@UnstableApi
private class BaseLayerExtractor(private val inner: Extractor) : Extractor {
    override fun sniff(input: ExtractorInput) = inner.sniff(input)
    override fun init(output: ExtractorOutput) = inner.init(BaseLayerOutput(output))
    override fun read(input: ExtractorInput, seekPosition: PositionHolder) = inner.read(input, seekPosition)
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
