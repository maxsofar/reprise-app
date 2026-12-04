package dev.player.tv

import dev.player.tv.data.TitleInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TitleInfoTest {
    private val whiteLotus = """{"lampa":true,"movie":{"name":"Белый лотос","original_name":"The White Lotus","title":"Белый лотос","original_title":"The White Lotus","first_air_date":"2021-07-11","overview":"Группа гостей…","vote_average":7.599,"poster_path":"/m50.jpg","backdrop_path":"/qVB.jpg","number_of_seasons":3}}"""

    @Test fun lampaSeries() {
        val info = TitleInfo.parse("[LAMPA] Белый лотос (1 сезон) / The White Lotus / 2021", null, whiteLotus)
        assertEquals("Белый лотос", info.title)
        assertEquals("The White Lotus", info.originalTitle)
        assertEquals(2021, info.year)
        assertTrue(info.isSeries)
        assertEquals(3, info.seasons)
        assertEquals("https://image.tmdb.org/t/p/w342/m50.jpg", info.posterUrl)
        assertEquals("https://image.tmdb.org/t/p/w1280/qVB.jpg", info.backdropUrl)
        assertEquals("2021 · The White Lotus", info.subtitle)
    }

    @Test fun filmWithSameOriginalTitle() {
        val data = """{"movie":{"title":"На деревню дедушке 2","original_title":"На деревню дедушке 2","release_date":"2026-07-16"}}"""
        val info = TitleInfo.parse("[LAMPA] На деревню дедушке 2 (2026)", null, data)
        assertNull(info.originalTitle)
        assertEquals(2026, info.year)
    }

    @Test fun plainTorrentNameFallback() {
        val info = TitleInfo.parse("[Rutracker] Пророк / Next (Ли Тамахори) [2007, BDRip 1080p]",
            "http://image.tmdb.org/t/p/w500//ltF.jpg", null)
        assertEquals("Пророк", info.title)
        assertEquals(2007, info.year)
        assertEquals("https://image.tmdb.org/t/p/w500/ltF.jpg", info.posterUrl)
    }

    @Test fun episodeLabels() {
        assertEquals("S1 · E2", TitleInfo.episodeLabel("The.White.Lotus.S01E02.2160p.mkv"))
        assertEquals("S2 · E5", TitleInfo.episodeLabel("Show - 2x05 - Title.mkv"))
        assertNull(TitleInfo.episodeLabel("Movie.2160p.x265.mkv"))
    }
}
