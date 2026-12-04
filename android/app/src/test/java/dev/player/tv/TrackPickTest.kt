package dev.player.tv

import dev.player.tv.data.MediaSource
import dev.player.tv.data.PlaybackProgress
import dev.player.tv.data.TrackPick
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TrackPickTest {
    private val tracks = listOf<Pair<String?, String?>>("Кравец" to "ru", "LostFilm" to "ru", null to "en", "Original" to "en")

    @Test fun sameNameWins() {
        assertEquals(1, TrackPick.of("lostfilm ", "ru").bestMatch(tracks))
        assertEquals(1, TrackPick.of("LostFilm", "uk").bestMatch(tracks))
    }

    @Test fun fallsBackToLanguage() {
        assertEquals(0, TrackPick.of("HDRezka", "ru").bestMatch(tracks))
        assertEquals(2, TrackPick.of(null, "en").bestMatch(tracks))
        assertNull(TrackPick.of("HDRezka", "fr").bestMatch(tracks))
        assertNull(TrackPick.SUBTITLES_OFF.bestMatch(tracks))
    }

    @Test fun rememberedPerShow() {
        fun rec(hash: String, i: Int, minutes: Long, audio: TrackPick?, subs: TrackPick? = null) = PlaybackProgress(
            source = MediaSource.TorrentItem(hash, i), title = "e$i", position = 100.0, duration = 3000.0,
            updatedAt = minutes * 60_000, deviceID = "d", deviceName = "d", audio = audio, subtitles = subs,
        )
        val records = listOf(
            rec("a", 1, 0, TrackPick.of("Кравец", "ru"), TrackPick.SUBTITLES_OFF),
            rec("a", 2, 10, TrackPick.of("LostFilm", "ru")),
            rec("a", 3, 20, null),
            rec("b", 1, 30, TrackPick.of("Other", "en")),
        )
        val (audio, subs) = TrackPick.remembered(MediaSource.TorrentItem("A", 4), records)
        assertEquals("LostFilm", audio?.title)
        assertEquals(TrackPick.SUBTITLES_OFF, subs)
    }

    @Test fun picksSurviveJson() {
        val r = PlaybackProgress(
            source = MediaSource.TorrentItem("a", 1), title = "e1", position = 1.0, duration = 2.0,
            deviceID = "d", deviceName = "d", audio = TrackPick.of("LostFilm", "ru"), subtitles = TrackPick.SUBTITLES_OFF,
        )
        val back = PlaybackProgress.fromJson(JSONObject(r.toJson().toString()))
        assertEquals(r.audio, back?.audio)
        assertEquals(r.subtitles, back?.subtitles)
    }
}
