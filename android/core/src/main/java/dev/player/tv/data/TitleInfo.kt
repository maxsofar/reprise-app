package dev.player.tv.data

import org.json.JSONObject

/**
 * What a torrent is, for display: clean title, year, artwork and description. Same rules as the
 * Apple apps' TitleInfo: from the TMDB record Lampa stores in TorrServer's `data` field, else a
 * title cleaned up from the torrent name and TorrServer's `poster` field.
 */
data class TitleInfo(
    /** Localized title (Lampa's language). */
    val title: String,
    /** Original title when it differs. */
    val originalTitle: String? = null,
    val year: Int? = null,
    val overview: String? = null,
    /** TMDB rating out of 10. */
    val rating: Double? = null,
    val posterUrl: String? = null,
    val backdropUrl: String? = null,
    val isSeries: Boolean = false,
    val seasons: Int? = null,
    /** "2021-07-11": first air date for a show, release date for a film. */
    val releaseDate: String? = null,
    val episodes: Int? = null,
    /** Minutes, for a film. */
    val runtime: Int? = null,
    /** ISO country codes ("US"). */
    val countries: List<String> = emptyList(),
    /** ISO language code ("en"). */
    val originalLanguage: String? = null,
    /** TMDB's status: "Ended", "Returning Series", "Released"… */
    val status: String? = null,
    /** The title's TMDB id, for what Lampa doesn't keep (see TmdbClient). */
    val tmdbId: Int? = null,
) {
    /** This title with its words and pictures swapped for [l]'s; what TMDB lacks in that language stays as it was. */
    fun localized(l: LocalizedTitle): TitleInfo = copy(
        title = l.title,
        originalTitle = l.originalTitle?.takeUnless { it.equals(l.title, ignoreCase = true) } ?: originalTitle,
        overview = l.overview ?: overview,
        posterUrl = l.posterUrl ?: posterUrl,
        backdropUrl = l.backdropUrl ?: backdropUrl,
    )

    /** "2021 · The White Lotus", or whichever parts exist. */
    val subtitle: String get() = listOfNotNull(year?.toString(), originalTitle).joinToString(" · ")

    companion object {
        // Compiled once: titles are cleaned and episode labels read for every card.
        private val titleYear = Regex("""(?<!\d)(19\d{2}|20\d{2})(?!\d)""")
        private val bracketed = Regex("""\s*[(\[][^)\]]*[)\]]""")
        private val episodePatterns = listOf(Regex("""[Ss](\d{1,2})[ ._-]?[Ee](\d{1,3})"""), Regex("""(?<!\d)(\d{1,2})x(\d{2,3})(?!\d)"""))

        fun parse(torrentTitle: String, poster: String?, data: String?): TitleInfo {
            data?.let(::lampaMovie)?.let { fromTmdb(it, poster) }?.let { return it }
            val (title, year) = cleanTorrentTitle(torrentTitle)
            return TitleInfo(title = title, year = year, posterUrl = imageUrl(poster))
        }

        private fun lampaMovie(data: String): JSONObject? =
            runCatching { JSONObject(data).optJSONObject("movie") }.getOrNull()

        private fun fromTmdb(m: JSONObject, poster: String?): TitleInfo? {
            fun text(key: String) = m.optString(key, "").trim().takeIf { it.isNotEmpty() && it != "null" }
            val isSeries = m.has("first_air_date") || m.has("number_of_seasons")
            val title = (if (isSeries) text("name") ?: text("title") else text("title") ?: text("name")) ?: return null
            val original = if (isSeries) text("original_name") ?: text("original_title") else text("original_title") ?: text("original_name")
            val date = text(if (isSeries) "first_air_date" else "release_date") ?: text("release_date") ?: text("first_air_date")
            val rating = m.optDouble("vote_average", 0.0)
            return TitleInfo(
                title = title,
                originalTitle = original?.takeUnless { it.equals(title, ignoreCase = true) },
                year = date?.take(4)?.toIntOrNull(),
                overview = text("overview"),
                rating = rating.takeIf { it > 0 && !it.isNaN() },
                posterUrl = tmdbImage(text("poster_path"), "w342") ?: imageUrl(poster),
                backdropUrl = tmdbImage(text("backdrop_path"), "w1280"),
                isSeries = isSeries,
                seasons = if (m.has("number_of_seasons")) m.optInt("number_of_seasons") else null,
                releaseDate = date,
                episodes = m.optInt("number_of_episodes", 0).takeIf { it > 0 },
                runtime = m.optInt("runtime", 0).takeIf { it > 0 },
                countries = countries(m),
                originalLanguage = text("original_language"),
                status = text("status"),
                tmdbId = m.optInt("id", 0).takeIf { it > 0 && (text("source") ?: "tmdb") == "tmdb" },
            )
        }

        /** "origin_country": ["US"] for shows, "production_countries": [{"iso_3166_1": "US"}] for films. */
        private fun countries(m: JSONObject): List<String> {
            m.optJSONArray("origin_country")?.let { a -> return (0 until a.length()).mapNotNull { a.optString(it).takeIf(String::isNotBlank) } }
            m.optJSONArray("production_countries")?.let { a ->
                return (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optString("iso_3166_1")?.takeIf(String::isNotBlank) }
            }
            return emptyList()
        }

        private fun tmdbImage(path: String?, size: String): String? =
            path?.takeIf { it.startsWith("/") }?.let { "https://image.tmdb.org/t/p/$size$it" }

        /** TorrServer's poster field, made loadable: Lampa writes "http://image.tmdb.org/...//x.jpg". */
        fun imageUrl(raw: String?): String? {
            var s = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            if (s.startsWith("http://image.tmdb.org")) s = "https" + s.removePrefix("http")
            val i = s.indexOf("://")
            if (i >= 0) s = s.substring(0, i + 3) + s.substring(i + 3).replace("//", "/")
            return s
        }

        /** "[LAMPA] Белый лотос (1 сезон) / The White Lotus / 2021" → ("Белый лотос", 2021). */
        fun cleanTorrentTitle(raw: String): Pair<String, Int?> {
            var s = raw
            while (s.startsWith("[") && s.contains("]")) s = s.substringAfter("]").trim()
            val year = titleYear.find(s)?.value?.toInt()
            var title = s.substringBefore(" / ")
            title = title.replace(bracketed, "").trim()
            return (title.ifEmpty { raw }) to year
        }

        /** "The.White.Lotus.S01E02..." → "S1 · E2". */
        fun episodeLabel(fileName: String): String? {
            for (p in episodePatterns) {
                val m = p.find(fileName) ?: continue
                return "S${m.groupValues[1].toInt()} · E${m.groupValues[2].toInt()}"
            }
            return null
        }
    }
}

/** A title's words and pictures as TMDB has them in one language. */
data class LocalizedTitle(
    val title: String,
    val originalTitle: String?,
    val overview: String?,
    val posterUrl: String?,
    val backdropUrl: String?,
) {
    fun toJson(): String = JSONObject().put("title", title).put("originalTitle", originalTitle ?: JSONObject.NULL)
        .put("overview", overview ?: JSONObject.NULL).put("posterUrl", posterUrl ?: JSONObject.NULL)
        .put("backdropUrl", backdropUrl ?: JSONObject.NULL).toString()

    companion object {
        private fun JSONObject.str(key: String) = optString(key, "").trim().takeIf { it.isNotEmpty() && it != "null" }

        fun fromJson(json: String): LocalizedTitle? = runCatching {
            val o = JSONObject(json)
            LocalizedTitle(o.str("title") ?: return null, o.str("originalTitle"), o.str("overview"), o.str("posterUrl"), o.str("backdropUrl"))
        }.getOrNull()

        /** Reads TMDB's answer for `movie/{id}` or `tv/{id}`; null when it has no title. */
        fun parse(body: String, isSeries: Boolean): LocalizedTitle? = runCatching {
            val m = JSONObject(body)
            fun text(key: String) = m.str(key)
            val title = (if (isSeries) text("name") ?: text("title") else text("title") ?: text("name")) ?: return null
            val original = if (isSeries) text("original_name") ?: text("original_title") else text("original_title") ?: text("original_name")
            fun image(key: String, size: String) = text(key)?.takeIf { it.startsWith("/") }?.let { "https://image.tmdb.org/t/p/$size$it" }
            LocalizedTitle(title, original, text("overview"), image("poster_path", "w342"), image("backdrop_path", "w1280"))
        }.getOrNull()
    }
}
