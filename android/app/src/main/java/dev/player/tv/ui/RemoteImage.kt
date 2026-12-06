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
