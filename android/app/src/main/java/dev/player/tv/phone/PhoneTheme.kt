package dev.player.tv.phone

import androidx.compose.runtime.getValue
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import dev.player.tv.ui.AppFont

/** Material 3 for the phone and tablet: black for AMOLED, white as the accent (the artwork brings the colour), Manrope. */
private val Scheme: ColorScheme = darkColorScheme(
    primary = Color.White,
    onPrimary = Color.Black,
    secondary = Color.White,
    onSecondary = Color.Black,
    background = Color.Black,
    onBackground = Color.White,
    surface = Color.Black,
    onSurface = Color.White,
    onSurfaceVariant = Color(0xB3FFFFFF),
    surfaceContainer = Color(0xFF1C1C1E),
    surfaceContainerHigh = Color(0xFF2C2C2E),
    surfaceContainerHighest = Color(0xFF3A3A3C),
    secondaryContainer = Color(0x33FFFFFF),
    onSecondaryContainer = Color.White,
    outlineVariant = Color(0x33FFFFFF),
)

private fun typography(): Typography {
    val base = Typography()
    return Typography(
        displayLarge = base.displayLarge.copy(fontFamily = AppFont), displayMedium = base.displayMedium.copy(fontFamily = AppFont),
        displaySmall = base.displaySmall.copy(fontFamily = AppFont), headlineLarge = base.headlineLarge.copy(fontFamily = AppFont),
        headlineMedium = base.headlineMedium.copy(fontFamily = AppFont), headlineSmall = base.headlineSmall.copy(fontFamily = AppFont),
        titleLarge = base.titleLarge.copy(fontFamily = AppFont), titleMedium = base.titleMedium.copy(fontFamily = AppFont),
        titleSmall = base.titleSmall.copy(fontFamily = AppFont), bodyLarge = base.bodyLarge.copy(fontFamily = AppFont),
        bodyMedium = base.bodyMedium.copy(fontFamily = AppFont), bodySmall = base.bodySmall.copy(fontFamily = AppFont),
        labelLarge = base.labelLarge.copy(fontFamily = AppFont), labelMedium = base.labelMedium.copy(fontFamily = AppFont),
        labelSmall = base.labelSmall.copy(fontFamily = AppFont),
    )
}

@Composable
fun PhoneTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Scheme, typography = typography(), content = content)
}

/**
 * The colour an artwork leans toward, for tinting the page around it: the saturated pixels of a
 * tiny copy averaged, so a grey sky doesn't wash out the one orange that gives the picture its feel.
 * Null until the picture has loaded, or for artwork with no colour in it.
 */
@Composable
internal fun artworkTint(url: String?): Color? {
    val context = androidx.compose.ui.platform.LocalContext.current
    val tint by androidx.compose.runtime.produceState<Color?>(null, url) {
        value = null
        if (url == null) return@produceState
        val bitmap = dev.player.tv.ui.ImageLoader.cached(url) ?: dev.player.tv.ui.ImageLoader.load(context, url) ?: return@produceState
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            val small = android.graphics.Bitmap.createScaledBitmap(bitmap.copy(android.graphics.Bitmap.Config.ARGB_8888, false), 24, 24, true)
            var r = 0f; var g = 0f; var b = 0f; var weight = 0f
            val hsv = FloatArray(3)
            for (y in 0 until 24) for (x in 0 until 24) {
                val p = small.getPixel(x, y)
                android.graphics.Color.colorToHSV(p, hsv)
                val w = hsv[1] * hsv[2] // vivid and bright counts most
                r += android.graphics.Color.red(p) * w; g += android.graphics.Color.green(p) * w; b += android.graphics.Color.blue(p) * w; weight += w
            }
            if (weight < 1f) null else Color(r / weight / 255f, g / weight / 255f, b / weight / 255f)
        }
    }
    return tint
}
