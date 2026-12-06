package dev.player.tv.data

/** Season and episode, for sorting and grouping. */
data class EpisodeNumber(val season: Int, val episode: Int) : Comparable<EpisodeNumber> {
    override fun compareTo(other: EpisodeNumber) = compareValuesBy(this, other, { it.season }, { it.episode })
}

/** What can be told about a release from its name and file names (same rules as the Apple apps). */
object Release {
    private val episodePatterns = listOf(Regex("""[Ss](\d{1,2})[ ._-]?[Ee](\d{1,3})"""), Regex("""(?<!\d)(\d{1,2})x(\d{2,3})(?!\d)"""))

    /** A season in a folder's name: "Season 2", "Hannah Montana season 2", "Сезон 2", "2 сезон", "S02". */
    private val folderSeason = listOf(
        Regex("""(?iu)(?:season|сезон)[ ._-]*(\d{1,2})(?!\d)"""),
        Regex("""(?iu)(?<!\d)(\d{1,2})[ ._-]*(?:season|сезон)"""),
        Regex("""(?iu)(?<![a-z0-9])s(\d{1,2})(?![0-9e])"""),
    )

    /** An episode in a name with no season in it: "Серия 04", "Episode 4", "E04", "04", "04. Title". */
    private val bareEpisode = listOf(
        Regex("""(?iu)(?:серия|episode|ep|эпизод)[ ._-]*(\d{1,3})(?!\d)"""),
        Regex("""(?iu)(\d{1,3})[ ._-]*(?:серия|episode)"""),
        Regex("""(?iu)(?<![a-z0-9])e(\d{1,3})(?!\d)"""),
        Regex("""^(\d{1,3})(?:\D|$)"""),
    )

    /**
     * "The.White.Lotus.S01E02..." → season 1, episode 2. Also "1x02". Given a file's path, a name
     * that holds only the episode ("Season 2/Серия 04.avi") takes its season from the folders.
     */
    fun episodeNumber(path: String): EpisodeNumber? {
        val name = path.substringAfterLast('/')
        for (p in episodePatterns) {
            val m = p.find(name) ?: continue
            return EpisodeNumber(m.groupValues[1].toInt(), m.groupValues[2].toInt())
        }
        val folders = path.substringBeforeLast('/', "").split('/').reversed()
        val season = folders.firstNotNullOfOrNull { f -> folderSeason.firstNotNullOfOrNull { it.find(f)?.groupValues?.get(1)?.toInt() } }
            ?: return null
        val stem = name.substringBeforeLast('.')
        val episode = bareEpisode.firstNotNullOfOrNull { it.find(stem)?.groupValues?.get(1)?.toInt() } ?: return null
        return EpisodeNumber(season, episode)
    }

    /** "S1 · E2" for a file's path, its season read from the folders when the name hasn't got one. */
    fun episodeLabel(path: String): String? = episodeNumber(path)?.let { "S${it.season} · E${it.episode}" }

    /** "4K", "Dolby Vision", "HDR10+", "Atmos", from the release and file names. */
    fun qualityBadges(names: List<String>): List<String> {
        val text = names.joinToString(" ")
        fun has(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE).containsMatchIn(text)
        val badges = mutableListOf<String>()
        if (has("""2160p|\b4K\b|\bUHD\b""")) badges += "4K" else if (has("""1080[pi]""")) badges += "HD"
        if (has("""dolby[ ._-]?vision|(?<![a-z])DV(?![a-z])|(?<![a-z])DVP[5-8](?!\d)|\bDoVi\b""")) badges += "Dolby Vision"
        if (has("""HDR10\+|HDR10Plus""")) badges += "HDR10+" else if (has("""(?<![a-z])HDR""")) badges += "HDR"
        if (has("atmos")) badges += "Atmos"
        return badges
    }

    /** "1 h 12 min left", "32 min left". */
    fun timeLeft(seconds: Double): String {
        val minutes = maxOf(1, Math.round(seconds / 60).toInt())
        return if (minutes >= 60) "${minutes / 60} h ${minutes % 60} min left" else "$minutes min left"
    }
}

/** A series: from TMDB when Lampa added it, otherwise from the release name. */
val Torrent.isShow: Boolean
    get() = info.isSeries || Regex("""(?iu)\bseason\b|сезон|\bS\d{2}\b""").containsMatchIn(title)

/** Backdrop at card size: TMDB serves w780 as well as w1280. */
val TitleInfo.cardBackdropUrl: String? get() = backdropUrl?.replace("/w1280/", "/w780/")

/**
 * Backdrop for the whole screen: TMDB's largest (w1280 stretched to the screen looks soft), which
 * the loader brings down to about the screen's width.
 */
val TitleInfo.heroBackdropUrl: String? get() = backdropUrl?.replace("/w1280/", "/original/")

/** Where a file stands for the viewer. */
sealed interface WatchState {
    data object Unwatched : WatchState
    data class InProgress(val record: PlaybackProgress) : WatchState
    data object Watched : WatchState
}

/** "S1 · E3 · 32 min left", "Up Next · S1 · E4", "32 min left". */
val UpNextItem.cardLine: String
    get() {
        val episode = TitleInfo.episodeLabel(fileName)
        if (isNextEpisode) return listOfNotNull("Up Next", episode).joinToString(" · ")
        return listOfNotNull(episode, Release.timeLeft(record.duration - record.position)).joinToString(" · ")
    }
