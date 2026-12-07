package dev.player.tv

import dev.player.tv.data.FileArt
import dev.player.tv.data.FileEntry
import dev.player.tv.data.NameGuess
import dev.player.tv.data.TmdbTitle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FileArtTest {
    @Test fun releaseNames() {
        assertEquals(NameGuess("The White Lotus", null, true), FileArt.guess("The.White.Lotus.S02.1080p.WEB-DL.DDP5.1"))
        assertEquals(NameGuess("The Office", null, true), FileArt.guess("The.Office.US.S02E03.720p.mkv".replace(".US", ""), isFile = true))
        assertEquals(NameGuess("Dune", 2021, false), FileArt.guess("Dune (2021) 2160p HDR"))
        assertEquals(NameGuess("Dune Part Two", 2024, false), FileArt.guess("Dune.Part.Two.2024.1080p.BluRay.x264.mkv", isFile = true))
        assertEquals(NameGuess("1917", 2019, false), FileArt.guess("1917.2019.BDRip"))
        assertEquals(NameGuess("Bruce Almighty", 2003, false), FileArt.guess("Bruce Almighty [Брюс всемогущий] (2003) 1920x1080 BDRip RusEngSubsChpt.mkv", isFile = true))
        assertEquals(NameGuess("Dune", 2021, false), FileArt.guess("Dune [2021] 2160p"))
        assertEquals(NameGuess("Белый лотос", null, true), FileArt.guess("Белый лотос. Сезон 2"))
        assertEquals(NameGuess("Fargo", null, false, isRelease = false), FileArt.guess("[Group] Fargo"))
        assertEquals(false, FileArt.guess("Music")?.isRelease)
        assertEquals(true, FileArt.guess("Breaking.Bad")?.isRelease)
    }

    @Test fun namesWithNoTitle() {
        assertNull(FileArt.guess("Season 2"))
        assertNull(FileArt.guess("Сезон 1"))
        assertNull(FileArt.guess("Серия 04.avi", isFile = true))
        assertNull(FileArt.guess("Movies"))
        assertNull(FileArt.guess("Сериалы"))
        assertNull(FileArt.guess("D"))
        assertNull(FileArt.guess("1080p"))
        assertNull(FileArt.guess("04", isFile = false))
    }

    @Test fun titlesFromFolders() {
        assertEquals("The White Lotus", FileArt.guessPath("TV/The White Lotus/Season 2/Серия 04.avi", isFile = true)?.title)
        assertEquals(true, FileArt.guessPath("TV/The White Lotus/Season 2/Серия 04.avi", isFile = true)?.isSeries)
        assertEquals("Fargo", FileArt.guessPath("Fargo/Season 1/05. The Six Ungraspables.mkv", isFile = true)?.title)
        assertEquals("Lost", FileArt.guessPath("Shows/Lost.S01.720p/Lost.S01E01.mkv", isFile = true)?.title)
        assertEquals("Lost", FileArt.guessPath("Shows/Lost/Season 3", isFile = false)?.title)
        assertNull(FileArt.guessPath("D/Movies", isFile = false))
        // A video's folder holds media, plain name or not.
        assertEquals(true, FileArt.guessPath("D/Breaking Bad/Серия 04.avi", isFile = true)?.isRelease)
    }

    @Test fun foldersThatHoldMedia() {
        assertEquals(true, FileArt.holdsMedia(listOf(FileEntry("a.mkv", "x/a.mkv", false))))
        assertEquals(true, FileArt.holdsMedia(listOf(FileEntry("Season 1", "x/Season 1", true))))
        assertEquals(false, FileArt.holdsMedia(listOf(FileEntry("Albums", "x/Albums", true))))
    }

    private fun title(id: Int, name: String, series: Boolean, year: Int?, original: String? = null) =
        TmdbTitle(id, name, series, year, null, "b", "p", original)

    @Test fun picksTheCloseOne() {
        val results = listOf(title(1, "Дюна", false, 1984, "Dune"), title(2, "Дюна", false, 2021, "Dune"), title(3, "Дюна", true, 2000, "Dune"))
        assertEquals(2, FileArt.pick(NameGuess("Dune", 2021, false), results)?.id)
        assertEquals(1, FileArt.pick(NameGuess("Dune", null, false), results)?.id)
        assertEquals(3, FileArt.pick(NameGuess("Dune", null, true), results)?.id)
        // TMDB's loose matches aren't taken.
        assertNull(FileArt.pick(NameGuess("Holiday Photos", null, false), listOf(title(4, "The Holiday", false, 2006))))
        assertEquals(5, FileArt.pick(NameGuess("Dune Part Two", 2024, false), listOf(title(5, "Дюна: Часть вторая", false, 2024, "Dune: Part Two")))?.id)
    }
}
