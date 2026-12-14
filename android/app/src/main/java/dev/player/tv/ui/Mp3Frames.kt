package dev.player.tv.ui

import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.MpegAudioUtil
import androidx.media3.extractor.TrackOutput

/**
 * Some AVIs pack half a second of MP3 into one chunk, which Android's MP3 decoder can't take whole: it failed
 * with "decoding failed". So an AVI's MP3 is handed over a frame at a time, a frame split between two chunks
 * included. Other sound passes through untouched.
 */
@UnstableApi
internal class Mp3FrameTrack(private val inner: TrackOutput) : TrackOutput {
    private var split = false
    private var buffer = ByteArray(16 * 1024)
    private var length = 0
    private var nextTimeUs = 0L
    private val header = MpegAudioUtil.Header()

    override fun format(format: Format) {
        split = format.sampleMimeType == MimeTypes.AUDIO_MPEG
        inner.format(format)
    }

    override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int {
        if (!split) return inner.sampleData(input, length, allowEndOfInput, sampleDataPart)
        room(length)
        val n = input.read(buffer, this.length, length)
        if (n == C.RESULT_END_OF_INPUT) {
            if (allowEndOfInput) return n
            throw java.io.EOFException()
        }
        this.length += n
        return n
    }

    override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) {
        if (!split) return inner.sampleData(data, length, sampleDataPart)
        room(length)
        data.readBytes(buffer, this.length, length)
        this.length += length
    }

    override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
        if (!split) return inner.sampleMetadata(timeUs, flags, size, offset, cryptoData)
        // Frames are timed by counting them. A chunk far from the count means a seek: what was left over goes.
        if (Math.abs(timeUs - nextTimeUs) > 1_000_000) {
            val fresh = minOf(size, length)
            buffer.copyInto(buffer, 0, length - fresh, length)
            length = fresh
            nextTimeUs = timeUs
        }
        var at = 0
        while (length - at >= 4) {
            val word = (0 until 4).fold(0) { all, i -> (all shl 8) or (buffer[at + i].toInt() and 0xff) }
            if (!header.setForHeaderData(word)) {
                at++
                continue
            }
            val frame = header.frameSize
            if (length - at < frame) break
            inner.sampleData(ParsableByteArray(buffer.copyOfRange(at, at + frame)), frame, TrackOutput.SAMPLE_DATA_PART_MAIN)
            inner.sampleMetadata(nextTimeUs, C.BUFFER_FLAG_KEY_FRAME, frame, 0, null)
            nextTimeUs += header.samplesPerFrame * C.MICROS_PER_SECOND / header.sampleRate
            at += frame
        }
        buffer.copyInto(buffer, 0, at, length)
        length -= at
    }

    private fun room(more: Int) {
        if (length + more > buffer.size) buffer = buffer.copyOf(maxOf(buffer.size * 2, length + more))
    }
}
