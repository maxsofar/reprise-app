package dev.player.tv

import dev.player.tv.data.TorrServerLink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExternalLinkTest {
    private val hash = "0123456789ABCDEF0123456789abcdef01234567"

    @Test fun parsesLampaStreamLink() {
        val link = TorrServerLink.parse(
            "http://192.168.3.230:8090/stream/Gravity%20Falls%20S01E08.mkv?link=$hash&index=9&play"
        )!!
        assertEquals("http://192.168.3.230:8090", link.base)
        assertEquals(hash.lowercase(), link.hash)
        assertEquals(9, link.fileIndex)
        assertEquals("Gravity Falls S01E08.mkv", link.fileName)
    }

    @Test fun takesTheHashOutOfAMagnet() {
        val magnet = "magnet%3A%3Fxt%3Durn%3Abtih%3A$hash%26dn%3Dx"
        val link = TorrServerLink.parse("http://ts:8090/stream/a.mkv?link=$magnet&index=2&play")!!
        assertEquals(hash.lowercase(), link.hash)
        assertEquals(2, link.fileIndex)
    }

    @Test fun defaultsToTheFirstFile() {
        assertEquals(1, TorrServerLink.parse("http://ts:8090/stream?link=$hash&play")!!.fileIndex)
    }

    @Test fun ignoresOtherLinks() {
        assertNull(TorrServerLink.parse("http://example.com/video.mp4"))
        assertNull(TorrServerLink.parse("http://ts:8090/stream/a.mkv?link=notahash&index=1"))
        assertNull(TorrServerLink.parse("not a url"))
    }

    @Test fun matchesServerByHostAndPort() {
        val link = TorrServerLink.parse("http://192.168.3.230:8090/stream/a.mkv?link=$hash&index=1")!!
        assertTrue(link.isOn("http://192.168.3.230:8090"))
        assertFalse(link.isOn("http://192.168.3.231:8090"))
        assertFalse(link.isOn("http://192.168.3.230:8091"))
    }
}
