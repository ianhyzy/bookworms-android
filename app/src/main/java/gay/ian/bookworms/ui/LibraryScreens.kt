@file:OptIn(androidx.tv.material3.ExperimentalTvMaterial3Api::class, androidx.compose.ui.ExperimentalComposeUiApi::class)

package gay.ian.bookworms.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.composed
import androidx.compose.ui.layout.LocalPinnableContainer
import androidx.compose.ui.layout.PinnableContainer
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.tv.material3.*
import coil3.compose.AsyncImage
import gay.ian.bookworms.domain.*
import java.io.File
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * My Shelf. With `filter`, a button under the caption clears it, passing the focused book, and
 * Down from any cover reaches it. A newly shown shelf starts at `entry` when it holds that book.
 */
@Composable
internal fun ShelfScreen(
    state: LibraryState, books: List<Book>, artwork: ArtworkRepository,
    filter: ShelfFilter? = null, entry: Book? = null, onClearFilter: (Book?) -> Unit = {},
    open: (Book) -> Unit,
) {
    if (books.isEmpty()) {
        if (filter != null) {
            StatusPanel("No books on your shelf match", "No books match your shelf choices. Change Collection in Settings → Shelf.")
            Button(onClick = { onClearFilter(null) }, modifier = Modifier.testTag("clear-shelf-filter").semantics { contentDescription = "Clear filter: ${filter.name}" }) { Text("Show all books") }
        } else if (state.configurations.isNotEmpty() && state.configurations.none { it.enabled }) {
            StatusPanel("Your sources are disabled", "Enable a source in Settings → Sources to show its books and reading activity.")
        } else StatusPanel("No books in this collection", "Choose another shelf filter in Settings, or connect a source to bring your library to the TV.")
        return
    }
    val start = remember { books.firstOrNull { it.isEntry(entry) } }
    var selectedId by rememberSaveable { mutableLongStateOf((start ?: books.first()).id) }
    val selected = books.firstOrNull { it.id == selectedId } ?: books.first()
    val clearFocus = remember { FocusRequester() }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("${state.preferences.collection.label()} · ${state.preferences.sort.label()}${if (state.preferences.reversed) " · Reversed" else ""}", style = MaterialTheme.typography.labelLarge)
            if (state.isPreparingArtwork) Text("Preparing covers…", style = MaterialTheme.typography.labelMedium)
        }
        Spacer(Modifier.height(12.dp))
        // A new photo each time the view appears.
        val photo = remember { shelfPhotos(Random.nextInt(3)).first() }
        BookShelf(books, state, artwork, onFocus = { selectedId = it.id }, open = open, modifier = Modifier.weight(1f), photo = photo,
            downTo = clearFocus.takeIf { filter != null }, entryKey = start?.key())
        Spacer(Modifier.height(12.dp))
        BookCaption(selected, state, comparesCommunity = state.preferences.sort == Sort.HOT_TAKES)
        if (filter != null) {
            Spacer(Modifier.height(12.dp))
            Button(onClick = { onClearFilter(selected) }, modifier = Modifier.focusRequester(clearFocus).testTag("clear-shelf-filter").semantics { contentDescription = "Clear filter: ${filter.name}" }) {
                Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(filter.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/**
 * The focused book's caption, shared by My Shelf and Year in Review: the format icon and title,
 * with "(Currently Reading)" for a current read, then the author, primary genre, and finish date,
 * then the user's star rating. With `comparesCommunity`, for the Hot takes sort, a book with both
 * ratings shows them side by side instead of the stars. For a series stack, `place`, the title is
 * the series name and book count, such as "The Island Cycle ×2", the date is the latest finish, and
 * the rating row stays empty.
 */
@Composable
internal fun BookCaption(book: Book, state: LibraryState, comparesCommunity: Boolean = false, place: ShelfItem? = null) {
    val series = place?.seriesName
    if (place != null && series != null) {
        val latest = place.books.maxBy { it.finishedDate.orEmpty() }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("$series ×${place.books.size}", Modifier.heightIn(min = 22.dp), style = MaterialTheme.typography.headlineSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(listOfNotNull(book.author, book.primaryGenre, latest.finishedDate?.let(state.preferences.dateStyle::format)).joinToString("\u00A0· "),
                style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(18.dp))
        }
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(Modifier.heightIn(min = 22.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            // One icon per format; a book read in two formats shows both.
            if (book.formatParts.isNotEmpty()) Row(Modifier.semantics(mergeDescendants = true) { contentDescription = book.formatLabel.orEmpty() }, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                book.formatParts.forEach { Icon(formatIcon(it), contentDescription = null, modifier = Modifier.size(22.dp)) }
            }
            // The title truncates first, so the reading status stays whole.
            BookText(book.title, book, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.headlineSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (book.isReading) Text("(Currently Reading)", style = MaterialTheme.typography.headlineSmall, maxLines = 1, softWrap = false)
        }
        // Non-breaking spaces keep each separator with the item it follows.
        Text(listOfNotNull(book.author, book.primaryGenre, book.finishedDate?.let(state.preferences.dateStyle::format)).joinToString("\u00A0· "),
            style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        // The shelf above consumes the remaining height. Reserve this row even without a rating
        // so focusing another book cannot move the board or resize every cover. With Hot takes,
        // the row fits a text line whether or not the focused book shows one.
        val textRow = with(LocalDensity.current) { MaterialTheme.typography.titleMedium.lineHeight.toDp() }
        Box(Modifier.height(if (comparesCommunity) maxOf(18.dp, textRow) else 18.dp), contentAlignment = Alignment.CenterStart) {
            val mine = book.personalRating
            // A gap means both ratings exist and are above zero.
            val community = book.communityRating.takeIf { comparesCommunity && book.ratingGap != null }
            if (mine != null && community != null) {
                val average = String.format(java.util.Locale.ROOT, "%.1f", community)
                Text("You ★${mine.score()} · Community ★$average", style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.clearAndSetSemantics { contentDescription = "Your rating ${mine.score()}, community average $average" })
            } else if (mine != null) StarRating(mine, size = 18.dp)
        }
    }
}

/**
 * A row of covers standing on a shelf board. When every book fits and at least 40% of the row
 * stays empty, `photo` stands in the empty space. A newly composed row starts at the book with
 * `entryKey`, and focus first enters there; afterward the row restores the cover last focused.
 * `describe` gives each cover's spoken label, and `stackSize` how many books of a series stack each
 * cover fronts.
 */
@Composable
internal fun BookShelf(
    books: List<Book>, state: LibraryState, artwork: ArtworkRepository,
    open: (Book) -> Unit, modifier: Modifier = Modifier,
    onFocus: (Book) -> Unit = {}, compact: Boolean = false,
    photo: Int? = null, downTo: FocusRequester? = null, entryKey: String? = null,
    describe: (Book) -> String = ::coverDescription,
    stackSize: (Book) -> Int = { 1 },
) {
    val list = rememberLazyListState(initialFirstVisibleItemIndex = remember { entryKey?.let { key -> books.indexOfFirst { it.key() == key }.coerceAtLeast(0) } ?: 0 })
    val entry = remember { FocusRequester() }
    val base = shelfBaseInset(compact) + BOARD_SHADOW
    // Measured from the laid-out row, so the photo never overlaps a cover.
    val emptyPixels by remember(list) {
        derivedStateOf {
            val info = list.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()
            if (last == null || info.visibleItemsInfo.size < info.totalItemsCount) 0
            else (info.viewportEndOffset - info.afterContentPadding - (last.offset + last.size)).takeIf { it >= info.viewportSize.width * .4f } ?: 0
        }
    }
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val coverHeight = (maxHeight - FOCUS_ROOM - base).coerceIn(64.dp, if (compact) 180.dp else 320.dp)
        ShelfBoard(Modifier.align(Alignment.BottomCenter).testTag("shelf-board"), compact)
        LazyRow(
            state = list,
            modifier = Modifier.fillMaxSize().focusRestorer(if (entryKey != null) LocalDetailsReturn.current ?: entry else FocusRequester.Default).focusGroup(),
            contentPadding = PaddingValues(start = 8.dp, end = 8.dp, top = FOCUS_ROOM, bottom = base),
            horizontalArrangement = Arrangement.spacedBy(24.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            items(books, key = { it.key() }) { book ->
                CoverCard(book, state, artwork, coverHeight, onClick = { open(book) }, onFocus = { onFocus(book) }, description = describe(book), downTo = downTo, stack = stackSize(book),
                    modifier = if (entryKey != null && book.key() == entryKey) Modifier.focusRequester(entry) else Modifier)
            }
        }
        if (SHOWS_SHELF_PHOTOS && photo != null && emptyPixels > 0) {
            ShelfPhoto(photo, coverHeight, Modifier.align(Alignment.BottomEnd).padding(bottom = base).width(with(LocalDensity.current) { emptyPixels.toDp() }))
        }
    }
}

/** Space above a row for a focused cover's lift, which is about 7% of the tallest cover height. */
private val FOCUS_ROOM = 24.dp

/** Book Club's cover height, matching tvOS's 290-point covers at half scale. */
private val BOOK_CLUB_COVER = 145.dp

/** The height of the board's shadow on the wall, below its front edge. */
private val BOARD_SHADOW = 8.dp

/**
 * A focusable cover at `height`, keeping its proportions. With `columnWidth`, the cover stands on
 * the shelf, centered in a column of that width, and wider covers shrink to fit it. A soft contact
 * shadow marks where the base meets the board.
 *
 * Focus lifts the cover as on tvOS, with no outline: it rises 3% of its height, grows 4% from its
 * base, brightens slightly, and casts a shadow. With animations off, only the brightening and
 * shadow show. A `stack` of two or more books draws the others standing behind the cover
 * ([seriesStack]) and the count on it; they lift with it.
 */
@Composable
internal fun CoverCard(
    book: Book, state: LibraryState, artwork: ArtworkRepository,
    height: androidx.compose.ui.unit.Dp, onClick: () -> Unit, onFocus: () -> Unit,
    modifier: Modifier = Modifier,
    description: String = coverDescription(book),
    columnWidth: androidx.compose.ui.unit.Dp? = null,
    onShelf: Boolean = true,
    downTo: FocusRequester? = null,
    stack: Int = 1,
) {
    val cover = artwork.cachedCover(book, state.configurations)
    // A prepared cover carries its proportions, so the card has its final size in its first frame.
    val ratio = when {
        cover == null -> 2f / 3f
        cover.ratio != null -> cover.ratio
        else -> measuredRatio(cover.path)
    }
    // Only the owner's current reads carry progress, so social rows draw nothing.
    val progressStyle = state.preferences.progressStyle
    var focused by remember { mutableStateOf(false) }
    val motion = LocalMotionEnabled.current
    // Read only while drawing, so the animation redraws the card without recomposing it.
    val lift = animateFloatAsState(if (focused) 1f else 0f, if (motion) tween(180, easing = FastOutSlowInEasing) else snap(), label = "Cover focus")
    val self = remember { FocusRequester() }
    val reportOrigin = LocalDetailsOrigin.current
    val item = LocalPinnableContainer.current
    val width = minOf(height * ratio, columnWidth ?: height * ratio)
    Box(Modifier.width(columnWidth ?: width).height(height), contentAlignment = Alignment.BottomCenter) {
        Card(
            onClick = { reportOrigin(self, item); onClick() },
            shape = CardDefaults.shape(shape = RectangleShape),
            colors = CardDefaults.colors(containerColor = Color.Transparent, focusedContainerColor = Color.Transparent, pressedContainerColor = Color.Transparent),
            border = CardDefaults.border(focusedBorder = Border.None),
            scale = CardDefaults.scale(focusedScale = 1f),
            modifier = modifier.focusRequester(self).size(width, width / ratio)
                .drawBehind { if (onShelf) contactShadow(1f - .55f * lift.value * (if (motion) 1f else 0f)) }
                .graphicsLayer {
                    val rise = if (motion) lift.value else 0f
                    transformOrigin = TransformOrigin(.5f, 1f)
                    scaleX = 1f + .04f * rise
                    scaleY = scaleX
                    translationY = -size.height * .03f * rise
                    shadowElevation = 14.dp.toPx() * lift.value
                }
                .seriesStack(stack)
                .focusProperties { if (downTo != null) down = downTo }
                .onFocusChanged { focused = it.isFocused; if (it.isFocused) onFocus() }
                .semantics {
                    contentDescription = description
                    if (progressStyle != ProgressStyle.HIDDEN) book.progress?.let { stateDescription = "${(it * 100).roundToInt()} percent read" }
                },
        ) {
            Box(Modifier.fillMaxSize()) {
                BookArtwork(book, state, artwork, Modifier.fillMaxSize().drawWithContent {
                    drawContent()
                    drawRect(Color.White.copy(alpha = .08f * lift.value))
                }, progressStyle, cover?.path)
                StackCount(stack)
            }
        }
    }
}

/** A cover file's proportions read off the main thread, 2:3 until read; for covers the repository has not measured. */
@Composable
private fun measuredRatio(path: String): Float {
    val ratio by produceState(2f / 3f, path) {
        value = withContext(Dispatchers.IO) {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            if (bounds.outWidth > 0 && bounds.outHeight > 0) bounds.outWidth.toFloat() / bounds.outHeight else 2f / 3f
        }
    }
    return ratio
}

/**
 * Receives the cover whose Select opens details and its lazy item, so the item stays composed and
 * closing details returns focus to it. The app provides it around its views only; covers inside
 * details, such as the series pop-up's, report nowhere.
 */
internal val LocalDetailsOrigin = staticCompositionLocalOf<(FocusRequester, PinnableContainer?) -> Unit> { { _, _ -> } }

/** The cover that opened the open details, or `null`. Entry redirects yield to it, so closing details returns there. */
internal val LocalDetailsReturn = compositionLocalOf<FocusRequester?> { null }

/** A cover's spoken label unless a view describes it. */
internal fun coverDescription(book: Book) = "${book.title}, ${book.author}. Open details"

/** An elliptical gradient under the base; a gradient, not a blur, so it is cheap to draw. */
private fun DrawScope.contactShadow(alpha: Float) {
    val width = size.width * 1.12f
    val height = maxOf(8.dp.toPx(), size.height * .045f)
    val center = Offset(size.width / 2, size.height)
    scale(1f, height / width, pivot = center) {
        drawCircle(Brush.radialGradient(listOf(Color.Black.copy(alpha = .4f * alpha), Color.Transparent), center, width / 2), width / 2, center)
    }
}

/**
 * A book's cached cover, fitted uncropped, or substitute artwork when none is cached or the file
 * fails to load. A current read shows its progress in `progressStyle` over a real cover only, never
 * over substitute art. Callers that already looked up the cover pass its `path`.
 */
@Composable
internal fun BookArtwork(
    book: Book, state: LibraryState, artwork: ArtworkRepository, modifier: Modifier = Modifier, progressStyle: ProgressStyle = ProgressStyle.HIDDEN,
    path: String? = artwork.cachedPath(book, state.configurations),
) {
    // A failed file loads again after the next preparation, which stores missing covers again.
    var failed by remember(path, state.isPreparingArtwork) { mutableStateOf(false) }
    Box(modifier, contentAlignment = Alignment.Center) {
        if (path != null && !failed) {
            val progress = book.progress.takeIf { progressStyle != ProgressStyle.HIDDEN }
            val image = remember(path) { mutableStateOf(Size.Unspecified) }
            AsyncImage(model = File(path), contentDescription = null, contentScale = ContentScale.Fit,
                onSuccess = { image.value = it.painter.intrinsicSize }, onError = { failed = true },
                modifier = Modifier.fillMaxSize().then(if (progress != null) Modifier.readingProgress(progress, progressStyle) { image.value } else Modifier))
        } else {
            val hue = (book.title.hashCode().toLong().let { if (it < 0) -it else it } % 360).toFloat()
            BoxWithConstraints(Modifier.fillMaxSize().background(Color.hsv(hue, .36f, .46f))) {
                val scale = (maxWidth.value / 160f).coerceAtMost(1f)
                // This is lettering on substitute cover artwork; accessible book text lives outside it.
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 1f), LocalBookTextGround provides Color.hsv(hue, .36f, .46f)) {
                    Column(Modifier.fillMaxSize().padding(12.dp * scale), verticalArrangement = Arrangement.SpaceBetween) {
                        Text(book.author.uppercase(), color = Color.White.copy(alpha = .85f), fontSize = (12 * scale).sp, lineHeight = (16 * scale).sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        BookText(book.title, book, color = Color.White, fontWeight = FontWeight.Bold, fontSize = (18 * scale).sp, lineHeight = (24 * scale).sp, maxLines = 4, overflow = TextOverflow.Ellipsis)
                        Text(if (state.sample) "BOOKWORMS\nSAMPLE EDITION" else "COVER UNAVAILABLE", color = Color.White.copy(alpha = .75f), fontSize = (10 * scale).sp, lineHeight = (14 * scale).sp, maxLines = 2)
                    }
                }
            }
        }
    }
}

/** The Feed view: followed readers' activity four cards per screen, with complete titles. Focus first enters at `entry`'s card. */
@Composable
internal fun FollowingScreen(state: LibraryState, artwork: ArtworkRepository, model: BookwormsViewModel, entry: Book? = null, open: (Book) -> Unit) {
    val activities = state.social?.activities.orEmpty().take(20)
    val start = remember { activities.indexOfFirst { it.book?.isEntry(entry) == true } }
    val entryCover = remember { FocusRequester() }
    var selectedId by rememberSaveable { mutableStateOf(activities.getOrNull(start)?.id) }
    val selected = activities.firstOrNull { it.id == selectedId } ?: activities.firstOrNull()
    Column(Modifier.fillMaxSize().entryFocus(entryCover.takeIf { start >= 0 }), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SocialStatus(state, Destination.FOLLOWING)
        if (selected == null) {
            SocialEmpty(state, "Feed", "Activities from readers you follow appear here after a Hardcover refresh.")
        } else {
            Text("Latest from your readers", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onBackground.copy(alpha = .65f))
            BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
                val gap = 24.dp
                val cardWidth = (maxWidth - gap * 3 - 16.dp) / 4
                val coverHeight = (maxHeight * .55f).coerceIn(72.dp, 240.dp)
                LazyRow(state = rememberLazyListState(initialFirstVisibleItemIndex = start.coerceAtLeast(0)), horizontalArrangement = Arrangement.spacedBy(gap), contentPadding = PaddingValues(start = 8.dp, end = 8.dp, top = FOCUS_ROOM, bottom = 14.dp), modifier = Modifier.fillMaxSize().focusRestorer().focusGroup()) {
                    itemsIndexed(activities, key = { _, activity -> activity.id }) { index, activity ->
                        val book = activity.book
                        Column(Modifier.width(cardWidth), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Box(Modifier.height(coverHeight), contentAlignment = Alignment.BottomStart) {
                                if (book != null) CoverCard(book, state, artwork, coverHeight,
                                    onClick = { open(state.bookWithOwnReadingMetadata(book)) }, onFocus = { selectedId = activity.id },
                                    description = "${activity.reader.name}: ${activity.summary}, ${book.title}. Open details", onShelf = false,
                                    modifier = if (index == start) Modifier.focusRequester(entryCover) else Modifier)
                                else Button(onClick = { selectedId = activity.id }, modifier = Modifier.fillMaxWidth().onFocusChanged { if (it.isFocused) selectedId = activity.id }) {
                                    Text("${activity.reader.name}: ${activity.summary}", maxLines = 4, overflow = TextOverflow.Ellipsis)
                                }
                            }
                            book?.let { BookText(it.title, it, style = MaterialTheme.typography.titleMedium) }
                            ReaderLabel(activity.reader.name, activity.reader, state, artwork, MaterialTheme.typography.bodyMedium)
                            Text(activity.summary, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onBackground.copy(alpha = .75f))
                            Text(listOfNotNull(activity.rating?.let { "Rated ${it.score()} / 5" }, activity.likes?.let { if (it == 1) "1 like" else "$it likes" },
                                activity.createdAt.takeIf { it.isNotBlank() }?.let(state.preferences.dateStyle::format)).joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onBackground.copy(alpha = .65f))
                        }
                    }
                }
            }
            ReviewPreview(selected.review, selected.book, Byline(selected.reader.name, selected.reader, selected.rating, selected.likes), state, artwork, state.revealsSpoilers(selected.book), maxLines = 2)
        }
    }
}

/**
 * Your rated books and one followed reader's, in two rows whose equal columns line up. The caption
 * describes the book selected in the row last focused, with both readers' ratings. Focus first
 * enters at `entry`, in your row when both rows hold it.
 */
@Composable
internal fun ComparisonScreen(state: LibraryState, data: DisplayCollections, artwork: ArtworkRepository, model: BookwormsViewModel, entry: Book? = null, open: (Book) -> Unit) {
    var picker by remember { mutableStateOf(false) }
    var ordering by remember { mutableStateOf(false) }
    // The row and column of `entry`.
    val start = remember {
        listOf(data.mine, data.theirs).withIndex().firstNotNullOfOrNull { (row, books) ->
            books.indexOfFirst { it.book.isEntry(entry) }.takeIf { it >= 0 }?.let { row to it }
        }
    }
    val entryCover = remember { FocusRequester() }
    var mineId by rememberSaveable { mutableStateOf(start?.takeIf { it.first == 0 }?.let { data.mine[it.second].book.id }) }
    var theirsId by rememberSaveable { mutableStateOf(start?.takeIf { it.first == 1 }?.let { data.theirs[it.second].book.id }) }
    var theirRowActive by rememberSaveable { mutableStateOf(start?.first == 1) }
    val mine = data.mine.firstOrNull { it.book.id == mineId } ?: data.mine.firstOrNull()
    val theirs = data.theirs.firstOrNull { it.book.id == theirsId } ?: data.theirs.firstOrNull()
    val reader = state.selectedReader()
    // Different photos on the two shelves, chosen again each time the view appears.
    val photos = remember { shelfPhotos(Random.nextInt(3)) }
    val empty = data.mine.isEmpty() && data.theirs.isEmpty()
    Column(Modifier.fillMaxSize().entryFocus(entryCover.takeIf { start != null }), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // The controls share the first row label's line so the two shelves keep their height.
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (empty) Spacer(Modifier.weight(1f)) else ReaderLabel("You", state.social?.owner, state, artwork, MaterialTheme.typography.bodyMedium, Modifier.weight(1f))
            ReaderButton(state, artwork) { picker = true }
            OptionButton(state.preferences.comparisonOrder.label(), busy = data.preferences?.comparisonOrder != state.preferences.comparisonOrder) { ordering = true }
        }
        SocialStatus(state, Destination.COMPARISON)
        if (empty) SocialEmpty(state, "Compare your shelves", "Choose a reader you follow to compare rated books. A Hardcover connection is required.")
        else {
            CompareGrid(
                data.mine.map { it.book.copy(personalRating = it.rating) }, data.theirs.map { it.book }, reader, state, artwork, photos,
                onFocus = { row, book -> if (row == 0) mineId = book.id else theirsId = book.id; theirRowActive = row == 1 },
                open = { row, book -> open(if (row == 0) book else state.bookWithOwnReadingMetadata(book)) },
                modifier = Modifier.weight(1f), start = start, entryCover = entryCover, entry = entry,
            )
            ComparisonCaption(state, artwork, if (theirRowActive) theirs else mine, reader)
        }
    }
    if (picker) ReaderDialog(state, model, artwork) { picker = false }
    if (ordering) OptionDialog("Order shelves by", ComparisonOrder.entries, state.preferences.comparisonOrder, { it.label() }, dismiss = { ordering = false }) { choice -> model.preferences { it.copy(comparisonOrder = choice) }; ordering = false }
}

/**
 * Two shelves in one horizontally scrolling grid: each column holds your book and the reader's book
 * at the same position, so Up and Down move within a column and both rows scroll together. Covers
 * share one column width, so the rows line up. A row with a mostly empty tail shows a shelf photo.
 * The grid starts at the column of `start`, a row and column, whose cover `entryCover` requests.
 */
@Composable
private fun CompareGrid(
    mine: List<Book>, theirs: List<Book>, reader: Reader?, state: LibraryState, artwork: ArtworkRepository, photos: List<Int>,
    onFocus: (row: Int, book: Book) -> Unit, open: (row: Int, book: Book) -> Unit, modifier: Modifier = Modifier,
    start: Pair<Int, Int>? = null, entryCover: FocusRequester? = null, entry: Book? = null,
) {
    val list = rememberLazyListState(initialFirstVisibleItemIndex = start?.second ?: 0)
    val base = shelfBaseInset(compact = true) + BOARD_SHADOW
    val labelHeight = 30.dp
    // Empty space after each row's last book, measured from the laid-out grid.
    fun emptyAfter(count: Int) = derivedStateOf {
        val info = list.layoutInfo
        val last = info.visibleItemsInfo.firstOrNull { it.index == count - 1 }
        if (count == 0 || last == null) 0
        else (info.viewportEndOffset - info.afterContentPadding - (last.offset + last.size)).takeIf { it >= info.viewportSize.width * .4f } ?: 0
    }
    val emptyMine by remember(list, mine.size) { emptyAfter(mine.size) }
    val emptyTheirs by remember(list, theirs.size) { emptyAfter(theirs.size) }
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val rowHeight = (maxHeight - labelHeight) / 2
        val coverHeight = (rowHeight - FOCUS_ROOM - base).coerceIn(48.dp, 240.dp)
        val columnWidth = coverHeight * 2 / 3
        val boardHeight = shelfBoardHeight(compact = true)
        ShelfBoard(Modifier.offset(y = rowHeight - boardHeight), compact = true)
        ShelfBoard(Modifier.offset(y = rowHeight + labelHeight + rowHeight - boardHeight), compact = true)
        ReaderLabel(reader?.name ?: "Choose a reader", reader, state, artwork, MaterialTheme.typography.bodyMedium, Modifier.offset(y = rowHeight).height(labelHeight))
        LazyRow(
            state = list,
            modifier = Modifier.fillMaxSize().focusRestorer(if (entry != null) LocalDetailsReturn.current ?: entryCover ?: FocusRequester.Default else FocusRequester.Default).focusGroup(),
            contentPadding = PaddingValues(horizontal = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            items(
                count = maxOf(mine.size, theirs.size),
                key = { index -> "${mine.getOrNull(index)?.key().orEmpty()}:${theirs.getOrNull(index)?.key().orEmpty()}" },
            ) { index ->
                Column(Modifier.width(columnWidth)) {
                    listOf(mine, theirs).forEachIndexed { row, books ->
                        if (row == 1) Spacer(Modifier.height(labelHeight))
                        Box(Modifier.height(rowHeight).fillMaxWidth().padding(top = FOCUS_ROOM, bottom = base), contentAlignment = Alignment.BottomCenter) {
                            books.getOrNull(index)?.let { book ->
                                val isEntry = entryCover != null && (
                                    if (entry != null) row == start?.first && book.isEntry(entry)
                                    else start == (row to index)
                                )
                                CoverCard(book, state, artwork, coverHeight, onClick = { open(row, book) }, onFocus = { onFocus(row, book) }, columnWidth = columnWidth,
                                    modifier = if (isEntry) Modifier.focusRequester(entryCover) else Modifier)
                            }
                        }
                    }
                }
            }
        }
        // Reading the empty space in composition recomposes the grid after layout, so only when photos show.
        if (SHOWS_SHELF_PHOTOS) listOf(emptyMine to 0.dp, emptyTheirs to rowHeight + labelHeight).forEachIndexed { row, (pixels, top) ->
            val density = LocalDensity.current
            if (pixels > 0) ShelfPhoto(photos[row], coverHeight, Modifier.align(Alignment.TopEnd).offset(y = top).padding(top = FOCUS_ROOM).width(with(density) { pixels.toDp() }).height(rowHeight - FOCUS_ROOM - base))
        }
    }
}

/** The selected book's title, author, and reading line, beside both readers' star ratings. */
@Composable
private fun ComparisonCaption(state: LibraryState, artwork: ArtworkRepository, selected: RatedBook?, reader: Reader?) {
    val ratings = remember(state.social, state.preferences.readerId) {
        state.social?.ownBooks.orEmpty().associate { it.book.id to it.rating } to
            state.social?.readerBooks?.get(state.preferences.readerId).orEmpty().associate { it.book.id to it.rating }
    }
    // Sizes follow the tvOS caption (33, 29, and 26 points), at half scale for Android TV's 960 × 540 dp.
    Row(Modifier.fillMaxWidth().height(80.dp), horizontalArrangement = Arrangement.spacedBy(32.dp), verticalAlignment = Alignment.Top) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            val book = selected?.book?.let { it.copy(finishedDate = it.finishedDate ?: selected.readAt) }
            BookText(book?.title ?: "Select a book", book, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            book?.let {
                Text(it.author, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onBackground.copy(alpha = .82f))
                ReadingLine(it, state.preferences.dateStyle)
            }
        }
        if (selected != null) {
            Column(Modifier.padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("You" to state.social?.owner, (reader?.name ?: "Reader") to reader).forEachIndexed { index, (name, person) ->
                    val rating = if (index == 0) ratings.first[selected.book.id] else ratings.second[selected.book.id]
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        ReaderLabel(name, person, state, artwork, MaterialTheme.typography.bodySmall, Modifier.widthIn(max = 180.dp))
                        StarRating(rating, size = 17.dp)
                    }
                }
            }
        }
    }
}

/**
 * A view option that opens its chooser. While the views prepare the new choice, a spinner shows
 * beside it; the button stays enabled, because disabling the focused button would move focus.
 */
@Composable
private fun OptionButton(label: String, busy: Boolean, onClick: () -> Unit) {
    Button(onClick = { if (!busy) onClick() }, modifier = Modifier.semantics { if (busy) stateDescription = "Updating" }) {
        if (busy) { BusyIndicator(16.dp); Spacer(Modifier.width(8.dp)) }
        Text("$label ▾")
    }
}

/** Opens the reader picker; shows the selected reader's photo and name. */
@Composable
private fun ReaderButton(state: LibraryState, artwork: ArtworkRepository, onClick: () -> Unit) {
    val label = state.selectedReader()?.let { "Reader: ${it.name}" } ?: "Choose reader"
    Button(onClick = onClick, modifier = Modifier.semantics { contentDescription = label }) {
        val reader = state.selectedReader()
        if (reader == null) Text("Choose reader")
        else ReaderLabel(reader.name, reader, state, artwork, MaterialTheme.typography.labelLarge)
    }
}

/** Book Club: books both readers rated, with both reviews. Focus first enters at `entry`'s cover. */
@Composable
internal fun SharedScreen(state: LibraryState, shared: List<SharedRead>, artwork: ArtworkRepository, model: BookwormsViewModel, entry: Book? = null, sorting: Boolean = false, open: (Book) -> Unit) {
    var picker by remember { mutableStateOf(false) }
    var ordering by remember { mutableStateOf(false) }
    val start = remember { shared.firstOrNull { it.book.isEntry(entry) }?.book }
    val shelfFocus = remember { FocusRequester() }
    var selectedId by rememberSaveable { mutableStateOf(start?.id) }
    val selected = shared.firstOrNull { it.book.id == selectedId } ?: shared.firstOrNull()
    Column(Modifier.fillMaxSize().entryFocus(shelfFocus.takeIf { start != null }), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            BookText(selected?.book?.title.orEmpty(), selected?.book, modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            ReaderButton(state, artwork) { picker = true }
            OptionButton(state.preferences.sharedSort.label(), busy = sorting) { ordering = true }
        }
        SocialStatus(state, Destination.SHARED)
        if (selected == null) SocialEmpty(state, "Book Club", "Books both readers have rated appear here. Choose a followed reader, then refresh if needed.")
        else {
            // Down from a cover reaches the first review action; the row's focus restorer brings Up back.
            val reviewFocus = remember { FocusRequester() }
            val firstReview = listOf(selected.mine, selected.theirs).indexOfFirst { !it.review?.text.isNullOrBlank() }
            Spacer(Modifier.height(8.dp))
            // Covers at the tvOS size (290 points, about 145 dp) leave the reviews most of the screen.
            BookShelf(shared.map { it.book }, state, artwork, onFocus = { selectedId = it.id }, open = open, modifier = Modifier.height(BOOK_CLUB_COVER + FOCUS_ROOM + shelfBaseInset(true) + BOARD_SHADOW).focusRequester(shelfFocus),
                compact = true, downTo = reviewFocus.takeIf { firstReview >= 0 }, entryKey = start?.key())
            Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                Column(Modifier.weight(1f).fillMaxHeight().background(MaterialTheme.colorScheme.surface, RoundedCornerShape(12.dp)).padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        ReaderLabel("You", state.social?.owner, state, artwork)
                        StarRating(selected.mine.rating)
                        LikesLabel(selected.mine.likes)
                    }
                    ReviewPreview(selected.mine.review, selected.book, Byline("You", state.social?.owner, selected.mine.rating, selected.mine.likes), state, artwork, state.revealsSpoilers(selected.book), Modifier.weight(1f, fill = false), reviewFocus.takeIf { firstReview == 0 })
                }
                Column(Modifier.weight(1f).fillMaxHeight().background(MaterialTheme.colorScheme.surface, RoundedCornerShape(12.dp)).padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        ReaderLabel(state.readerName() ?: "Reader", state.selectedReader(), state, artwork, modifier = Modifier.weight(1f, fill = false))
                        StarRating(selected.theirs.rating)
                        LikesLabel(selected.theirs.likes)
                    }
                    ReviewPreview(selected.theirs.review, selected.book, Byline(state.readerName() ?: "Reader", state.selectedReader(), selected.theirs.rating, selected.theirs.likes), state, artwork, state.revealsSpoilers(selected.book), Modifier.weight(1f, fill = false), reviewFocus.takeIf { firstReview == 1 })
                }
            }
        }
    }
    if (picker) ReaderDialog(state, model, artwork) { picker = false }
    if (ordering) OptionDialog("Sort shared reads by", SharedSort.entries, state.preferences.sharedSort, { it.label() }, dismiss = { ordering = false }) { choice -> model.preferences { it.copy(sharedSort = choice) }; ordering = false }
}

/**
 * Books followed readers rated highly that you haven't read, on one shelf. The caption names the
 * focused book's fans; details open with this account's reading metadata, not a fan's. Focus first
 * enters at `entry`'s cover; the shelf is the only focusable content, so it needs no redirect.
 */
@Composable
internal fun FriendsPicksScreen(state: LibraryState, picks: List<FriendPick>, artwork: ArtworkRepository, entry: Book? = null, open: (Book) -> Unit) {
    val start = remember { picks.firstOrNull { it.book.isEntry(entry) }?.book }
    var selectedId by rememberSaveable { mutableStateOf(start?.id) }
    val selected = picks.firstOrNull { it.book.id == selectedId } ?: picks.firstOrNull()
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SocialStatus(state, Destination.FRIENDS_PICKS)
        if (selected == null) {
            SocialEmpty(state, "Friends' picks", "Books that people you follow rated ${LibraryRules.PICK_MINIMUM_RATING.score()} stars or higher, and you haven't read, appear here.",
                loading = "Loading your friends' libraries…")
        } else {
            val books = remember(picks) { picks.map { it.book } }
            val byId = remember(picks) { picks.associateBy { it.book.id } }
            val photo = remember { shelfPhotos(Random.nextInt(3)).first() }
            BookShelf(books, state, artwork, onFocus = { selectedId = it.id }, open = { open(state.bookWithOwnReadingMetadata(it)) }, modifier = Modifier.weight(1f), photo = photo, entryKey = start?.key(),
                describe = { book -> byId[book.id]?.let { "${book.title}, ${book.author}. Loved by ${it.lovedBy()}. Friends' average ${it.average()} out of 5. Open details" } ?: coverDescription(book) })
            PickCaption(selected, state, artwork)
        }
    }
}

/** The focused pick's title, up to three fans, and its author with the friends' average; each cover speaks the same text. */
@Composable
private fun PickCaption(pick: FriendPick, state: LibraryState, artwork: ArtworkRepository) {
    val secondary = MaterialTheme.colorScheme.onBackground.copy(alpha = .82f)
    // Every line is a single line, so focusing another pick never moves the shelf.
    Column(Modifier.fillMaxWidth().heightIn(min = 80.dp).clearAndSetSemantics {}, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        BookText(pick.book.title, pick.book, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Loved by", style = MaterialTheme.typography.bodyMedium, color = secondary, softWrap = false)
            pick.fans.take(3).forEach { ReaderLabel(it.name, it, state, artwork, MaterialTheme.typography.bodyMedium, Modifier.weight(1f, fill = false)) }
            if (pick.fans.size > 3) Text("and ${pick.fans.size - 3} more", style = MaterialTheme.typography.bodyMedium, color = secondary, softWrap = false)
        }
        Text("${pick.book.author} · Friends' average ★${pick.average()}", style = MaterialTheme.typography.bodyMedium, color = secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** The fans as spoken: "A", "A and B", "A, B, and C", or the first three and "and N more". */
internal fun FriendPick.lovedBy(): String {
    val names = fans.take(3).map { it.name } + listOfNotNull((fans.size - 3).takeIf { it > 0 }?.let { "$it more" })
    return if (names.size <= 2) names.joinToString(" and ") else names.dropLast(1).joinToString(", ") + ", and " + names.last()
}

private fun FriendPick.average() = String.format(java.util.Locale.getDefault(), "%.1f", averageRating)

@Composable
private fun ReviewPreview(review: Review?, book: Book?, byline: Byline, state: LibraryState, artwork: ArtworkRepository, revealed: Boolean, modifier: Modifier = Modifier, focus: FocusRequester? = null, maxLines: Int = Int.MAX_VALUE) {
    var reading by remember(review) { mutableStateOf(false) }
    if (review == null || review.text.isBlank()) {
        Text("No written review", style = MaterialTheme.typography.bodyMedium)
        return
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val hidden = review.spoiler && !revealed
        // Fills the card's free height; the button opens the complete review.
        BookText(if (hidden) "This review contains spoilers." else review.text, book, style = MaterialTheme.typography.bodyMedium, maxLines = maxLines, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        Button(onClick = { reading = true }, modifier = if (focus != null) Modifier.focusRequester(focus) else Modifier) { Text(if (hidden) "Reveal spoilers" else "Read review") }
    }
    // Revealing is the spoiler confirmation; the review opens with spoilers shown.
    if (reading) LongTextDialog(review.text, dismiss = { reading = false }, book = book) { BylineRow(byline, state, artwork) }
}

/**
 * Text that takes focus, so D-pad scrolling and TalkBack reach it. A soft platter, not an outline,
 * marks focus. With `maxLines`, the text ends in an ellipsis and `onOverflow` reports whether it
 * was cut short. Text about `book`, such as its description, is lettered as [BookText].
 */
@Composable
internal fun FocusableParagraph(
    text: String, modifier: Modifier = Modifier, style: TextStyle = MaterialTheme.typography.bodyLarge,
    maxLines: Int = Int.MAX_VALUE, onOverflow: (Boolean) -> Unit = {}, book: Book? = null,
) {
    var focused by remember { mutableStateOf(false) }
    BookText(text, book, style = style, maxLines = maxLines, overflow = TextOverflow.Ellipsis, onTextLayout = { onOverflow(it.hasVisualOverflow) },
        modifier = modifier.fillMaxWidth()
            .background(LocalContentColor.current.copy(alpha = if (focused) .12f else 0f), RoundedCornerShape(10.dp))
            .onFocusChanged { focused = it.isFocused }.focusable().padding(8.dp))
}

@Composable
internal fun StatusPanel(title: String, body: String) {
    Column(Modifier.fillMaxWidth().padding(vertical = 36.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(title, style = MaterialTheme.typography.headlineSmall)
        FocusableParagraph(body)
    }
}

/** Explains a failed social load. Manual sync lives only in Settings. */
@Composable
private fun SocialStatus(state: LibraryState, destination: Destination) {
    state.socialErrors[destination]?.let { error ->
        Text("$error To try again, choose Settings → Sources → Sync now.", modifier = Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun SocialEmpty(state: LibraryState, title: String, message: String, loading: String = "Loading your reading activity…") {
    val hardcover = state.configurations.firstOrNull { it.source == Source.HARDCOVER }
    val explanation = when {
        state.isRefreshing -> loading
        hardcover != null && !hardcover.enabled -> "Hardcover is disabled. Enable it in Settings → Sources to show your reading activity."
        hardcover?.requiresVerification == true -> "Select Reconnect Hardcover in Settings → Sources to load reading activity."
        else -> message
    }
    StatusPanel(title, explanation)
}
/** Social books carry another reader's metadata; detail labels always describe this account. */
internal fun LibraryState.bookWithOwnReadingMetadata(book: Book): Book {
    val isHardcover = Source.HARDCOVER in book.sources
    val own = books.firstOrNull { isHardcover && Source.HARDCOVER in it.sources && it.id == book.id }
    val rated = if (own == null) social?.ownBooks?.firstOrNull {
        isHardcover && Source.HARDCOVER in it.book.sources && it.book.id == book.id
    } else null
    return book.copy(
        personalRating = own?.personalRating ?: rated?.rating,
        finishedDate = own?.finishedDate ?: rated?.readAt,
        isRead = own?.isRead ?: (rated?.readAt != null),
        isOwned = own?.isOwned ?: false,
        isReading = own?.isReading ?: false, progress = own?.progress, startedDate = own?.startedDate,
    )
}

/** Spoilers show automatically only when the user opted in and has read the book on Hardcover. */
internal fun LibraryState.revealsSpoilers(book: Book?) =
    preferences.spoilersForRead && book != null && bookWithOwnReadingMetadata(book).isRead

/** Whether this is the book `entry` opened details for. A details copy from a social view keeps the ID and a shared source. */
internal fun Book.isEntry(entry: Book?) = entry != null && id == entry.id && sources.any(entry.sources::contains)

/**
 * With `target`, makes a view a focus group that focus first enters at `target`, the book whose
 * details reopened over the view after a filtered shelf; later entries restore the last focused item.
 * While details are open, the cover that opened them takes `target`'s place, so closing them returns
 * there. Callers pass `target` for the whole time the view is composed, or never.
 */
internal fun Modifier.entryFocus(target: FocusRequester?) = if (target == null) this else composed {
    focusRestorer(LocalDetailsReturn.current ?: target).focusGroup()
}

internal fun LibraryState.selectedReader() = social?.following?.firstOrNull { it.id == preferences.readerId }
internal fun LibraryState.readerName() = selectedReader()?.name
internal fun Book.key() = "${sources.sortedBy { it.name }.joinToString { it.name }}:$id"
internal fun Double.score(): String = if (this % 1.0 == 0.0) toInt().toString() else String.format(java.util.Locale.ROOT, "%.1f", this)
internal fun gay.ian.bookworms.domain.Collection.label() = when (this) { gay.ian.bookworms.domain.Collection.READ -> "Default"; gay.ian.bookworms.domain.Collection.OWNED -> "Owned"; gay.ian.bookworms.domain.Collection.ALL -> "All books" }
internal fun ComparisonOrder.label() = when (this) { ComparisonOrder.RATING -> "Top rated · All time"; ComparisonOrder.RECENT -> "Recently read" }
internal fun SharedSort.label() = when (this) { SharedSort.AGREEMENT -> "Rating agreement"; SharedSort.DISAGREEMENT -> "Rating disagreement" }
internal fun Sort.label() = when (this) { Sort.DATE_READ -> "Date read"; Sort.RATING -> "Rating"; Sort.YEAR -> "Publication year"; Sort.TITLE -> "Title"; Sort.AUTHOR -> "Author"; Sort.LENGTH -> "Length"; Sort.HOT_TAKES -> "Hot takes" }
internal fun ProgressStyle.label() = when (this) { ProgressStyle.HIDDEN -> "Don't show"; ProgressStyle.HORIZONTAL -> "Horizontal"; ProgressStyle.VERTICAL -> "Vertical" }
