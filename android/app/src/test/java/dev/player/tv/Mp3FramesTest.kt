package dev.player.tv

import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.extractor.TrackOutput
import dev.player.tv.ui.Mp3FrameTrack
import org.junit.Assert.assertEquals
import org.junit.Test

class Mp3FramesTest {
    /** MPEG-1 Layer III, 128 kb/s at 44.1 kHz: 417 bytes and 1152 samples a frame. */
    private val frame = byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0x64) + ByteArray(413)

    @Test
    fun chunksComeOutAsSingleFrames() {
        val samples = mutableListOf<Pair<Long, Int>>()
        val inner = object : TrackOutput {
            override fun format(format: Format) = Unit
            override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int) = length
            override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) = Unit
            override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
                samples += timeUs to size
            }
        }
        val track = Mp3FrameTrack(inner)
        track.format(Format.Builder().setSampleMimeType(MimeTypes.AUDIO_MPEG).build())
        fun chunk(bytes: ByteArray, timeUs: Long) {
            track.sampleData(ParsableByteArray(bytes), bytes.size)
            track.sampleMetadata(timeUs, 1, bytes.size, 0, null)
        }
        val three = frame + frame + frame
        chunk(three.copyOfRange(0, 1000), 0)
        chunk(three.copyOfRange(1000, three.size), 500_000)
        assertEquals(listOf(0L to 417, 26_122L to 417, 52_244L to 417), samples)
        // A seek: the time jumps, and counting starts again from the chunk's own.
        samples.clear()
        chunk(frame, 60_000_000)
        assertEquals(listOf(60_000_000L to 417), samples)
    }
}
