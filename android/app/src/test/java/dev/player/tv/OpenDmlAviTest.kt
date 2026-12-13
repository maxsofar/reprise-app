package dev.player.tv

import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import dev.player.tv.ui.OpenDmlAviExtractor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

/** Runs the reader over [file] the way the player does, including its jumps. */
private class Playback(private val file: ByteArray) : ExtractorOutput {
    data class Sample(val track: Int, val timeUs: Long, val key: Boolean, val size: Int)

    val samples = mutableListOf<Sample>()
    lateinit var seekMap: SeekMap
    private val extractor = OpenDmlAviExtractor()
    private var position = 0L
    private var input = open(0)

    fun sniffs() = extractor.sniff(open(0))

    init {
        extractor.init(this)
    }

    private fun open(from: Long): DefaultExtractorInput {
        var at = from.toInt()
        val source = DataReader { target, offset, length ->
            if (at >= file.size) return@DataReader C.RESULT_END_OF_INPUT
            val n = minOf(length, file.size - at, 700)
            file.copyInto(target, offset, at, at + n)
            at += n
            n
        }
        return DefaultExtractorInput(source, from, file.size.toLong())
    }

    fun play(limit: Int = Int.MAX_VALUE) {
        val holder = PositionHolder()
        while (samples.size < limit) {
            when (extractor.read(input, holder)) {
                Extractor.RESULT_END_OF_INPUT -> return
                Extractor.RESULT_SEEK -> input = open(holder.position)
            }
        }
    }

    fun seek(timeUs: Long) {
        samples.clear()
        val at = seekMap.getSeekPoints(timeUs).first.position
        input = open(at)
        extractor.seek(at, timeUs)
    }

    override fun track(id: Int, type: Int): TrackOutput = object : TrackOutput {
        override fun format(format: Format) = Unit
        override fun sampleData(data: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int =
            data.read(ByteArray(length), 0, length)
        override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) = Unit
        override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
            samples += Sample(id, timeUs, flags and C.BUFFER_FLAG_KEY_FRAME != 0, size)
        }
    }
    override fun endTracks() = Unit
    override fun seekMap(seekMap: SeekMap) { this.seekMap = seekMap }
}

private fun le(value: Long, bytes: Int) = ByteArray(bytes) { (value shr (8 * it)).toByte() }
private fun int(value: Int) = le(value.toLong(), 4)
private fun cat(vararg parts: ByteArray) = ByteArrayOutputStream().apply { parts.forEach { write(it) } }.toByteArray()
private fun chunk(id: String, body: ByteArray) =
    cat(id.toByteArray(), int(body.size), body, ByteArray(body.size and 1))
private fun list(id: String, kind: String, vararg parts: ByteArray) = chunk(id, cat(kind.toByteArray(), *parts))

/**
 * Three segments of four frames at 25 fps, with a sound chunk of 320 bytes (40 ms at 8000 bytes/s) before each
 * picture, bundled in "rec " lists. The first frame of the first two segments is a key frame.
 */
private fun openDml(): ByteArray {
    val frames = 4
    val segments = 3
    fun picture(key: Boolean) = cat(byteArrayOf(0, 0, 1, 0xB6.toByte(), if (key) 0 else 0x40), ByteArray(96))
    fun strl(video: Boolean, offsets: List<Long>): ByteArray {
        val strh = cat(
            (if (video) "vidsXVID" else "auds\u0000\u0000\u0000\u0000").toByteArray(), ByteArray(12),
            int(1), int(if (video) 25 else 8000), ByteArray(8), int(1000), ByteArray(4), int(if (video) 0 else 1), ByteArray(8),
        )
        val strf = if (video) {
            cat(int(40), int(640), int(480), ByteArray(4), "XVID".toByteArray(), ByteArray(20))
        } else {
            cat(le(0x55, 2), le(2, 2), int(48000), int(8000), le(1, 2), le(0, 2), le(0, 2))
        }
        val entries = offsets.map { cat(le(it, 8), int(0), int(if (video) frames else frames * 320)) }
        val indx = cat(le(4, 2), byteArrayOf(0, 0), int(segments), ByteArray(16), *entries.toTypedArray())
        return list("LIST", "strl", chunk("strh", strh), chunk("strf", strf), chunk("indx", indx))
    }
    fun header(video: List<Long>, audio: List<Long>) = list("LIST", "hdrl", chunk("avih", ByteArray(56)), strl(true, video), strl(false, audio))

    val blank = List(segments) { 0L }
    val headerSize = header(blank, blank).size
    val videoIndexes = mutableListOf<Long>()
    val audioIndexes = mutableListOf<Long>()
    val body = ByteArrayOutputStream()
    for (s in 0 until segments) {
        val first = s == 0
        // RIFF header (12) then, in the first segment, the headers; the movi list's own header is 12 more.
        val moviStart = 12L + headerSize + body.size() + (if (first) 12 else 24)
        val movi = ByteArrayOutputStream()
        val videoEntries = ByteArrayOutputStream()
        val audioEntries = ByteArrayOutputStream()
        for (f in 0 until frames) {
            val key = f == 0 && s < 2
            val sound = chunk("01wb", ByteArray(320) { 7 })
            val frame = chunk("00dc", picture(key))
            val rec = moviStart + movi.size() + 12
            audioEntries.write(cat(int((rec + 8 - moviStart).toInt()), int(320)))
            videoEntries.write(cat(int((rec + sound.size + 8 - moviStart).toInt()), int(101 or if (key) 0 else (1 shl 31))))
            movi.write(list("LIST", "rec ", sound, frame))
        }
        var at = moviStart + movi.size()
        for ((entries, indexes, id) in listOf(Triple(videoEntries, videoIndexes, "ix00"), Triple(audioEntries, audioIndexes, "ix01"))) {
            val ix = chunk(id, cat(le(2, 2), byteArrayOf(0, 1), int(frames), ByteArray(4), le(moviStart, 8), ByteArray(4), entries.toByteArray()))
            indexes += at
            movi.write(ix)
            at += ix.size
        }
        val list = list("LIST", "movi", movi.toByteArray())
        if (first) body.write(list) else body.write(list("RIFF", "AVIX", list))
    }
    val rest = body.toByteArray()
    return cat("RIFF".toByteArray(), int(0), "AVI ".toByteArray(), header(videoIndexes, audioIndexes), rest)
}

class OpenDmlAviTest {
    @Test
    fun everySegmentIsRead() {
        val playback = Playback(openDml())
        assertTrue(playback.sniffs())
        playback.play()
        val video = playback.samples.filter { it.track == 0 }
        assertEquals((0 until 12).map { it * 40_000L }, video.map { it.timeUs })
        assertEquals(listOf(0, 4), video.indices.filter { video[it].key })
        assertEquals((0 until 12).map { it * 40_000L }, playback.samples.filter { it.track == 1 }.map { it.timeUs })
        assertEquals(480_000L, playback.seekMap.durationUs)
    }

    @Test
    fun aSeekStartsAtTheKeyFrameBefore() {
        val playback = Playback(openDml())
        playback.play(limit = 1)
        // Frame 6, in the second segment: its key frame is frame 4.
        playback.seek(240_000)
        playback.play()
        assertEquals(160_000L, playback.samples.first { it.track == 0 }.timeUs)
        assertTrue(playback.samples.first { it.track == 0 }.key)
        // The sound of frame 4 comes before its picture, so reading resumes with the next frame's.
        assertEquals(200_000L, playback.samples.first { it.track == 1 }.timeUs)
        assertEquals(440_000L, playback.samples.last().timeUs)
    }

    @Test
    fun aSeekIntoASegmentWithoutAKeyFrameGoesBack() {
        val playback = Playback(openDml())
        playback.play(limit = 1)
        playback.seek(400_000)
        playback.play()
        assertEquals(160_000L, playback.samples.first { it.track == 0 }.timeUs)
        playback.seek(0)
        playback.play()
        assertEquals(0L, playback.samples.first { it.track == 0 }.timeUs)
        assertEquals(24, playback.samples.size)
    }
}
