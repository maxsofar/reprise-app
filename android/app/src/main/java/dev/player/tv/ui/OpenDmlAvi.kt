package dev.player.tv.ui

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import androidx.media3.extractor.TrackOutput

/**
 * OpenDML AVI: the film is split over several RIFF segments, each with its own index. Media3's AVI reader
 * stops at the end of the first one (some releases put only nine seconds there), so these files are read here:
 * the chunks of every segment in order, and a seek looks up the index of the segment it lands in.
 * Other AVIs are left to Media3.
 */
@UnstableApi
class OpenDmlAviExtractor : Extractor {
    private class IndexEntry(val offset: Long, val duration: Long)

    private class Stream(
        val number: Int,
        val video: Boolean,
        val scale: Long,
        val rate: Long,
        /** Bytes per unit of time for constant bitrate sound; 0 when every chunk is one unit. */
        val sampleSize: Int,
        val format: Format,
        val index: List<IndexEntry>,
    ) {
        lateinit var track: TrackOutput
        var units = 0L
        fun unitsIn(bytes: Int) = if (sampleSize > 0) (bytes / sampleSize).toLong() else 1L
        fun timeUs(units: Long) = units * scale * C.MICROS_PER_SECOND / rate
        fun unitsBefore(segment: Int) = (0 until segment).sumOf { index[it].duration }
    }

    private enum class State { HEADER, FIND_MOVI, START, INDEX, READ }

    private var state = State.HEADER
    private var output: ExtractorOutput? = null
    private var streams = emptyList<Stream>()
    private var moviStart = 0L

    // The seek being looked up: the time asked for, the segment, and the chunk found so far.
    private var seekTimeUs = 0L
    private var segment = 0
    private var indexOf = 0
    private var target = 0L

    // The chunk being handed over.
    private var current: Stream? = null
    private var size = 0
    private var remaining = 0
    private var keyFrame = false

    override fun sniff(input: ExtractorInput): Boolean {
        val head = ByteArray(24)
        if (!input.peekFully(head, 0, head.size, true)) return false
        val length = headerLength(head) ?: return false
        val header = ByteArray(length)
        input.resetPeekPosition()
        if (!input.peekFully(header, 0, length, true)) return false
        return parse(header) != null
    }

    override fun init(output: ExtractorOutput) {
        this.output = output
    }

    override fun release() = Unit

    override fun seek(position: Long, timeUs: Long) {
        current = null
        if (streams.isEmpty()) {
            state = State.HEADER
            return
        }
        streams.forEach { it.units = 0 }
        if (timeUs <= 0) {
            state = State.START
            return
        }
        val video = streams.first { it.video }
        seekTimeUs = timeUs
        segment = segmentAt(timeUs)
        target = timeUs * video.rate / (video.scale * C.MICROS_PER_SECOND) - video.unitsBefore(segment)
        indexOf = 0
        state = State.INDEX
    }

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int = when (state) {
        State.HEADER -> readHeader(input)
        State.FIND_MOVI -> findMovi(input)
        State.START -> if (input.position == moviStart) {
            state = State.READ
            Extractor.RESULT_CONTINUE
        } else {
            jump(seekPosition, moviStart)
        }
        State.INDEX -> readIndex(input, seekPosition)
        State.READ -> readChunk(input)
    }

    private fun jump(holder: PositionHolder, position: Long): Int {
        holder.position = position
        return Extractor.RESULT_SEEK
    }

    private fun readHeader(input: ExtractorInput): Int {
        val head = ByteArray(24)
        input.resetPeekPosition()
        input.peekFully(head, 0, head.size)
        input.resetPeekPosition()
        val header = ByteArray(checkNotNull(headerLength(head)))
        input.readFully(header, 0, header.size)
        streams = checkNotNull(parse(header))
        val output = checkNotNull(output)
        streams.forEach {
            it.track = output.track(it.number, if (it.video) C.TRACK_TYPE_VIDEO else C.TRACK_TYPE_AUDIO)
            it.track.format(it.format)
        }
        output.endTracks()
        val video = streams.first { it.video }
        val durationUs = video.timeUs(video.unitsBefore(video.index.size))
        output.seekMap(object : SeekMap {
            override fun isSeekable() = true
            override fun getDurationUs() = durationUs
            // The index of the segment: seek() then finds the key frame in it.
            override fun getSeekPoints(timeUs: Long) =
                SeekMap.SeekPoints(SeekPoint(timeUs, video.index[segmentAt(timeUs)].offset))
        })
        state = State.FIND_MOVI
        return Extractor.RESULT_CONTINUE
    }

    private fun findMovi(input: ExtractorInput): Int {
        skipPadding(input)
        val head = ByteArray(12)
        input.resetPeekPosition()
        input.peekFully(head, 0, head.size)
        input.resetPeekPosition()
        if (head.fourcc(0) == "LIST" && head.fourcc(8) == "movi") {
            input.skipFully(12)
            moviStart = input.position
            state = State.READ
        } else {
            input.skipFully(8 + head.int(4))
        }
        return Extractor.RESULT_CONTINUE
    }

    private fun segmentAt(timeUs: Long): Int {
        val video = streams.first { it.video }
        var end = 0L
        video.index.forEachIndexed { i, entry ->
            end += entry.duration
            if (timeUs < video.timeUs(end)) return i
        }
        return video.index.lastIndex
    }

    /** One index chunk per call: the picture's first (it decides where to go), then each sound track's. */
    private fun readIndex(input: ExtractorInput, seekPosition: PositionHolder): Int {
        val video = streams.first { it.video }
        val ordered = listOf(video) + streams.filter { !it.video }
        val stream = ordered[indexOf]
        val at = stream.index[segment.coerceAtMost(stream.index.lastIndex)].offset
        if (input.position != at) return jump(seekPosition, at)
        val head = ByteArray(32)
        input.readFully(head, 0, head.size)
        val count = head.int(12).coerceIn(0, MAX_INDEX_ENTRIES)
        val entries = ByteArray(count * 8)
        input.readFully(entries, 0, entries.size)
        val base = head.long(20)
        // An entry points at the chunk's data, 8 bytes after its header; the top bit of its size marks "not a key frame".
        fun header(i: Int) = base + (entries.int(i * 8).toLong() and 0xffffffffL) - 8

        if (stream.video) {
            var i = target.coerceIn(0, (count - 1L).coerceAtLeast(0)).toInt()
            while (i > 0 && entries.int(i * 8 + 4) < 0) i--
            if (count == 0 || entries.int(i * 8 + 4) < 0) {
                if (segment > 0) {
                    // The key frame is back in the segment before.
                    segment--
                    target = video.index[segment].duration - 1
                } else {
                    state = State.START
                }
                return Extractor.RESULT_CONTINUE
            }
            video.units = video.unitsBefore(segment) + i
            moviOffset = header(i)
        } else {
            var units = stream.unitsBefore(segment)
            for (i in 0 until count) {
                if (header(i) >= moviOffset) break
                units += stream.unitsIn(entries.int(i * 8 + 4) and 0x7fffffff)
            }
            stream.units = units
        }
        if (++indexOf < ordered.size) return Extractor.RESULT_CONTINUE
        state = State.READ
        return jump(seekPosition, moviOffset)
    }

    /** Where reading goes on after a seek. */
    private var moviOffset = 0L

    private fun skipPadding(input: ExtractorInput) {
        // Chunks start on even positions.
        if (input.position and 1 == 1L) input.skipFully(1)
    }

    private fun readChunk(input: ExtractorInput): Int {
        current?.let { return readSample(input, it) }
        if (input.length != C.LENGTH_UNSET.toLong() && input.length - input.position < 9) return Extractor.RESULT_END_OF_INPUT
        skipPadding(input)
        val head = ByteArray(12)
        input.resetPeekPosition()
        if (!input.peekFully(head, 0, 8, true)) return Extractor.RESULT_END_OF_INPUT
        val id = head.fourcc(0)
        val length = head.int(4)
        if (id == "LIST" || id == "RIFF") {
            input.peekFully(head, 8, 4)
            input.resetPeekPosition()
            // The next segment and the lists of chunks are walked into; anything else is stepped over.
            val kind = head.fourcc(8)
            if (id == "RIFF" || kind == "movi" || kind == "rec ") {
                input.skipFully(12)
                return Extractor.RESULT_CONTINUE
            }
        }
        input.resetPeekPosition()
        // A length that runs past the end: a cut-off or damaged file, nothing more to read.
        if (length < 0 || (input.length != C.LENGTH_UNSET.toLong() && input.position + 8 + length > input.length)) {
            return Extractor.RESULT_END_OF_INPUT
        }
        val stream = streamOf(id)
        if (stream == null) {
            input.skipFully(8 + length)
            return Extractor.RESULT_CONTINUE
        }
        if (length == 0) {
            // A dropped frame still takes its time.
            input.skipFully(8)
            stream.units += stream.unitsIn(0)
            return Extractor.RESULT_CONTINUE
        }
        var key = true
        if (stream.video) {
            val start = ByteArray(8 + minOf(length, KEY_FRAME_PROBE))
            input.peekFully(start, 0, start.size)
            input.resetPeekPosition()
            key = isKeyFrame(stream.format.sampleMimeType, start, 8)
        }
        input.skipFully(8)
        current = stream
        size = length
        remaining = length
        keyFrame = key
        return Extractor.RESULT_CONTINUE
    }

    private fun readSample(input: ExtractorInput, stream: Stream): Int {
        val n = stream.track.sampleData(input, remaining, true)
        if (n == C.RESULT_END_OF_INPUT) return Extractor.RESULT_END_OF_INPUT
        remaining -= n
        if (remaining == 0) {
            stream.track.sampleMetadata(stream.timeUs(stream.units), if (keyFrame) C.BUFFER_FLAG_KEY_FRAME else 0, size, 0, null)
            stream.units += stream.unitsIn(size)
            current = null
        }
        return Extractor.RESULT_CONTINUE
    }

    /** "00dc" is picture of stream 0, "01wb" sound of stream 1. */
    private fun streamOf(id: String): Stream? {
        if (!id[0].isDigit() || !id[1].isDigit()) return null
        val kind = id.substring(2)
        if (kind != "dc" && kind != "db" && kind != "wb") return null
        return streams.firstOrNull { it.number == id.substring(0, 2).toInt() }
    }

    private fun isKeyFrame(mime: String?, data: ByteArray, from: Int): Boolean = when (mime) {
        MimeTypes.VIDEO_MJPEG -> true
        MimeTypes.VIDEO_MP42, MimeTypes.VIDEO_MP43 -> data[from].toInt() and 0xC0 == 0
        else -> {
            var result = false
            var i = from
            while (i + 3 < data.size) {
                if (data[i].toInt() == 0 && data[i + 1].toInt() == 0 && data[i + 2].toInt() == 1) {
                    val next = data[i + 3].toInt() and 0xff
                    if (mime == MimeTypes.VIDEO_H264) {
                        val type = next and 0x1f
                        if (type == 5 || type == 7) { result = true; break }
                        if (type == 1) break
                    } else if (next == 0xB6) {
                        // The two bits after the picture's start code are its type; 0 is a key frame.
                        result = i + 4 < data.size && data[i + 4].toInt() and 0xC0 == 0
                        break
                    }
                }
                i++
            }
            result
        }
    }

    /** How many bytes from the start of the file hold the headers, if this looks like an AVI. */
    private fun headerLength(head: ByteArray): Int? {
        if (head.fourcc(0) != "RIFF" || head.fourcc(8) != "AVI " || head.fourcc(12) != "LIST" || head.fourcc(20) != "hdrl") return null
        val length = head.int(16)
        return if (length in 4..MAX_HEADER_BYTES) 20 + length else null
    }

    /** The streams of an AVI split over several segments; null for any other, which Media3 reads. */
    private fun parse(header: ByteArray): List<Stream>? {
        val found = mutableListOf<Stream>()
        var number = 0
        var at = 24
        while (at + 12 <= header.size) {
            val length = header.int(at + 4)
            if (length < 0 || at + 8L + length > header.size) break
            if (header.fourcc(at) == "LIST" && header.fourcc(at + 8) == "strl") {
                parseStream(header, at + 12, at + 8 + length, number)?.let(found::add)
                number++
            }
            at += 8 + length + (length and 1)
        }
        val video = found.firstOrNull { it.video } ?: return null
        if (video.index.size < 2) return null
        return listOf(video) + found.filter { !it.video }
    }

    private fun parseStream(data: ByteArray, from: Int, to: Int, number: Int): Stream? {
        var strh = -1
        var strf = -1
        var strfLength = 0
        var index = emptyList<IndexEntry>()
        var at = from
        while (at + 8 <= to) {
            val length = data.int(at + 4)
            if (length < 0 || at + 8L + length > to) break
            val body = at + 8
            when (data.fourcc(at)) {
                "strh" -> if (length >= 48) strh = body
                "strf" -> if (length >= 16) { strf = body; strfLength = length }
                // A "super index" (type 0): where each segment's own index is, and how long the segment runs.
                "indx" -> if (length >= 24 && data[body + 3].toInt() == 0) {
                    val count = data.int(body + 4).coerceIn(0, (length - 24) / 16)
                    index = (0 until count).map {
                        val entry = body + 24 + it * 16
                        IndexEntry(data.long(entry), data.int(entry + 12).toLong() and 0xffffffffL)
                    }
                }
            }
            at += 8 + length + (length and 1)
        }
        if (strh < 0 || strf < 0 || index.isEmpty()) return null
        val type = data.fourcc(strh)
        val scale = data.int(strh + 20).toLong()
        val rate = data.int(strh + 24).toLong()
        if (scale <= 0 || rate <= 0) return null
        val format = Format.Builder().setId(number)
        val maxSize = data.int(strh + 36)
        if (maxSize > 0) format.setMaxInputSize(maxSize)
        return when (type) {
            "vids" -> {
                if (strfLength < 20) return null
                val mime = videoMime(data.fourcc(strf + 16)) ?: return null
                format.setSampleMimeType(mime).setWidth(data.int(strf + 4)).setHeight(Math.abs(data.int(strf + 8)))
                    .setFrameRate(rate.toFloat() / scale)
                Stream(number, true, scale, rate, 0, format.build(), index)
            }
            "auds" -> {
                val tag = data.short(strf)
                val mime = audioMime(tag) ?: return null
                format.setSampleMimeType(mime).setChannelCount(data.short(strf + 2)).setSampleRate(data.int(strf + 4))
                if (mime == MimeTypes.AUDIO_RAW) {
                    if (data.short(strf + 14) != 16) return null
                    format.setPcmEncoding(C.ENCODING_PCM_16BIT)
                }
                // AAC needs the setup bytes that follow the fixed fields.
                if (mime == MimeTypes.AUDIO_AAC && strfLength > 18) {
                    format.setInitializationData(listOf(data.copyOfRange(strf + 18, strf + strfLength)))
                }
                Stream(number, false, scale, rate, data.int(strh + 44), format.build(), index)
            }
            else -> null
        }
    }

    private fun videoMime(fourcc: String): String? = when (fourcc.uppercase()) {
        "XVID", "DIVX", "DX50", "FMP4", "MP4V" -> MimeTypes.VIDEO_MP4V
        "H264", "X264", "AVC1" -> MimeTypes.VIDEO_H264
        "MP42" -> MimeTypes.VIDEO_MP42
        "MP43", "DIV3" -> MimeTypes.VIDEO_MP43
        "MJPG" -> MimeTypes.VIDEO_MJPEG
        else -> null
    }

    private fun audioMime(tag: Int): String? = when (tag) {
        0x55 -> MimeTypes.AUDIO_MPEG
        0x2000 -> MimeTypes.AUDIO_AC3
        0x2001 -> MimeTypes.AUDIO_DTS
        0xff -> MimeTypes.AUDIO_AAC
        1 -> MimeTypes.AUDIO_RAW
        else -> null
    }

    private fun ByteArray.fourcc(at: Int) = String(this, at, 4, Charsets.ISO_8859_1)
    private fun ByteArray.short(at: Int) = (this[at].toInt() and 0xff) or (this[at + 1].toInt() and 0xff shl 8)
    private fun ByteArray.int(at: Int) = short(at) or (short(at + 2) shl 16)
    private fun ByteArray.long(at: Int) = (int(at).toLong() and 0xffffffffL) or (int(at + 4).toLong() shl 32)

    private companion object {
        const val MAX_HEADER_BYTES = 2 * 1024 * 1024
        const val MAX_INDEX_ENTRIES = 1_000_000
        const val KEY_FRAME_PROBE = 256
    }
}
