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
) {
    /** "2021 · The White Lotus", or whichever parts exist. */
    val subtitle: String get() = listOfNotNull(year?.toString(), originalTitle).joinToString(" · ")

    companion object {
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
            )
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
            val year = Regex("""(?<!\d)(19\d{2}|20\d{2})(?!\d)""").find(s)?.value?.toInt()
            var title = s.substringBefore(" / ")
            title = title.replace(Regex("""\s*[(\[][^)\]]*[)\]]"""), "").trim()
            return (title.ifEmpty { raw }) to year
        }

        /** "The.White.Lotus.S01E02..." → "S1 · E2". */
        fun episodeLabel(fileName: String): String? {
            val patterns = listOf(Regex("""[Ss](\d{1,2})[ ._-]?[Ee](\d{1,3})"""), Regex("""(?<!\d)(\d{1,2})x(\d{2,3})(?!\d)"""))
            for (p in patterns) {
                val m = p.find(fileName) ?: continue
                return "S${m.groupValues[1].toInt()} · E${m.groupValues[2].toInt()}"
            }
            return null
        }
    }
}
