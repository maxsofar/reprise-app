package dev.player.tv

import dev.player.tv.data.Release
import dev.player.tv.data.Torrent
import dev.player.tv.data.TorrentFile
import dev.player.tv.data.MediaSource
import dev.player.tv.data.TitleInfo
import dev.player.tv.data.UpNext
import dev.player.tv.data.UpNextItem
import dev.player.tv.data.WatchState
import dev.player.tv.data.isShow

/** The one button a title's page and the home banner lead with. */
data class MainAction(val title: String, val detail: String?, val request: PlayRequest) {
    /** "Resume S1 · E3 · 32 min left". */
    val label: String get() = detail?.let { "$title $it" } ?: title
}

/** One video of one of a title's releases. [id] is unique across releases ("hash:fileIndex"). */
data class ReleaseFile(val torrent: Torrent, val file: TorrentFile) {
    val id: String get() = "${torrent.hash.lowercase()}:${file.id}"
}

/** A show's releases (TorrServer keeps one entry per season or pack): every entry with its TMDB id. Anything else stands alone. */
fun AppModel.releases(torrent: Torrent): List<Torrent> {
    val id = torrent.info.tmdbId
    if (!torrent.isShow || id == null) return listOf(torrent)
    return listOf(torrent) + torrents.filter { it.isShow && it.info.tmdbId == id && it.hash != torrent.hash }
}

/** The library's titles: one torrent stands for each show, however many releases it has. */
val AppModel.titles: List<Torrent>
    get() {
        val seen = HashSet<Int>()
        return torrents.filter { t ->
            val id = t.info.tmdbId
            !t.isShow || id == null || seen.add(id)
        }
    }

/** The videos of all of a title's releases in watching order. */
fun AppModel.releaseVideos(torrent: Torrent): List<ReleaseFile> {
    val releases = releases(torrent)
    // Each path read once, not on every comparison (a season pack sorts hundreds of times).
    return releases.flatMap { t -> orderedVideos(t).map { ReleaseFile(t, it) } }
        .map { it to Release.episodeNumber(it.file.path) }
        .sortedWith { a, b ->
            val x = a.second
            val y = b.second
            when {
                x != null && y != null && x != y -> x.compareTo(y)
                x != null && y == null -> -1
                x == null && y != null -> 1
                else -> 0  // stable: same-numbered files keep their release's order
            }
        }
        .map { it.first }
}

/** The Continue Watching card for any of this title's releases. */
fun AppModel.titleUpNext(torrent: Torrent): UpNextItem? {
    val groups = releases(torrent).map { UpNext.group(MediaSource.TorrentItem(it.hash, 0)) }.toSet()
    return upNext.firstOrNull { it.group in groups }
}

/** [mainAction] for a title: resume or continue in whichever of its releases the viewer is in. */
fun AppModel.titleMainAction(torrent: Torrent): MainAction? {
    titleUpNext(torrent)?.let { item ->
        val src = item.source as? MediaSource.TorrentItem
        val owner = src?.let { s -> releases(torrent).firstOrNull { it.hash.equals(s.hash, ignoreCase = true) } }
        val episode = owner?.let { o -> files(o).firstOrNull { it.id == src.fileIndex }?.let { Release.episodeLabel(it.path) } }
            ?: TitleInfo.episodeLabel(item.fileName)
        if (item.isNextEpisode) return MainAction("Play", episode, playRequest(item))
        val left = Release.timeLeft(item.record.duration - item.record.position)
        return MainAction("Resume", listOfNotNull(episode, left).joinToString(" · "), playRequest(item))
    }
    val first = releaseVideos(torrent).firstOrNull() ?: return null
    return MainAction("Play", Release.episodeLabel(first.file.path), playRequest(first.torrent, first.file))
}

val AppModel.shows: List<Torrent> get() = torrents.filter { it.isShow }
val AppModel.movies: List<Torrent> get() = torrents.filterNot { it.isShow }

fun AppModel.qualityBadges(torrent: Torrent): List<String> {
    // What plays is the online version: the torrent's 4K says nothing about it.
    if (usesOnline(torrent)) return listOf("ONLINE")
    val files = files(torrent)
    return memo("badges:${torrent.hash}", files) { Release.qualityBadges(listOf(torrent.title) + files.map { it.name }) }
}

/** The Continue Watching card for this torrent, if there is one. */
fun AppModel.upNext(torrent: Torrent): UpNextItem? =
    upNext.firstOrNull { it.group == UpNext.group(MediaSource.TorrentItem(torrent.hash, 0)) }

fun AppModel.watchState(source: MediaSource): WatchState {
    val r = liveRecord(source) ?: return WatchState.Unwatched
    return when {
        r.isFinished -> WatchState.Watched
        r.isResumable -> WatchState.InProgress(r)
        else -> WatchState.Unwatched
    }
}

/** Video files in watching order: by season and episode, then by name. */
fun AppModel.orderedVideos(torrent: Torrent): List<TorrentFile> {
    val files = files(torrent)
    return memo("videos:${torrent.hash}", files) {
        // Each name read once, not on every comparison.
        files.filter { it.isVideo }
            .map { Triple(it, Release.episodeNumber(it.path), naturalParts(it.path)) }
            .sortedWith { a, b ->
                val x = a.second
                val y = b.second
                when {
                    x != null && y != null && x != y -> x.compareTo(y)
                    x != null && y == null -> -1
                    x == null && y != null -> 1
                    else -> compareNaturalParts(a.third, b.third)
                }
            }
            .map { it.first }
    }
}

/** Resume where the viewer is, start the next episode, or play from the beginning. */
fun AppModel.mainAction(torrent: Torrent): MainAction? {
    upNext(torrent)?.let { item ->
        val index = (item.source as? MediaSource.TorrentItem)?.fileIndex
        val episode = files(torrent).firstOrNull { it.id == index }?.let { Release.episodeLabel(it.path) }
            ?: TitleInfo.episodeLabel(item.fileName)
        if (item.isNextEpisode) return MainAction("Play", episode, playRequest(item))
        val left = Release.timeLeft(item.record.duration - item.record.position)
        return MainAction("Resume", listOfNotNull(episode, left).joinToString(" · "), playRequest(item))
    }
    val first = orderedVideos(torrent).firstOrNull() ?: return null
    return MainAction("Play", Release.episodeLabel(first.path), playRequest(torrent, first))
}

/**
 * Home's banner carousel: what's being watched first, then the newest arrivals, each with
 * artwork big enough to fill the screen.
 */
val AppModel.carousel: List<Torrent>
    get() {
        val watching = upNext.mapNotNull { item ->
            (item.source as? MediaSource.TorrentItem)?.hash?.let { h -> torrents.firstOrNull { it.hash.equals(h, ignoreCase = true) } }
        }
        return (watching + torrents).filter { it.info.backdropUrl != null }.distinctBy { it.hash }.take(7)
            .ifEmpty { torrents.take(1) }
    }
