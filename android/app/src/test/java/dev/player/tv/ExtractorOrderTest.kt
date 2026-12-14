package dev.player.tv

import androidx.media3.extractor.avi.AviExtractor
import androidx.media3.extractor.mp3.Mp3Extractor
import androidx.media3.extractor.text.SubtitleParser
import dev.player.tv.ui.aviFirst
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtractorOrderTest {
    /** MP3 sound inside an AVI passes for an MP3 file, so AVI has to be asked before it. */
    @Test
    fun aviIsAskedBeforeMp3() {
        val ordered = aviFirst(listOf(Mp3Extractor(), AviExtractor(0, SubtitleParser.Factory.UNSUPPORTED)))
        assertTrue(ordered.first() is AviExtractor)
    }
}
