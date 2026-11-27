package gay.ian.bookworms.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.qrcode.encoder.Encoder
import gay.ian.bookworms.domain.Book
import gay.ian.bookworms.domain.Source
import kotlin.math.floor

/** Hardcover's device-link page, where a reader enters the sign-in code. */
internal const val HARDCOVER_LINK_PAGE = "https://hardcover.app/link"

/** Hardcover's page for creating a personal access token. */
internal const val HARDCOVER_API_PAGE = "https://hardcover.app/account/api"

/** Hardcover's permanent page for a book, which survives slug changes and merges. */
internal fun hardcoverBookUrl(book: Book) = "https://hardcover.app/id/books/${book.id}"

/** A reader's Hardcover profile, or `null` when `username` cannot be one: 1 to 40 letters, digits, `_`, `.`, or `-`. */
internal fun hardcoverProfileUrl(username: String?) = username?.takeIf { USERNAME.matches(it) }?.let { "https://hardcover.app/@$it" }

private val USERNAME = Regex("[A-Za-z0-9_.-]{1,40}")

/** Whether `book` has a real Hardcover page: the sample library's IDs are fictional, and CWA IDs aren't Hardcover's. */
internal fun hasHardcoverPage(book: Book, sample: Boolean) = !sample && Source.HARDCOVER in book.sources

/**
 * A QR code for `url` above a short caption, sized for scanning from a couch. It never takes
 * focus. TalkBack reads `description`.
 */
@Composable
internal fun ScanToOpen(url: String, caption: String, description: String, modifier: Modifier = Modifier, size: Dp = 112.dp, captionColor: Color = Color.Unspecified) {
    Column(modifier.width(size), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        QrCode(url, description, Modifier.size(size))
        Text(caption, style = MaterialTheme.typography.labelMedium, color = captionColor, textAlign = TextAlign.Center, maxLines = 2)
    }
}

/**
 * Dark modules on white with the four-module quiet zone scanners need, in every appearance.
 * Modules snap to whole pixels so the code stays sharp; rows draw as runs of dark modules.
 */
@Composable
internal fun QrCode(url: String, description: String, modifier: Modifier = Modifier) {
    // Encoding a short URL takes well under a millisecond, and only when the URL changes.
    val matrix = remember(url) { Encoder.encode(url, ErrorCorrectionLevel.M).matrix }
    Canvas(modifier.clip(RoundedCornerShape(8.dp)).semantics { contentDescription = description }) {
        val modules = matrix.width + 2 * QUIET_ZONE
        val module = floor(size.minDimension / modules).coerceAtLeast(1f)
        val origin = floor((size.minDimension - module * modules) / 2) + QUIET_ZONE * module
        drawRect(Color.White)
        for (y in 0 until matrix.height) {
            var x = 0
            while (x < matrix.width) {
                if (matrix.get(x, y).toInt() != 1) { x++; continue }
                val start = x
                while (x < matrix.width && matrix.get(x, y).toInt() == 1) x++
                drawRect(Color.Black, Offset(origin + start * module, origin + y * module), Size((x - start) * module, module))
            }
        }
    }
}

private const val QUIET_ZONE = 4
