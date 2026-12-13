package dev.player.tv

import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import dev.player.tv.ui.BaseLayerExtractor
import dev.player.tv.ui.skipRecordList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.SocketTimeoutException

class ResyncTest {
    /** A torrent too slow to answer must not look like a damaged file: skipping on ran off the end of it. */
    @Test
    fun aNetworkErrorLeavesThePositionAlone() {
        val slow = object : Extractor {
            override fun sniff(input: ExtractorInput) = true
            override fun init(output: ExtractorOutput) = Unit
            override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int = throw SocketTimeoutException()
            override fun seek(position: Long, timeUs: Long) = Unit
            override fun release() = Unit
        }
        val input = DefaultExtractorInput(DataReader { _, _, length -> length }, 0, C.LENGTH_UNSET.toLong())
        assertThrows(SocketTimeoutException::class.java) { BaseLayerExtractor(slow).read(input, PositionHolder()) }
        assertEquals(0L, input.position)
    }

    /** The bundled chunks of some AVIs: the whole 12-byte header goes, or the reader takes a name for a length. */
    @Test
    fun aRecordListHeaderIsSteppedOver() {
        val bytes = "??LIST\u0004\u0000\u0000\u0000rec 00dc".toByteArray()
        var read = 0
        val source = DataReader { target, offset, length ->
            if (read == bytes.size) return@DataReader C.RESULT_END_OF_INPUT
            val n = minOf(length, bytes.size - read)
            bytes.copyInto(target, offset, read, read + n)
            read += n
            n
        }
        val input = DefaultExtractorInput(source, 0, bytes.size.toLong())
        input.skipFully(1)
        assertTrue(skipRecordList(input))
        assertEquals(14L, input.position)
        assertFalse(skipRecordList(input))
        assertEquals(14L, input.position)
    }
}
