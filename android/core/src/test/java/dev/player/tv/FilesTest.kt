package dev.player.tv

import dev.player.tv.data.FileEntry
import dev.player.tv.data.SmbAddress
import dev.player.tv.data.SmbServer
import dev.player.tv.data.VideoFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FilesTest {
    @Test fun smbAddressesRoundTrip() {
        val a = SmbAddress("nas.local", "Media Files", "Shows/Ханна Монтана/Season 2/Серия 04 #1+2.avi")
        assertEquals(a, SmbAddress.parse(a.url))
        assertTrue(a.url.startsWith("smb://nas.local/Media%20Files/Shows/"))
        assertEquals("Серия 04 #1+2.avi", a.name)
        assertNull(SmbAddress.parse("http://x/y"))
        assertNull(SmbAddress.parse("smb://onlyhost"))
    }

    @Test fun aServersSharesAreItsTopFolders() {
        val url = SmbServer("nas").url("D/Shows/a b.mkv")
        assertEquals("smb://nas/D/Shows/a%20b.mkv", url)
        assertEquals("D/Shows/a b.mkv", SmbAddress.parse(url)!!.browsePath)
    }

    @Test fun serversAreKept() {
        val list = listOf(SmbServer("192.168.3.20", "me", "pw"), SmbServer("nas"))
        assertEquals(list, SmbServer.listFromJson(SmbServer.listToJson(list)))
        assertEquals(emptyList<SmbServer>(), SmbServer.listFromJson(null))
    }

    @Test fun foldersInNaturalOrder() {
        fun f(n: String, folder: Boolean = false) = FileEntry(n, n, folder)
        val sorted = VideoFiles.sorted(listOf(f("Episode 10.mkv"), f("Season 2", true), f("Episode 2.mkv"), f("Extras", true)))
        assertEquals(listOf("Extras", "Season 2", "Episode 2.mkv", "Episode 10.mkv"), sorted.map { it.name })
        assertEquals("Episode 10.mkv", VideoFiles.after("Episode 2.mkv", sorted)?.name)
        assertNull(VideoFiles.after("Episode 10.mkv", sorted))
    }

    @Test fun videosOnly() {
        assertTrue(VideoFiles.isVideo("a.MKV"))
        assertFalse(VideoFiles.isVideo("a.srt"))
        assertEquals("Shows/A", VideoFiles.parent("Shows/A/Season 1"))
        assertEquals("", VideoFiles.parent("Shows"))
    }
}
