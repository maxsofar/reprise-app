package dev.player.tv

import dev.player.tv.data.MediaSource
import dev.player.tv.data.NextEpisode
import dev.player.tv.data.PlaybackProgress
import dev.player.tv.data.TorrentFile
import dev.player.tv.data.UpNext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpNextTest {
    private fun ep(hash: String, index: Int, minutes: Long, position: Double, next: Int? = null, deleted: Boolean = false) =
        PlaybackProgress(
            source = MediaSource.TorrentItem(hash, index), title = "Show.S01E0$index.mkv",
            position = position, duration = 3000.0, updatedAt = 1_800_000_000_000 + minutes * 60_000,
            deviceID = "tv", deviceName = "TV", deleted = deleted,
            next = next?.let { NextEpisode(it, "Show.S01E0$it.mkv") },
        )

    @Test fun nextEpisodeFollowsLibraryOrder() {
        val files = listOf(
            TorrentFile(3, "Show/Show.S01E10.mkv", 1),
            TorrentFile(1, "Show/Show.S01E02.mkv", 1),
            TorrentFile(4, "Show/Show.S01E02.srt", 1),
            TorrentFile(2, "Show/Show.S01E09.mkv", 1),
        )
        assertEquals(NextEpisode(2, "Show.S01E09.mkv"), NextEpisode.after(files[1], files))
        assertEquals(3, NextEpisode.after(files[3], files)?.fileIndex)
        assertNull(NextEpisode.after(files[0], files))
        val film = TorrentFile(0, "RoboCop.1987.mkv", 1)
        assertNull(NextEpisode.after(film, listOf(film, files[1])))
    }

    @Test fun nextEpisodeWithTheSeasonInTheFolder() {
        val root = "Ханна Монтана/Ханна Монтана 1-4 сезоны"
        val files = listOf(
            TorrentFile(1, "Ханна Монтана/MTV Special HANNAH MONTANA.avi", 1),
            TorrentFile(26, "$root/Hannah Montana season 1/Hannah.Montana.1x26.Rus.Eng.HR.DVDrip.avi", 1),
            TorrentFile(27, "$root/Hannah Montana season 2/Серия 01.avi", 1),
            TorrentFile(30, "$root/Hannah Montana season 2/Серия 04.avi", 1),
            TorrentFile(31, "$root/Hannah Montana season 2/Серия 05.avi", 1),
            TorrentFile(56, "$root/Hannah Montana season 2/Серия 30.avi", 1),
            TorrentFile(57, "$root/Hannah Montana season 3/s3e01.avi", 1),
        )
        fun after(id: Int) = NextEpisode.after(files.first { it.id == id }, files)?.fileIndex
        assertEquals(31, after(30))
        // Across seasons, though the names don't sort that way.
        assertEquals(27, after(26))
        assertEquals(57, after(56))
        // The special isn't an episode.
        assertNull(after(1))
    }

    @Test fun oneCardPerShowNewestFirst() {
        val items = UpNext.items(listOf(ep("a", 1, 0, 1000.0), ep("a", 2, 10, 1500.0), ep("b", 1, 5, 600.0)))
        assertEquals(listOf("torrent:a:2", "torrent:b:1"), items.map { it.record.key })
        assertEquals(2, items[0].keys.size)
    }

    @Test fun finishedEpisodeOffersTheNext() {
        val item = UpNext.items(listOf(ep("a", 1, 0, 2990.0, next = 2))).single()
        assertTrue(item.isNextEpisode)
        assertEquals(MediaSource.TorrentItem("a", 2), item.source)
        assertEquals("Show.S01E02.mkv", item.fileName)
        assertEquals(0.0, item.fraction, 0.0)
    }

    @Test fun finishedShowsAndGlancesAreLeftOut() {
        assertTrue(UpNext.items(listOf(ep("a", 6, 0, 2990.0))).isEmpty())
        assertEquals(listOf("torrent:a:1"), UpNext.items(listOf(ep("a", 1, 0, 1200.0), ep("a", 2, 5, 8.0))).map { it.record.key })
        assertTrue(UpNext.items(listOf(ep("b", 1, 0, 1200.0, deleted = true))).isEmpty())
    }

    @Test fun nextEpisodeSurvivesJson() {
        val r = ep("a", 1, 0, 2990.0, next = 2)
        assertEquals(r.next, PlaybackProgress.fromJson(JSONObject(r.toJson().toString()))?.next)
    }
}
