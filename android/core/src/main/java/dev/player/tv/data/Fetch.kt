package dev.player.tv.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.net.UnknownHostException
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * A plain GET that tries a host's IPv4 addresses before its IPv6 ones.
 *
 * Android's own HTTP client tries IPv6 first, each address for the whole connect timeout. On a
 * network that hands out IPv6 addresses but doesn't carry IPv6 traffic (as some TVs' do), TMDB's
 * eight IPv6 addresses kept a request waiting well over a minute before it tried IPv4.
 */
internal object Fetch {
    class Response(val code: Int, val body: ByteArray)

    /** Opens a socket to [host], IPv4 first, giving each address [timeoutMs] to answer. */
    fun connect(host: String, port: Int, timeoutMs: Int): Socket {
        val addresses = InetAddress.getAllByName(host).sortedBy { if (it is Inet4Address) 0 else 1 }
        var last: IOException? = null
        for (a in addresses) {
            val s = Socket()
            try {
                s.connect(InetSocketAddress(a, port), timeoutMs)
                return s
            } catch (e: IOException) {
                s.close()
                last = e
            }
        }
        throw last ?: UnknownHostException(host)
    }

    /** Fetches [url], following up to three redirects. [onSocket] gets the socket, to close it from elsewhere. */
    fun get(
        url: String,
        headers: Map<String, String> = emptyMap(),
        connectTimeoutMs: Int = 4_000,
        readTimeoutMs: Int = 15_000,
        onSocket: (Socket) -> Unit = {},
    ): Response {
        var current = url
        repeat(4) {
            val r = once(current, headers, connectTimeoutMs, readTimeoutMs, onSocket)
            if (r.code in 300..399 && r.location != null) {
                current = URL(URL(current), r.location).toString()
            } else return Response(r.code, r.body)
        }
        throw IOException("Too many redirects: $url")
    }

    /**
     * Any method, with a body or none, and no redirects followed: for WebDAV, whose PROPFIND and
     * MKCOL Android's own HTTP client refuses to send.
     */
    fun request(
        url: String,
        method: String,
        headers: Map<String, String> = emptyMap(),
        body: ByteArray? = null,
        connectTimeoutMs: Int = 8_000,
        readTimeoutMs: Int = 20_000,
        onSocket: (Socket) -> Unit = {},
    ): Response = once(url, headers, connectTimeoutMs, readTimeoutMs, onSocket, method, body).let { Response(it.code, it.body) }

    /** [request] off the main thread; cancelling closes the connection, so leaving doesn't leave a request hanging. */
    suspend fun call(url: String, method: String, headers: Map<String, String> = emptyMap(), body: ByteArray? = null): Response =
        withContext(Dispatchers.IO) {
            var socket: Socket? = null
            val handle = coroutineContext[Job]?.invokeOnCompletion { runCatching { socket?.close() } }
            try {
                request(url, method, headers, body, onSocket = { socket = it })
            } finally {
                handle?.dispose()
            }
        }

    private class Raw(val code: Int, val location: String?, val body: ByteArray)

    private fun once(
        url: String, headers: Map<String, String>, connectTimeoutMs: Int, readTimeoutMs: Int, onSocket: (Socket) -> Unit,
        method: String = "GET", body: ByteArray? = null,
    ): Raw {
        val u = URL(url)
        val https = u.protocol.equals("https", ignoreCase = true)
        val port = if (u.port > 0) u.port else if (https) 443 else 80
        val plain = connect(u.host, port, connectTimeoutMs)
        onSocket(plain)
        plain.soTimeout = readTimeoutMs
        val socket: Socket = if (https) {
            val ssl = (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(plain, u.host, port, true) as SSLSocket
            ssl.startHandshake()
            if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(u.host, ssl.session)) {
                ssl.close()
                throw SSLException("Certificate doesn't match ${u.host}")
            }
            ssl
        } else plain
        socket.use { s ->
            val path = (u.path.ifEmpty { "/" }) + (u.query?.let { "?$it" } ?: "")
            val request = buildString {
                // HTTP/1.0: the answer comes whole, not in chunks, and the connection then closes.
                append(method).append(' ').append(path).append(" HTTP/1.0\r\n")
                append("Host: ").append(u.host).append(if (u.port > 0) ":${u.port}" else "").append("\r\n")
                append("User-Agent: Player-TV\r\n")
                append("Connection: close\r\n")
                headers.forEach { (k, v) -> append(k).append(": ").append(v).append("\r\n") }
                if (body != null) append("Content-Length: ").append(body.size).append("\r\n")
                append("\r\n")
            }
            s.getOutputStream().apply { write(request.toByteArray()); body?.let(::write); flush() }
            val all = ByteArrayOutputStream()
            s.getInputStream().copyTo(all)
            val bytes = all.toByteArray()
            val end = indexOf(bytes, "\r\n\r\n".toByteArray())
            if (end < 0) throw IOException("Bad response from ${u.host}")
            val head = String(bytes, 0, end, Charsets.ISO_8859_1).split("\r\n")
            val code = head.first().split(' ').getOrNull(1)?.toIntOrNull() ?: throw IOException("Bad status from ${u.host}")
            val location = head.drop(1).firstOrNull { it.startsWith("location:", ignoreCase = true) }?.substringAfter(':')?.trim()
            return Raw(code, location, bytes.copyOfRange(end + 4, bytes.size))
        }
    }

    private fun indexOf(data: ByteArray, pattern: ByteArray): Int {
        outer@ for (i in 0..data.size - pattern.size) {
            for (j in pattern.indices) if (data[i + j] != pattern[j]) continue@outer
            return i
        }
        return -1
    }
}
