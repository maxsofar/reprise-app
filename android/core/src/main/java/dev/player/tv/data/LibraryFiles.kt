package dev.player.tv.data

import org.json.JSONArray
import org.json.JSONObject

/*
 * Library folders: folders on this device or a network share that are scanned for videos, each
 * matched against TMDB by its name. A match becomes a title in the library; anything TMDB doesn't
 * know is left in Files only.
 */

/** A video in a library folder. [id] comes from its address, so it holds still between scans. */
data class LibraryFile(val id: Int, val path: String, val url: String, val size: Long) {
    val torrentFile get() = TorrentFile(id, path, size)

    companion object {
        fun idOf(url: String) = url.hashCode() and 0x7fffffff
    }
}

/** What one library folder holds of one TMDB title. */
data class LibraryTitle(
    /** The [PinnedFolder.id] it was found in. */
    val folder: String,
    val tmdbId: Int,
    val isSeries: Boolean,
    val title: String,
    val originalTitle: String?,
    val year: Int?,
    val overview: String?,
    val posterUrl: String?,
    val backdropUrl: String?,
    /** When it was first found (seconds), so new arrivals sort first. */
    val addedAt: Long,
    val files: List<LibraryFile>,
) {
    private val kind get() = if (isSeries) "tv" else "movie"
    val hash get() = hashOf(tmdbId, isSeries)

    val info: TitleInfo
        get() = TitleInfo(
            title = title, originalTitle = originalTitle?.takeIf { it != title }, year = year, overview = overview,
            posterUrl = posterUrl, backdropUrl = backdropUrl, isSeries = isSeries, tmdbId = tmdbId,
        )

    fun toJson(): JSONObject = JSONObject()
        .put("folder", folder).put("tmdbId", tmdbId).put("isSeries", isSeries).put("title", title)
        .putOpt("originalTitle", originalTitle).putOpt("year", year).putOpt("overview", overview)
        .putOpt("posterUrl", posterUrl).putOpt("backdropUrl", backdropUrl).put("addedAt", addedAt)
        .put("files", JSONArray().apply {
            files.forEach { put(JSONObject().put("path", it.path).put("url", it.url).put("size", it.size)) }
        })

    companion object {
        /** Stands in for a torrent's info hash; never 40 hex digits. */
        fun hashOf(tmdbId: Int, isSeries: Boolean) = "files-${if (isSeries) "tv" else "movie"}-$tmdbId"
        fun isHash(hash: String) = hash.startsWith("files-")

        fun fromJson(o: JSONObject): LibraryTitle? = runCatching {
            val files = o.getJSONArray("files")
            LibraryTitle(
                folder = o.getString("folder"), tmdbId = o.getInt("tmdbId"), isSeries = o.getBoolean("isSeries"),
                title = o.getString("title"), originalTitle = o.catString("originalTitle"), year = o.catInt("year"),
                overview = o.catString("overview"), posterUrl = o.catString("posterUrl"), backdropUrl = o.catString("backdropUrl"),
                addedAt = o.getLong("addedAt"),
                files = (0 until files.length()).map { i ->
                    val f = files.getJSONObject(i)
                    LibraryFile(LibraryFile.idOf(f.getString("url")), f.getString("path"), f.getString("url"), f.optLong("size"))
                },
            )
        }.getOrNull()

        fun listFromJson(text: String?): List<LibraryTitle> = runCatching {
            val a = JSONArray(text ?: return emptyList())
            (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(::fromJson) }
        }.getOrDefault(emptyList())

        fun listToJson(titles: List<LibraryTitle>): String = JSONArray().apply { titles.forEach { put(it.toJson()) } }.toString()
    }
}

/** The titles of every library folder, as one library entry each: a title in two folders is one entry with both folders' files. */
fun asTorrentsOf(titles: List<LibraryTitle>): List<Torrent> =
    titles.groupBy { it.hash }.values.map { group ->
        val first = group.first()
        val files = group.flatMap { it.files }.distinctBy { it.id }.map { it.torrentFile }
        Torrent(hash = first.hash, title = first.title, poster = first.posterUrl, timestamp = group.minOf { it.addedAt },
            files = files, info = first.info)
    }
