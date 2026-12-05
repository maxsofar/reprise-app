package dev.player.tv

import dev.player.tv.data.CatalogServerClient
import dev.player.tv.data.CatalogEntry
import dev.player.tv.data.CatalogEpisodes
import dev.player.tv.data.CatalogResponse
import dev.player.tv.data.SyncServerConfig
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogTest {
    @Test fun seriesWithVoicesSeasonsAndEpisodes() {
        val r = CatalogResponse.parse(JSONObject("""{"kind":"series",
            "voices":[{"ref":"v1","name":"HDrezka Studio","active":true},{"ref":"v2","name":"Кравец","active":false}],
            "seasons":[{"ref":"s1","name":"1 сезон","active":false}],
            "episodes":[{"ref":"e1","name":"Серия 1","season":1,"episode":1},{"ref":"e2","name":"Серия 2","season":null,"episode":2}]}"""))
        assertEquals("series", r.kind)
        assertEquals(listOf("HDrezka Studio", "Кравец"), r.voices.map { it.name })
        assertTrue(r.voices[0].active)
        assertEquals("s1", r.seasons.single().ref)
        assertEquals(1, r.episodes[0].season)
        assertNull(r.episodes[1].season)
        assertEquals(2, r.episodes[1].episode)
    }

    @Test fun streamsPickTheBestQuality() {
        val r = CatalogResponse.parse(JSONObject("""{"kind":"streams","url":"/v1/catalog/asset?ref=d",
            "qualities":[{"label":"480p","url":"/a480"},{"label":"1080p Ultra","url":"/a1080"},{"label":"720p","url":"/a720"}],
            "subtitles":[]}"""))
        assertEquals("/a1080", r.bestUrl)
        assertEquals("/v1/catalog/asset?ref=d", CatalogResponse.parse(JSONObject("""{"kind":"streams","url":"/v1/catalog/asset?ref=d"}""")).bestUrl)
        assertEquals(2160, CatalogResponse.height("4K"))
    }

    @Test fun emptyWithMessage() {
        val r = CatalogResponse.parse(JSONObject("""{"kind":"empty","message":"Нет доступа"}"""))
        assertEquals("empty", r.kind)
        assertEquals("Нет доступа", r.message)
        assertTrue(r.voices.isEmpty())
    }

    @Test fun resolvesServerPaths() {
        val c = CatalogServerClient(SyncServerConfig("http://192.168.3.230:8095"))
        assertEquals("http://192.168.3.230:8095/v1/catalog/asset?ref=abc", c.resolve("/v1/catalog/asset?ref=abc"))
        assertEquals("https://cdn.example/x.m3u8", c.resolve("https://cdn.example/x.m3u8"))
        assertTrue(c.headersFor("http://192.168.3.230:8095/v1/catalog/asset?ref=abc").isEmpty())
        val withToken = CatalogServerClient(SyncServerConfig("http://h:1", "t"))
        assertEquals(mapOf("Authorization" to "Bearer t"), withToken.headersFor("http://h:1/v1/catalog/asset?ref=abc"))
        // A provider's own file server mustn't get the token.
        assertTrue(withToken.headersFor("https://cdn.example/x.mp4").isEmpty())
    }

    @Test fun entryRoundTripsAndLatestWins() {
        val e = CatalogEntry(tmdbId = 1398, isSeries = true, title = "Сопрано", year = 1999, posterUrl = "p",
            voice = "Амедиа", ref = "r", addedAt = 1000)
        val back = CatalogEntry.fromJson(e.toJson())!!
        assertEquals(e, back)
        assertEquals("library:catalog:tv:1398", e.key)
        assertEquals("catalog-tv-1398", e.hash)
        assertTrue(CatalogEntry.isCatalogHash(e.hash))
        assertFalse(CatalogEntry.isCatalogHash("a".repeat(40)))

        val removed = e.copy(deleted = true, updatedAt = 2000)
        val progress = JSONObject("""{"key":"torrent:abc:1","updatedAt":5000,"source":{}}""")
        val latest = CatalogEntry.latest(listOf(removed.toJson(), e.toJson(), progress))
        assertEquals(1, latest.size)
        assertTrue(latest[e.key]!!.deleted)
    }

    @Test fun episodeFiles() {
        assertEquals(2005, CatalogEpisodes.fileId(2, 5))
        val f = CatalogEpisodes.file(2, 5)
        assertEquals("S02E05.mp4", f.name)
        assertTrue(f.isVideo)
        assertEquals(1, CatalogEpisodes.movieFile.id)
    }

    @Test fun searchAddressRoundTrips() {
        val r = SearchRef("Ханна Монтана", 2006, "filmix", "Hannah Montana", true)
        assertEquals(r, SearchRef.decode(r.encode()))
        val bare = SearchRef("Lost", null)
        assertEquals(bare, SearchRef.decode(bare.encode()))
        assertNull(SearchRef.decode("/lite/rezka/serial?id=1"))
    }

    @Test fun streamFormats() {
        val r = CatalogResponse.parse(JSONObject("""{"kind":"streams","url":"/a","format":"hls",
            "qualities":[{"label":"480p","url":"https://cdn/x_480.mp4","format":"file"},{"label":"360p","url":"https://cdn/x_360.mp4","format":"file"}]}"""))
        assertEquals("https://cdn/x_480.mp4", r.best?.url)
        assertFalse(r.best!!.isHls)
        // Saved by an older server, which said nothing: HLS, as Rezka's are.
        assertTrue(CatalogResponse.parse(JSONObject("""{"kind":"streams","url":"/a"}""")).best!!.isHls)
    }

    @Test fun entryKeepsItsProvider() {
        val e = CatalogEntry(tmdbId = 1, isSeries = true, title = "T", voice = OnlyVoice, ref = "search:{}", addedAt = 5,
            source = "filmix", sourceName = "Filmix")
        val back = CatalogEntry.fromJson(e.toJson())!!
        assertEquals("filmix", back.source)
        assertEquals("Filmix", back.label)
        assertEquals("Rezka", e.copy(source = null, sourceName = null).label)
        assertEquals("HDrezka Studio", e.copy(voice = "HDrezka Studio").label)
    }
}
