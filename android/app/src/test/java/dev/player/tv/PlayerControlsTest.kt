package dev.player.tv

import dev.player.tv.ui.Scan
import dev.player.tv.ui.clock
import dev.player.tv.ui.offsetLabel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerControlsTest {
    @Test fun scanSpeedsDouble() {
        assertEquals(10, Scan.rate(0))
        assertEquals(20, Scan.rate(1))
        assertEquals(320, Scan.rate(Scan.top))
        // Past the fastest it stays the fastest.
        assertEquals(Scan.rate(Scan.top), Scan.rate(Scan.top + 3))
        assertEquals("2×", Scan.labels[1])
        // The fastest crosses an hour in under 15 s.
        assertTrue(3_600_000 / Scan.rate(Scan.top) < 15_000)
    }

    @Test fun times() {
        assertEquals("04:05", clock(245_000))
        assertEquals("1:02:03", clock(3_723_000))
        assertEquals("+10 s", offsetLabel(10_000))
        assertEquals("−1:30", offsetLabel(-90_000))
    }
}
