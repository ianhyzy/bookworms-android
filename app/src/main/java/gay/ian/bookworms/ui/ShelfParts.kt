@file:OptIn(androidx.tv.material3.ExperimentalTvMaterial3Api::class)

package gay.ian.bookworms.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.LibraryBooks
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.automirrored.filled.StarHalf
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.TabletAndroid
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Icon
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import gay.ian.bookworms.R
import gay.ian.bookworms.domain.*
import java.io.File

/** The board color for the current appearance and wood setting. */
internal val LocalShelfColor = staticCompositionLocalOf { Color(0xFF4D3321) }

internal fun shelfColor(dark: Boolean, wood: Boolean) = when {
    wood && dark -> Color(0xFF4D3321)
    wood -> Color(0xFF8A613B)
    dark -> Color(0xFF3A362F)
    else -> Color(0xFFD6CCBD)
}

/** The distance from a shelf board's bottom to the base of the covers standing on it. */
internal fun shelfBaseInset(compact: Boolean) = if (compact) 11.dp else 16.dp

/**
 * A bookcase board: a top surface that darkens toward the wall, a lit front edge, and a soft
 * shadow on the wall below. Rows draw it behind their covers, [shelfBaseInset] above its bottom,
 * so each base stands partway into the surface.
 */
@Composable
internal fun ShelfBoard(modifier: Modifier = Modifier, compact: Boolean = false, color: Color = LocalShelfColor.current) {
    val surface = if (compact) 10.dp else 16.dp
    val edge = if (compact) 7.dp else 10.dp
    Column(modifier.fillMaxWidth().clearAndSetSemantics {}) {
        Box(Modifier.fillMaxWidth().height(surface).background(Brush.verticalGradient(listOf(lerp(color, Color.Black, .35f), lerp(color, Color.Black, .1f)))))
        Box(Modifier.fillMaxWidth().height(edge).background(Brush.verticalGradient(listOf(lerp(color, Color.White, .08f), lerp(color, Color.Black, .12f)))))
        Box(Modifier.fillMaxWidth().height(8.dp).background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = .18f), Color.Transparent))))
    }
}

/** The framed shelf photos, in a fixed order; a seed picks the first. */
private val shelfPhotos = listOf(R.drawable.shelf_photo_1, R.drawable.shelf_photo_2, R.drawable.shelf_photo_3)

/**
 * Every photo, starting at a position chosen by `seed`. Views pick a random seed when they appear;
 * a two-shelf view gives its shelves the first two photos, which always differ.
 */
internal fun shelfPhotos(seed: Int): List<Int> = shelfPhotos.indices.map { shelfPhotos[(seed + it).mod(shelfPhotos.size)] }

/** A decorative framed photo standing on the shelf, bottom aligned and centered in its width. */
@Composable
internal fun ShelfPhoto(photo: Int, height: Dp, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val request = remember(photo) { ImageRequest.Builder(context).data(photo).size(600).build() }
    Box(modifier.testTag("shelf-photo").clearAndSetSemantics {}, contentAlignment = Alignment.BottomCenter) {
        AsyncImage(request, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.height(height))
    }
}

/** A caption line with the format icon and [Book.readingSummary]; `extra` follows, such as a genre. */
@Composable
internal fun ReadingLine(book: Book, dates: DateStyle, extra: String? = null, style: TextStyle = MaterialTheme.typography.bodyMedium) {
    val text = listOf(book.readingSummary(dates), extra.orEmpty()).filter { it.isNotBlank() }.joinToString(" • ")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (book.formatLabel != null) Icon(book.formatIcon(), contentDescription = null, modifier = Modifier.size(18.dp))
        Text(text, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

private fun Book.formatIcon() = when (format?.lowercase()) {
    "listened", "audio", "audiobook" -> Icons.Default.Headphones
    "ebook", "e-book", "digital" -> Icons.Default.TabletAndroid
    "both" -> Icons.AutoMirrored.Filled.LibraryBooks
    else -> Icons.AutoMirrored.Filled.MenuBook
}

/**
 * Five gold stars in half steps, like Hardcover's rating display, with one spoken description.
 * A missing rating keeps the stars' space so rows do not change size.
 */
@Composable
internal fun StarRating(rating: Double?, size: Dp = 22.dp) {
    Box(contentAlignment = Alignment.CenterStart, modifier = Modifier.semantics(mergeDescendants = true) {
        contentDescription = rating?.let { "${it.score()} out of 5 stars" } ?: "Not rated"
    }) {
        Row(Modifier.clearAndSetSemantics {}, horizontalArrangement = Arrangement.spacedBy(size * .12f)) {
            repeat(5) { index ->
                val fill = (rating ?: 0.0) - index
                Icon(
                    if (fill >= .75) Icons.Default.Star else if (fill >= .25) Icons.AutoMirrored.Filled.StarHalf else Icons.Default.StarBorder,
                    contentDescription = null, tint = if (rating == null) Color.Transparent else Color(0xFFF2AE1A), modifier = Modifier.size(size),
                )
            }
        }
        if (rating == null) Text("Not rated", Modifier.clearAndSetSemantics {}, style = MaterialTheme.typography.bodyMedium, color = LocalContentColor.current.copy(alpha = .7f))
    }
}

/**
 * A reader's Hardcover profile photo and name. The photo comes from prepared artwork only;
 * readers without a cached photo show a person symbol.
 */
@Composable
internal fun ReaderLabel(name: String, reader: Reader?, state: LibraryState, artwork: ArtworkRepository, style: TextStyle = MaterialTheme.typography.titleMedium, modifier: Modifier = Modifier) {
    val avatar = reader?.avatarArtwork()?.let { artwork.cachedPath(it, state.configurations) }
    val size = with(androidx.compose.ui.platform.LocalDensity.current) { (style.fontSize * 1.5f).toDp() }
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(size * .3f), verticalAlignment = Alignment.CenterVertically) {
        if (avatar != null) AsyncImage(File(avatar), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.size(size).clip(CircleShape))
        else Icon(Icons.Default.AccountCircle, contentDescription = null, modifier = Modifier.size(size), tint = LocalContentColor.current.copy(alpha = .7f))
        Text(name, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
