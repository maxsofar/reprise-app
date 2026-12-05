package dev.player.tv.data

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLEncoder

/*
 * The online catalog: Lampac's online providers (Rezka, Filmix…), asked directly (Lampac.kt) or
 * through player-sync started with --catalog-upstream (the `/v1/catalog` endpoints, see
 * sync-server/player_sync.py): streams that don't go through TorrServer. Its address is a
 * setting of its own, apart from sync's.
 *
 * A film answers a search with its voices ("variants"), each opening to streams. A show answers
 * with its voices and the seasons of the current one; a season opens to its episodes, an episode
 * to streams. An ambiguous name answers with a list of titles to choose from.
 */

data class CatalogItem(val ref: String, val title: String, val year: Int?, val details: String, val poster: String?)
data class CatalogOption(val ref: String, val name: String, val active: Boolean = false, val season: Int? = null, val episode: Int? = null)
/** A stream; [format] is "hls", "file", or null when the server can't tell (then HLS, as Rezka's are). */
data class CatalogQuality(val label: String, val url: String, val format: String? = null) {
    val isHls get() = format != "file"
}

/** One of the catalog's providers (Rezka, Filmix…), each with its own voices. */
data class CatalogSource(val id: String, val name: String)
data class CatalogSubtitle(val label: String, val url: String)

data class CatalogResponse(
    val kind: String,
    val message: String? = null,
    val items: List<CatalogItem> = emptyList(),
    /** A film's voices. */
    val variants: List<CatalogOption> = emptyList(),
    /** A show's voices; the [CatalogOption.active] one is what [seasons] and [episodes] are of. */
    val voices: List<CatalogOption> = emptyList(),
    val seasons: List<CatalogOption> = emptyList(),
    val episodes: List<CatalogOption> = emptyList(),
    val url: String? = null,
    val format: String? = null,
    val qualities: List<CatalogQuality> = emptyList(),
    val subtitles: List<CatalogSubtitle> = emptyList(),
) {
    companion object {
        fun parse(o: JSONObject): CatalogResponse {
            fun options(key: String) = o.optJSONArray(key).catObjects().mapNotNull { v ->
                val ref = v.catString("ref") ?: return@mapNotNull null
                CatalogOption(
                    ref = ref,
                    name = v.optString("name").ifEmpty { v.optString("title") },
                    active = v.optBoolean("active"),
                    season = v.catInt("season"),
                    episode = v.catInt("episode"),
                )
            }
            return CatalogResponse(
                kind = o.optString("kind", "empty"),
                message = o.catString("message"),
                items = o.optJSONArray("items").catObjects().mapNotNull { v ->
                    CatalogItem(
                        ref = v.catString("ref") ?: return@mapNotNull null,
                        title = v.optString("title"),
                        year = v.catInt("year") ?: v.catString("year")?.take(4)?.toIntOrNull(),
                        details = v.optString("details"),
                        poster = v.catString("poster"),
                    )
                },
                variants = options("variants"),
                voices = options("voices"),
                seasons = options("seasons"),
                episodes = options("episodes"),
                url = o.catString("url"),
                format = o.catString("format"),
                qualities = o.optJSONArray("qualities").catObjects().mapNotNull { q ->
                    CatalogQuality(q.optString("label"), q.catString("url") ?: return@mapNotNull null, q.catString("format"))
                },
                subtitles = o.optJSONArray("subtitles").catObjects().mapNotNull { s ->
                    CatalogSubtitle(s.optString("label"), s.catString("url") ?: return@mapNotNull null)
                },
            )
        }

        /** The number in "720p", "1080p Ultra", "4K" (as 2160), for picking the best quality. */
        fun height(label: String): Int {
            if (label.contains("4k", ignoreCase = true)) return 2160
            return Regex("""(\d{3,4})""").find(label)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        }
    }

    /** The best quality's stream, else the default one. */
    val best: CatalogQuality?
        get() = qualities.maxByOrNull { height(it.label) } ?: url?.let { CatalogQuality("", it, format) }

    val bestUrl: String? get() = best?.url
}

/**
 * Where online titles come from: Lampac itself, or player-sync passing Lampac through. Both
 * answer in [CatalogResponse]'s terms, and with the same refs, so a title saved through one
 * opens through the other.
 */
interface CatalogClient {
    /** A title from one provider ([source] null: the default one, Rezka). */
    suspend fun search(query: String, year: Int? = null, source: String? = null, original: String? = null, serial: Boolean? = null): CatalogResponse

    /** The providers to look in for a title, in Lampac's order. */
    suspend fun sources(query: String, year: Int?, original: String?, serial: Boolean?, tmdbId: Int?): List<CatalogSource>

    /** What a ref from an answer opens to. */
    suspend fun item(ref: String): CatalogResponse

    /** A stream's address from an answer, made whole. */
    fun resolve(pathOrUrl: String): String

    /** The headers a stream at [url] needs (a token for our own server; none for anyone else's). */
    fun headersFor(url: String): Map<String, String>
}

internal fun catalogQuery(vararg pairs: Pair<String, String?>): String =
    pairs.filter { it.second != null }.joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, "UTF-8")}" }

/** Client for player-sync's `/v1/catalog` endpoints. */
class CatalogServerClient(val config: SyncServerConfig) : CatalogClient {
    private val headers: Map<String, String>
        get() = config.token?.takeIf { it.isNotEmpty() }?.let { mapOf("Authorization" to "Bearer $it") } ?: emptyMap()

    override suspend fun search(query: String, year: Int?, source: String?, original: String?, serial: Boolean?): CatalogResponse =
        get("${config.baseUrl}/v1/catalog/search?" + params(query, year, original, serial, "source" to source))

    override suspend fun sources(query: String, year: Int?, original: String?, serial: Boolean?, tmdbId: Int?): List<CatalogSource> {
        val o = JSONObject(Http.send(
            "${config.baseUrl}/v1/catalog/sources?" + params(query, year, original, serial, "tmdb" to tmdbId?.toString()),
            headers = headers, timeoutMs = 30_000,
        ))
        return o.optJSONArray("sources").catObjects().mapNotNull { s ->
            CatalogSource(s.catString("id") ?: return@mapNotNull null, s.optString("name").ifEmpty { s.getString("id") })
        }
    }

    private fun params(query: String, year: Int?, original: String?, serial: Boolean?, extra: Pair<String, String?>): String =
        catalogQuery("q" to query, "year" to year?.toString(), "original" to original?.takeIf { it != query },
            "serial" to serial?.let { if (it) "1" else "0" }, extra)

    override suspend fun item(ref: String): CatalogResponse =
        get("${config.baseUrl}/v1/catalog/item?ref=${URLEncoder.encode(ref, "UTF-8")}")

    /** A path the server returned (`/v1/catalog/asset?ref=…`) as a full address. */
    override fun resolve(pathOrUrl: String): String =
        if (Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://").containsMatchIn(pathOrUrl)) pathOrUrl
        else URI(config.baseUrl + "/").resolve(pathOrUrl.removePrefix("/")).toString()

    // Our own server's address needs the token; a provider's own (Filmix's files) must not get it.
    override fun headersFor(url: String) = if (url.startsWith(config.baseUrl)) headers else emptyMap()

    private suspend fun get(url: String): CatalogResponse =
        CatalogResponse.parse(JSONObject(Http.send(url, headers = headers, timeoutMs = 30_000)))
}

/**
 * A catalog title saved to the library. Kept on the TV, and with sync set up also as a record in
 * the sync server's store (which reads only "key" and "updatedAt"), so every device has it; the
 * apps skip records they don't know.
 */
data class CatalogEntry(
    val tmdbId: Int,
    val isSeries: Boolean,
    val title: String,
    val originalTitle: String? = null,
    val year: Int? = null,
    val overview: String? = null,
    val posterUrl: String? = null,
    val backdropUrl: String? = null,
    /** The voice chosen, and the catalog's address for it: a show's seasons, or a film's streams. */
    val voice: String,
    val ref: String,
    val addedAt: Long,
    /** The provider it's from (Rezka, Filmix…); null for the server's own one, as saved before there were others. */
    val source: String? = null,
    val sourceName: String? = null,
    val updatedAt: Long = addedAt,
    val deleted: Boolean = false,
) {
    private val kind get() = if (isSeries) "tv" else "movie"
    val key get() = "library:catalog:$kind:$tmdbId"

    /** Stands in for a torrent's info hash; never 40 hex digits, so never a real one. */
    val hash get() = "catalog-$kind-$tmdbId"

    val info: TitleInfo
        get() = TitleInfo(
            title = title, originalTitle = originalTitle?.takeIf { it != title }, year = year, overview = overview,
            posterUrl = posterUrl, backdropUrl = backdropUrl, isSeries = isSeries, tmdbId = tmdbId,
        )

    /** As a library title, sorted by when it was added. Its files come from [CatalogEpisodes]. */
    fun torrent(files: List<TorrentFile> = emptyList()) =
        Torrent(hash = hash, title = title, poster = posterUrl, timestamp = addedAt / 1000, files = files, info = info)

    fun toJson(): JSONObject = JSONObject()
        .put("key", key).put("updatedAt", updatedAt).put("deleted", deleted)
        .put("catalog", JSONObject()
            .put("tmdbId", tmdbId).put("isSeries", isSeries).put("title", title)
            .putOpt("originalTitle", originalTitle).putOpt("year", year).putOpt("overview", overview)
            .putOpt("posterUrl", posterUrl).putOpt("backdropUrl", backdropUrl)
            .put("voice", voice).put("ref", ref).put("addedAt", addedAt)
            .putOpt("source", source).putOpt("sourceName", sourceName))

    companion object {
        fun isCatalogHash(hash: String) = hash.startsWith("catalog-")

        /** What every saved title's record key starts with. */
        const val KEY_PREFIX = "library:catalog:"

        fun fromJson(o: JSONObject): CatalogEntry? = runCatching {
            val key = o.optString("key")
            if (!key.startsWith("library:catalog:")) return null
            val c = o.getJSONObject("catalog")
            CatalogEntry(
                tmdbId = c.getInt("tmdbId"),
                isSeries = c.getBoolean("isSeries"),
                title = c.getString("title"),
                originalTitle = c.catString("originalTitle"),
                year = c.catInt("year"),
                overview = c.catString("overview"),
                posterUrl = c.catString("posterUrl"),
                backdropUrl = c.catString("backdropUrl"),
                voice = c.optString("voice"),
                ref = c.getString("ref"),
                addedAt = c.getLong("addedAt"),
                source = c.catString("source"),
                sourceName = c.catString("sourceName"),
                updatedAt = o.getLong("updatedAt"),
                deleted = o.optBoolean("deleted"),
            ).takeIf { it.key == key }
        }.getOrNull()

        /** The newest copy of each title from a batch of records; removed ones included, to know they're gone. */
        fun latest(records: List<JSONObject>): Map<String, CatalogEntry> {
            val out = HashMap<String, CatalogEntry>()
            for (e in records.mapNotNull(::fromJson)) {
                val had = out[e.key]
                if (had == null || e.updatedAt >= had.updatedAt) out[e.key] = e
            }
            return out
        }
    }
}

/** A catalog show's episodes for one voice, each with the address that opens to its streams. */
object CatalogEpisodes {
    /** A file id for an episode: season 2, episode 5 is 2005. Films have the one file, 1. */
    fun fileId(season: Int, episode: Int) = season * 1000 + episode

    fun file(season: Int, episode: Int) = TorrentFile(fileId(season, episode), "S%02dE%02d.mp4".format(season, episode), 0)

    val movieFile = TorrentFile(1, "Movie.mp4", 0)
}

internal fun JSONArray?.catObjects(): List<JSONObject> = this?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }.orEmpty()

internal fun JSONObject.catString(key: String): String? =
    if (isNull(key)) null else optString(key).trim().takeIf { it.isNotEmpty() && it != "null" }

internal fun JSONObject.catInt(key: String): Int? = if (has(key) && !isNull(key)) (opt(key) as? Number)?.toInt() else null
