package dev.player.tv.data

import dev.player.tv.sortedNaturally
import org.json.JSONObject

/** The file that follows another in the same torrent. */
data class NextEpisode(val fileIndex: Int, val title: String) {
    fun toJson(): JSONObject = JSONObject().put("fileIndex", fileIndex).put("title", title)

    companion object {
        fun fromJson(o: JSONObject): NextEpisode? = runCatching {
            NextEpisode(o.getInt("fileIndex"), o.getString("title"))
        }.getOrNull()

        /**
         * The episode after [file] in [files], by season and episode (read from the folders too, for
         * "Season 2/Серия 04.avi"), then by path. Only for episodes, not films or extras.
         */
        fun after(file: TorrentFile, files: List<TorrentFile>): NextEpisode? {
            if (Release.episodeNumber(file.path) == null) return null
            val episodes = files.filter { it.isVideo }
                .mapNotNull { f -> Release.episodeNumber(f.path)?.let { f to it } }
                .sortedNaturally { it.first.path }
                .sortedBy { it.second }
            val i = episodes.indexOfFirst { it.first.id == file.id }
            val next = episodes.getOrNull(i + 1)?.takeIf { i >= 0 }?.first ?: return null
            return NextEpisode(next.id, next.name)
        }
    }
}

/** One card in Continue Watching: resume something, or start the next episode of a show. */
data class UpNextItem(
    /** One card per torrent: the show, or the film. */
    val group: String,
    /** What was watched last. */
    val record: PlaybackProgress,
    /** Every record behind this card, so removing the card removes the whole show. */
    val keys: List<String>,
    /** The last episode was finished; this card starts the one after it. */
    val isNextEpisode: Boolean,
) {
    val source: MediaSource
        get() {
            val s = record.source
            val next = record.next
            return if (isNextEpisode && next != null && s is MediaSource.TorrentItem) MediaSource.TorrentItem(s.hash, next.fileIndex) else s
        }

    val fileName: String get() = if (isNextEpisode) record.next?.title ?: record.title else record.title

    val fraction: Double get() = if (isNextEpisode) 0.0 else record.fraction
}

object UpNext {
    /**
     * Continue Watching, newest first: per show, the episode in progress, or the next one after a
     * finished episode. Finished shows, and things only glanced at, are left out.
     */
    fun items(records: List<PlaybackProgress>, limit: Int = 30): List<UpNextItem> {
        val groups = records.filter { !it.deleted }.sortedByDescending { it.updatedAt }.groupBy(::group)
        val items = mutableListOf<UpNextItem>()
        for ((g, rs) in groups) { // groupBy keeps first-seen order: newest show first
            // Newest record that gives a card, so a few seconds of a later episode doesn't hide one
            // that's half watched.
            for (r in rs) {
                if (r.isResumable) {
                    items += UpNextItem(g, r, rs.map { it.key }, isNextEpisode = false); break
                }
                if (r.isFinished) {
                    if (r.next != null) items += UpNextItem(g, r, rs.map { it.key }, isNextEpisode = true)
                    break
                }
            }
            if (items.size == limit) break
        }
        return items
    }

    private fun group(r: PlaybackProgress): String = group(r.source)

    fun group(source: MediaSource): String =
        (source as? MediaSource.TorrentItem)?.let { "torrent:${it.hash.lowercase()}" } ?: source.key
}
