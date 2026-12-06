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

@Composable
fun QrImage(text: String, size: Dp, modifier: Modifier = Modifier) {
    val image = remember(text) { Qr.bitmap(text).asImageBitmap() }
    Image(image, contentDescription = "QR code for $text", modifier = modifier.size(size), filterQuality = FilterQuality.None)
}
