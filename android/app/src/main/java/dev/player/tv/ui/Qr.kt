package dev.player.tv.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.Dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas

/** A QR code for [text]: black modules on white, with the quiet border scanners need. */
object Qr {
    /** One entry per module, true where dark, including a [quiet]-module white border. */
    fun modules(text: String, quiet: Int = 2): Array<BooleanArray> {
        val hints = mapOf(EncodeHintType.MARGIN to quiet, EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M)
        val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, hints)
        return Array(m.height) { y -> BooleanArray(m.width) { x -> m.get(x, y) } }
    }

    fun bitmap(text: String, scale: Int = 8): Bitmap {
        val grid = modules(text)
        val size = grid.size * scale
        val pixels = IntArray(size * size) { i ->
            if (grid[i / size / scale][i % size / scale]) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
        }
        return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
    }
}

/**
 * The QR code drawn as a soft card with rounded dots. It keeps a dark-on-light contrast and a quiet
 * border, which is what makes phones read it quickly.
 */
@Composable
fun QrImage(text: String, size: Dp, modifier: Modifier = Modifier) {
    val grid = remember(text) { Qr.modules(text, quiet = 3) }
    val n = grid.size
    val ink = Color(0xFF15171D)
    Canvas(
        modifier.size(size).clip(RoundedCornerShape(size * 0.14f)).background(Color(0xFFF3F4F8))
    ) {
        val m = this.size.width / n
        val q = 3
        fun inFinder(x: Int, y: Int): Boolean {
            val far = n - q - 7
            return (x in q until q + 7 || x in far until far + 7) && (y in q until q + 7 || y in far until far + 7) &&
                !(x >= far && y >= far)
        }
        // Finder patterns: a rounded ring with a rounded eye.
        for ((fx, fy) in listOf(q to q, (n - q - 7) to q, q to (n - q - 7))) {
            // The stroke is centred on its path, so the path sits half a module inside the 7x7 square.
            drawRoundRect(ink, Offset((fx + 0.5f) * m, (fy + 0.5f) * m), Size(6 * m, 6 * m), CornerRadius(1.5f * m), style = Stroke(width = m))
            drawRoundRect(ink, Offset((fx + 2) * m, (fy + 2) * m), Size(3 * m, 3 * m), CornerRadius(0.9f * m))
        }
        for (y in 0 until n) for (x in 0 until n) {
            if (grid[y][x] && !inFinder(x, y)) {
                drawRoundRect(ink, Offset(x * m, y * m), Size(m, m), CornerRadius(0.32f * m))
            }
        }
    }
}
