package dev.player.tv

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import dev.player.tv.ui.NightCompressor
import dev.player.tv.ui.NightModeProcessor
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class NightModeTest {
    /** The loudest sample after a second of a tone at [amplitude], once the compressor has settled. */
    private fun peakAfter(amplitude: Float): Float {
        val input = ByteBuffer.allocateDirect(48_000 * 2 * 2).order(ByteOrder.nativeOrder())
        for (n in 0 until 48_000) repeat(2) { input.putShort((sin(2 * PI * 440 * n / 48_000) * amplitude * 32767).toInt().toShort()) }
        input.flip()
        val output = ByteBuffer.allocateDirect(input.remaining()).order(ByteOrder.nativeOrder())
        NightCompressor(48_000, 2).process(input, output)
        output.flip()
        var peak = 0
        output.position(output.limit() / 2)
        while (output.hasRemaining()) peak = maxOf(peak, abs(output.short.toInt()))
        return peak / 32768f
    }

    /** The player hands over an empty chunk now and then; that once ended playback ("The source buffer is this buffer"). */
    @Test
    fun emptyInputIsNothingToDo() {
        val processor = NightModeProcessor()
        processor.configure(AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT))
        processor.flush(AudioProcessor.StreamMetadata.DEFAULT)
        processor.queueInput(AudioProcessor.EMPTY_BUFFER)
        assertTrue(!processor.output.hasRemaining())
    }

    @Test
    fun quietComesUpAndLoudComesDown() {
        val quiet = peakAfter(0.02f)
        val loud = peakAfter(0.9f)
        assertTrue("quiet $quiet", quiet > 0.05f)
        assertTrue("loud $loud", loud < 0.6f)
        assertTrue("loud stays louder", loud > quiet)
    }
}
