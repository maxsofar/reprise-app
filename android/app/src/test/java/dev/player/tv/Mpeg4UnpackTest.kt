package dev.player.tv

import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.extractor.TrackOutput
import dev.player.tv.ui.Mpeg4UnpackTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Mpeg4UnpackTest {
    /** A picture: start code, coding type in the top two bits, then [body] bytes of [fill]. */
    private fun vop(type: Int, body: Int, fill: Int) =
        byteArrayOf(0, 0, 1, 0xB6.toByte(), (type shl 6).toByte()) + ByteArray(body) { fill.toByte() }

    private class Out : TrackOutput {
        val samples = mutableListOf<Triple<Long, Int, ByteArray>>()
        private var pending = ByteArray(0)
        override fun format(format: Format) = Unit
        override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int) = length
        override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) {
            val b = ByteArray(length); data.readBytes(b, 0, length); pending += b
        }
        override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
            samples += Triple(timeUs, flags, pending); pending = ByteArray(0)
        }
    }

    private fun track(out: Out) = Mpeg4UnpackTrack(out).also {
        it.format(Format.Builder().setSampleMimeType(MimeTypes.VIDEO_MP4V).build())
    }

    private fun Mpeg4UnpackTrack.chunk(bytes: ByteArray, timeUs: Long, flags: Int = 0) {
        sampleData(ParsableByteArray(bytes), bytes.size)
        sampleMetadata(timeUs, flags, bytes.size, 0, null)
    }

    @Test
    fun packedPairsAreSplitAndShownInOrder() {
        val out = Out()
        val t = track(out)
        val i0 = vop(0, 50, 1); val p1 = vop(1, 40, 2); val b2 = vop(2, 30, 3); val p3 = vop(1, 40, 4); val b4 = vop(2, 30, 5)
        val placeholder = vop(1, 2, 0)
        t.chunk(i0, 0, flags = 1)
        t.chunk(p1 + b2, 40_000)
        t.chunk(placeholder, 80_000)
        t.chunk(p3 + b4, 120_000)
        t.chunk(placeholder, 160_000)
        t.chunk(vop(1, 40, 6), 200_000)
        // Handed over in decoding order, timed in showing order: I0 B2 P1 B4 P3.
        assertEquals(listOf(0L, 80_000L, 40_000L, 160_000L, 120_000L), out.samples.map { it.first })
        assertEquals(listOf(i0, p1, b2, p3, b4).map { it.toList() }, out.samples.map { it.third.toList() })
        assertEquals(1, out.samples[0].second)
    }

    @Test
    fun withoutBFramesTimesStay() {
        val out = Out()
        val t = track(out)
        for (n in 0 until 5) t.chunk(vop(if (n == 0) 0 else 1, 20, n), n * 40_000L)
        assertEquals(listOf(0L, 40_000L, 80_000L, 120_000L), out.samples.map { it.first })
    }

    @Test
    fun aSeekDropsWhatWasHeld() {
        val out = Out()
        val t = track(out)
        t.chunk(vop(0, 20, 1), 0, flags = 1)
        t.chunk(vop(1, 20, 2), 40_000)
        t.reset()
        t.chunk(vop(0, 20, 3), 600_000, flags = 1)
        t.chunk(vop(1, 20, 4), 640_000)
        assertEquals(listOf(0L, 600_000L), out.samples.map { it.first })
        assertTrue(out.samples[1].third[5] == 3.toByte())
    }

    @Test
    fun thePackedMarkIsCleared() {
        val vol = "DivX503b1393p".toByteArray() + byteArrayOf(0, 0, 1)
        Mpeg4UnpackTrack.unmarkPacked(vol)
        assertEquals("DivX503b1393n", String(vol, 0, 13))
        val other = "DivX503b1393n".toByteArray()
        Mpeg4UnpackTrack.unmarkPacked(other)
        assertEquals("DivX503b1393n", String(other))
    }
}
