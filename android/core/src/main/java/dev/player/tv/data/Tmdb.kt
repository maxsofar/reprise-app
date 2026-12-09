package dev.player.tv.data

import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale

/** What Lampa doesn't keep of a title's TMDB entry: its age rating, genres, cast, logo and trailers. */
data class TmdbExtras(
    /** "18+", "16+"… (Russia's ratings when TMDB has them, else America's, in the same style). */
    val ageRating: String?,
    /** "Comedy", "Drama"… in the titles' language. */
    val genres: List<String>,
    val cast: List<CastMember>,
    /** The title as artwork (a transparent PNG): Russian if there is one, else English. */
    val logo: TmdbLogo? = null,
    /** Trailers and teasers on YouTube, Russian ones first. */
    val trailers: List<TmdbVideo> = emptyList(),
    /** TMDB's "if you liked this": More Like This. */
    val related: List<TmdbTitle> = emptyList(),
    /** For a show, its networks; for a film, its studios. */
    val studios: List<String> = emptyList(),
    /** For a show, who created it; for a film, its directors. */
    val creators: List<String> = emptyList(),
    /** Languages spoken in it, in English ("English", "Thai"). */
    val spokenLanguages: List<String> = emptyList(),
)

/** A title TMDB knows, which may or may not be in the library. */
data class TmdbTitle(
    val id: Int,
    val title: String,
    val isSeries: Boolean,
    val year: Int?,
    val overview: String?,
    val backdropUrl: String?,
    val posterUrl: String?,
    /** The name in its own language, which online catalogs match better. */
    val originalTitle: String? = null,
)

data class TmdbLogo(val url: String, /** Width over height. */ val aspectRatio: Float)

data class TmdbVideo(val name: String, /** YouTube's video id. */ val key: String, val language: String?) {
    /** YouTube's 4:3 still, the 16:9 picture letterboxed in it: cropped to 16:9 it fills the card. */
    val thumbnailUrl: String get() = "https://i.ytimg.com/vi/$key/hqdefault.jpg"
    val watchUrl: String get() = "https://www.youtube.com/watch?v=$key"
}

data class CastMember(val name: String, val character: String?, val photoUrl: String?)

/** One episode as TMDB describes it. */
/** A TMDB picture at 1280 px, for the whole screen (cards ask for smaller ones). */
fun tmdbLarge(url: String?): String? = url?.replace(tmdbSize, "/t/p/w1280/")
private val tmdbSize = Regex("/t/p/w\\d+/")

data class TmdbEpisode(
    val number: Int,
    val name: String?,
    val overview: String?,
    /** A frame from the episode. */
    val stillUrl: String?,
    /** "2021-07-11". */
    val airDate: String?,
    /** Minutes. */
    val runtime: Int?,
)

/**
 * Asks TMDB about a title. With an API Read Access Token (a build from source with its own) it
 * goes to TMDB directly; with none, which is every release build, through [PROXY], which adds
 * the project's key so users never need one.
 */
class TmdbClient(private val token: String = "", @Volatile var language: String = "en") {
    private val base = if (token.isBlank()) PROXY else "https://api.themoviedb.org/3"
    private val headers = if (token.isBlank()) mapOf("Accept" to "application/json")
    else mapOf("Authorization" to "Bearer $token", "Accept" to "application/json")

    suspend fun extras(id: Int, isSeries: Boolean): TmdbExtras = parse(JSONObject(extrasJson(id, isSeries)), isSeries)

    /** TMDB's answer as it came, for keeping on disk; [parse] reads it. */
    suspend fun extrasJson(id: Int, isSeries: Boolean): String {
        val kind = if (isSeries) "tv" else "movie"
        val more = if (isSeries) "content_ratings,credits,images,videos,recommendations" else "release_dates,credits,images,videos,recommendations"
        // Logos and trailers in other languages come only when asked for by name; null is "no words".
        val lang = language.substringBefore('-')
        val body = Http.send(
            "$base/$kind/$id?language=${URLEncoder.encode(language, "UTF-8")}&append_to_response=$more" +
                "&include_image_language=$lang,en,null&include_video_language=$lang,en",
            headers = headers,
        )
        return body
    }

    /** A film's or show's details in [language] (this client's by default), as TMDB sent them; [LocalizedTitle.parse] reads them. */
    suspend fun detailsJson(id: Int, isSeries: Boolean, language: String = this.language): String =
        Http.send("$base/${if (isSeries) "tv" else "movie"}/$id?language=${URLEncoder.encode(language, "UTF-8")}", headers = headers)

    /** Films and shows whose names match [query], most popular first. */
    suspend fun search(query: String): List<TmdbTitle> = parseSearch(JSONObject(searchJson(query)))

    /** TMDB's answer to [search] as it came, for keeping on disk; [parseSearch] reads it. */
    suspend fun searchJson(query: String): String {
        return Http.send(
            "$base/search/multi?query=${URLEncoder.encode(query, "UTF-8")}" +
                "&language=${URLEncoder.encode(language, "UTF-8")}&include_adult=false",
            headers = headers,
        )
    }

    /** A season's episodes, by episode number. */
    suspend fun season(id: Int, season: Int): Map<Int, TmdbEpisode> {
        val body = Http.send(
            "$base/tv/$id/season/$season?language=${URLEncoder.encode(language, "UTF-8")}",
            headers = headers,
        )
        return parseSeason(JSONObject(body))
    }

    companion object {
        const val PROXY = "https://player-site-delta.vercel.app/api/tmdb"

        fun parse(json: JSONObject, isSeries: Boolean, language: String = "ru"): TmdbExtras {
            val genres = json.optJSONArray("genres")?.let { a ->
                (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optString("name")?.trim()?.takeIf(String::isNotEmpty) }
            }.orEmpty().map { g -> g.replaceFirstChar { it.titlecase(Locale.getDefault()) } }

            val ratings = HashMap<String, String>()
            if (isSeries) {
                json.optJSONObject("content_ratings")?.optJSONArray("results")?.let { a ->
                    for (i in 0 until a.length()) {
                        val r = a.optJSONObject(i) ?: continue
                        r.optString("rating").trim().takeIf(String::isNotEmpty)?.let { ratings[r.optString("iso_3166_1")] = it }
                    }
                }
            } else {
                json.optJSONObject("release_dates")?.optJSONArray("results")?.let { a ->
                    for (i in 0 until a.length()) {
                        val r = a.optJSONObject(i) ?: continue
                        val dates = r.optJSONArray("release_dates") ?: continue
                        val cert = (0 until dates.length()).firstNotNullOfOrNull { j ->
                            dates.optJSONObject(j)?.optString("certification")?.trim()?.takeIf(String::isNotEmpty)
                        } ?: continue
                        ratings[r.optString("iso_3166_1")] = cert
                    }
                }
            }

            val cast = json.optJSONObject("credits")?.optJSONArray("cast")?.let { a ->
                (0 until minOf(a.length(), 20)).mapNotNull { i ->
                    val c = a.optJSONObject(i) ?: return@mapNotNull null
                    val name = c.optString("name").trim().takeIf(String::isNotEmpty) ?: return@mapNotNull null
                    CastMember(
                        name = name,
                        character = c.optString("character").trim().takeIf { it.isNotEmpty() && it != "null" },
                        photoUrl = c.optString("profile_path").takeIf { it.startsWith("/") }?.let { "https://image.tmdb.org/t/p/w185$it" },
                    )
                }
            }.orEmpty()

            return TmdbExtras(
                ageRating(ratings), genres, cast, logo(json, language), trailers(json, language),
                related = related(json, isSeries),
                studios = names(json.optJSONArray(if (isSeries) "networks" else "production_companies")).take(3),
                creators = if (isSeries) names(json.optJSONArray("created_by")).take(3) else directors(json),
                spokenLanguages = json.optJSONArray("spoken_languages")?.let { a ->
                    (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optString("english_name")?.trim()?.takeIf(String::isNotEmpty) }
                }.orEmpty(),
            )
        }

        private fun names(a: org.json.JSONArray?): List<String> = a?.let {
            (0 until it.length()).mapNotNull { i -> it.optJSONObject(i)?.optString("name")?.trim()?.takeIf(String::isNotEmpty) }
        }.orEmpty().distinct()

        private fun directors(json: JSONObject): List<String> {
            val crew = json.optJSONObject("credits")?.optJSONArray("crew") ?: return emptyList()
            return (0 until crew.length()).mapNotNull { crew.optJSONObject(it) }
                .filter { it.optString("job") == "Director" }
                .mapNotNull { it.optString("name").trim().takeIf(String::isNotEmpty) }
                .distinct().take(3)
        }

        /** TMDB's recommendations, with pictures to show them by; the same kind as this title unless it says otherwise. */
        private fun related(json: JSONObject, isSeries: Boolean): List<TmdbTitle> =
            titles(json.optJSONObject("recommendations")?.optJSONArray("results"), isSeries).take(20)

        /** What a search found: films and shows only (not people), each with a picture. */
        fun parseSearch(json: JSONObject): List<TmdbTitle> {
            val a = json.optJSONArray("results") ?: return emptyList()
            val kept = org.json.JSONArray()
            for (i in 0 until a.length()) {
                val r = a.optJSONObject(i) ?: continue
                if (r.optString("media_type") in setOf("tv", "movie")) kept.put(r)
            }
            return titles(kept, isSeries = false)
        }

        /** Titles as TMDB lists them, in recommendations and searches; ones with no picture are left out. */
        private fun titles(a: org.json.JSONArray?, isSeries: Boolean): List<TmdbTitle> {
            a ?: return emptyList()
            return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.mapNotNull { r ->
                fun text(key: String) = r.optString(key).trim().takeIf { it.isNotEmpty() && it != "null" }
                val series = when (r.optString("media_type")) { "tv" -> true; "movie" -> false; else -> isSeries }
                val title = (if (series) text("name") else text("title")) ?: text("title") ?: text("name") ?: return@mapNotNull null
                val backdrop = text("backdrop_path")?.takeIf { it.startsWith("/") }
                val poster = text("poster_path")?.takeIf { it.startsWith("/") }
                if (backdrop == null && poster == null) return@mapNotNull null
                TmdbTitle(
                    id = r.optInt("id"),
                    title = title,
                    originalTitle = text(if (series) "original_name" else "original_title"),
                    isSeries = series,
                    year = (text(if (series) "first_air_date" else "release_date"))?.take(4)?.toIntOrNull(),
                    overview = text("overview"),
                    backdropUrl = backdrop?.let { "https://image.tmdb.org/t/p/w780$it" },
                    posterUrl = poster?.let { "https://image.tmdb.org/t/p/w342$it" },
                )
            }
        }

        /** The content language, then English, then wordless; within each, as TMDB ranks them. SVGs can't be drawn here. */
        private fun logo(json: JSONObject, language: String): TmdbLogo? {
            val a = json.optJSONObject("images")?.optJSONArray("logos") ?: return null
            val logos = (0 until a.length()).mapNotNull { a.optJSONObject(it) }
                .filter { it.optString("file_path").let { p -> p.startsWith("/") && p.endsWith(".png") } }
            fun rank(o: JSONObject) = when (o.optString("iso_639_1")) { language -> 0; "en" -> 1; "", "null" -> 2; else -> 3 }
            val best = logos.withIndex().minWithOrNull(compareBy({ rank(it.value) }, { it.index }))?.value ?: return null
            val ratio = best.optDouble("aspect_ratio", 0.0).toFloat().takeIf { it > 0f } ?: return null
            return TmdbLogo("https://image.tmdb.org/t/p/w500${best.optString("file_path")}", ratio)
        }

        /** YouTube trailers and teasers: the content language before English, trailers before teasers, newest first. */
        private fun trailers(json: JSONObject, language: String): List<TmdbVideo> {
            val a = json.optJSONObject("videos")?.optJSONArray("results") ?: return emptyList()
            return (0 until a.length()).mapNotNull { a.optJSONObject(it) }
                .filter { it.optString("site") == "YouTube" && it.optString("type") in setOf("Trailer", "Teaser") && it.optString("key").isNotBlank() }
                .sortedWith(compareBy<JSONObject>(
                    { if (it.optString("iso_639_1") == language) 0 else 1 },
                    { if (it.optString("type") == "Trailer") 0 else 1 },
                ).thenByDescending { it.optString("published_at") })
                .take(12)
                .map { TmdbVideo(it.optString("name").trim().ifEmpty { "Trailer" }, it.optString("key"), it.optString("iso_639_1").takeIf { l -> l.isNotEmpty() && l != "null" }) }
        }

        fun parseSeason(json: JSONObject): Map<Int, TmdbEpisode> {
            val a = json.optJSONArray("episodes") ?: return emptyMap()
            return (0 until a.length()).mapNotNull { i ->
                val e = a.optJSONObject(i) ?: return@mapNotNull null
                fun text(key: String) = e.optString(key).trim().takeIf { it.isNotEmpty() && it != "null" }
                val n = e.optInt("episode_number", 0).takeIf { it > 0 } ?: return@mapNotNull null
                TmdbEpisode(
                    number = n,
                    // TMDB's stand-in when nobody has named it ("Episode 3", "Эпизод 3"); the card says that already.
                    name = text("name")?.takeUnless { Regex("""^\D{0,12}\s$n$""").matches(it) },
                    overview = text("overview"),
                    stillUrl = text("still_path")?.takeIf { it.startsWith("/") }?.let { "https://image.tmdb.org/t/p/w500$it" },
                    airDate = text("air_date"),
                    runtime = e.optInt("runtime", 0).takeIf { it > 0 },
                )
            }.associateBy { it.number }
        }

        /** Russia's rating as it is ("18+"); failing that, America's put the same way. */
        fun ageRating(byCountry: Map<String, String>): String? {
            byCountry["RU"]?.let { r -> r.filter(Char::isDigit).takeIf(String::isNotEmpty)?.let { return "$it+" } }
            byCountry["US"]?.let { r -> usAges[r.uppercase()]?.let { return it } }
            // Anywhere else that rates by age alone ("16", "MA 15+").
            return byCountry.values.firstNotNullOfOrNull { r -> ageDigits.find(r.trim())?.groupValues?.get(1) }
                ?.let { "$it+" }
        }

        private val usAges = mapOf(
            "TV-MA" to "18+", "NC-17" to "18+", "R" to "18+",
            "TV-14" to "14+", "PG-13" to "13+",
            "TV-PG" to "7+", "PG" to "7+", "TV-Y7" to "7+", "TV-Y7-FV" to "7+",
            "TV-G" to "0+", "TV-Y" to "0+", "G" to "0+",
        )
    }
}

/** The number in an age rating ("16+", "TV-14"): compiled once. */
private val ageDigits = Regex("""^\D{0,4}(\d{1,2})\+?$""")
