package dev.reprise.desktop

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.net.URI
import java.security.MessageDigest

/** Posters and backdrops: a memory cache of the last few hundred, and the files on disk. */
object Pictures {
    private val memory = object : LinkedHashMap<String, ImageBitmap>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageBitmap>) = size > 200
    }
    private val limit = Semaphore(6)
    private val dir = File(appDir, "pictures").apply { mkdirs() }

    fun cached(url: String): ImageBitmap? = synchronized(memory) { memory[url] }

    suspend fun load(url: String): ImageBitmap? = cached(url) ?: withContext(Dispatchers.IO) {
        limit.withPermit {
            runCatching {
                val file = File(dir, MessageDigest.getInstance("SHA-1").digest(url.toByteArray()).joinToString("") { "%02x".format(it) })
                val bytes = if (file.isFile) file.readBytes() else {
                    val connection = URI(if (url.startsWith("//")) "https:$url" else url).toURL().openConnection()
                    connection.connectTimeout = 10_000
                    connection.readTimeout = 20_000
                    connection.getInputStream().use { it.readBytes() }.also { file.writeBytes(it) }
                }
                org.jetbrains.skia.Image.makeFromEncoded(bytes).toComposeImageBitmap()
            }.getOrNull()?.also { synchronized(memory) { memory[url] = it } }
        }
    }
}

@Composable
fun Picture(url: String?, modifier: Modifier) {
    val image by produceState(url?.let(Pictures::cached), url) { value = url?.let { Pictures.load(it) } }
    val shown = image
    if (shown != null) Image(shown, null, modifier, contentScale = ContentScale.Crop)
    else Box(modifier.background(Color(0xFF1C1C1E)))
}
