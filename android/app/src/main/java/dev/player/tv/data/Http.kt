package dev.player.tv.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

class HttpException(val code: Int, val body: String) : IOException("HTTP $code${if (body.isEmpty()) "" else ": $body"}")

internal object Http {
    /** Runs a request on the IO dispatcher. Cancelling the coroutine closes the connection, so
     *  long polls stop right away. Returns the body for 2xx, throws [HttpException] otherwise. */
    suspend fun send(
        url: String,
        method: String = "GET",
        body: String? = null,
        headers: Map<String, String> = emptyMap(),
        timeoutMs: Int = 15_000,
    ): String = withContext(Dispatchers.IO) {
        val conn = URL(url).openConnection() as HttpURLConnection
        val cancelHandle = coroutineContext[Job]?.invokeOnCompletion { conn.disconnect() }
        try {
            conn.requestMethod = method
            conn.connectTimeout = minOf(timeoutMs, 10_000)
            conn.readTimeout = timeoutMs
            headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.outputStream.use { it.write(body.toByteArray()) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) throw HttpException(code, text.take(300))
            text
        } finally {
            cancelHandle?.dispose()
            conn.disconnect()
        }
    }
}
