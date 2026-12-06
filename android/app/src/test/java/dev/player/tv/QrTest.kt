package dev.player.tv

import dev.player.tv.ui.Qr
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QrTest {
    @Test fun squareWithAQuietBorderAndFinderPatterns() {
        val g = Qr.modules("https://www.google.com/device", quiet = 2)
        assertTrue(g.size >= 21 + 4)
        assertTrue(g.all { it.size == g.size })
        // The border is white; the top-left finder pattern's corner is dark.
        assertFalse(g[0].any { it } || g[1].any { it })
        assertTrue(g[2][2])
    }
}
