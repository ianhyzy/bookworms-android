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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.LibraryBooks
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.automirrored.filled.StarHalf
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.TabletAndroid
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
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
internal fun ReaderLabel(
    name: String, reader: Reader?, state: LibraryState, artwork: ArtworkRepository, style: TextStyle = MaterialTheme.typography.titleMedium,
    modifier: Modifier = Modifier, needsReconnect: Boolean = false,
) {
    val avatar = reader?.avatarArtwork()?.let { rememberCachedCover(it, state, artwork)?.path }
    var failed by remember(avatar, state.isPreparingArtwork) { mutableStateOf(false) }
    val size = with(androidx.compose.ui.platform.LocalDensity.current) { (style.fontSize * 1.5f).toDp() }
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(size * .3f), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(size)) {
            if (avatar != null && !failed) AsyncImage(File(avatar), contentDescription = null, contentScale = ContentScale.Crop, onError = { failed = true }, modifier = Modifier.fillMaxSize().clip(CircleShape))
            else Icon(Icons.Default.AccountCircle, contentDescription = null, modifier = Modifier.fillMaxSize(), tint = LocalContentColor.current.copy(alpha = .7f))
            // At the photo's lower trailing corner, overhanging it slightly, as on tvOS.
            if (needsReconnect) ReconnectMark(size * .55f, Modifier.align(Alignment.BottomEnd).offset(size * .18f, size * .18f))
        }
        Text(name, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * The sign that Hardcover rejected the saved login, on the drawer's profile and its Settings item,
 * as tvOS's `ReconnectMark`: a white exclamation mark on a red disc. TalkBack hears the state from
 * the element it marks instead.
 */
@Composable
internal fun ReconnectMark(size: Dp, modifier: Modifier = Modifier) {
    Box(modifier.size(size).clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
        // The icon's exclamation mark is a cutout, so a white disc behind it shows through.
        Box(Modifier.size(size * .6f).background(Color.White, CircleShape))
        Icon(Icons.Default.Error, contentDescription = null, modifier = Modifier.fillMaxSize(), tint = Color(0xFFFF3B30))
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
        Text(likesText(count), style = MaterialTheme.typography.bodySmall, color = LocalContentColor.current.copy(alpha = .7f))
    }
}

/** "1 like" or "1,234 likes". */
internal fun likesText(count: Int) = if (count == 1) "1 like" else "${NumberFormat.getIntegerInstance().format(count)} likes"

/** Whether this review's text stays hidden: it's a spoiler, and `revealed` doesn't show spoilers automatically. */
internal fun Review.isHidden(revealed: Boolean) = spoiler && !revealed

/** What shows in place of a hidden spoiler review, in every view, as on tvOS. */
internal const val SPOILER_TEXT = "Review contains spoilers"

/** The action that shows a hidden spoiler review: the Feed and Book Club panels' button, and a details card's label. */
internal const val REVEAL_REVIEW = "Reveal review"

/**
 * A details card's hidden spoiler review, as on tvOS: the notice, then [REVEAL_REVIEW] in the
 * accent color, since selecting the card opens the review.
 */
@Composable
internal fun HiddenSpoiler() {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(SPOILER_TEXT, style = MaterialTheme.typography.bodyMedium.copy(fontStyle = androidx.compose.ui.text.font.FontStyle.Italic), color = LocalContentColor.current.copy(alpha = .72f))
        Text(REVEAL_REVIEW, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
    }
}

/** A complete review under its byline. Opening it is the spoiler confirmation, so spoilers show. */
@Composable
internal fun ReviewDialog(text: String, book: Book?, byline: Byline, state: LibraryState, artwork: ArtworkRepository, dismiss: () -> Unit) {
    LongTextDialog(text, dismiss = dismiss, book = book) { BylineRow(byline, state, artwork) }
}

/**
 * Makes text that isn't a control, such as a statistic or a book fact, one item that takes focus
 * only for TalkBack, which on TV reads what has focus.
 */
internal fun Modifier.talkBackStop() = composed {
    semantics(mergeDescendants = true) {}.focusable(LocalAccessibilityPreferences.current?.talkBack == true)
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
