package dev.player.tv.data

import android.net.Uri
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

data class TorrServerConfig(val baseUrl: String, val username: String? = null, val password: String? = null) {
    /** For TorrServer running with basic auth (`--httpauth`). */
    val authorizationHeader: String?
        get() {
            if (username.isNullOrEmpty()) return null
            val token = Base64.encodeToString("$username:${password.orEmpty()}".toByteArray(), Base64.NO_WRAP)
            return "Basic $token"
        }

    companion object {
        /** Accepts "192.168.1.10", "192.168.1.10:8090", "http://nas.local:8090", etc. */
        fun normalizedUrl(input: String, defaultPort: Int = 8090): String? {
            var text = input.trim()
            if (text.isEmpty()) return null
            val hadPort = text.substringAfter("://").contains(':')
            if (!text.contains("://")) text = "http://$text"
            val uri = Uri.parse(text)
            val host = uri.host
            if (host.isNullOrEmpty()) return null
            val scheme = uri.scheme ?: "http"
            val port = when {
                uri.port != -1 -> uri.port
                scheme == "http" && !hadPort -> defaultPort
                else -> -1
            }
            val path = (uri.path ?: "").trimEnd('/')
            return "$scheme://$host${if (port != -1) ":$port" else ""}$path"
        }
    }
}

class TorrServerException(message: String) : IOException(message)

/** Thin client for the TorrServer (MatriX) HTTP API. Torrenting happens on the server. */
class TorrServerClient(val config: TorrServerConfig) {
    private val headers: Map<String, String>
        get() = config.authorizationHeader?.let { mapOf("Authorization" to it) } ?: emptyMap()

    /** Headers the player must send with stream requests. */
    val streamHeaders: Map<String, String> get() = headers

    /** `GET /echo` returns the server version; used as a connection test. */
    suspend fun echo(): String = send("${config.baseUrl}/echo").trim()

    suspend fun list(): List<Torrent> {
        val text = torrents(JSONObject().put("action", "list")).trim()
        if (text.isEmpty() || text == "null") return emptyList()
        return JSONArray(text).objects().map(Torrent::fromJson)
    }

    /** Status only; doesn't wake a torrent that is just stored in the DB. */
    suspend fun get(hash: String): Torrent =
        Torrent.fromJson(JSONObject(torrents(JSONObject().put("action", "get").put("hash", hash))))

    /** `GET /stream?link=<hash>&stat` loads the torrent on the server and returns `file_stats`. */
    suspend fun activate(hash: String): Torrent =
        Torrent.fromJson(JSONObject(send("${config.baseUrl}/stream?link=$hash&stat", timeoutMs = 90_000)))

    suspend fun remove(hash: String) {
        torrents(JSONObject().put("action", "rem").put("hash", hash))
    }

    /** Playable URL. The file name goes in the path so players can tell the container; TorrServer ignores it. */
    fun streamUrl(hash: String, fileIndex: Int, fileName: String): String =
        "${config.baseUrl}/stream/${Uri.encode(fileName)}?link=$hash&index=$fileIndex&play"

    private suspend fun torrents(body: JSONObject) =
        send("${config.baseUrl}/torrents", method = "POST", body = body.toString(), timeoutMs = 60_000)

    private suspend fun send(url: String, method: String = "GET", body: String? = null, timeoutMs: Int = 15_000): String =
        try {
            Http.send(url, method, body, headers, timeoutMs)
        } catch (e: HttpException) {
            throw TorrServerException(
                if (e.code == 401) "TorrServer rejected the credentials (HTTP 401)."
                else "TorrServer returned HTTP ${e.code}${if (e.body.isEmpty()) "" else ": ${e.body}"}"
            )
        }
}
