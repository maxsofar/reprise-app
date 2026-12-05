package dev.player.tv

import dev.player.tv.data.LampacClient
import dev.player.tv.data.ServerDiscovery
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class LampacTest {
    private val lampac = LampacClient("http://192.168.3.230:9118/")

    private fun b64(s: String) = Base64.getUrlEncoder().withoutPadding().encodeToString(s.toByteArray())

    @Test fun readsTitlesSavedThroughPlayerSync() {
        // player-sync reached Lampac at 127.0.0.1; its refs mean this Lampac.
        val saved = b64("http://127.0.0.1:9118/lite/rezka?title=x&s=1&t=56")
        assertEquals("http://192.168.3.230:9118/lite/rezka?title=x&s=1&t=56", lampac.decodeRef(saved))
        // Its own refs are the same as player-sync's would be.
        val url = "http://192.168.3.230:9118/lite/rezka?title=x"
        assertEquals(b64(url), lampac.encodeRef(url))
        assertEquals(b64(url), lampac.encodeRef("/lite/rezka?title=x"))
        // Another site's address isn't one to fetch.
        assertNull(lampac.decodeRef(b64("http://evil.example/lite/rezka")))
    }

    @Test fun putsAFilmInCatalogTerms() {
        val r = lampac.normalize(JSONObject("""{"type":"movie","data":[
            {"method":"call","url":"http://192.168.3.230:9118/lite/rezka/movie?id=1&t=2","translate":"Дубляж"},
            {"method":"play","url":"http://127.0.0.1:9118/proxy/a.m3u8","translate":"Оригинал","quality":{"1080p":"http://127.0.0.1:9118/proxy/b.m3u8"}}
        ]}"""))
        assertEquals("movie", r.kind)
        assertEquals(listOf("Дубляж", "Оригинал"), r.variants.map { it.name })
        assertEquals("http://192.168.3.230:9118/lite/rezka/movie?id=1&t=2", lampac.decodeRef(r.variants[0].ref))
        assertTrue(r.variants[1].ref.startsWith("play."))
    }

    @Test fun streamsComeWholeAndHere() {
        val r = lampac.normalize(JSONObject("""{"method":"play","url":"/proxy/a.m3u8",
            "quality":{"720p":"/proxy/720.m3u8","1080p":"https://cdn.example/1080.mp4"},
            "subtitles":[{"label":"Рус","url":"/proxy/ru.vtt"}]}"""))
        assertEquals("streams", r.kind)
        assertEquals("http://192.168.3.230:9118/proxy/a.m3u8", r.url)
        assertEquals("https://cdn.example/1080.mp4", r.bestUrl)
        assertFalse(r.best!!.isHls)
        assertEquals("http://192.168.3.230:9118/proxy/ru.vtt", r.subtitles.single().url)
    }

    @Test fun putsAShowInCatalogTerms() {
        val seasons = lampac.normalize(JSONObject("""{"type":"season",
            "voice":[{"name":"HDrezka","url":"/lite/rezka?t=1","active":true}],
            "data":[{"name":"1 сезон","url":"/lite/rezka?s=1"},{"name":"2 сезон","url":"/lite/rezka?s=2"}]}"""))
        assertEquals("series", seasons.kind)
        assertEquals(2, seasons.seasons.size)
        assertTrue(seasons.voices.single().active)
        val episodes = lampac.normalize(JSONObject("""{"type":"episode","data":[
            {"method":"play","url":"/proxy/e1.m3u8","name":"Серия 1","s":1,"e":1},
            {"method":"call","url":"/lite/rezka?s=1&e=2","name":"Серия 2","s":"1","e":"2"}]}"""))
        assertEquals(listOf(1, 2), episodes.episodes.map { it.episode })
        assertEquals(listOf(1, 1), episodes.episodes.map { it.season })
    }

    @Test fun anAccountWallSaysWhy() {
        val r = lampac.normalize(JSONObject("""{"accsdb":true,"msg":"Войдите в аккаунт"}"""))
        assertEquals("empty", r.kind)
        assertEquals("Войдите в аккаунт", r.message)
    }

    @Test fun recognisesLampacOnTheNetwork() {
        assertTrue(ServerDiscovery.isLampacEvents("""[{"name":"Filmix","url":"http://h:9118/lite/filmix","balanser":"filmix"},{"na"""))
        assertFalse(ServerDiscovery.isLampacEvents("<html>"))
    }
}
