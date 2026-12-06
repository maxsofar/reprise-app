package dev.player.tv

import dev.player.tv.data.MediaSource
import dev.player.tv.data.PlaybackProgress
import dev.player.tv.data.Torrent
import dev.player.tv.data.formatTime
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelsTest {
    /** A record exactly as the Mac app stores it on the sync server. */
    private val macRecord = """
        {"collectionTitle":"The White Lotus S01","deleted":false,
         "deviceID":"62A19799-5361-45FD-8841-FE47456A8D45","deviceName":"Mac",
         "duration":3941.023,"key":"torrent:d8ef0a5a533a3e36901a9041281050ae7272216e:6",
         "position":1200.5,
         "source":{"torrent":{"fileIndex":6,"hash":"d8ef0a5a533a3e36901a9041281050ae7272216e"}},
         "title":"S01E06.mkv","updatedAt":1796337948382.4001}
    """.trimIndent()

    @Test fun readsAppleRecord() {
        val p = PlaybackProgress.fromJson(JSONObject(macRecord))
        assertNotNull(p)
        p!!
        assertEquals(MediaSource.TorrentItem("d8ef0a5a533a3e36901a9041281050ae7272216e", 6), p.source)
        assertEquals("torrent:d8ef0a5a533a3e36901a9041281050ae7272216e:6", p.key)
        assertEquals(1796337948382L, p.updatedAt)
        assertTrue(p.isResumable)
    }

    @Test fun roundTripsUrlSource() {
        val p = PlaybackProgress(MediaSource.Url("http://x/a.mkv"), "a.mkv", null, 40.0, 100.0, 5, "id", "TV")
        val json = p.toJson()
        assertEquals("http://x/a.mkv", json.getJSONObject("source").getJSONObject("url").getString("_0"))
        assertEquals("url:http://x/a.mkv", json.getString("key"))
        assertEquals(p, PlaybackProgress.fromJson(JSONObject(json.toString())))
    }

    @Test fun resumeRules() {
        fun at(pos: Double) = PlaybackProgress(MediaSource.Url("u"), "t", null, pos, 1000.0, 0, "d", "n")
        assertFalse(at(20.0).isResumable)
        assertTrue(at(500.0).isResumable)
        assertFalse(at(960.0).isResumable) // credits count as finished
        assertEquals(495.0, at(500.0).resumePosition, 0.0)
    }

    @Test fun newestWins() {
        val a = PlaybackProgress(MediaSource.Url("u"), "t", null, 10.0, 100.0, 1000, "d", "n")
        val b = a.copy(position = 50.0, updatedAt = 2000)
        assertEquals(b, PlaybackProgress.newest(a, b))
        assertEquals(b, PlaybackProgress.newest(b, a))
    }

    @Test fun torrentFilesFromStoredData() {
        val json = JSONObject()
            .put("hash", "ABC")
            .put("title", "")
            .put("name", "Show")
            .put("data", """{"TorrServer":{"Files":[{"id":1,"path":"Show/E01.mkv","length":5},{"id":2,"path":"Show/info.nfo","length":1}]}}""")
        val t = Torrent.fromJson(json)
        assertEquals("abc", t.hash)
        assertEquals("Show", t.title)
        assertEquals(listOf("E01.mkv"), t.videoFiles.map { it.name })
    }

    @Test fun naturalSort() {
        val sorted = listOf("E10.mkv", "E2.mkv", "E1.mkv").sortedWith { a, b -> naturalCompare(a, b) }
        assertEquals(listOf("E1.mkv", "E2.mkv", "E10.mkv"), sorted)
    }

    @Test fun times() {
        assertEquals("2:03", formatTime(123.0))
        assertEquals("1:02:03", formatTime(3723.0))
    }
}
