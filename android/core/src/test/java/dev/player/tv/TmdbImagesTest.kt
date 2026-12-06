package dev.player.tv

import dev.player.tv.data.tmdbLarge
import org.junit.Assert.assertEquals
import org.junit.Test

class TmdbImagesTest {
    @Test fun fullScreenPictures() {
        assertEquals("https://image.tmdb.org/t/p/w1280/x.jpg", tmdbLarge("https://image.tmdb.org/t/p/w500/x.jpg"))
    }
}
