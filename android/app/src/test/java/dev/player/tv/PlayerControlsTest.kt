package dev.player.tv

import dev.player.tv.ui.clock
import dev.player.tv.ui.offsetLabel
import dev.player.tv.ui.scrubStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerControlsTest {
    @Test fun scrubGetsFasterTheLongerItsHeld() {
        // Key repeats come about every 50 ms.
        assertEquals(1_500L, scrubStep(500, 50))
        assertEquals(4_500L, scrubStep(2_000, 50))
        assertEquals(12_000L, scrubStep(4_000, 50))
        assertEquals(30_000L, scrubStep(8_000, 50))
        // A repeat that arrives late still moves at most 200 ms' worth.
        assertEquals(scrubStep(500, 200), scrubStep(500, 5_000))
        // Ten seconds of holding covers well over an hour.
        var moved = 0L
        var t = 0L
        while (t < 10_000) { t += 50; moved += scrubStep(t, 50) }
        assertTrue(moved > 3_600_000)
    }

    @Test fun times() {
        assertEquals("4:05", clock(245_000))
        assertEquals("1:02:03", clock(3_723_000))
        assertEquals("+10 s", offsetLabel(10_000))
        assertEquals("−1:30", offsetLabel(-90_000))
    }
}
