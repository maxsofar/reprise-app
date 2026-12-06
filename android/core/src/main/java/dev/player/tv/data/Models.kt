package dev.player.tv.data

import org.json.JSONArray
import org.json.JSONObject

/** A file inside a torrent (`file_stats`). `id` is 1-based and is TorrServer's `index`. */
data class TorrentFile(val id: Int, val path: String, val length: Long) {
    val name: String get() = path.substringAfterLast('/')
    val extension: String get() = name.substringAfterLast('.', "").lowercase()
    val isVideo: Boolean get() = extension in VIDEO_EXTENSIONS

    companion object {
        val VIDEO_EXTENSIONS = setOf(
            "mkv", "mp4", "m4v", "mov", "avi", "ts", "m2ts", "mts", "webm",
            "wmv", "flv", "mpg", "mpeg", "vob", "ogv", "3gp",
        )

        fun fromJson(o: JSONObject) = TorrentFile(o.optInt("id"), o.optString("path"), o.optLong("length"))
    }
}

/**
 * A torrent known to TorrServer. Status fields are nullable because TorrServer returns different
 * subsets depending on the torrent's state (in DB only, getting info, working, ...).
 */
data class Torrent(
    val hash: String,
    val title: String,
    val poster: String? = null,
    val statString: String? = null,
    val torrentSize: Long? = null,
    val preloadedBytes: Long? = null,
    val preloadSize: Long? = null,
    val downloadSpeed: Double? = null,
    val activePeers: Int? = null,
    val connectedSeeders: Int? = null,
    val timestamp: Long? = null,
    val files: List<TorrentFile> = emptyList(),
    /** Clean title, year and artwork (from Lampa's TMDB record when present). */
    val info: TitleInfo = TitleInfo.parse(title, poster, null),
) {
    val videoFiles: List<TorrentFile> get() = files.filter { it.isVideo }

    companion object {
        fun fromJson(o: JSONObject): Torrent {
            val hash = o.getString("hash").lowercase()
            val title = listOf(o.optStringOrNull("title"), o.optStringOrNull("name"))
                .firstOrNull { !it.isNullOrEmpty() } ?: hash
            val stats = o.optJSONArray("file_stats")
            val files = if (stats != null && stats.length() > 0) {
                stats.objects().map(TorrentFile::fromJson)
            } else {
                o.optStringOrNull("data")?.let(::filesFromStoredData) ?: emptyList()
            }
            return Torrent(
                hash = hash,
                title = title,
                poster = o.optStringOrNull("poster")?.ifEmpty { null },
                statString = o.optStringOrNull("stat_string"),
                torrentSize = o.optLongOrNull("torrent_size"),
                preloadedBytes = o.optLongOrNull("preloaded_bytes"),
                preloadSize = o.optLongOrNull("preload_size"),
                downloadSpeed = if (o.has("download_speed")) o.optDouble("download_speed") else null,
                activePeers = o.optLongOrNull("active_peers")?.toInt(),
                connectedSeeders = o.optLongOrNull("connected_seeders")?.toInt(),
                timestamp = o.optLongOrNull("timestamp"),
                files = files,
                info = TitleInfo.parse(title, o.optStringOrNull("poster"), o.optStringOrNull("data")),
            )
        }

        /** Torrents stored in TorrServer's DB keep their file list in `data`:
         *  {"TorrServer":{"Files":[{"id":1,"path":"...","length":123}]}}. */
        fun filesFromStoredData(data: String): List<TorrentFile> = runCatching {
            JSONObject(data).optJSONObject("TorrServer")?.optJSONArray("Files")
                ?.objects()?.map(TorrentFile::fromJson)
        }.getOrNull() ?: emptyList()
    }
}

/**
 * What the player is playing. `key` is the sync identity and doesn't depend on the server
 * address, so the same file matches on every device. The JSON shape matches Swift's Codable
 * enum encoding used by the Mac and iPad apps.
 */
sealed class MediaSource {
    abstract val key: String

    data class TorrentItem(val hash: String, val fileIndex: Int) : MediaSource() {
        override val key get() = "torrent:${hash.lowercase()}:$fileIndex"
    }

    data class Url(val url: String) : MediaSource() {
        override val key get() = "url:$url"
    }

    fun toJson(): JSONObject = when (this) {
        is TorrentItem -> JSONObject().put("torrent", JSONObject().put("hash", hash).put("fileIndex", fileIndex))
        is Url -> JSONObject().put("url", JSONObject().put("_0", url))
    }

    companion object {
        fun fromJson(o: JSONObject): MediaSource? {
            o.optJSONObject("torrent")?.let {
                return TorrentItem(it.getString("hash"), it.getInt("fileIndex"))
            }
            o.optJSONObject("url")?.let { return Url(it.getString("_0")) }
            return null
        }
    }
}

/** One saved playback position: the record every device reads and writes. */
data class PlaybackProgress(
    val source: MediaSource,
    val title: String,
    val collectionTitle: String? = null,
    val position: Double,
    val duration: Double,
    /** Milliseconds since 1970; the sync server compares these. */
    val updatedAt: Long = System.currentTimeMillis(),
    val deviceID: String,
    val deviceName: String,
    /** Removed from Continue Watching; kept as a tombstone so the removal reaches every device. */
    val deleted: Boolean = false,
    /** The episode after this one, so any device can offer it once this one is finished. */
    val next: NextEpisode? = null,
    /** Audio and subtitle tracks chosen while watching, for the next episodes of the show. */
    val audio: TrackPick? = null,
    val subtitles: TrackPick? = null,
) {
    val key: String get() = source.key

    val fraction: Double get() = if (duration > 0) (position / duration).coerceIn(0.0, 1.0) else 0.0

    /** The last ~5% (credits) counts as finished. */
    val isFinished: Boolean get() = duration > 0 && fraction >= 0.95

    /** Worth offering "Resume": past the first 30 s, not finished, not removed. */
    val isResumable: Boolean get() = !deleted && position >= 30 && !isFinished

    /** A few seconds early so the viewer gets context back. */
    val resumePosition: Double get() = maxOf(0.0, position - 5)

    fun toJson(): JSONObject = JSONObject()
        .put("key", key)
        .put("source", source.toJson())
        .put("title", title)
        .apply { collectionTitle?.let { put("collectionTitle", it) } }
        .put("position", position)
        .put("duration", duration)
        .put("updatedAt", updatedAt)
        .put("deviceID", deviceID)
        .put("deviceName", deviceName)
        .put("deleted", deleted)
        .apply { next?.let { put("next", it.toJson()) } }
        .apply { audio?.let { put("audio", it.toJson()) } }
        .apply { subtitles?.let { put("subtitles", it.toJson()) } }

    companion object {
        fun fromJson(o: JSONObject): PlaybackProgress? = runCatching {
            val source = MediaSource.fromJson(o.getJSONObject("source")) ?: return null
            PlaybackProgress(
                source = source,
                title = o.getString("title"),
                collectionTitle = o.optStringOrNull("collectionTitle"),
                position = o.getDouble("position"),
                duration = o.getDouble("duration"),
                updatedAt = o.getDouble("updatedAt").toLong(),
                deviceID = o.getString("deviceID"),
                deviceName = o.getString("deviceName"),
                deleted = o.optBoolean("deleted", false),
                next = o.optJSONObject("next")?.let(NextEpisode::fromJson),
                audio = o.optJSONObject("audio")?.let(TrackPick::fromJson),
                subtitles = o.optJSONObject("subtitles")?.let(TrackPick::fromJson),
            )
        }.getOrNull()

        /** Conflict rule between devices: the most recent write wins. */
        fun newest(a: PlaybackProgress?, b: PlaybackProgress?): PlaybackProgress? = when {
            a == null -> b
            b == null -> a
            a.updatedAt >= b.updatedAt -> a
            else -> b
        }
    }
}

internal fun JSONArray.objects(): List<JSONObject> = (0 until length()).mapNotNull { optJSONObject(it) }

internal fun JSONObject.optStringOrNull(name: String): String? =
    if (has(name) && !isNull(name)) optString(name) else null

internal fun JSONObject.optLongOrNull(name: String): Long? =
    if (has(name) && !isNull(name)) optLong(name) else null

/** "1:02:03" or "2:03". */
fun formatTime(seconds: Double): String {
    if (!seconds.isFinite() || seconds < 0) return "--:--"
    val s = seconds.toLong()
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60)
    else "%d:%02d".format(s / 60, s % 60)
}

fun formatBytes(bytes: Long): String {
    if (bytes < 1000) return "$bytes B"
    val units = listOf("KB", "MB", "GB", "TB")
    var v = bytes.toDouble()
    var i = -1
    while (v >= 1000 && i < units.lastIndex) { v /= 1000; i++ }
    return if (v >= 100) "%.0f %s".format(v, units[i]) else "%.1f %s".format(v, units[i])
}
