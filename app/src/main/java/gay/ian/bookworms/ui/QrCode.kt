package gay.ian.bookworms.ui

import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter

/** Generates a high-contrast QR code bitmap for TV viewing. */
internal fun generateQrBitmap(
    content: String,
    sizePx: Int = 360,
    darkColor: Color = Color.Black,
    lightColor: Color = Color.White,
): ImageBitmap? {
    if (content.isBlank()) return null
    return try {
        val hints = mapOf(
            EncodeHintType.MARGIN to 1,
            EncodeHintType.CHARACTER_SET to "UTF-8",
        )
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
        val width = matrix.width
        val height = matrix.height
        val darkArgb = darkColor.toArgb()
        val lightArgb = lightColor.toArgb()
        val pixels = IntArray(width * height)
        for (y in 0 until height) {
            val offset = y * width
            for (x in 0 until width) {
                pixels[offset + x] = if (matrix.get(x, y)) darkArgb else lightArgb
            }
        }
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.setPixels(pixels, 0, width, 0, 0, width, height)
        bitmap.asImageBitmap()
    } catch (_: Exception) {
        null
    }
}

/** Encodes off the main thread; `null` until the code is ready or when [content] can't be encoded. */
@Composable
internal fun rememberQrBitmap(
    content: String,
    sizePx: Int = 360,
    darkColor: Color = Color.Black,
    lightColor: Color = Color.White,
): ImageBitmap? {
    val bitmap by produceState<ImageBitmap?>(null, content, sizePx, darkColor, lightColor) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { generateQrBitmap(content, sizePx, darkColor, lightColor) }
    }
    return bitmap
}
