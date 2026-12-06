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

    @Test fun logoAndTrailers() {
        val json = JSONObject("""{
            "images":{"logos":[
                {"iso_639_1":"en","file_path":"/en.png","aspect_ratio":6.3},
                {"iso_639_1":"ru","file_path":"/ru.svg","aspect_ratio":5.0},
                {"iso_639_1":"ru","file_path":"/ru.png","aspect_ratio":8.97}]},
            "videos":{"results":[
                {"iso_639_1":"en","site":"YouTube","type":"Featurette","key":"f","name":"Set"},
                {"iso_639_1":"en","site":"YouTube","type":"Trailer","key":"en1","name":"Official Trailer","published_at":"2021-06-23"},
                {"iso_639_1":"ru","site":"YouTube","type":"Teaser","key":"ru2","name":"Тизер","published_at":"2021-05-01"},
                {"iso_639_1":"ru","site":"YouTube","type":"Trailer","key":"ru1","name":"Трейлер","published_at":"2021-07-12"},
                {"iso_639_1":"en","site":"Vimeo","type":"Trailer","key":"v","name":"Elsewhere"}]}}""")
        val e = TmdbClient.parse(json, isSeries = true)
        assertEquals("https://image.tmdb.org/t/p/w500/ru.png", e.logo?.url)
        assertEquals(8.97f, e.logo!!.aspectRatio, 0.001f)
        assertEquals(listOf("ru1", "ru2", "en1"), e.trailers.map { it.key })
        assertEquals("https://i.ytimg.com/vi/ru1/hqdefault.jpg", e.trailers[0].thumbnailUrl)
    }

    @Test fun noLogoOrTrailers() {
        val e = TmdbClient.parse(JSONObject("{}"), isSeries = false)
        assertNull(e.logo)
        assertEquals(emptyList<Any>(), e.trailers)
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
    @Test fun relatedStudiosCreatorsLanguages() {
        val json = JSONObject("""{
            "networks":[{"name":"HBO"}],
            "created_by":[{"name":"Mike White"}],
            "spoken_languages":[{"english_name":"English"},{"english_name":"Italian"}],
            "recommendations":{"results":[
                {"id":7,"media_type":"tv","name":"Лучше звоните Солу","first_air_date":"2015-02-08","overview":"О","backdrop_path":"/b.jpg","poster_path":"/p.jpg"},
                {"id":8,"media_type":"movie","title":"Фильм","release_date":"2020-01-01","overview":"","backdrop_path":null,"poster_path":null}]}}""")
        val e = TmdbClient.parse(json, isSeries = true)
        assertEquals(listOf("HBO"), e.studios)
        assertEquals(listOf("Mike White"), e.creators)
        assertEquals(listOf("English", "Italian"), e.spokenLanguages)
        assertEquals(listOf(7), e.related.map { it.id }) // one with no picture is left out
        assertEquals("Лучше звоните Солу", e.related[0].title)
        assertEquals(true, e.related[0].isSeries)
        assertEquals(2015, e.related[0].year)
    }

    @Test fun movieDirectors() {
        val json = JSONObject("""{"production_companies":[{"name":"A"},{"name":"B"}],
            "credits":{"crew":[{"name":"Writer","job":"Writer"},{"name":"Denis Villeneuve","job":"Director"}]}}""")
        val e = TmdbClient.parse(json, isSeries = false)
        assertEquals(listOf("A", "B"), e.studios)
        assertEquals(listOf("Denis Villeneuve"), e.creators)
    }
    @Test fun searchKeepsFilmsAndShowsWithPictures() {
        val json = JSONObject("""{"results":[
            {"id":1,"media_type":"person","name":"Someone","profile_path":"/x.jpg"},
            {"id":2,"media_type":"tv","name":"Белый лотос","first_air_date":"2021-07-11","poster_path":"/p.jpg"},
            {"id":3,"media_type":"movie","title":"Робокоп","release_date":"1987-07-17","backdrop_path":"/b.jpg"},
            {"id":4,"media_type":"movie","title":"No picture"}]}""")
        val r = TmdbClient.parseSearch(json)
        assertEquals(listOf(2, 3), r.map { it.id })
        assertEquals(true, r[0].isSeries)
        assertEquals("https://image.tmdb.org/t/p/w342/p.jpg", r[0].posterUrl)
        assertEquals(false, r[1].isSeries)
        assertEquals(1987, r[1].year)
    }
}
