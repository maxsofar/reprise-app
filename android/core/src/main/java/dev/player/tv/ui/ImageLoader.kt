package dev.player.tv.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Posters and backdrops: a memory cache, a disk cache in the app's cache folder (the system may
 * clear it), and plain HTTP. Small enough not to need an image library.
 */
object ImageLoader {
    private val memory = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 8).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val locks = HashMap<String, Mutex>()

    fun cached(url: String): Bitmap? = memory.get(url)

    /**
     * While a video plays the posters aren't on screen: keep a quarter of them (what's in view when the player
     * closes), and let the rest go back to the TV, which on a 2.4 GB set has little to spare.
     */
    fun shrinkForPlayback() = memory.trimToSize(memory.maxSize() / 4)

    /** The system is short of memory, or the app is in the background: the disk cache has them all again. */
    fun clear() = memory.evictAll()

    /**
     * Decoding is the costly part (a 4K banner takes the TV a second or more), and the IO pool
     * would run dozens at once: at a cold start every poster, both banners and a logo for every
     * title decoded together, leaving the interface no core to draw on, and frames of several
     * seconds. Two at a time keeps the other cores for the interface.
     */
    private val decoding = Semaphore(2)

    /** Prefetches (logos, the next banner) take turns, one at a time, behind what's on screen. */
    private val prefetching = Semaphore(1)

    /** Starts fetching artwork that's about to be shown, so it appears without a blank frame. */
    fun prefetch(context: Context, url: String?) {
        if (url == null || memory.get(url) != null) return
        prefetchScope.launch { prefetching.withPermit { load(context, url) } }
    }

    private val prefetchScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)

    suspend fun load(context: Context, url: String): Bitmap? {
        memory.get(url)?.let { return it }
        val lock = synchronized(locks) { locks.getOrPut(url) { Mutex() } }
        try {
            return lock.withLock {
                memory.get(url) ?: withContext(Dispatchers.IO) {
                    val file = File(File(context.cacheDir, "images").apply { mkdirs() }, sha1(url))
                    val bytes = if (file.exists()) file.readBytes() else download(url)?.also { file.writeBytes(it) }
                    bytes?.let { decoding.withPermit { decode(it, keepAlpha = url.endsWith(".png", ignoreCase = true)) } }
                }?.also { memory.put(url, it) }
            }
        } finally {
            // One lock per address being fetched, not per address ever shown.
            synchronized(locks) { if (!lock.isLocked) locks.remove(url) }
        }
    }

    /**
     * Straight into graphics memory: the upload to the GPU happens here, on a background thread,
     * not in the first frame that draws the picture, where a row of new posters sliding into view
     * would cost a frame or two each and make the glide stutter.
     */
    private fun decode(bytes: ByteArray, keepAlpha: Boolean): Bitmap? {
        // A 4K original is halved (by whole steps, which stay sharp) to about the screen's width:
        // the UI draws at 1920, and a full-size one would take a quarter of the memory cache.
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= 1920) sample *= 2
        val hardware = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.HARDWARE; inSampleSize = sample }
        runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, hardware) }.getOrNull()?.let { return it }
        // Artwork has no transparency: half the memory, which the 32-bit TVs feel. Logos do.
        val plain = BitmapFactory.Options().apply { inPreferredConfig = if (keepAlpha) Bitmap.Config.ARGB_8888 else Bitmap.Config.RGB_565; inSampleSize = sample }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, plain)?.also { it.prepareToDraw() }
    }

    private fun download(url: String): ByteArray? = runCatching {
        // TMDB's pictures: IPv4 first (see Fetch), or a TV whose IPv6 goes nowhere waits ~10 s for each.
        if (url.startsWith("https://")) {
            val r = dev.player.tv.data.Fetch.get(url)
            return@runCatching if (r.code == 200) r.body else null
        }
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 8_000
            conn.readTimeout = 15_000
            if (conn.responseCode != 200) null else conn.inputStream.use { it.readBytes() }
        } finally {
            conn.disconnect()
        }
    }.getOrNull()

    private fun sha1(s: String) = MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
}
