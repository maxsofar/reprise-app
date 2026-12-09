package dev.player.tv.data

/** What a file or folder name says it is, for looking it up on TMDB. */
data class NameGuess(
    val title: String,
    val year: Int?,
    /** It names episodes or seasons. */
    val isSeries: Boolean,
    /**
     * It's written like a release ("Dune.2021.1080p", "Lost S01"), so it is a film or show; a
     * plain name ("Music", "Breaking Bad") may be anything until its folder is seen to hold videos.
     */
    val isRelease: Boolean = true,
)

/**
 * Reads film and show names out of file and folder names, the way people (and release groups)
 * write them: "The.White.Lotus.S02.1080p.WEB-DL", "Dune (2021) 2160p", "Season 2/Серия 04.avi".
 */
object FileArt {
    /** Where the name stops and the release's details begin. */
    private val cut = listOf(
        Regex("""(?i)[Ss]\d{1,2}[ ._-]?[Ee]\d{1,3}"""),
        Regex("""(?<!\d)\d{1,2}x\d{2,3}(?!\d)"""),
        Regex("""(?iu)(?<![a-zа-я0-9])(?:s\d{1,2}|season[ ._-]*\d{1,2}|сезон[ ._-]*\d{1,2}|\d{1,2}[ ._-]*(?:season|сезон)|серия[ ._-]*\d|episode[ ._-]*\d|complete|full[ ._-]?season)(?![a-zа-я])"""),
        // A picture size ("1920x1080"), which would otherwise pass for the year 1920.
        Regex("""(?<![0-9])\d{3,4}[xх×]\d{3,4}(?![0-9])"""),
        Regex("""(?i)(?<![a-z0-9])(?:2160p|1080[pi]|720p|480p|576p|4k|uhd|hdr\d*|dv|sdr|web[ ._-]?dl|web[ ._-]?rip|webrip|bdrip|brrip|blu[ ._-]?ray|bdremux|remux|hdtv|hdrip|dvdrip|dvd\d?|x26[45]|h[ ._]?26[45]|hevc|avc|xvid|divx|aac\d*|ac3|dts|ddp?\d|atmos|10bit|proper|repack|extended|unrated|imax|rus|eng|multi|amzn|nf|hmax|itunes)(?![a-z0-9])"""),
    )
    private val leadingGroup = Regex("""^\s*\[[^\]]*]\s*""")
    private val dottedWords = Regex("""\p{L}[._]\p{L}""")
    private val secondTitle = Regex("""\[(?![^\]]*(?:19|20)\d\d)[^\]]*]""")
    private val separators = Regex("""[._]""")
    private val brackets = Regex("""[\[\](){}]""")
    private val spaces = Regex("""\s+""")
    private val leadingNumber = Regex("""^\s*\d{1,3}\b""")
    private val year = Regex("""(?<![0-9])(19[2-9]\d|20[0-4]\d)(?![0-9])""")
    private val seriesMark = Regex("""(?iu)[Ss]\d{1,2}[ ._-]?[Ee]\d{1,3}|(?<!\d)\d{1,2}x\d{2,3}(?!\d)|(?<![a-zа-я0-9])(?:s\d{1,2}|season|сезон|серия|episode)(?![a-zа-я])""")

    /** Names that say where something is, not what it is. */
    private val generic = setOf(
        "video", "videos", "movie", "movies", "film", "films", "tv", "tv shows", "shows", "series", "serials",
        "downloads", "download", "torrents", "media", "new", "new folder", "extras", "featurettes", "bonus", "specials",
        "subs", "subtitles", "sample", "public", "share", "shared", "users", "home", "data", "storage", "usb", "nas", "documents",
        "desktop", "dcim", "camera", "internal storage", "torrent", "temp", "tmp", "other", "misc", "old", "archive", "backup", "видео", "фильмы", "кино", "сериалы", "мультфильмы", "мультики", "загрузки", "новая папка",
    )

    /**
     * The title in one file or folder name, or null when it holds none ("Season 2", "Серия 04",
     * "1080p", "Movies"). The year is taken only when a title comes before it ("1917 (2019)").
     */
    fun guess(name: String, isFile: Boolean = false): NameGuess? {
        var s = if (isFile) name.substringBeforeLast('.') else name
        val series = seriesMark.containsMatchIn(s)
        // Leading "[Group]" and "01. " (track numbers).
        s = s.replace(leadingGroup, "")
        // Everything from the first marker of the release's details on.
        val end = cut.mapNotNull { it.find(s)?.range?.first }.minOrNull() ?: s.length
        val dotted = dottedWords.containsMatchIn(s.substring(0, end))
        val tagged = end < s.length
        s = s.substring(0, end)
        // A second title in brackets after the first ("Bruce Almighty [Брюс всемогущий]"): TMDB
        // can't be asked for both at once. A bracketed year stays.
        if (s.substringBefore('[').any(Char::isLetterOrDigit)) s = s.replace(secondTitle, " ")
        // The year: the last one that has a title before it ("2001 A Space Odyssey 1968": 1968).
        var found: Int? = null
        year.findAll(s).toList().lastOrNull { m -> s.substring(0, m.range.first).any(Char::isLetterOrDigit) }?.let { m ->
            found = m.value.toInt()
            s = s.substring(0, m.range.first)
        }
        s = s.replace(separators, " ")
            .replace(brackets, " ")
            .replace(spaces, " ")
            .trim(' ', '-', '–', ',', '+')
        if (s.isEmpty() || (s.none(Char::isLetter) && found == null)) return null
        if (s.lowercase() in generic) return null
        // A drive letter ("D"), a share's one-letter name.
        if (s.length < 2) return null
        return NameGuess(s, found, series, isRelease = isFile || series || tagged || dotted || found != null)
    }

    /** Whether a folder's listing is a film's or a show's: videos in it, or season folders. */
    fun holdsMedia(entries: List<FileEntry>): Boolean =
        entries.any { !it.isFolder } || entries.any { it.isFolder && seriesMark.containsMatchIn(it.name) }

    /**
     * The title for something at [path] ("Show/Season 1/Show.S01E02.mkv"; the last part is the
     * item itself): its own name, or the nearest folder's that has one. A file named after its
     * episode only ("Серия 04", "05. Pilot" in a season folder) takes its show from the folders.
     */
    fun guessPath(path: String, isFile: Boolean): NameGuess? {
        val parts = path.split('/').filter { it.isNotEmpty() }
        if (parts.isEmpty()) return null
        val own = parts.last()
        val episodeOnly = isFile && Release.episodeNumber(path) != null && leadingNumber.containsMatchIn(own)
        if (!episodeOnly) guess(own, isFile)?.let { return it }
        val series = isFile && Release.episodeNumber(path) != null
        for (folder in parts.dropLast(1).reversed()) {
            // A folder a video is in holds media, whatever its name looks like.
            guess(folder)?.let { return it.copy(isSeries = it.isSeries || series, isRelease = true) }
        }
        return null
    }

    /** The best of TMDB's answers for [guess]: the kind and year it names, else the most popular; null when none is close. */
    fun pick(guess: NameGuess, results: List<TmdbTitle>): TmdbTitle? {
        fun norm(s: String?) = s.orEmpty().lowercase().replace('ё', 'е').filter(Char::isLetterOrDigit)
        val q = norm(guess.title)
        // TMDB answers nearly anything with something: keep only titles that are the name, or
        // nearly ("Dune" for "Dune Part Two" isn't; "Dune: Part Two" is).
        fun close(name: String?): Boolean {
            val n = norm(name)
            if (n.isEmpty() || q.isEmpty()) return false
            if (n == q) return true
            val (short, long) = if (n.length < q.length) n to q else q to n
            return long.startsWith(short) && short.length >= 0.75 * long.length
        }
        return results.withIndex().filter { (_, t) -> close(t.title) || close(t.originalTitle) }.minByOrNull { (i, t) ->
            var score = i
            if (guess.year != null) score += if (t.year == guess.year) -20 else if (t.year != null && kotlin.math.abs(t.year - guess.year) <= 1) -10 else 10
            if (guess.isSeries && !t.isSeries) score += 15
            if (norm(t.title) == q || norm(t.originalTitle) == q) score -= 5
            score
        }?.value
    }
}
