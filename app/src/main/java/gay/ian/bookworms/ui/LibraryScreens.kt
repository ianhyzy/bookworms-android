@file:OptIn(androidx.tv.material3.ExperimentalTvMaterial3Api::class, androidx.compose.ui.ExperimentalComposeUiApi::class)

package gay.ian.bookworms.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.tv.material3.*
import coil3.compose.AsyncImage
import gay.ian.bookworms.domain.*
import java.io.File
import kotlin.random.Random

@Composable
internal fun ShelfScreen(state: LibraryState, books: List<Book>, artwork: ArtworkRepository, open: (Book) -> Unit) {
    if (books.isEmpty()) {
        if (state.configurations.isNotEmpty() && state.configurations.none { it.enabled }) {
            StatusPanel("Your sources are disabled", "Enable a source in Settings → Sources to show its books and reading activity.")
        } else StatusPanel("No books in this collection", "Choose another shelf filter in Settings, or connect a source to bring your library to the TV.")
        return
    }
    var selectedId by rememberSaveable { mutableLongStateOf(books.first().id) }
    val selected = books.firstOrNull { it.id == selectedId } ?: books.first()
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("${state.preferences.collection.label()} · ${state.preferences.sort.label()}${if (state.preferences.reversed) " · Reversed" else ""}", style = MaterialTheme.typography.labelLarge)
            Text("${books.size} books${if (state.isPreparingArtwork) " · Preparing covers…" else ""}", style = MaterialTheme.typography.labelMedium)
        }
        Spacer(Modifier.height(12.dp))
        // A new photo each time the view appears.
        val photo = remember { shelfPhotos(Random.nextInt(3)).first() }
        BookShelf(books, state, artwork, onFocus = { selectedId = it.id }, open = open, modifier = Modifier.weight(1f), photo = photo)
        Spacer(Modifier.height(12.dp))
        Text(selected.title, style = MaterialTheme.typography.headlineSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(selected.author, style = MaterialTheme.typography.titleMedium)
        ReadingLine(selected, state.preferences.dateStyle, selected.genres.firstOrNull { it.isNotBlank() })
    }
}

/**
 * A row of covers standing on a shelf board. `columns` gives every cover the same column width,
 * so two rows of the same height line their books up. When every book fits and at least 40% of
 * the row stays empty, `photo` stands in the empty space.
 */
@Composable
internal fun BookShelf(
    books: List<Book>, state: LibraryState, artwork: ArtworkRepository,
    open: (Book) -> Unit, modifier: Modifier = Modifier,
    onFocus: (Book) -> Unit = {}, compact: Boolean = false,
    columns: Boolean = false, photo: Int? = null,
) {
    val list = rememberLazyListState()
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
        val coverHeight = (maxHeight - 14.dp - base).coerceIn(64.dp, if (compact) 180.dp else 320.dp)
        ShelfBoard(Modifier.align(Alignment.BottomCenter), compact)
        LazyRow(
            state = list,
            modifier = Modifier.fillMaxSize().focusRestorer().focusGroup(),
            contentPadding = PaddingValues(start = 8.dp, end = 8.dp, top = 14.dp, bottom = base),
            horizontalArrangement = Arrangement.spacedBy(24.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            items(books, key = { it.key() }) { book ->
                CoverCard(book, state, artwork, coverHeight, onClick = { open(book) }, onFocus = { onFocus(book) }, columnWidth = if (columns) coverHeight * 2 / 3 else null)
            }
        }
        if (photo != null && emptyPixels > 0) {
            ShelfPhoto(photo, coverHeight, Modifier.align(Alignment.BottomEnd).padding(bottom = base).width(with(LocalDensity.current) { emptyPixels.toDp() }))
        }
    }
}

/** The height of the board's shadow on the wall, below its front edge. */
private val BOARD_SHADOW = 8.dp

/**
 * A focusable cover at `height`, keeping its proportions. With `columnWidth`, the cover stands on
 * the shelf, centered in a column of that width, and wider covers shrink to fit it. A soft contact
 * shadow marks where the base meets the board; it lightens while focus lifts the cover.
 */
@Composable
private fun CoverCard(
    book: Book, state: LibraryState, artwork: ArtworkRepository,
    height: androidx.compose.ui.unit.Dp, onClick: () -> Unit, onFocus: () -> Unit,
    description: String = "${book.title}, ${book.author}. Open details",
    columnWidth: androidx.compose.ui.unit.Dp? = null,
    onShelf: Boolean = true,
) {
    val path = artwork.cachedPath(book, state.configurations)
    val ratio by produceState(2f / 3f, path) {
        value = withContext(Dispatchers.IO) {
            if (path == null) 2f / 3f else {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(path, bounds)
                if (bounds.outWidth > 0 && bounds.outHeight > 0) bounds.outWidth.toFloat() / bounds.outHeight else 2f / 3f
            }
        }
    }
    var focused by remember { mutableStateOf(false) }
    val motion = LocalMotionEnabled.current
    val width = minOf(height * ratio, columnWidth ?: height * ratio)
    Box(Modifier.width(columnWidth ?: width).height(height), contentAlignment = Alignment.BottomCenter) {
        Card(
            onClick = onClick,
            shape = CardDefaults.shape(shape = RectangleShape),
            colors = CardDefaults.colors(containerColor = Color.Transparent, focusedContainerColor = Color.Transparent, pressedContainerColor = Color.Transparent),
            border = CardDefaults.border(focusedBorder = Border(BorderStroke(2.dp, MaterialTheme.colorScheme.primary), inset = (-4).dp, shape = RectangleShape)),
            scale = CardDefaults.scale(focusedScale = if (motion) 1.035f else 1f),
            modifier = Modifier.size(width, width / ratio)
                .drawBehind { if (onShelf) contactShadow(if (focused && motion) .45f else 1f) }
                .onFocusChanged { focused = it.isFocused; if (it.isFocused) onFocus() }
                .semantics { contentDescription = description },
        ) { BookArtwork(book, state, artwork, Modifier.fillMaxSize()) }
    }
}

/** An elliptical gradient under the base; a gradient, not a blur, so it is cheap to draw. */
private fun DrawScope.contactShadow(alpha: Float) {
    val width = size.width * 1.12f
    val height = maxOf(8.dp.toPx(), size.height * .045f)
    val center = Offset(size.width / 2, size.height)
    scale(1f, height / width, pivot = center) {
        drawCircle(Brush.radialGradient(listOf(Color.Black.copy(alpha = .4f * alpha), Color.Transparent), center, width / 2), width / 2, center)
    }
}

@Composable
internal fun BookArtwork(book: Book, state: LibraryState, artwork: ArtworkRepository, modifier: Modifier = Modifier) {
    val path = artwork.cachedPath(book, state.configurations)
    Box(modifier, contentAlignment = Alignment.Center) {
        if (path != null) {
            AsyncImage(model = File(path), contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        } else {
            val hue = (book.title.hashCode().toLong().let { if (it < 0) -it else it } % 360).toFloat()
            BoxWithConstraints(Modifier.fillMaxSize().background(Color.hsv(hue, .36f, .46f))) {
                val scale = (maxWidth.value / 160f).coerceAtMost(1f)
                // This is lettering on substitute cover artwork; accessible book text lives outside it.
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 1f)) {
                    Column(Modifier.fillMaxSize().padding(12.dp * scale), verticalArrangement = Arrangement.SpaceBetween) {
                        Text(book.author.uppercase(), color = Color.White.copy(alpha = .85f), fontSize = (12 * scale).sp, lineHeight = (16 * scale).sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(book.title, color = Color.White, fontWeight = FontWeight.Bold, fontSize = (18 * scale).sp, lineHeight = (24 * scale).sp, maxLines = 4, overflow = TextOverflow.Ellipsis)
                        Text(if (state.sample) "BOOKWORMS\nSAMPLE EDITION" else "COVER UNAVAILABLE", color = Color.White.copy(alpha = .75f), fontSize = (10 * scale).sp, lineHeight = (14 * scale).sp, maxLines = 2)
                    }
                }
            }
        }
    }
}

/** Shows followed readers' activity four cards per screen, with complete titles. */
@Composable
internal fun FollowingScreen(state: LibraryState, artwork: ArtworkRepository, model: BookwormsViewModel, open: (Book) -> Unit) {
    val activities = state.social?.activities.orEmpty().take(20)
    var selectedId by rememberSaveable { mutableStateOf<Long?>(null) }
    val selected = activities.firstOrNull { it.id == selectedId } ?: activities.firstOrNull()
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SocialStatus(state, Destination.FOLLOWING, model)
        if (selected == null) {
            SocialEmpty(state, "Following", "Activities from readers you follow appear here after a Hardcover refresh.")
        } else {
            Text("Latest from your readers", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onBackground.copy(alpha = .65f))
            BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
                val gap = 24.dp
                val cardWidth = (maxWidth - gap * 3 - 16.dp) / 4
                val coverHeight = (maxHeight * .55f).coerceIn(72.dp, 240.dp)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(gap), contentPadding = PaddingValues(8.dp, 14.dp), modifier = Modifier.fillMaxSize().focusRestorer().focusGroup()) {
                    items(activities, key = { it.id }) { activity ->
                        val book = activity.book
                        Column(Modifier.width(cardWidth), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Box(Modifier.height(coverHeight), contentAlignment = Alignment.BottomStart) {
                                if (book != null) CoverCard(book, state, artwork, coverHeight,
                                    onClick = { open(state.bookWithOwnReadingMetadata(book)) }, onFocus = { selectedId = activity.id },
                                    description = "${activity.reader.name}: ${activity.summary}, ${book.title}. Open details", onShelf = false)
                                else Button(onClick = { selectedId = activity.id }, modifier = Modifier.fillMaxWidth().onFocusChanged { if (it.isFocused) selectedId = activity.id }) {
                                    Text("${activity.reader.name}: ${activity.summary}", maxLines = 4, overflow = TextOverflow.Ellipsis)
                                }
                            }
                            book?.let { Text(it.title, style = MaterialTheme.typography.titleMedium) }
                            ReaderLabel("${activity.reader.name} · ${activity.summary}", activity.reader, state, artwork, MaterialTheme.typography.bodyMedium)
                            Text(listOfNotNull(activity.rating?.let { "Rated ${it.score()} / 5" }, activity.likes?.let { "$it likes" },
                                activity.createdAt.takeIf { it.isNotBlank() }?.let(state.preferences.dateStyle::format)).joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onBackground.copy(alpha = .65f))
                        }
                    }
                }
            }
            ReviewPreview(selected.review, "${selected.reader.name}'s review", state.revealsSpoilers(selected.book))
        }
    }
}

/**
 * Your rated books and one followed reader's, in two rows whose equal columns line up. The caption
 * describes the book selected in the row last focused, with both readers' ratings.
 */
@Composable
internal fun ComparisonScreen(state: LibraryState, data: DisplayCollections, artwork: ArtworkRepository, model: BookwormsViewModel, open: (Book) -> Unit) {
    var picker by remember { mutableStateOf(false) }
    var mineId by rememberSaveable { mutableStateOf<Long?>(null) }
    var theirsId by rememberSaveable { mutableStateOf<Long?>(null) }
    var theirRowActive by rememberSaveable { mutableStateOf(false) }
    val mine = data.mine.firstOrNull { it.book.id == mineId } ?: data.mine.firstOrNull()
    val theirs = data.theirs.firstOrNull { it.book.id == theirsId } ?: data.theirs.firstOrNull()
    val reader = state.selectedReader()
    // Different photos on the two shelves, chosen again each time the view appears.
    val photos = remember { shelfPhotos(Random.nextInt(3)) }
    val empty = data.mine.isEmpty() && data.theirs.isEmpty()
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // The controls share the first row label's line so the two shelves keep their height.
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (empty) Spacer(Modifier.weight(1f)) else ReaderLabel("You", state.social?.owner, state, artwork, modifier = Modifier.weight(1f))
            ReaderButton(state, artwork) { picker = true }
            Button(onClick = { model.preferences { it.copy(comparisonOrder = if (it.comparisonOrder == ComparisonOrder.RATING) ComparisonOrder.RECENT else ComparisonOrder.RATING) } }) {
                Text(if (state.preferences.comparisonOrder == ComparisonOrder.RATING) "Top rated · All time" else "Recently read")
            }
        }
        SocialStatus(state, Destination.COMPARISON, model)
        if (empty) SocialEmpty(state, "Compare your shelves", "Choose a reader you follow to compare rated books. A Hardcover connection is required.")
        else {
            if (data.mine.isEmpty()) Text("No rated books available.")
            else BookShelf(data.mine.map { it.book.copy(personalRating = it.rating) }, state, artwork, onFocus = { mineId = it.id; theirRowActive = false }, open = open, modifier = Modifier.weight(1f), compact = true, columns = true, photo = photos[0])
            ReaderLabel(reader?.name ?: "Choose a reader", reader, state, artwork, modifier = Modifier.padding(top = 4.dp))
            if (data.theirs.isEmpty()) Text("No rated books available for this reader.")
            else BookShelf(data.theirs.map { it.book }, state, artwork, onFocus = { theirsId = it.id; theirRowActive = true }, open = { open(state.bookWithOwnReadingMetadata(it)) }, modifier = Modifier.weight(1f), compact = true, columns = true, photo = photos[1])
            ComparisonCaption(state, artwork, if (theirRowActive) theirs else mine, reader)
        }
    }
    if (picker) ReaderDialog(state, model, artwork) { picker = false }
}

/** The selected book's title, author, and reading line, beside both readers' star ratings. */
@Composable
private fun ComparisonCaption(state: LibraryState, artwork: ArtworkRepository, selected: RatedBook?, reader: Reader?) {
    val ratings = remember(state.social, state.preferences.readerId) {
        state.social?.ownBooks.orEmpty().associate { it.book.id to it.rating } to
            state.social?.readerBooks?.get(state.preferences.readerId).orEmpty().associate { it.book.id to it.rating }
    }
    Row(Modifier.fillMaxWidth().height(100.dp), horizontalArrangement = Arrangement.spacedBy(32.dp), verticalAlignment = Alignment.Top) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val book = selected?.book?.let { it.copy(finishedDate = it.finishedDate ?: selected.readAt) }
            Text(book?.title ?: "Select a book", style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            book?.let {
                Text(it.author, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onBackground.copy(alpha = .82f))
                ReadingLine(it, state.preferences.dateStyle)
            }
        }
        if (selected != null) {
            Column(Modifier.background(MaterialTheme.colorScheme.surface.copy(alpha = .85f), RoundedCornerShape(20.dp)).padding(horizontal = 20.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                listOf("You" to state.social?.owner, (reader?.name ?: "Reader") to reader).forEachIndexed { index, (name, person) ->
                    val rating = if (index == 0) ratings.first[selected.book.id] else ratings.second[selected.book.id]
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        ReaderLabel(name, person, state, artwork, MaterialTheme.typography.titleSmall, Modifier.widthIn(max = 220.dp))
                        StarRating(rating)
                    }
                }
            }
        }
    }
}

/** Opens the reader picker; shows the selected reader's photo and name. */
@Composable
private fun ReaderButton(state: LibraryState, artwork: ArtworkRepository, onClick: () -> Unit) {
    Button(onClick = onClick) {
        val reader = state.selectedReader()
        if (reader == null) Text("Choose reader")
        else ReaderLabel(reader.name, reader, state, artwork, MaterialTheme.typography.labelLarge)
    }
}

@Composable
internal fun SharedScreen(state: LibraryState, shared: List<SharedRead>, artwork: ArtworkRepository, model: BookwormsViewModel, open: (Book) -> Unit) {
    var picker by remember { mutableStateOf(false) }
    var selectedId by rememberSaveable { mutableStateOf<Long?>(null) }
    val selected = shared.firstOrNull { it.book.id == selectedId } ?: shared.firstOrNull()
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(selected?.book?.title.orEmpty(), modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            ReaderButton(state, artwork) { picker = true }
            Button(onClick = { model.preferences { it.copy(sharedSort = if (it.sharedSort == SharedSort.AGREEMENT) SharedSort.DISAGREEMENT else SharedSort.AGREEMENT) } }) {
                Text(if (state.preferences.sharedSort == SharedSort.AGREEMENT) "Rating agreement" else "Rating disagreement")
            }
        }
        SocialStatus(state, Destination.SHARED, model)
        if (selected == null) SocialEmpty(state, "Find your shared reads", "Books both readers have rated appear here. Choose a followed reader, then refresh if needed.")
        else {
            BookShelf(shared.map { it.book }, state, artwork, onFocus = { selectedId = it.id }, open = open, modifier = Modifier.weight(1f), compact = true)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                Column(Modifier.weight(1f).background(MaterialTheme.colorScheme.surface, RoundedCornerShape(12.dp)).padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        ReaderLabel("You", state.social?.owner, state, artwork)
                        StarRating(selected.mine.rating)
                    }
                    ReviewPreview(selected.mine.review, "Your review", state.revealsSpoilers(selected.book))
                }
                Column(Modifier.weight(1f).background(MaterialTheme.colorScheme.surface, RoundedCornerShape(12.dp)).padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        ReaderLabel(state.readerName() ?: "Reader", state.selectedReader(), state, artwork, modifier = Modifier.weight(1f, fill = false))
                        StarRating(selected.theirs.rating)
                    }
                    ReviewPreview(selected.theirs.review, "${state.readerName() ?: "Reader"}'s review", state.revealsSpoilers(selected.book))
                }
            }
        }
    }
    if (picker) ReaderDialog(state, model, artwork) { picker = false }
}

@Composable
private fun ReviewPreview(review: Review?, label: String, revealed: Boolean) {
    var reading by remember(review) { mutableStateOf(false) }
    if (review == null || review.text.isBlank()) {
        Text("No written review", style = MaterialTheme.typography.bodyMedium)
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val hidden = review.spoiler && !revealed
        Text(if (hidden) "This review contains spoilers." else review.text, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Button(onClick = { reading = true }) { Text(if (hidden) "Reveal spoilers" else "Read review") }
    }
    if (reading) {
        val closeFocus = remember { FocusRequester() }
        TvDialog(dismiss = { reading = false }) {
            Text(label, style = MaterialTheme.typography.headlineSmall)
            Button(onClick = { reading = false }, modifier = Modifier.focusRequester(closeFocus)) { Text(if (review.spoiler && !revealed) "Hide spoilers" else "Close review") }
            review.text.chunked(550).forEach { FocusableParagraph(it) }
        }
        LaunchedEffect(Unit) { closeFocus.requestFocus() }
    }
}

@Composable
internal fun FocusableParagraph(text: String, modifier: Modifier = Modifier, style: TextStyle = MaterialTheme.typography.bodyLarge) {
    var focused by remember { mutableStateOf(false) }
    Text(text, style = style, modifier = modifier.fillMaxWidth()
        .border(if (focused) 2.dp else 0.dp, if (focused) MaterialTheme.colorScheme.primary else Color.Transparent, RoundedCornerShape(6.dp))
        .onFocusChanged { focused = it.isFocused }.focusable().padding(8.dp))
}

@Composable
internal fun StatusPanel(title: String, body: String) {
    Column(Modifier.fillMaxWidth().padding(vertical = 36.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(title, style = MaterialTheme.typography.headlineSmall)
        FocusableParagraph(body)
    }
}

@Composable
private fun SocialStatus(state: LibraryState, destination: Destination, model: BookwormsViewModel) {
    state.socialErrors[destination]?.let { error ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(error, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            Button(onClick = model::refresh, enabled = !state.isRefreshing) { Text("Retry") }
        }
    }
}

@Composable
private fun SocialEmpty(state: LibraryState, title: String, message: String) {
    val hardcover = state.configurations.firstOrNull { it.source == Source.HARDCOVER }
    val explanation = when {
        state.isRefreshing -> "Loading your reading activity…"
        hardcover != null && !hardcover.enabled -> "Hardcover is disabled. Enable it in Settings → Sources to show your reading activity."
        hardcover?.requiresVerification == true -> "Verify your Hardcover account in Settings → Sources to load reading activity."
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
    )
}

/** Spoilers show automatically only when the user opted in and has read the book on Hardcover. */
internal fun LibraryState.revealsSpoilers(book: Book?) =
    preferences.spoilersForRead && book != null && bookWithOwnReadingMetadata(book).isRead

internal fun LibraryState.selectedReader() = social?.following?.firstOrNull { it.id == preferences.readerId }
internal fun LibraryState.readerName() = selectedReader()?.name
internal fun Book.key() = "${sources.sortedBy { it.name }.joinToString { it.name }}:$id"
internal fun Double.score(): String = if (this % 1.0 == 0.0) toInt().toString() else String.format(java.util.Locale.ROOT, "%.1f", this)
internal fun gay.ian.bookworms.domain.Collection.label() = when (this) { gay.ian.bookworms.domain.Collection.READ -> "Read"; gay.ian.bookworms.domain.Collection.OWNED -> "Owned"; gay.ian.bookworms.domain.Collection.ALL -> "All books" }
internal fun Sort.label() = when (this) { Sort.DATE_READ -> "Date read"; Sort.RATING -> "Rating"; Sort.YEAR -> "Publication year"; Sort.TITLE -> "Title"; Sort.AUTHOR -> "Author"; Sort.LENGTH -> "Length" }
