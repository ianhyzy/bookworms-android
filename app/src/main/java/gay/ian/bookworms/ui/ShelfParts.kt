@file:OptIn(androidx.tv.material3.ExperimentalTvMaterial3Api::class)

package gay.ian.bookworms.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.drawBehind
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.LibraryBooks
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.automirrored.filled.StarHalf
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.TabletAndroid
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isUnspecified
import androidx.compose.ui.graphics.drawscope.translate
import java.text.NumberFormat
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

/** A shelf board's full height: surface, front edge, and the shadow below it. */
internal fun shelfBoardHeight(compact: Boolean) = if (compact) 25.dp else 34.dp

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

/**
 * Draws a series stack's other books standing behind a cover: up to two, each a little farther
 * right on the same base and in deeper shadow, so only their right edges show beside it. The
 * modified element must be the cover's exact size, so the books touch it and the shelf. Static
 * fills only, drawn outside the element's bounds.
 */
internal fun Modifier.seriesStack(count: Int) = if (count < 2) this else drawBehind {
    val step = size.width * .045f
    val edge = 1.dp.toPx()
    for (layer in minOf(count - 1, 2) downTo 1) {
        val left = step * layer
        drawRect(lerp(Color(0xFF6B5A48), Color.Black, .2f * layer), Offset(left, 0f), size)
        // The lit edge of the book's boards.
        drawRect(Color.White.copy(alpha = .14f), Offset(left + size.width - edge, 0f), Size(edge, size.height))
    }
}

/** A series stack's book count, such as "×5", in a dark capsule at the cover's lower right; the cover's label speaks it. */
@Composable
internal fun BoxScope.StackCount(count: Int) {
    if (count < 2) return
    Text("×$count", Modifier.align(Alignment.BottomEnd).padding(6.dp).background(Color.Black.copy(alpha = .72f), RoundedCornerShape(6.dp))
        .padding(horizontal = 8.dp, vertical = 2.dp).clearAndSetSemantics {}, color = Color.White, style = MaterialTheme.typography.titleMedium, maxLines = 1, softWrap = false)
}

/**
 * Whether mostly empty shelves show a framed photo. Off for now; [ShelfPhoto], its assets, and the
 * layout that places it remain.
 */
internal const val SHOWS_SHELF_PHOTOS = false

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

/**
 * Draws a current read's progress over its cover, as tvOS does: Vertical dims the unread part and
 * lets light bleed left from the reader's place; Horizontal draws a bar along the base over a dark
 * gradient. `image` is the decoded image size, read only while drawing, so the overlay covers the
 * fitted artwork rather than its letterbox and nothing draws before the image does. The overlay is
 * static plain fills, with no animation, blur, or offscreen layer.
 */
internal fun Modifier.readingProgress(progress: Double, style: ProgressStyle, image: () -> Size) = drawWithContent {
    drawContent()
    val source = image()
    if (style == ProgressStyle.HIDDEN || source.isUnspecified || source.minDimension <= 0f) return@drawWithContent
    val scale = minOf(size.width / source.width, size.height / source.height)
    val width = source.width * scale
    val height = source.height * scale
    val fraction = progress.toFloat().coerceIn(0f, 1f)
    translate((size.width - width) / 2, (size.height - height) / 2) {
        if (style == ProgressStyle.VERTICAL) {
            val x = width * fraction
            val bleed = minOf(x, width * .1f)
            drawRect(Color.Black.copy(alpha = .4f), Offset(x, 0f), Size(width - x, height))
            if (bleed > 0f) drawRect(Brush.horizontalGradient(listOf(Color.White.copy(alpha = 0f), Color.White.copy(alpha = .2f)), x - bleed, x), Offset(x - bleed, 0f), Size(bleed, height))
        } else {
            drawRect(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .6f)), height * .84f, height), Offset(0f, height * .84f), Size(width, height * .16f))
            val bar = 4.dp.toPx()
            val inset = width * .06f
            val top = height - width * .04f - bar
            drawRoundRect(Color.White.copy(alpha = .3f), Offset(inset, top), Size(width - inset * 2, bar), CornerRadius(bar / 2))
            drawRoundRect(Color(0xFFF5F0E8), Offset(inset, top), Size((width - inset * 2) * fraction, bar), CornerRadius(bar / 2))
        }
    }
}

/** A caption line with the format icon and [Book.readingSummary]; `extra` follows, such as a genre. */
@Composable
internal fun ReadingLine(book: Book, dates: DateStyle, extra: String? = null, style: TextStyle = MaterialTheme.typography.bodyMedium) {
    val text = listOf(book.readingSummary(dates), extra.orEmpty()).filter { it.isNotBlank() }.joinToString(" • ")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        book.formatParts.forEach { Icon(formatIcon(it), contentDescription = null, modifier = Modifier.size(18.dp)) }
        Text(text, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** The icon for one of [Book.formatParts]: Physical, Audiobook, Ebook, or another recorded format. */
internal fun formatIcon(format: String) = when (format) {
    "Audiobook" -> Icons.Default.Headphones
    "Ebook" -> Icons.Default.TabletAndroid
    else -> Icons.AutoMirrored.Filled.MenuBook
}

/**
 * Five stars in half steps, like Hardcover's rating display, in the surrounding text color with a
 * static top-lit highlight, and one spoken description. A missing rating keeps the stars' space
 * so rows do not change size.
 */
@Composable
internal fun StarRating(rating: Double?, size: Dp = 22.dp) {
    Box(contentAlignment = Alignment.CenterStart, modifier = Modifier.semantics(mergeDescendants = true) {
        contentDescription = rating?.let { "${it.score()} out of 5 stars" } ?: "Not rated"
    }) {
        Row(Modifier.clearAndSetSemantics {}
            // The highlight paints only over the stars themselves.
            .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
            .drawWithContent {
                drawContent()
                drawRect(Brush.verticalGradient(listOf(Color.White.copy(alpha = .35f), Color.Transparent, Color.Black.copy(alpha = .15f))), blendMode = BlendMode.SrcAtop)
            }, horizontalArrangement = Arrangement.spacedBy(size * .12f)) {
            repeat(5) { index ->
                val fill = (rating ?: 0.0) - index
                Icon(
                    if (fill >= .75) Icons.Default.Star else if (fill >= .25) Icons.AutoMirrored.Filled.StarHalf else Icons.Default.StarBorder,
                    contentDescription = null, tint = if (rating == null) Color.Transparent else LocalContentColor.current, modifier = Modifier.size(size),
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
    var failed by remember(avatar, state.isPreparingArtwork) { mutableStateOf(false) }
    val size = with(androidx.compose.ui.platform.LocalDensity.current) { (style.fontSize * 1.5f).toDp() }
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(size * .3f), verticalAlignment = Alignment.CenterVertically) {
        if (avatar != null && !failed) AsyncImage(File(avatar), contentDescription = null, contentScale = ContentScale.Crop, onError = { failed = true }, modifier = Modifier.size(size).clip(CircleShape))
        else Icon(Icons.Default.AccountCircle, contentDescription = null, modifier = Modifier.size(size), tint = LocalContentColor.current.copy(alpha = .7f))
        Text(name, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** A review's author: photo, name, star rating, and Hardcover likes. */
internal data class Byline(val name: String, val reader: Reader?, val rating: Double?, val likes: Int?)

/** A review or activity's Hardcover like count, hidden when there are none. */
@Composable
internal fun LikesLabel(count: Int?) {
    if (count == null || count <= 0) return
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Default.FavoriteBorder, contentDescription = null, modifier = Modifier.size(14.dp), tint = LocalContentColor.current.copy(alpha = .7f))
        Text(if (count == 1) "1 like" else "${NumberFormat.getIntegerInstance().format(count)} likes", style = MaterialTheme.typography.bodySmall, color = LocalContentColor.current.copy(alpha = .7f))
    }
}

@Composable
internal fun BylineRow(byline: Byline, state: LibraryState, artwork: ArtworkRepository) {
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
        ReaderLabel(byline.name, byline.reader, state, artwork, MaterialTheme.typography.titleMedium, Modifier.weight(1f, fill = false))
        byline.rating?.let { StarRating(it, size = 18.dp) }
        LikesLabel(byline.likes)
    }
}

/**
 * Long text in a dialog with no close button, as one block that holds focus without a highlight.
 * Text about `book`, such as a review of it, is lettered as [BookText].
 * Up and Down scroll it, and the remote's Back closes the dialog and returns focus to what opened
 * it. Rapid presses add up, so each scrolls a full step.
 */
@Composable
internal fun LongTextDialog(text: String, dismiss: () -> Unit, textTag: String? = null, book: Book? = null, header: @Composable () -> Unit) {
    val focus = remember { FocusRequester() }
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    val motion = LocalMotionEnabled.current
    val step = with(LocalDensity.current) { 160.dp.roundToPx() }
    var target by remember { mutableIntStateOf(0) }
    TvDialog(dismiss, scroll = scroll) {
        header()
        BookText(text, book, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.fillMaxWidth()
            .then(textTag?.let { Modifier.testTag(it) } ?: Modifier)
            .focusRequester(focus)
            .onKeyEvent { event ->
                val direction = when (event.key) { Key.DirectionDown -> 1; Key.DirectionUp -> -1; else -> 0 }
                if (direction != 0 && event.type == KeyEventType.KeyDown) {
                    target = (target + direction * step).coerceIn(0, scroll.maxValue)
                    scope.launch { if (motion) scroll.animateScrollTo(target) else scroll.scrollTo(target) }
                }
                // Nothing else in the dialog takes focus, so Up and Down only scroll.
                direction != 0
            }
            .focusable())
    }
    LaunchedEffect(Unit) { focus.requestFocus() }
}
