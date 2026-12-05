package dev.player.tv

import dev.player.tv.data.MediaSource
import dev.player.tv.data.Openable
import dev.player.tv.data.PlaybackProgress
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenableTest {
    private fun rec(source: MediaSource, device: String = "TV") =
        PlaybackProgress(source = source, title = "x", position = 60.0, duration = 600.0, deviceID = device, deviceName = device)

    private fun ok(r: PlaybackProgress) = Openable.check(r, thisDevice = "TV", smbHosts = setOf("192.168.3.2"))

    @Test fun streamsAndTorrents() {
        assertTrue(ok(rec(MediaSource.TorrentItem("ab", 0), "MAC")))
        assertTrue(ok(rec(MediaSource.Url("http://server/stream/a.mkv"), "MAC")))
    }

    @Test fun otherDevicesFilesAreHidden() {
        assertFalse(ok(rec(MediaSource.Url("file:///Users/me/Movies/a.mkv"), "MAC")))
        assertFalse(ok(rec(MediaSource.Url("content://media/external/video/media/5"), "OTHER-TV")))
        assertTrue(ok(rec(MediaSource.Url("content://media/external/video/media/5"), "TV")))
    }

    @Test fun sharesOnlyOnComputersAddedHere() {
        assertTrue(ok(rec(MediaSource.Url("smb://192.168.3.2/D/Show/e1.mkv"))))
        assertFalse(ok(rec(MediaSource.Url("smb://nas/Movies/a.mkv"))))
    }
}
