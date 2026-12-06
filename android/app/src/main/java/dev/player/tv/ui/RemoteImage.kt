package dev.player.tv.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.key
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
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

    /** Starts fetching artwork that's about to be shown, so it appears without a blank frame. */
    fun prefetch(context: Context, url: String?) {
        if (url == null || memory.get(url) != null) return
        prefetchScope.launch { load(context, url) }
    }

    private val prefetchScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)

    suspend fun load(context: Context, url: String): Bitmap? {
        memory.get(url)?.let { return it }
        val lock = synchronized(locks) { locks.getOrPut(url) { Mutex() } }
        return lock.withLock {
            memory.get(url) ?: withContext(Dispatchers.IO) {
                val file = File(File(context.cacheDir, "images").apply { mkdirs() }, sha1(url))
                val bytes = if (file.exists()) file.readBytes() else download(url)?.also { file.writeBytes(it) }
                bytes?.let { decode(it, keepAlpha = url.endsWith(".png", ignoreCase = true)) }
            }?.also { memory.put(url, it) }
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

/** An image from the network; shows [placeholder] colour until (or unless) it loads. */
@Composable
fun RemoteImage(
    url: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    placeholder: Color = AppColors.field,
) {
    val context = LocalContext.current
    // Keyed on the address: a new one (an episode's picture replacing the show's) starts afresh
    // instead of keeping the old picture.
    val bitmap by key(url) {
        produceState(url?.let(ImageLoader::cached), url) {
            if (url != null && value == null) value = ImageLoader.load(context, url)
        }
    }
    // A picture that's on its way shimmers; one that arrives fades in (one from the cache is just there).
    val alpha by androidx.compose.animation.core.animateFloatAsState(if (bitmap != null) 1f else 0f, androidx.compose.animation.core.tween(260), label = "fade")
    Box(modifier.background(placeholder)) {
        if (url != null && bitmap == null) Shimmer(Modifier.matchParentSize())
        bitmap?.let {
            Image(it.asImageBitmap(), contentDescription = null, contentScale = contentScale,
                modifier = Modifier.matchParentSize().graphicsLayer { this.alpha = alpha })
        }
    }
}

/** A soft light sweeping across a placeholder. The sweep is read only when drawing, so nothing recomposes. */
@Composable
fun Shimmer(modifier: Modifier = Modifier) {
    val phase by androidx.compose.animation.core.rememberInfiniteTransition(label = "shimmer").animateFloat(
        -0.5f, 1.5f,
        androidx.compose.animation.core.infiniteRepeatable(androidx.compose.animation.core.tween(1400, easing = androidx.compose.animation.core.LinearEasing)),
        label = "sweep",
    )
    Box(modifier.drawBehind {
        val w = size.width
        val x = phase * w
        drawRect(
            Brush.horizontalGradient(
                0f to Color.Transparent, 0.5f to Color(0x1AFFFFFF), 1f to Color.Transparent,
                startX = x - w * 0.5f, endX = x + w * 0.5f,
            )
        )
    })
}
