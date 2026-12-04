package dev.player.tv

import dev.player.tv.data.TmdbClient
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TmdbTest {
    @Test fun showRatingGenresAndCast() {
        val json = JSONObject("""{"genres":[{"name":"комедия"},{"name":"драма"}],
            "content_ratings":{"results":[{"iso_3166_1":"US","rating":"TV-MA"},{"iso_3166_1":"DE","rating":"16"}]},
            "credits":{"cast":[{"name":"Лесли Бибб","character":"Kate Bohr","profile_path":"/g3a.jpg"},{"name":"X","character":"","profile_path":null}]}}""")
        val e = TmdbClient.parse(json, isSeries = true)
        assertEquals("18+", e.ageRating)
        assertEquals(listOf("Комедия", "Драма"), e.genres)
        assertEquals("https://image.tmdb.org/t/p/w185/g3a.jpg", e.cast[0].photoUrl)
        assertEquals("Kate Bohr", e.cast[0].character)
        assertNull(e.cast[1].character)
        assertNull(e.cast[1].photoUrl)
    }

    @Test fun movieTakesRussiasRating() {
        val json = JSONObject("""{"release_dates":{"results":[
            {"iso_3166_1":"US","release_dates":[{"certification":""},{"certification":"R"}]},
            {"iso_3166_1":"RU","release_dates":[{"certification":"16+"}]}]}}""")
        assertEquals("16+", TmdbClient.parse(json, isSeries = false).ageRating)
    }

    @Test fun season() {
        val json = JSONObject("""{"episodes":[
            {"episode_number":1,"name":"Новоприбывшие","overview":"Текст","still_path":"/a.jpg","air_date":"2021-07-11","runtime":55},
            {"episode_number":2,"name":"Эпизод 2","overview":"","still_path":null,"air_date":null,"runtime":null}]}""")
        val s = TmdbClient.parseSeason(json)
        assertEquals("Новоприбывшие", s[1]!!.name)
        assertEquals("https://image.tmdb.org/t/p/w500/a.jpg", s[1]!!.stillUrl)
        assertEquals(55, s[1]!!.runtime)
        assertNull(s[2]!!.name)
        assertNull(s[2]!!.overview)
        assertNull(s[2]!!.stillUrl)
        assertNull(s[2]!!.runtime)
    }

    @Test fun ageRatings() {
        assertEquals("13+", TmdbClient.ageRating(mapOf("US" to "PG-13")))
        assertEquals("15+", TmdbClient.ageRating(mapOf("AU" to "MA 15+")))
        assertNull(TmdbClient.ageRating(mapOf("LT" to "S")))
        assertNull(TmdbClient.ageRating(emptyMap()))
    }
}
