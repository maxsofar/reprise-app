package dev.player.tv

import dev.player.tv.data.EpisodeNumber
import dev.player.tv.data.Release
import dev.player.tv.data.Torrent
import dev.player.tv.data.isShow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleaseTest {
    @Test fun episodeNumbers() {
        assertEquals(EpisodeNumber(1, 2), Release.episodeNumber("The.White.Lotus.S01E02.2160p.mkv"))
        assertEquals(EpisodeNumber(3, 10), Release.episodeNumber("Show 3x10 Name.mkv"))
        assertNull(Release.episodeNumber("Movie.2021.1080p.mkv"))
        assertTrue(EpisodeNumber(1, 10) > EpisodeNumber(1, 9))
        assertTrue(EpisodeNumber(2, 1) > EpisodeNumber(1, 9))
    }

    @Test fun qualityBadges() {
        assertEquals(listOf("4K", "Dolby Vision", "HDR10+", "Atmos"),
            Release.qualityBadges(listOf("Dune.2021.2160p.DV.HDR10+.TrueHD.Atmos.mkv")))
        assertEquals(listOf("HD"), Release.qualityBadges(listOf("Show.S01E01.1080p.WEB-DL.mkv")))
        assertEquals(listOf("4K", "Dolby Vision", "HDR"), Release.qualityBadges(listOf("Film.2160p.DVP8.HDR.mkv")))
        // "DVD" and "HDRip"-free names don't trip the patterns.
        assertEquals(emptyList<String>(), Release.qualityBadges(listOf("Old.Film.DVDRip.avi")))
    }

    @Test fun timeLeft() {
        assertEquals("32 min left", Release.timeLeft(32 * 60.0))
        assertEquals("1 h 12 min left", Release.timeLeft(72 * 60.0))
        assertEquals("1 min left", Release.timeLeft(5.0))
    }

    @Test fun showsFromReleaseNames() {
        assertTrue(Torrent(hash = "a", title = "Белый лотос (1 сезон) / 2021").isShow)
        assertTrue(Torrent(hash = "b", title = "The.Show.S02.1080p").isShow)
        assertFalse(Torrent(hash = "c", title = "Dune / 2021 / 2160p").isShow)
    }
}
