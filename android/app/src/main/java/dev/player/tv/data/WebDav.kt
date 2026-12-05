package dev.player.tv.data

import org.w3c.dom.Element
import java.net.URI
import java.net.URL
import java.net.URLDecoder
import javax.xml.parsers.DocumentBuilderFactory

/**
 * A folder in the viewer's own cloud storage, over WebDAV (Nextcloud, ownCloud, Yandex Disk,
 * Koofr, a NAS…): sync without running a server. [folderUrl] is the folder's full address and
 * ends with "/".
 */
data class WebDavConfig(val folderUrl: String, val user: String, val password: String) {
    companion object {
        /**
         * The folder's address as typed, made whole: https:// when no scheme is given, spaces and
         * other letters encoded, and a closing "/". Null when it isn't an address.
         */
        fun normalizedUrl(input: String): String? {
            val trimmed = input.trim()
            if (trimmed.isEmpty()) return null
            val withScheme = if ("://" in trimmed) trimmed else "https://$trimmed"
            return runCatching {
                val u = URL(withScheme)
                if (u.protocol !in setOf("http", "https") || u.host.isNullOrEmpty()) return null
                // Decode first, so an address that was already encoded isn't encoded twice.
                val path = URLDecoder.decode(u.path.replace("+", "%2B"), "UTF-8").ifEmpty { "/" }
                val encoded = URI(u.protocol, null, u.host, u.port, path, null, null).toASCIIString()
                if (encoded.endsWith("/")) encoded else "$encoded/"
            }.getOrNull()
        }
    }
}

/** The four WebDAV requests sync needs. */
class WebDavFolder(val config: WebDavConfig) : SyncFolder {

    private val auth: Map<String, String>
        get() = if (config.user.isEmpty() && config.password.isEmpty()) emptyMap()
        else mapOf("Authorization" to "Basic " + java.util.Base64.getEncoder().encodeToString("${config.user}:${config.password}".toByteArray()))

    /** The files in the folder (not the folder itself, nor folders in it). Creates the folder when it isn't there. */
    override suspend fun list(): List<SyncFolder.Entry> {
        val r = send(config.folderUrl, "PROPFIND", PROPFIND_BODY, mapOf("Depth" to "1", "Content-Type" to "application/xml; charset=utf-8"))
        if (r.code == 404) {
            create()
            return emptyList()
        }
        check(r, "read the folder")
        return parseListing(String(r.body, Charsets.UTF_8), config.folderUrl)
    }

    /** A file's text, or null when there's no such file. */
    override suspend fun get(name: String): String? {
        val r = send(config.folderUrl + encode(name), "GET")
        if (r.code == 404) return null
        check(r, "read $name")
        return String(r.body, Charsets.UTF_8)
    }

    override suspend fun put(name: String, text: String) {
        var r = send(config.folderUrl + encode(name), "PUT", text.toByteArray(), mapOf("Content-Type" to "application/json"))
        if (r.code == 404 || r.code == 409) {
            // The folder was removed meanwhile (or never made): make it, and try once more.
            create()
            r = send(config.folderUrl + encode(name), "PUT", text.toByteArray(), mapOf("Content-Type" to "application/json"))
        }
        check(r, "save $name")
    }

    private suspend fun create() {
        val r = send(config.folderUrl, "MKCOL")
        // 405: it's there already.
        if (r.code == 405) return
        if (r.code == 409) throw SyncException("The folder's parent folder doesn't exist on the server.")
        check(r, "create the folder")
    }

    private fun check(r: Fetch.Response, doing: String) {
        when {
            r.code in 200..299 -> return
            r.code == 401 -> throw SyncException("The folder's server rejected the user name or password.")
            r.code == 403 -> throw SyncException("The folder's server doesn't allow this account to $doing.")
            else -> throw SyncException("Couldn't $doing: the server returned HTTP ${r.code}.")
        }
    }

    private suspend fun send(url: String, method: String, body: ByteArray? = null, headers: Map<String, String> = emptyMap()) =
        Fetch.call(url, method, auth + headers, body)

    companion object {
        private val PROPFIND_BODY = """<?xml version="1.0" encoding="utf-8"?><d:propfind xmlns:d="DAV:"><d:prop><d:getetag/><d:getlastmodified/><d:getcontentlength/><d:resourcetype/></d:prop></d:propfind>"""
            .toByteArray()

        private fun encode(name: String) = URI(null, null, name, null).rawPath

        /** A PROPFIND answer's files: names decoded, the folder itself and folders in it left out. */
        fun parseListing(xml: String, folderUrl: String): List<SyncFolder.Entry> {
            val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            runCatching { factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            val doc = factory.newDocumentBuilder().parse(xml.byteInputStream())
            val folderPath = URI(folderUrl).rawPath.trimEnd('/')
            val responses = doc.getElementsByTagNameNS("DAV:", "response")
            return (0 until responses.length).mapNotNull { i ->
                val response = responses.item(i) as Element
                val href = response.text("href") ?: return@mapNotNull null
                // An href is a path or a whole address; either way its last part is the name.
                val path = runCatching { URI(href).rawPath }.getOrNull() ?: href
                if (path.trimEnd('/') == folderPath || path.endsWith("/")) return@mapNotNull null
                if (response.getElementsByTagNameNS("DAV:", "collection").length > 0) return@mapNotNull null
                val name = URLDecoder.decode(path.substringAfterLast('/').replace("+", "%2B"), "UTF-8")
                // Some servers have no ETag: the time and size stand in for it.
                val tag = response.text("getetag")
                    ?: listOfNotNull(response.text("getlastmodified"), response.text("getcontentlength")).joinToString("/")
                SyncFolder.Entry(name, tag)
            }
        }

        private fun Element.text(name: String): String? {
            val nodes = getElementsByTagNameNS("DAV:", name)
            return (0 until nodes.length).firstNotNullOfOrNull { nodes.item(it).textContent?.trim()?.takeIf(String::isNotEmpty) }
        }
    }
}

/** Sync through a WebDAV folder: see [FolderSyncTransport]. */
class WebDavTransport(config: WebDavConfig, deviceID: String, deviceName: String) :
    FolderSyncTransport(WebDavFolder(config), "webdav:${config.folderUrl}", deviceID, deviceName)
