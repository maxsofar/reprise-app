package dev.player.tv.ui

import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.TrackOutput

/**
 * XviD and DivX AVIs with B-frames, as handed to the TV's decoder.
 *
 * "Packed bitstream" releases (VirtualDub's, like Hannah Montana season 2) put a picture and the B-frame after it
 * in one chunk and leave a few-byte placeholder in the next. The MediaTek TV's hardware decoder choked on those
 * chunks, and each time kept some memory: within two minutes the whole TV had none left and hung. So the pair is
 * split, and the B-frame takes the placeholder's place, as ffmpeg's mpeg4_unpack_bframes does.
 *
 * An AVI also times its chunks in decoding order, while the decoder hands pictures back in showing order with the
 * times they came in with: a B-frame came out before the picture decoded ahead of it, its time running backwards.
 * So times are given in showing order: a B-frame is shown one frame before its slot, and a picture the B-frames
 * depend on just before the next such picture. That means holding a picture until the next one arrives.
 *
 * Other video passes straight through.
 */
@UnstableApi
internal class Mpeg4UnpackTrack(private val inner: TrackOutput) : TrackOutput {
    private class Frame(val data: ByteArray, val decodeUs: Long, val flags: Int)

    private var active = false
    private var buffer = ByteArray(256 * 1024)
    private var length = 0

    /** The B-frame of a packed chunk, waiting for the placeholder whose place it takes. */
    private var waitingB: ByteArray? = null

    /** A picture B-frames depend on, and the B-frames after it, until the next such picture says when it's shown. */
    private val held = ArrayList<Frame>()
    private var lastUs = C.TIME_UNSET
    private var frameUs = 0L

    override fun format(format: Format) {
        active = format.sampleMimeType == MimeTypes.VIDEO_MP4V
        inner.format(format)
    }

    /** After a seek: what was held belongs to the place left. */
    fun reset() {
        waitingB = null
        held.clear()
        length = 0
        lastUs = C.TIME_UNSET
    }

    override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int {
        if (!active) return inner.sampleData(input, length, allowEndOfInput, sampleDataPart)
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
        if (!active) return inner.sampleData(data, length, sampleDataPart)
        room(length)
        data.readBytes(buffer, this.length, length)
        this.length += length
    }

    override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
        if (!active) return inner.sampleMetadata(timeUs, flags, size, offset, cryptoData)
        val end = length - offset
        val chunk = buffer.copyOfRange(end - size, end)
        buffer.copyInto(buffer, 0, end, length)
        length = offset
        if (lastUs != C.TIME_UNSET && timeUs > lastUs && (frameUs == 0L || timeUs - lastUs < frameUs)) frameUs = timeUs - lastUs
        lastUs = timeUs

        val picture = unpack(chunk) ?: return
        unmarkPacked(picture)
        val frame = Frame(picture, timeUs, flags)
        if (codingType(picture) == B_VOP) {
            // A B-frame right after a seek has nothing to lean on; the decoder throws it away anyway.
            if (held.isNotEmpty()) held += frame
        } else {
            release(nextUs = timeUs)
            held += frame
        }
    }

    /** The picture this chunk stands for: a packed pair loses its B-frame, a placeholder gets it. */
    private fun unpack(chunk: ByteArray): ByteArray? {
        val vops = vopStarts(chunk)
        val b = waitingB
        return when {
            vops.size >= 2 -> {
                waitingB = chunk.copyOfRange(vops[1], chunk.size)
                chunk.copyOfRange(0, vops[1])
            }
            b != null && vops.size == 1 && chunk.size <= MAX_PLACEHOLDER -> {
                waitingB = null
                b
            }
            else -> {
                // No placeholder came for it: that B-frame is lost, as in ffmpeg.
                waitingB = null
                chunk
            }
        }
    }

    /** Hands over the held picture, shown just before [nextUs], and its B-frames, each shown a frame early. */
    private fun release(nextUs: Long) {
        if (held.isEmpty()) return
        val reference = held[0]
        write(reference, (nextUs - frameUs).coerceAtLeast(reference.decodeUs))
        for (i in 1 until held.size) write(held[i], held[i].decodeUs - frameUs)
        held.clear()
    }

    private fun write(frame: Frame, timeUs: Long) {
        inner.sampleData(ParsableByteArray(frame.data), frame.data.size, TrackOutput.SAMPLE_DATA_PART_MAIN)
        inner.sampleMetadata(timeUs, frame.flags, frame.data.size, 0, null)
    }

    private fun room(more: Int) {
        if (length + more > buffer.size) buffer = buffer.copyOf(maxOf(buffer.size * 2, length + more))
    }

    internal companion object {
        /** ffmpeg's limit for a placeholder ("N-VOP") chunk. */
        const val MAX_PLACEHOLDER = 19
        const val B_VOP = 2

        /** Where each picture (a VOP, start code 00 00 01 B6) begins. */
        fun vopStarts(data: ByteArray): List<Int> {
            val found = ArrayList<Int>(2)
            var i = 0
            while (i + 3 < data.size) {
                if (data[i].toInt() == 0 && data[i + 1].toInt() == 0 && data[i + 2].toInt() == 1 && data[i + 3] == 0xB6.toByte()) {
                    found += i
                    i += 4
                } else i++
            }
            return found
        }

        /** 0 I, 1 P, 2 B, 3 S; -1 without a picture. */
        fun codingType(data: ByteArray): Int {
            val at = vopStarts(data).firstOrNull() ?: return -1
            if (at + 4 >= data.size) return -1
            return (data[at + 4].toInt() and 0xff) shr 6
        }

        /**
         * DivX writes "DivX503b1393p" into the stream: the "p" says packed, and a decoder that reads it may try to
         * unpack again. Made "n", as ffmpeg does.
         */
        fun unmarkPacked(data: ByteArray) {
            var i = 0
            while (i + 4 < data.size) {
                if (data[i] == 'D'.code.toByte() && data[i + 1] == 'i'.code.toByte() && data[i + 2] == 'v'.code.toByte() && data[i + 3] == 'X'.code.toByte()) {
                    // The marker is plain text up to the next start code: its last letter is the one.
                    var j = i + 4
                    while (j < data.size && (data[j].toInt() and 0xff) in 0x21..0x7e) j++
                    val last = j - 1
                    if (last > i + 4 && data[last] == 'p'.code.toByte() && data[last - 1].toInt().toChar().isDigit()) {
                        data[last] = 'n'.code.toByte()
                    }
                    return
                }
                i++
            }
        }
    }
}
