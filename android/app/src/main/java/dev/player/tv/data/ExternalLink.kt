package dev.player.tv.data

import java.net.URI
import java.net.URLDecoder

/**
 * A TorrServer stream link, as other apps (Lampa) hand it over when they open this player:
 * `http://server:8090/stream/<file name>?link=<hash or magnet>&index=<file>&play`.
 */
data class TorrServerLink(
    /** Scheme, host and port (and any path before /stream) of the server it points at. */
    val base: String,
    val hash: String,
    val fileIndex: Int,
    val fileName: String,
) {
    /** Whether it points at the server at [baseUrl] (same host and port). */
    fun isOn(baseUrl: String): Boolean {
        val a = runCatching { URI(base) }.getOrNull() ?: return false
        val b = runCatching { URI(baseUrl) }.getOrNull() ?: return false
        return a.host.equals(b.host, ignoreCase = true) && a.portOrDefault() == b.portOrDefault()
    }

    companion object {
        /** The link's torrent and file, or null if [url] isn't a TorrServer stream of a known torrent. */
        fun parse(url: String): TorrServerLink? {
            val uri = runCatching { URI(url) }.getOrNull() ?: return null
            if (uri.scheme == null || uri.rawAuthority == null) return null
            val path = uri.rawPath ?: return null
            val at = path.indexOf("/stream")
            if (at < 0) return null
            val params = (uri.rawQuery ?: return null).split('&').associate { part ->
                val eq = part.indexOf('=')
                if (eq < 0) decode(part) to "" else decode(part.substring(0, eq)) to decode(part.substring(eq + 1))
            }
            val hash = params["link"]?.let(::hashOf) ?: return null
            val index = params["index"]?.toIntOrNull() ?: 1
            val name = path.substring(at + "/stream".length).trim('/').let {
                runCatching { URLDecoder.decode(it.replace("+", "%2B"), "UTF-8") }.getOrDefault(it)
            }
            return TorrServerLink("${uri.scheme}://${uri.rawAuthority}${path.substring(0, at)}", hash.lowercase(), index, name)
        }

        private val hex40 = Regex("^[0-9a-fA-F]{40}$")
        private val btih = Regex("urn:btih:([0-9a-fA-F]{40})", RegexOption.IGNORE_CASE)

        /** A plain info hash, or the one inside a magnet link. */
        private fun hashOf(link: String): String? =
            if (hex40.matches(link)) link else btih.find(link)?.groupValues?.get(1)

        private fun decode(s: String) = runCatching { URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)

        private fun URI.portOrDefault() = if (port != -1) port else if (scheme.equals("https", true)) 443 else 80
    }
}
