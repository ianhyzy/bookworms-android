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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.TabletAndroid
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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

@Composable
internal fun ShelfScreen(state: LibraryState, books: List<Book>, artwork: ArtworkRepository, open: (Book) -> Unit) {
    if (books.isEmpty()) {
        if (state.configurations.isNotEmpty() && state.configurations.none { it.enabled }) {
            StatusPanel("Your sources are disabled", "Enable a source in Settings → Library sources to show its books and reading activity.")
        } else StatusPanel("No books in this collection", "Choose another shelf filter in Settings, or connect a source to bring your library to the TV.")
        return
    }
    var selectedId by rememberSaveable { mutableLongStateOf(books.first().id) }
    val selected = books.firstOrNull { it.id == selectedId } ?: books.first()
    Column(Modifier.fillMaxSize().focusRestorer().focusGroup()) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("${LibraryRules.collection(state.books, state.preferences).label()} · ${state.preferences.sort.label()}${if (state.preferences.reversed) " · Reversed" else ""}", style = MaterialTheme.typography.labelLarge)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (state.isRefreshing || state.isPreparingArtwork) {
                    LoadingSpinner(Modifier.size(12.dp), strokeWidth = 2.dp)
                }
                val statusDetail = when {
                    state.isRefreshing -> " · Syncing library…"
                    state.isPreparingArtwork -> " · Preparing covers…"
                    else -> ""
                }
                Text("${books.size} books$statusDetail", style = MaterialTheme.typography.labelMedium)
            }
        }
        Spacer(Modifier.height(12.dp))
        BookShelf(books, state, artwork, onFocus = { selectedId = it.id }, open = open, modifier = Modifier.weight(1f), progress = state.preferences.progressBars)
        Spacer(Modifier.height(12.dp))
        ShelfCaption(selected, state)
    }
}

/** Title, author and caption line; a current read adds "(Currently Reading)" and Hot Takes shows both ratings. */
@Composable
internal fun ShelfCaption(book: Book, state: LibraryState) {
    Text(book.title + if (book.isReading) " (Currently Reading)" else "", style = MaterialTheme.typography.headlineSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
    Text(book.author, style = MaterialTheme.typography.titleMedium)
    if (state.preferences.sort == Sort.HOT_TAKES && LibraryRules.hotTake(book) != null)
        Text("You ★${book.personalRating!!.score()} · Community ★${String.format(java.util.Locale.ROOT, "%.1f", book.communityRating)}", style = MaterialTheme.typography.bodyMedium)
    BookCaptionLine(book, state.preferences.dateFormat)
}

/** My Shelf narrowed to one author or genre, over book details. Back returns to the details. */
@Composable
internal fun FilteredShelf(filter: ShelfFilter, state: LibraryState, artwork: ArtworkRepository, open: (Book) -> Unit, clear: () -> Unit, dismiss: () -> Unit) {
    val books = remember(filter, state.books, state.preferences) { LibraryRules.select(state.books.filter(filter::matches), state.preferences) }
    var selectedId by rememberSaveable(filter) { mutableStateOf<Long?>(null) }
    val selected = books.firstOrNull { it.id == selectedId } ?: books.firstOrNull()
    val shelfFocus = remember { FocusRequester() }
    androidx.compose.ui.window.Dialog(onDismissRequest = dismiss, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground) {
            Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).padding(horizontal = 48.dp, vertical = 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(if (filter.kind == ShelfFilter.Kind.AUTHOR) "My Shelf · ${filter.value}" else "My Shelf · Genre: ${filter.value}", style = MaterialTheme.typography.headlineSmall)
                if (books.isEmpty()) StatusPanel("No books on this shelf", "My Shelf's collection choice leaves out every book for this filter.")
                else BookShelf(books, state, artwork, onFocus = { selectedId = it.id }, open = open, modifier = Modifier.weight(1f),
                    progress = state.preferences.progressBars, firstFocus = shelfFocus)
                selected?.let { ShelfCaption(it, state) }
                Button(onClick = clear, modifier = Modifier.semantics { contentDescription = "Clear ${filter.value} and show all of My Shelf" }) { Text("✕ ${filter.value}") }
                // The first cover takes focus, so Select opens it without pointing the remote first.
                InitialDialogFocus(filter, shelfFocus)
            }
        }
    }
}

/** Books followed readers rated 4 stars or higher that you haven't read, on one shelf. */
@Composable
internal fun FriendsPicksScreen(state: LibraryState, picks: List<FriendPick>, artwork: ArtworkRepository, model: BookwormsViewModel, open: (Book) -> Unit) {
    var selectedId by rememberSaveable { mutableStateOf<Long?>(null) }
    val selected = picks.firstOrNull { it.book.id == selectedId } ?: picks.firstOrNull()
    Column(Modifier.fillMaxSize().focusRestorer().focusGroup(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SocialStatus(state, Destination.FRIENDS_PICKS, model)
        if (selected == null) SocialEmpty(state, "Friends' Picks", if (state.social?.following.isNullOrEmpty())
            "Books readers you follow rate 4 stars or higher appear here once their libraries load."
            else "Loading the libraries of readers you follow. Books they rate 4 stars or higher that you haven't read appear here.")
        else {
            BookShelf(remember(picks) { picks.map { it.book } }, state, artwork, onFocus = { selectedId = it.id }, open = { open(state.bookWithOwnReadingMetadata(it)) }, modifier = Modifier.weight(1f))
            Text(selected.book.title, style = MaterialTheme.typography.headlineSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text("Loved by ${selected.readers.take(3).joinToString { it.name }}${if (selected.readers.size > 3) " and ${selected.readers.size - 3} more" else ""}",
                style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("${selected.book.author} · Friends' average ★${String.format(java.util.Locale.ROOT, "%.1f", selected.average)}", style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** Format icons, the most-tagged English genre and the finish date, as on My Shelf and Year in Review. */
@Composable
internal fun BookCaptionLine(book: Book, dateFormat: DateFormat) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FormatIcons(book)
        Text(listOfNotNull(book.formatLabel, book.englishGenres(1).firstOrNull(), book.finishedDate?.let { "Finished ${book.finishedLabel(dateFormat)}" }).joinToString("   •   "),
            style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/** One icon per format the book was read in; the adjacent text names the format for TalkBack. */
@Composable
internal fun FormatIcons(book: Book, size: androidx.compose.ui.unit.Dp = 18.dp) {
    book.formatParts.forEach { part ->
        Icon(formatIcon(part), contentDescription = null, modifier = Modifier.size(size))
    }
}

internal fun formatIcon(format: String) = when (format) {
    "Audiobook" -> Icons.Default.Headphones
    "Ebook" -> Icons.Default.TabletAndroid
    else -> Icons.AutoMirrored.Filled.MenuBook
}

@Composable
internal fun BookShelf(
    books: List<Book>, state: LibraryState, artwork: ArtworkRepository,
    open: (Book) -> Unit, modifier: Modifier = Modifier,
    onFocus: (Book) -> Unit = {}, compact: Boolean = false, progress: ProgressBars = ProgressBars.HIDDEN,
    firstFocus: FocusRequester? = null,
) {
    val list = rememberLazyListState()
    BoxWithConstraints(modifier.fillMaxWidth()) {
        // A crowded screen (large text) can leave no room; a zero-height card can't draw its focus border.
        if (maxHeight < 48.dp) return@BoxWithConstraints
        val coverHeight = (maxHeight - 28.dp).coerceIn(64.dp, if (compact) 180.dp else 320.dp)
        LazyRow(
            state = list,
            modifier = Modifier.fillMaxSize().focusRestorer().focusGroup(),
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(24.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            items(books, key = { it.key() }) { book ->
                CoverCard(book, state, artwork, coverHeight, onClick = { open(book) }, onFocus = { onFocus(book) }, linkTabUp = !compact, progress = progress,
                    focusRequester = firstFocus?.takeIf { book.key() == books.first().key() })
            }
        }
    }
}

@Composable
private fun CoverCard(
    book: Book, state: LibraryState, artwork: ArtworkRepository,
    height: androidx.compose.ui.unit.Dp, onClick: () -> Unit, onFocus: () -> Unit,
    description: String = "${book.title}, ${book.author}${book.progress?.takeIf { book.isReading }?.let { ", ${(it * 100).toInt()}% read" }.orEmpty()}. Open details",
    linkTabUp: Boolean = false,
    progress: ProgressBars = ProgressBars.HIDDEN,
    focusRequester: FocusRequester? = null,
) {
    val path = artwork.cachedPath(book, state.configurations)
    // Prepared covers carry a known ratio; decoding here would resize the card after its first layout.
    val known = path?.let(artwork::cachedAspectRatio)
    val ratio by produceState(known ?: 2f / 3f, path) {
        if (known == null && path != null) value = withContext(Dispatchers.IO) {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            if (bounds.outWidth > 0 && bounds.outHeight > 0) bounds.outWidth.toFloat() / bounds.outHeight else 2f / 3f
        }
    }
    val tabFocus = if (linkTabUp) LocalSelectedTabFocus.current else null
    Card(
        onClick = onClick,
        shape = CardDefaults.shape(shape = RectangleShape),
        colors = CardDefaults.colors(containerColor = Color.Transparent, focusedContainerColor = Color.Transparent, pressedContainerColor = Color.Transparent),
        border = CardDefaults.border(focusedBorder = Border(BorderStroke(2.dp, MaterialTheme.colorScheme.primary), inset = (-4).dp, shape = RectangleShape)),
        scale = CardDefaults.scale(focusedScale = if (LocalMotionEnabled.current) 1.035f else 1f),
        modifier = Modifier.size(height * ratio, height)
            .then(if (tabFocus != null) Modifier.focusProperties { up = tabFocus } else Modifier)
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged { if (it.isFocused) onFocus() }
            .semantics { contentDescription = description },
    ) {
        Box(Modifier.fillMaxSize()) {
            BookArtwork(book, state, artwork, Modifier.fillMaxSize())
            book.progress?.takeIf { book.isReading }?.let { ProgressOverlay(it.toFloat(), progress) }
        }
    }
}

/** Vertical dims the unread part of the cover with light bleeding from the reader's place; Horizontal draws a bar along the bottom. */
@Composable
private fun BoxScope.ProgressOverlay(fraction: Float, style: ProgressBars) {
    when (style) {
        ProgressBars.HIDDEN -> Unit
        ProgressBars.VERTICAL -> Row(Modifier.matchParentSize()) {
            if (fraction > 0f) Spacer(Modifier.weight(fraction))
            if (fraction < 1f) Box(Modifier.weight(1f - fraction).fillMaxHeight().background(
                androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(Color.Black.copy(alpha = .25f), Color.Black.copy(alpha = .6f), Color.Black.copy(alpha = .6f)))))
        }
        ProgressBars.HORIZONTAL -> Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(6.dp).height(5.dp).background(Color.Black.copy(alpha = .55f), RoundedCornerShape(3.dp))) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(fraction).background(MaterialTheme.colorScheme.primary, RoundedCornerShape(3.dp)))
        }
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

@Composable
internal fun FollowingScreen(state: LibraryState, artwork: ArtworkRepository, model: BookwormsViewModel, open: (Book) -> Unit) {
    val activities = state.social?.activities.orEmpty().take(20)
    var selectedId by rememberSaveable { mutableStateOf<Long?>(null) }
    val selected = activities.firstOrNull { it.id == selectedId } ?: activities.firstOrNull()
    val tabFocus = LocalSelectedTabFocus.current
    Column(Modifier.fillMaxSize().focusRestorer().focusGroup(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SocialStatus(state, Destination.FOLLOWING, model)
        if (selected == null) {
            SocialEmpty(state, "Feed", "Activities from readers you follow appear here after a Hardcover refresh.")
        } else {
            Text("Latest from your readers", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onBackground.copy(alpha = .65f))
            BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
                val coverHeight = (maxHeight - 28.dp).coerceIn(72.dp, 260.dp)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(24.dp), contentPadding = PaddingValues(8.dp, 14.dp), modifier = Modifier.fillMaxSize().focusRestorer().focusGroup(), verticalAlignment = Alignment.CenterVertically) {
                    items(activities, key = { it.id }) { activity ->
                        val book = activity.book
                        if (book != null) CoverCard(book, state, artwork, coverHeight,
                            onClick = { open(state.bookWithOwnReadingMetadata(book)) }, onFocus = { selectedId = activity.id },
                            description = "${activity.reader.name}: ${activity.summary}, ${book.title}. Open details",
                            linkTabUp = true)
                        else Button(
                            onClick = { selectedId = activity.id },
                            modifier = Modifier
                                .width(200.dp)
                                .then(if (tabFocus != null) Modifier.focusProperties { up = tabFocus } else Modifier)
                                .onFocusChanged { if (it.isFocused) selectedId = activity.id },
                        ) {
                            Text("${activity.reader.name}: ${activity.summary}", maxLines = 4, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            Text(selected.book?.title ?: selected.summary, style = MaterialTheme.typography.headlineSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(listOfNotNull(selected.reader.name, selected.summary, selected.rating?.let { "Rated ${it.score()} / 5" }, selected.likes?.let { "$it likes" }, selected.createdAt.takeIf { it.isNotBlank() }?.let { LibraryRules.formatDate(it, state.preferences.dateFormat) }).joinToString(" · "), style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            ReviewPreview(selected.review?.forReader(state.preferences, selected.book?.let { state.bookWithOwnReadingMetadata(it).isRead } == true), "${selected.reader.name}'s review")
        }
    }
}

@Composable
internal fun ComparisonScreen(state: LibraryState, data: DisplayCollections, artwork: ArtworkRepository, model: BookwormsViewModel, open: (Book) -> Unit) {
    var picker by remember { mutableStateOf(false) }
    var mineId by rememberSaveable { mutableStateOf<Long?>(null) }
    var theirsId by rememberSaveable { mutableStateOf<Long?>(null) }
    val mine = data.mine.firstOrNull { it.book.id == mineId } ?: data.mine.firstOrNull()
    val theirs = data.theirs.firstOrNull { it.book.id == theirsId } ?: data.theirs.firstOrNull()
    val tabFocus = LocalSelectedTabFocus.current
    val buttonModifier = if (tabFocus != null) Modifier.focusProperties { up = tabFocus } else Modifier
    Column(Modifier.fillMaxSize().focusRestorer().focusGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = { picker = true }, modifier = buttonModifier) { Text(state.readerName() ?: "Choose reader") }
            Button(onClick = { model.preferences { it.copy(comparisonOrder = if (it.comparisonOrder == ComparisonOrder.RATING) ComparisonOrder.RECENT else ComparisonOrder.RATING) } }, modifier = buttonModifier) {
                Text(if (state.preferences.comparisonOrder == ComparisonOrder.RATING) "Top rated" else "Recently read")
            }
        }
        SocialStatus(state, Destination.COMPARISON, model)
        if (data.mine.isEmpty() && data.theirs.isEmpty()) SocialEmpty(state, "Compare Shelves", "Choose a reader you follow to compare rated books. A Hardcover connection is required.")
        else {
            ComparisonLabel("Your shelf", mine)
            if (data.mine.isEmpty()) Text("No rated books available.")
            else BookShelf(remember(data.mine) { data.mine.map { it.book.copy(personalRating = it.rating) } }, state, artwork, onFocus = { mineId = it.id }, open = open, modifier = Modifier.weight(1f), compact = true)
            ComparisonLabel(state.readerName() ?: "Choose a reader", theirs)
            if (data.theirs.isEmpty()) Text("No rated books available for this reader.")
            else BookShelf(remember(data.theirs) { data.theirs.map { it.book } }, state, artwork, onFocus = { theirsId = it.id }, open = { open(state.bookWithOwnReadingMetadata(it)) }, modifier = Modifier.weight(1f), compact = true)
        }
    }
    if (picker) ReaderDialog(state, model) { picker = false }
}

@Composable
private fun ComparisonLabel(label: String, selected: RatedBook?) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.titleMedium)
        selected?.let {
            Text("${it.book.title} · ${it.rating?.score() ?: "Unrated"} / 5", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onBackground.copy(alpha = .7f))
        }
    }
}

@Composable
internal fun SharedScreen(state: LibraryState, shared: List<SharedRead>, artwork: ArtworkRepository, model: BookwormsViewModel, open: (Book) -> Unit) {
    var picker by remember { mutableStateOf(false) }
    var selectedId by rememberSaveable { mutableStateOf<Long?>(null) }
    val selected = shared.firstOrNull { it.book.id == selectedId } ?: shared.firstOrNull()
    val tabFocus = LocalSelectedTabFocus.current
    val buttonModifier = if (tabFocus != null) Modifier.focusProperties { up = tabFocus } else Modifier
    Column(Modifier.fillMaxSize().focusRestorer().focusGroup(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = { picker = true }, modifier = buttonModifier) { Text(state.readerName() ?: "Choose reader") }
            Button(onClick = {
                model.preferences {
                    it.copy(
                        sharedReadsOrder = if (it.sharedReadsOrder == SharedReadsOrder.REVIEWS_AGREED) {
                            SharedReadsOrder.REVIEWS_DISAGREED
                        } else {
                            SharedReadsOrder.REVIEWS_AGREED
                        }
                    )
                }
            }, modifier = buttonModifier) {
                Text(state.preferences.sharedReadsOrder.label())
            }
            selected?.let { Text(it.book.title, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        SocialStatus(state, Destination.SHARED, model)
        if (selected == null) SocialEmpty(state, "Book Club", "Books both readers have rated appear here. Choose a followed reader, then refresh if needed.")
        else {
            BookShelf(remember(shared) { shared.map { it.book } }, state, artwork, onFocus = { selectedId = it.id }, open = open, modifier = Modifier.weight(1f), compact = true)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                Column(Modifier.weight(1f).background(MaterialTheme.colorScheme.surface, RoundedCornerShape(12.dp)).padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("You: ${selected.mine.rating?.score() ?: "Unrated"} / 5", style = MaterialTheme.typography.titleMedium)
                    ReviewPreview(selected.mine.review?.forReader(state.preferences, isRead = true), "Your review")
                }
                Column(Modifier.weight(1f).background(MaterialTheme.colorScheme.surface, RoundedCornerShape(12.dp)).padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("${state.readerName() ?: "Reader"}: ${selected.theirs.rating?.score() ?: "Unrated"} / 5", style = MaterialTheme.typography.titleMedium)
                    // Rating a shared read means this account read it; the spoiler policy decides the reveal.
                    ReviewPreview(selected.theirs.review?.forReader(state.preferences, isRead = true), "${state.readerName() ?: "Reader"}'s review")
                }
            }
        }
    }
    if (picker) ReaderDialog(state, model) { picker = false }
}

@Composable
internal fun ReviewPreview(review: Review?, label: String) {
    var reading by remember(review) { mutableStateOf(false) }
    if (review == null || review.text.isBlank()) {
        Text("No written review", style = MaterialTheme.typography.bodyMedium)
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(if (review.spoiler) "This review contains spoilers." else review.text, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Button(onClick = { reading = true }) { Text(if (review.spoiler) "Reveal spoilers" else "Read review") }
    }
    if (reading) {
        val closeFocus = remember { FocusRequester() }
        TvDialog(dismiss = { reading = false }) {
            Text(label, style = MaterialTheme.typography.headlineSmall)
            Button(onClick = { reading = false }, modifier = Modifier.focusRequester(closeFocus)) { Text(if (review.spoiler) "Hide spoilers" else "Close review") }
            review.text.chunked(550).forEach { FocusableParagraph(it) }
        }
        LaunchedEffect(Unit) { closeFocus.requestFocus() }
    }
}

@Composable
internal fun FocusableParagraph(text: String, modifier: Modifier = Modifier, style: androidx.compose.ui.text.TextStyle = MaterialTheme.typography.bodyLarge) {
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
        hardcover != null && !hardcover.enabled -> "Hardcover is disabled. Enable it in Settings → Library sources to show your reading activity."
        hardcover?.requiresVerification == true -> "Verify your Hardcover account in Settings → Library sources to load reading activity."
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

internal fun LibraryState.readerName() = social?.following?.firstOrNull { it.id == preferences.readerId }?.name
internal fun Book.key() = "${sources.sortedBy { it.name }.joinToString { it.name }}:$id"
internal fun Double.score(): String = if (this % 1.0 == 0.0) toInt().toString() else String.format(java.util.Locale.ROOT, "%.1f", this)
internal fun Sort.label() = when (this) { Sort.DATE_READ -> "Date read"; Sort.RATING -> "Rating"; Sort.YEAR -> "Publication year"; Sort.TITLE -> "Title"; Sort.AUTHOR -> "Author"; Sort.LENGTH -> "Length"; Sort.HOT_TAKES -> "Hot Takes" }
