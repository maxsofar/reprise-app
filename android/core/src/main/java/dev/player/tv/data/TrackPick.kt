package dev.player.tv.data

import org.json.JSONObject

/**
 * An audio or subtitle track chosen for a show, remembered with the progress (and synced) so the
 * next episodes, on any device, pick the same one. Identified by the file's track name (the dub's
 * studio, e.g. "LostFilm") and language, never position or codec. Same rules as on Mac and iPad.
 */
data class TrackPick(val title: String?, val language: String?, val off: Boolean = false) {
    fun toJson(): JSONObject = JSONObject()
        .apply { title?.let { put("title", it) } }
        .apply { language?.let { put("language", it) } }
        .put("off", off)

    /** Index of the track to play: same name (and language), else same name, else same language. */
    fun bestMatch(tracks: List<Pair<String?, String?>>): Int? {
        if (off) return null
        val t = norm(title)
        val l = norm(language)
        if (t != null) {
            tracks.indexOfFirst { norm(it.first) == t && (l == null || norm(it.second) == l) }.takeIf { it >= 0 }?.let { return it }
            tracks.indexOfFirst { norm(it.first) == t }.takeIf { it >= 0 }?.let { return it }
        }
        if (l != null) return tracks.indexOfFirst { norm(it.second) == l }.takeIf { it >= 0 }
        return null
    }

    companion object {
        val SUBTITLES_OFF = TrackPick(null, null, off = true)

        fun of(title: String?, language: String?) =
            TrackPick(title?.trim()?.ifEmpty { null }, language?.lowercase()?.ifEmpty { null })

        fun fromJson(o: JSONObject): TrackPick =
            of(o.optStringOrNull("title"), o.optStringOrNull("language")).copy(off = o.optBoolean("off", false))

        private fun norm(s: String?) = s?.trim()?.lowercase()?.ifEmpty { null }

        /** The most recent audio and subtitle picks for the show [source] belongs to. */
        fun remembered(source: MediaSource, records: List<PlaybackProgress>): Pair<TrackPick?, TrackPick?> {
            val group = UpNext.group(source)
            val mine = records.filter { UpNext.group(it.source) == group }.sortedByDescending { it.updatedAt }
            return mine.firstOrNull { it.audio != null }?.audio to mine.firstOrNull { it.subtitles != null }?.subtitles
        }
    }
}
