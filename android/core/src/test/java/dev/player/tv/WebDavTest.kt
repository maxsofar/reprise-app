package dev.player.tv

import dev.player.tv.data.WebDavConfig
import dev.player.tv.data.WebDavFolder
import dev.player.tv.data.SyncFolder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WebDavTest {
    @Test
    fun makesFolderAddressesWhole() {
        assertEquals("https://dav.example.com/Player/", WebDavConfig.normalizedUrl("dav.example.com/Player"))
        assertEquals("https://webdav.yandex.ru/", WebDavConfig.normalizedUrl(" https://webdav.yandex.ru "))
        assertEquals("http://nas.local:5005/My%20Player/", WebDavConfig.normalizedUrl("http://nas.local:5005/My Player"))
        // Already encoded: not encoded twice.
        assertEquals("http://nas.local:5005/My%20Player/", WebDavConfig.normalizedUrl("http://nas.local:5005/My%20Player/"))
        assertNull(WebDavConfig.normalizedUrl(""))
        assertNull(WebDavConfig.normalizedUrl("ftp://x/y"))
    }

    @Test
    fun listsFilesNotFolders() {
        // Nextcloud-style: paths for hrefs, a prefix other than "d:", one file without an ETag.
        val xml = """<?xml version="1.0"?>
            <D:multistatus xmlns:D="DAV:">
              <D:response><D:href>/remote.php/dav/files/me/My%20Player/</D:href>
                <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype><D:getetag>"f"</D:getetag></D:prop></D:propstat></D:response>
              <D:response><D:href>/remote.php/dav/files/me/My%20Player/progress-AB.json</D:href>
                <D:propstat><D:prop><D:resourcetype/><D:getetag>"1"</D:getetag></D:prop></D:propstat></D:response>
              <D:response><D:href>https://cloud.example.com/remote.php/dav/files/me/My%20Player/progress-CD.json</D:href>
                <D:propstat><D:prop><D:resourcetype/><D:getlastmodified>Sun, 06 Dec 2026 10:00:00 GMT</D:getlastmodified><D:getcontentlength>42</D:getcontentlength></D:prop></D:propstat></D:response>
              <D:response><D:href>/remote.php/dav/files/me/My%20Player/old/</D:href>
                <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat></D:response>
            </D:multistatus>"""
        val entries = WebDavFolder.parseListing(xml, "https://cloud.example.com/remote.php/dav/files/me/My%20Player/")
        assertEquals(
            listOf(
                SyncFolder.Entry("progress-AB.json", "\"1\""),
                SyncFolder.Entry("progress-CD.json", "Sun, 06 Dec 2026 10:00:00 GMT/42"),
            ),
            entries,
        )
    }
}
