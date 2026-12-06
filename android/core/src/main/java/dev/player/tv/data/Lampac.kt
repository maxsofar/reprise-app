package dev.player.tv.data

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.util.Base64

/**
 * Lampac's online providers, asked straight from the TV: no player-sync in between. [origin] is
 * Lampac's address (http://192.168.1.10:9118); each provider answers at `/lite/<id>`.
 *
 * Answers are put in [CatalogResponse]'s terms the way player-sync does, with the same refs (an
 * address of Lampac's, base64url; or "play." and the streams themselves), so titles saved
 * through player-sync open here too. A ref saved through a player-sync that reached Lampac at
 * 127.0.0.1 is taken to mean this Lampac.
 */
class LampacClient(origin: String) : CatalogClient {
    val origin: String = origin.trimEnd('/')
    private val lite = "${this.origin}/lite"

    override suspend fun search(query: String, year: Int?, source: String?, original: String?, serial: Boolean?): CatalogResponse {
        val provider = source?.takeIf { SOURCE_ID.matches(it) } ?: DEFAULT_SOURCE
        return normalize(fetch("$lite/$provider?" + params(query, year, original, serial, "rjson" to "true")))
    }

    override suspend fun sources(query: String, year: Int?, original: String?, serial: Boolean?, tmdbId: Int?): List<CatalogSource> {
        val extra = tmdbId?.let { arrayOf("id" to it.toString(), "source" to "tmdb") } ?: emptyArray()
        val rows = JSONArray(Http.send("$lite/events?" + params(query, year, original, serial, *extra), timeoutMs = 30_000))
        return rows.catObjects()
            .sortedBy { it.optInt("index") }
            .filter { it.opt("show") != false }
            .mapNotNull { r ->
                val id = r.optString("balanser").takeIf { SOURCE_ID.matches(it) } ?: return@mapNotNull null
                CatalogSource(id, r.optString("name").ifEmpty { id })
            }
    }

    override suspend fun item(ref: String): CatalogResponse {
        playPayload(ref)?.let { return normalize(it) }
        val url = decodeRef(ref) ?: throw IllegalArgumentException("Not an address of this catalog's.")
        return normalize(fetch(url))
    }

    override fun resolve(pathOrUrl: String): String = absolute(pathOrUrl)

    override fun headersFor(url: String): Map<String, String> = emptyMap()

    private suspend fun fetch(url: String): JSONObject = JSONObject(Http.send(url, timeoutMs = 30_000))

    private fun params(query: String, year: Int?, original: String?, serial: Boolean?, vararg extra: Pair<String, String?>) =
        catalogQuery(
            "title" to query, "original_title" to original?.takeIf { it != query }, "year" to year?.toString(),
            "serial" to serial?.let { if (it) "1" else "0" }, *extra,
        )

    // Refs

    /** An address of this Lampac's (a path, or one at 127.0.0.1) as a whole address here. */
    fun absolute(raw: String): String {
        val u = runCatching { URI(raw) }.getOrNull() ?: return raw
        if (u.scheme == null) return origin + "/" + raw.removePrefix("/")
        return if (u.host in LOOPBACK) origin + (u.rawPath ?: "") + (u.rawQuery?.let { "?$it" } ?: "") else raw
    }

    private fun isOurs(url: String) = url == origin || url.startsWith("$origin/")

    fun encodeRef(raw: String?): String? {
        if (raw.isNullOrEmpty()) return null
        val url = absolute(raw)
        return if (!isOurs(url)) raw else B64.encodeToString(url.toByteArray()).trimEnd('=')
    }

    fun decodeRef(ref: String): String? {
        val url = runCatching { String(Base64.getUrlDecoder().decode(ref.trimEnd('=')), Charsets.UTF_8) }.getOrNull() ?: return null
        return absolute(url).takeIf(::isOurs)
    }

    /** A film's voice or an episode: its address, or for a row that holds its streams already, the streams. */
    private fun rowRef(row: JSONObject): String? {
        if (row.optString("method") != "play") return encodeRef(row.catString("url"))
        val keep = JSONObject()
        for (k in listOf("url", "quality", "subtitles")) row.opt(k)?.takeUnless { it == JSONObject.NULL || it == "" }?.let { keep.put(k, it) }
        return PLAY_PREFIX + B64.encodeToString(keep.toString().toByteArray()).trimEnd('=')
    }

    private fun playPayload(ref: String): JSONObject? {
        if (!ref.startsWith(PLAY_PREFIX)) return null
        return runCatching {
            JSONObject(String(Base64.getUrlDecoder().decode(ref.removePrefix(PLAY_PREFIX).trimEnd('=')), Charsets.UTF_8)).put("method", "play")
        }.getOrNull()
    }

    // Answers

    private fun format(url: String?): String? {
        val path = runCatching { URI(url ?: "").path?.lowercase() }.getOrNull() ?: return null
        return when {
            path.endsWith(".m3u8") -> "hls"
            path.endsWith(".mp4") || path.endsWith(".mkv") -> "file"
            else -> null
        }
    }

    /** One of Lampac's answers in [CatalogResponse]'s terms (player-sync's `normalize`). */
    fun normalize(o: JSONObject): CatalogResponse {
        if (o.optBoolean("accsdb")) return CatalogResponse("empty", message = o.catString("msg"))
        if (o.optString("method") == "play") {
            val qualities = o.optJSONObject("quality")?.let { q ->
                q.keys().asSequence().mapNotNull { label ->
                    val u = q.optString(label).ifEmpty { null } ?: return@mapNotNull null
                    CatalogQuality(label, absolute(u), format(u))
                }.toList()
            }.orEmpty()
            val subtitles = o.optJSONArray("subtitles").catObjects().mapNotNull { s ->
                CatalogSubtitle(s.optString("label"), absolute(s.catString("url") ?: return@mapNotNull null))
            }
            val url = o.catString("url")
            return CatalogResponse("streams", url = url?.let(::absolute), format = format(url), qualities = qualities, subtitles = subtitles)
        }
        val data = o.optJSONArray("data").catObjects()
        return when (val type = o.optString("type")) {
            "similar" -> CatalogResponse("list", items = data.mapNotNull { r ->
                CatalogItem(
                    ref = encodeRef(r.catString("url")) ?: return@mapNotNull null,
                    title = r.optString("title"),
                    year = r.catInt("year") ?: r.catString("year")?.take(4)?.toIntOrNull(),
                    details = r.optString("details"),
                    poster = r.catString("img")?.let(::absolute),
                )
            })
            "movie" -> CatalogResponse("movie", variants = data.mapNotNull { r ->
                CatalogOption(rowRef(r) ?: return@mapNotNull null, r.optString("translate").ifEmpty { r.optString("title") })
            })
            "season", "episode" -> CatalogResponse(
                "series",
                voices = o.optJSONArray("voice").catObjects().mapNotNull { v ->
                    CatalogOption(encodeRef(v.catString("url")) ?: return@mapNotNull null, v.optString("name"), v.optBoolean("active"))
                },
                seasons = if (type != "season") emptyList() else data.mapNotNull { r ->
                    CatalogOption(encodeRef(r.catString("url")) ?: return@mapNotNull null, r.optString("name"), r.optBoolean("active"))
                },
                episodes = if (type != "episode") emptyList() else data.mapNotNull { r ->
                    CatalogOption(rowRef(r) ?: return@mapNotNull null, r.optString("name"),
                        season = r.catInt("s") ?: r.catString("s")?.toIntOrNull(),
                        episode = r.catInt("e") ?: r.catString("e")?.toIntOrNull())
                },
            )
            else -> CatalogResponse("empty")
        }
    }

    companion object {
        const val DEFAULT_PORT = 9118
        /** Titles saved without a provider came from player-sync's default, Rezka. */
        const val DEFAULT_SOURCE = "rezka"
        private const val PLAY_PREFIX = "play."
        private val SOURCE_ID = Regex("^[a-z0-9_-]{1,40}$")
        private val LOOPBACK = setOf("127.0.0.1", "localhost", "0.0.0.0")
        private val B64 = Base64.getUrlEncoder()

        /** Whether [origin] is a Lampac: it lists the providers for a title. Throws when it can't be reached. */
        suspend fun check(origin: String): Boolean = runCatching {
            JSONArray(Http.send("${origin.trimEnd('/')}/lite/events?title=test", timeoutMs = 10_000))
        }.map { true }.getOrElse { if (it is java.io.IOException && it !is HttpException) throw it else false }
    }
}
