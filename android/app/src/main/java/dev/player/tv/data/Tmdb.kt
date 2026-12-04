package dev.player.tv.data

import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale

/** What Lampa doesn't keep of a title's TMDB entry: its age rating, genres and cast. */
data class TmdbExtras(
    /** "18+", "16+"… (Russia's ratings when TMDB has them, else America's, in the same style). */
    val ageRating: String?,
    /** "Comedy", "Drama"… in the titles' language. */
    val genres: List<String>,
    val cast: List<CastMember>,
)

data class CastMember(val name: String, val character: String?, val photoUrl: String?)

/** One episode as TMDB describes it. */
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

/** Asks TMDB about a title, with the user's own API Read Access Token. */
class TmdbClient(private val token: String, private val language: String = "ru-RU") {
    suspend fun extras(id: Int, isSeries: Boolean): TmdbExtras {
        val kind = if (isSeries) "tv" else "movie"
        val more = if (isSeries) "content_ratings,credits" else "release_dates,credits"
        val body = Http.send(
            "https://api.themoviedb.org/3/$kind/$id?language=${URLEncoder.encode(language, "UTF-8")}&append_to_response=$more",
            headers = mapOf("Authorization" to "Bearer $token", "Accept" to "application/json"),
        )
        return parse(JSONObject(body), isSeries)
    }

    /** A season's episodes, by episode number. */
    suspend fun season(id: Int, season: Int): Map<Int, TmdbEpisode> {
        val body = Http.send(
            "https://api.themoviedb.org/3/tv/$id/season/$season?language=${URLEncoder.encode(language, "UTF-8")}",
            headers = mapOf("Authorization" to "Bearer $token", "Accept" to "application/json"),
        )
        return parseSeason(JSONObject(body))
    }

    companion object {
        fun parse(json: JSONObject, isSeries: Boolean): TmdbExtras {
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

            return TmdbExtras(ageRating(ratings), genres, cast)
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
            return byCountry.values.firstNotNullOfOrNull { r -> Regex("""^\D{0,4}(\d{1,2})\+?$""").find(r.trim())?.groupValues?.get(1) }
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
