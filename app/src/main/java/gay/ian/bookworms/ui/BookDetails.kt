@file:OptIn(androidx.tv.material3.ExperimentalTvMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package gay.ian.bookworms.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.LibraryBooks
import androidx.compose.material.icons.filled.AutoStories
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Sell
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.activity.compose.BackHandler
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.*
import gay.ian.bookworms.domain.*
import java.text.NumberFormat
import java.time.LocalDate
import kotlin.math.roundToInt

/** Community reviews for the details view, loaded only when the user selects the ratings box. */
private sealed interface ReviewsState {
    data object Idle : ReviewsState
    data object Loading : ReviewsState
    data class Loaded(val reviews: List<CommunityReview>) : ReviewsState
    data class Failed(val message: String) : ReviewsState
}

/**
 * The selected book's details: a large cover under Back; the title; the author and series label
 * above a facts line; one row with the genres and ratings cards; community reviews once requested;
 * followed readers who read the book; and the description, when the book has one. The author and
 * genres call `onShowShelf` to filter My Shelf, or are text when it is `null`. Selecting the
 * ratings, or **Reviews** for a book nobody has rated, fetches up to 50 Hardcover reviews on
 * request, and the series pop-up shows prepared covers only; nothing is fetched while browsing. `onOpenBook` opens a series
 * book from your library in place of this one.
 *
 * Details are an opaque full-screen page in the app's window, composed over the view that opened
 * them, so opening them creates no window. Remote moves stay on the page; focus leaves it only while
 * `exitAllowed` returns true, when the caller returns focus to the view before closing it. Back calls
 * `dismiss`. The page opens with focus on **Back to shelf**, or on the author or genre button that
 * set `focusedFilter`, the filter of the shelf that Back returned from to these details.
 */
@Composable
internal fun BookDetails(
    book: Book, state: LibraryState, artwork: ArtworkRepository, loadReviews: suspend (Book) -> List<CommunityReview>,
    onShowShelf: ((ShelfFilter) -> Unit)?, onOpenBook: (Book) -> Unit, exitAllowed: () -> Boolean, dismiss: () -> Unit,
    focusedFilter: ShelfFilter? = null,
) {
    val initialFocus = remember { FocusRequester() }
    // The filter button that takes focus as the page opens. It clears once that button has focus,
    // so the lazy list composing the button again never moves focus.
    val entryFilter = remember(book.key()) { mutableStateOf(focusedFilter.takeIf { onShowShelf != null }) }
    val density = LocalDensity.current
    val coverColumnWidth = 230.dp * density.fontScale.coerceIn(1f, 1.2f)
    // Without a description, details show no About this book section.
    val description = remember(book.description) { book.description?.trim()?.takeIf { it.isNotEmpty() } }
    var truncated by remember(book.description) { mutableStateOf(false) }
    var reading by rememberSaveable(book.key()) { mutableStateOf(false) }
    var reviews by remember(book.key(), state.configurations) { mutableStateOf<ReviewsState>(ReviewsState.Idle) }
    // A social copy finds its series through this library's Hardcover copy.
    val series = remember(book, state.series, state.books) { state.shownSeries(book) }
    val friends = remember(book.id, book.sources, state.social) { LibraryRules.friendsWhoRead(state.social, book) }
    val revealed = remember(book, state.books, state.social, state.preferences.spoilersForRead) { state.revealsSpoilers(book) }
    var showsSeries by remember(book.key()) { mutableStateOf(false) }
    val seriesFocus = remember { FocusRequester() }
    val scope = rememberCoroutineScope()
    val hardcover = state.configurations.any { it.source == Source.HARDCOVER && it.enabled && !it.requiresVerification }
    val offersReviews = state.sample || (Source.HARDCOVER in book.sources && hardcover)
    val openReviews = {
        if (reviews !is ReviewsState.Loading && reviews !is ReviewsState.Loaded) scope.launch {
            reviews = ReviewsState.Loading
            reviews = try { ReviewsState.Loaded(loadReviews(book)) }
                catch (cancelled: CancellationException) { reviews = ReviewsState.Idle; throw cancelled }
                catch (failure: SourceFailure) { ReviewsState.Failed(failure.message ?: REVIEWS_FAILED) }
                catch (_: Exception) { ReviewsState.Failed(REVIEWS_FAILED) }
        }
    }
    BackHandler(onBack = dismiss)
    // The page's background is darker than its review cards in the dark appearance and lighter in the light one.
    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground, LocalBookTextGround provides MaterialTheme.colorScheme.surface) {
        Row(
            Modifier.fillMaxSize().testTag("book-details").background(MaterialTheme.colorScheme.background)
                // The view beneath stays composed; pointer input stops here instead of reaching it.
                .pointerInput(Unit) {}
                // TalkBack announces the page as it appears and closes.
                .semantics { paneTitle = book.title }
                .focusProperties { onExit = { if (!exitAllowed()) cancelFocusChange() } }
                .focusGroup()
                .padding(horizontal = 48.dp, vertical = 32.dp),
            horizontalArrangement = Arrangement.spacedBy(40.dp),
        ) {
            Column(Modifier.width(coverColumnWidth).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(20.dp)) {
                Button(onClick = dismiss, modifier = Modifier.fillMaxWidth().focusRequester(initialFocus)) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Back to shelf", modifier = Modifier.weight(1f))
                }
                // The cover hangs from Back and takes the rest of the column.
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                    BookArtwork(book, state, artwork, Modifier.aspectRatio(2f / 3f, matchHeightConstraintsFirst = true))
                }
            }
            LazyColumn(
                Modifier.weight(1f).fillMaxHeight().testTag("book-details-list"),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                // Room for focused cards' borders inside the list's clip.
                contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp),
            ) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        BookText(book.title, book, style = MaterialTheme.typography.headlineMedium, modifier = Modifier.semantics { heading() })
                        // The series label wraps below the author when the row is too narrow. Right moves
                        // only from the author to a series button, never down to the ratings.
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (onShowShelf != null) ShelfFilterChip(ShelfFilter.Author(book.author), "Show your books by this author",
                                Modifier.testTag("detail-author").focusProperties { right = if (series?.opens == true) seriesFocus else FocusRequester.Cancel },
                                entryFilter, onShowShelf, Icons.Default.Person, MaterialTheme.typography.titleMedium)
                            else Text(book.author, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onBackground.copy(alpha = .72f))
                            series?.let { shown ->
                                // The label opens the book's series when there is something to list; otherwise focus skips it.
                                if (shown.opens) DetailChip(seriesLabel(shown.membership), if (shown.all.size > 1) "Show the book's series" else "Show every book in the series",
                                    Modifier.testTag("detail-series").focusRequester(seriesFocus).focusProperties { right = FocusRequester.Cancel },
                                    Icons.AutoMirrored.Filled.LibraryBooks) { showsSeries = true }
                                else Row(Modifier.testTag("detail-series-label").talkBackStop().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                    val caption = MaterialTheme.colorScheme.onBackground.copy(alpha = .72f)
                                    Icon(Icons.AutoMirrored.Filled.LibraryBooks, contentDescription = null, modifier = Modifier.size(AssistChipDefaults.IconSize), tint = caption)
                                    Text(seriesLabel(shown.membership), style = MaterialTheme.typography.labelLarge, color = caption, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                        FactsLine(book, state.preferences.dateStyle)
                    }
                }
                item { DetailOverview(book, onShowShelf, entryFilter, if (offersReviews) openReviews else null) }
                // Reviews load right below the ratings that request them, above any friends' cards.
                when (val current = reviews) {
                    ReviewsState.Idle -> Unit
                    ReviewsState.Loading -> item { Text("Loading reviews…", style = MaterialTheme.typography.bodyLarge) }
                    is ReviewsState.Failed -> item { FocusableParagraph(current.message) }
                    is ReviewsState.Loaded -> {
                        item { Text("Reviews", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() }) }
                        if (current.reviews.isEmpty()) item { FocusableParagraph("No written reviews on Hardcover yet.") }
                        items(current.reviews, key = { it.id }) { review -> ReviewCard(review, book, revealed, state, artwork) }
                    }
                }
                if (friends.isNotEmpty()) {
                    item { Text("Friends who read this", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() }) }
                    items(friends, key = { "friend-${it.reader.id}" }) { friend -> FriendCard(friend, book, revealed, state, artwork) }
                }
                if (description != null) {
                    item { Text("About this book", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() }) }
                    item { FocusableParagraph(description, Modifier.testTag("description-preview"), maxLines = 6, onOverflow = { truncated = it }, book = book) }
                    // The full text opens in its own dialog, so focus stays on Show more and returns there.
                    if (truncated) item {
                        Button(onClick = { reading = true }) { Text("Show more") }
                    }
                }
            }
        }
    }
    if (reading && description != null) LongTextDialog(description, dismiss = { reading = false }, textTag = "description-text", book = book) {
        BookText(book.title, book, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    if (showsSeries && series != null) SeriesBrowser(series, book, state, artwork, dismiss = { showsSeries = false }) { chosen ->
        showsSeries = false
        // The pop-up closes first; details then switch to the chosen book with Back focused.
        if (chosen.id != book.id) onOpenBook(chosen)
    }
    LaunchedEffect(book.key()) { if (entryFilter.value == null) initialFocus.requestFocus() }
}

/**
 * A card on the surface color with a primary border while focused, the style of every card in
 * details. With `onClick`, the card is a button that TalkBack names `clickLabel`; without it, the
 * card takes focus only when `focusable`.
 */
private fun Modifier.detailCard(focusable: Boolean = false, clickLabel: String? = null, onClick: (() -> Unit)? = null) = composed {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(12.dp)
    border(2.dp, if (focused) MaterialTheme.colorScheme.primary else Color.Transparent, shape)
        .background(MaterialTheme.colorScheme.surface, shape)
        .onFocusChanged { focused = it.isFocused }
        .then(if (onClick != null) Modifier.clickable(onClickLabel = clickLabel, onClick = onClick) else if (focusable) Modifier.focusable() else Modifier)
}

/**
 * A review or friend's card in details. With `review`, selecting the card
 * opens it in full under `byline`, which is the spoiler confirmation; without one, the card still
 * takes focus so the list scrolls with the remote.
 */
@Composable
private fun ReviewCardFrame(review: Review?, book: Book, byline: Byline, state: LibraryState, artwork: ArtworkRepository, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    var reading by remember { mutableStateOf(false) }
    Column(
        modifier.fillMaxWidth()
            .then(if (review != null) Modifier else Modifier.semantics(mergeDescendants = true) {})
            .detailCard(focusable = true, "Read review", review?.let { { reading = true } })
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        content = content,
    )
    if (reading && review != null) ReviewDialog(review.text, book, byline, state, artwork) { reading = false }
}

/** A community review showing five lines; selecting it opens the complete review. */
@Composable
private fun ReviewCard(review: CommunityReview, book: Book, revealed: Boolean, state: LibraryState, artwork: ArtworkRepository) {
    val shown = Review(review.text, review.spoiler)
    ReviewCardFrame(shown, book, Byline(review.reader.name, review.reader, review.rating, review.likes), state, artwork) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(review.reader.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            StarRating(review.rating, size = 16.dp)
            LikesLabel(review.likes)
        }
        if (shown.isHidden(revealed)) HiddenSpoiler()
        else BookText(review.text, book, style = MaterialTheme.typography.bodyMedium, maxLines = 5, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * A followed reader's rating, finish date, and up to three lines of their review, from their synced
 * library. Every card takes focus so the list scrolls with the remote; one with a review opens it.
 */
@Composable
private fun FriendCard(friend: FriendRead, book: Book, revealed: Boolean, state: LibraryState, artwork: ArtworkRepository) {
    val review = friend.read.review?.takeIf { it.text.isNotBlank() }
    val byline = Byline(friend.reader.name, friend.reader, friend.read.rating, friend.read.likes)
    ReviewCardFrame(review, book, byline, state, artwork, Modifier.testTag("friend-${friend.reader.id}")) {
        BylineRow(byline, state, artwork)
        friend.read.readAt?.let { Text("Finished ${state.preferences.dateStyle.format(it)}", style = MaterialTheme.typography.bodySmall, color = LocalContentColor.current.copy(alpha = .72f)) }
        review?.let { if (it.isHidden(revealed)) HiddenSpoiler() else BookText(it.text, book, style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis) }
    }
}

/**
 * A book's place in `series`, such as "2 of 3", or "Book 2" when the size is unknown or doesn't
 * include the position; `null` without a position.
 */
internal fun seriesPlace(series: SeriesMembership): String? = series.position?.let { position ->
    if (series.size != null && position >= 1 && position <= series.size) "${position.score()} of ${series.size}" else "Book ${position.score()}"
}

/** A series label as the Apple apps write it: the name, then [seriesPlace], such as "The Island Cycle 2 of 3". */
internal fun seriesLabel(series: SeriesMembership): String = listOfNotNull(series.name, seriesPlace(series)).joinToString(" ")

/** "#3" or "#2.5", a book's place in its series. */
private fun positionLabel(position: Double) = "#${position.score()}"

/**
 * A button named for `filter` that filters My Shelf by it. When `entry` holds `filter`, the button
 * takes focus as it first composes, which in the details list is as the list lays out, then clears
 * `entry`.
 */
@Composable
private fun ShelfFilterChip(
    filter: ShelfFilter, action: String, modifier: Modifier, entry: MutableState<ShelfFilter?>, onShowShelf: (ShelfFilter) -> Unit,
    icon: ImageVector? = null, style: TextStyle = MaterialTheme.typography.labelLarge,
) {
    val focus = remember { FocusRequester() }
    val takesFocus = entry.value == filter
    DetailChip(filter.name, action, if (takesFocus) modifier.focusRequester(focus) else modifier, icon, style) { onShowShelf(filter) }
    if (takesFocus) LaunchedEffect(Unit) {
        focus.requestFocus()
        entry.value = null
    }
}

/**
 * A compact capsule in details that filters My Shelf or opens the series. TalkBack names its
 * action; with animations off it doesn't grow on focus.
 */
@Composable
private fun DetailChip(text: String, action: String, modifier: Modifier, icon: ImageVector? = null, style: TextStyle = MaterialTheme.typography.labelLarge, select: () -> Unit) {
    AssistChip(
        onClick = select,
        modifier = modifier.semantics { onClick(label = action) { select(); true } },
        leadingIcon = icon?.let { { Icon(it, contentDescription = null, modifier = Modifier.size(AssistChipDefaults.IconSize)) } },
        colors = AssistChipDefaults.colors(containerColor = MaterialTheme.colorScheme.onBackground.copy(alpha = .12f), contentColor = MaterialTheme.colorScheme.onBackground),
        scale = AssistChipDefaults.scale(focusedScale = if (LocalMotionEnabled.current) 1.06f else 1f),
        border = AssistChipDefaults.border(border = Border.None),
    ) { Text(text, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis) }
}

/**
 * Format, with one icon per format; publication year; length, such as "Length: 12 hr, 22 min" for
 * an audiobook; the finish date; and how many times you finished the book when it's more than
 * once. Missing facts are left out. Each fact is a [talkBackStop].
 */
@Composable
private fun FactsLine(book: Book, dates: DateStyle) {
    val caption = MaterialTheme.colorScheme.onBackground.copy(alpha = .72f)
    // A book read in print and on audio shows both format icons, as the shelf caption does.
    val facts = listOfNotNull(
        book.formatLabel?.let { Triple(book.formatParts.map(::formatIcon), "Format", "Format: $it") },
        book.publicationYear?.let { Triple(listOf(Icons.Default.CalendarMonth), "Published", "Published: $it") },
        book.lengthLabel?.let { Triple(listOf(Icons.Default.AutoStories), "Length", "Length: $it") },
        book.finishedDate?.let { Triple(listOf(Icons.Default.CheckCircle), "Finished", "Finished: ${dates.format(it)}") },
        book.readCount.takeIf { it > 1 }?.let { Triple(listOf(Icons.Default.Replay), "Read", "Read $it times") },
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(13.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        facts.forEach { (icons, tag, text) ->
            Row(Modifier.testTag("detail-fact-$tag").talkBackStop(), horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) { icons.forEach { Icon(it, contentDescription = null, modifier = Modifier.size(16.dp), tint = caption) } }
                Text(text, style = MaterialTheme.typography.titleSmall, color = caption, maxLines = 1)
            }
        }
    }
}

/**
 * The genres and the ratings as two cards of equal height, stacked when larger text needs more
 * room. A book with neither your rating nor a community average shows no ratings card; when
 * Hardcover can supply reviews, a **Reviews** card takes its place. Down from the author and Up
 * from below enter the row at the first genre button, or at the ratings or **Reviews** card
 * without genres.
 */
@Composable
private fun DetailOverview(book: Book, onShowShelf: ((ShelfFilter) -> Unit)?, entryFilter: MutableState<ShelfFilter?>, openReviews: (() -> Unit)?) {
    val fontScale = LocalDensity.current.fontScale
    val genres = remember(book.genres) { book.displayGenres().take(3) }
    val firstGenre = remember { FocusRequester() }
    val entry = if (onShowShelf != null && genres.isNotEmpty()) Modifier.focusProperties {
        // Only vertical moves redirect; a direct request, such as TalkBack's, keeps its target.
        onEnter = { if (requestedFocusDirection == FocusDirection.Down || requestedFocusDirection == FocusDirection.Up) firstGenre.requestFocus() }
    }.focusGroup() else Modifier
    val genreCard: (@Composable (Modifier) -> Unit)? = if (genres.isEmpty()) null else { modifier ->
        Genres(genres, onShowShelf, firstGenre, entryFilter, modifier.testTag("detail-genres").detailCard().padding(12.dp))
    }
    val ratingsCard: (@Composable (Modifier) -> Unit)? = when {
        book.personalRating != null || book.communityRating != null -> { modifier -> Ratings(book, openReviews, modifier) }
        openReviews != null -> { modifier -> ReviewsCard(openReviews, modifier) }
        else -> null
    }
    if (genreCard == null && ratingsCard == null) return
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth >= 500.dp && fontScale <= 1.2f) {
            EqualCards(Modifier.fillMaxWidth().testTag("book-metadata").then(entry), genreCard?.let { { it(Modifier) } }, ratingsCard?.let { { it(Modifier) } })
        } else {
            Column(Modifier.testTag("book-metadata").then(entry), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                genreCard?.invoke(Modifier.fillMaxWidth())
                ratingsCard?.invoke(Modifier.fillMaxWidth().height(IntrinsicSize.Min))
            }
        }
    }
}

/**
 * `genres` beside `ratings` at the same height. `ratings` keep their natural width and `genres`
 * take the rest, measured at that real width so wrapped genre buttons aren't cut off, which an
 * intrinsic height estimate based on single words would do. `genres` are at least as tall as
 * `ratings` need, and `ratings` then take the height `genres` reach, so the histogram fills it.
 */
@Composable
private fun EqualCards(modifier: Modifier, genres: (@Composable () -> Unit)?, ratings: (@Composable () -> Unit)?) {
    Layout({ genres?.invoke(); ratings?.invoke() }, modifier) { measurables, constraints ->
        val genresMeasurable = measurables.firstOrNull().takeIf { genres != null }
        val ratingsMeasurable = measurables.lastOrNull().takeIf { ratings != null }
        val gap = if (genresMeasurable != null && ratingsMeasurable != null) 22.dp.roundToPx() else 0
        val ratingsWidth = ratingsMeasurable?.maxIntrinsicWidth(Constraints.Infinity)?.coerceAtMost(constraints.maxWidth) ?: 0
        val ratingsHeight = ratingsMeasurable?.minIntrinsicHeight(ratingsWidth) ?: 0
        val genresWidth = (constraints.maxWidth - ratingsWidth - gap).coerceAtLeast(0)
        val genresPlaceable = genresMeasurable?.measure(Constraints(minWidth = genresWidth, maxWidth = genresWidth, minHeight = ratingsHeight))
        val height = maxOf(genresPlaceable?.height ?: 0, ratingsHeight)
        val ratingsPlaceable = ratingsMeasurable?.measure(Constraints.fixed(ratingsWidth, height))
        layout(constraints.maxWidth, height) {
            genresPlaceable?.placeRelative(0, 0)
            ratingsPlaceable?.placeRelative(if (genresPlaceable != null) genresWidth + gap else 0, 0)
        }
    }
}

/** Up to three genres: buttons that filter My Shelf, or text when `onShowShelf` is `null`. */
@Composable
private fun Genres(genres: List<String>, onShowShelf: ((ShelfFilter) -> Unit)?, first: FocusRequester, entryFilter: MutableState<ShelfFilter?>, modifier: Modifier = Modifier) {
    // A non-breaking space keeps each dot with the genre before it.
    if (onShowShelf == null) MetadataItem("Genres", genres.joinToString("\u00A0· "), Icons.Default.Sell, modifier, lines = 3)
    else Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        // Each button names its genre, so TalkBack skips the label.
        MetadataLabel("Genres", Icons.Default.Sell, Modifier.clearAndSetSemantics {})
        FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            genres.forEachIndexed { index, genre ->
                ShelfFilterChip(ShelfFilter.Genre(genre), "Show your books in this genre",
                    Modifier.testTag("detail-genre-$genre").then(if (index == 0) Modifier.focusRequester(first) else Modifier), entryFilter, onShowShelf)
            }
        }
    }
}

@Composable
private fun MetadataLabel(label: String, icon: ImageVector, modifier: Modifier = Modifier) {
    val caption = MaterialTheme.colorScheme.onBackground.copy(alpha = .72f)
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(14.dp), tint = caption)
        Text(label, style = MaterialTheme.typography.labelMedium, color = caption)
    }
}

/** A labeled value in the metadata row, a [talkBackStop]. */
@Composable
private fun MetadataItem(label: String, value: String, icon: ImageVector, modifier: Modifier = Modifier, lines: Int = 2) {
    Column(modifier.talkBackStop(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        MetadataLabel(label, icon)
        Text(value, style = MaterialTheme.typography.titleSmall, maxLines = lines, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * Your rating above the community average and its rating count, beside a ten-bin histogram in
 * which only your rating's bar is solid, on a card that shows only when the book has either
 * rating. The histogram fills the height the card is offered, up to a limit, so the caller must
 * bound that height. The card is one focus target whose spoken summary includes every bin; when
 * Hardcover can supply reviews, selecting it loads them.
 */
@Composable
private fun Ratings(book: Book, openReviews: (() -> Unit)?, modifier: Modifier = Modifier) {
    val distribution = remember(book.ratingDistribution) {
        if (book.ratingDistribution.size == 5) {
            List(10) { index -> if (index % 2 == 1) book.ratingDistribution[index / 2] else 0 }
        } else {
            List(10) { book.ratingDistribution.getOrElse(it) { 0 } }
        }
    }
    // The ratings line formats every number in the reader's locale.
    val mine = book.personalRating?.score()
    val average = book.communityRating?.score()
    val count = book.communityRating?.let { "${NumberFormat.getIntegerInstance().format(book.ratingsCount ?: 0)} ratings" }
    // The half-star bin that holds your rating.
    val yours = book.personalRating?.let { (it * 2).roundToInt() - 1 }?.takeIf { it in distribution.indices }
    val summary = buildString {
        mine?.let { append("Your rating: $it out of 5. ") }
        average?.let { append("Community rating: $it out of 5. ") }
        count?.let { append("$it. ") }
        if (book.ratingDistribution.isNotEmpty()) {
            append("Rating distribution: ")
            append(distribution.mapIndexed { index, ratings -> "${((index + 1) / 2.0).score()} stars, $ratings ratings${if (index == yours) ", your rating" else ""}" }.joinToString("; "))
        }
    }.trim()
    val caption = MaterialTheme.colorScheme.onBackground.copy(alpha = .72f)
    Box(
        modifier.testTag("rating-summary")
            .detailCard(focusable = true, "Show reviews", openReviews)
            .semantics(mergeDescendants = true) { contentDescription = summary }
            .padding(12.dp),
    ) {
        // The summary speaks for the text and the histogram.
        Row(Modifier.clearAndSetSemantics {}, horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    // Labels and values in separate columns keep the stars aligned.
                    Column { listOfNotNull(mine?.let { "You" }, average?.let { "Community" }).forEach { Text(it, style = MaterialTheme.typography.titleSmall, maxLines = 1, softWrap = false) } }
                    Column { listOfNotNull(book.personalRating, book.communityRating).forEach { Text(it.stars(), style = MaterialTheme.typography.titleSmall, maxLines = 1, softWrap = false) } }
                }
                count?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = caption, maxLines = 1, softWrap = false) }
            }
            if (book.ratingDistribution.isNotEmpty()) RatingDistribution(distribution, yours)
        }
    }
}

/** The card that loads community reviews for a book nobody has rated, in the ratings' place. */
@Composable
private fun ReviewsCard(openReviews: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier.testTag("community-reviews").detailCard(clickLabel = "Show reviews", onClick = openReviews).padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Default.ChatBubbleOutline, contentDescription = null, modifier = Modifier.size(20.dp))
        Text("Reviews", style = MaterialTheme.typography.titleSmall, maxLines = 1, softWrap = false)
    }
}

/**
 * Ten half-star bars beside the rating text, filling the available height from 72 to 150 dp; the
 * bar at `yours` is solid and the others are translucent.
 */
@Composable
private fun RatingDistribution(distribution: List<Int>, yours: Int?) {
    val peak = distribution.maxOrNull()?.coerceAtLeast(1) ?: 1
    val bars = LocalContentColor.current
    // The limit comes before the fill, so the fill stops at it.
    Column(Modifier.width(120.dp).heightIn(min = 72.dp, max = 150.dp).fillMaxHeight().testTag("rating-distribution"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.Bottom) {
            distribution.forEachIndexed { index, count ->
                Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.BottomCenter) {
                    if (count > 0) {
                        Box(Modifier.fillMaxWidth().fillMaxHeight(count.toFloat() / peak).background(bars.copy(alpha = if (index == yours) 1f else .45f), RoundedCornerShape(topStart = 3.dp, topEnd = 3.dp)))
                    }
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(MaterialTheme.colorScheme.onBackground.copy(alpha = .15f)))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            distribution.indices.forEach { index ->
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    Text(if (index % 2 == 1) ((index + 1) / 2).toString() else "", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onBackground.copy(alpha = .72f))
                }
            }
        }
    }
}

/**
 * A book's series, opened from its series label: the list of every series the book belongs to
 * ([SeriesList]), each opening its books ([SeriesPopup]). A book in one series opens straight to its
 * books. Back from a series' books returns to the list, focused on that series; Back from the list
 * closes it.
 */
@Composable
private fun SeriesBrowser(series: ShownSeries, current: Book, state: LibraryState, artwork: ArtworkRepository, dismiss: () -> Unit, open: (Book) -> Unit) {
    var opened by remember { mutableStateOf<Long?>(null) }
    var lastOpened by remember { mutableStateOf<Long?>(null) }
    val shownId = opened ?: series.membership.seriesId.takeIf { series.all.size == 1 }
    // Listings hold only series with books to list, so a series with none shows the list instead.
    val entries = shownId?.let(series.listings::get)
    if (entries != null) SeriesPopup(series.all.first { it.seriesId == shownId }.name, entries, current, state, artwork, dismiss = { if (opened != null) opened = null else dismiss() }, open)
    else SeriesList(series, current, lastOpened ?: series.membership.seriesId, dismiss) { id ->
        lastOpened = id
        opened = id
    }
}

/**
 * Every series a book belongs to, one row each in Hardcover's order with the book's place in it.
 * Selecting a series opens its books; a series the last sync couldn't fetch is text that focus
 * skips. Focus starts on `entry`'s row, else on the first series that opens.
 */
@Composable
private fun SeriesList(series: ShownSeries, current: Book, entry: Long, dismiss: () -> Unit, openSeries: (Long) -> Unit) {
    val density = LocalDensity.current
    val focus = remember(series) { series.all.associate { it.seriesId to FocusRequester() } }
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface, LocalDensity provides density) {
            val caption = LocalContentColor.current.copy(alpha = .72f)
            Column(Modifier.widthIn(max = 640.dp).background(MaterialTheme.colorScheme.surface, RoundedCornerShape(22.dp)).verticalScroll(rememberScrollState())
                .padding(horizontal = 30.dp, vertical = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Series", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
                BookText(current.title, current, style = MaterialTheme.typography.titleMedium, color = caption, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(4.dp))
                series.all.forEach { membership ->
                    val id = membership.seriesId
                    val text: @Composable () -> Unit = { Text(membership.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    val place = seriesPlace(membership)
                    // The list item colors its own supporting text, which stays legible on the focused row's inverse fill.
                    if (series.opens(id)) ListItem(selected = false, onClick = { openSeries(id) }, headlineContent = text,
                        supportingContent = place?.let { { Text(it, style = MaterialTheme.typography.bodyMedium) } },
                        modifier = Modifier.testTag("series-row-$id").focusRequester(focus.getValue(id))
                            .semantics { onClick(label = "Show the books in this series") { openSeries(id); true } })
                    else Column(Modifier.testTag("series-row-$id").talkBackStop().padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        text()
                        place?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = caption) }
                    }
                }
            }
        }
        LaunchedEffect(Unit) {
            (entry.takeIf(series::opens) ?: series.all.firstOrNull { series.opens(it.seriesId) }?.seriesId)?.let { focus.getValue(it).requestFocus() }
        }
    }
}

/** The series pop-up's columns: tvOS's six, or five wider ones above 1.2 times text. */
internal fun seriesColumns(fontScale: Float) = if (fontScale > 1.2f) 5 else 6

/** The books on one page of the series pop-up, two rows of [seriesColumns]. */
internal fun seriesPageSize(fontScale: Float) = seriesColumns(fontScale) * 2

/**
 * The series' books ([SeriesEntry.listings]) on pages of two rows, opened from details. Covers come
 * only from prepared artwork, so opening it makes no request. Books you haven't read are faded;
 * selecting a book you own calls `open`, and other books show their position, year, and title only.
 * Focus starts on the current book, else on the first book when the series gives the current one
 * no place ([startIndex]), and the pager turns the page as focus crosses its edge.
 */
@Composable
private fun SeriesPopup(name: String, entries: List<SeriesEntry>, current: Book, state: LibraryState, artwork: ArtworkRepository, dismiss: () -> Unit, open: (Book) -> Unit) {
    val density = LocalDensity.current
    val year = remember { LocalDate.now().year }
    val columns = seriesColumns(density.fontScale)
    val pageSize = seriesPageSize(density.fontScale)
    // Each column is 1.4 times a cover's width, so "#3 · Out in 2027" fits under its cover.
    val columnWidth = 104.dp * density.fontScale.coerceIn(1f, 1.4f)
    val startIndex = remember(entries) { entries.startIndex(current) }
    val start = entries[startIndex]
    val pages = remember(entries, pageSize) { entries.chunked(pageSize) }
    val pager = rememberPagerState(startIndex / pageSize) { pages.size }
    val initialFocus = remember { FocusRequester() }
    var focusPlaced by remember { mutableStateOf(false) }
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface, LocalDensity provides density) {
            val caption = LocalContentColor.current.copy(alpha = .72f)
            Column(Modifier.background(MaterialTheme.colorScheme.surface, RoundedCornerShape(22.dp)).verticalScroll(rememberScrollState())
                .padding(horizontal = 30.dp, vertical = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.padding(horizontal = 36.dp)) {
                    Text(name, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
                    Text("${entries.count { it.book?.isFinished == true }} of ${entries.size} read", style = MaterialTheme.typography.titleMedium, color = caption)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = null, tint = if (pager.currentPage > 0) caption else Color.Transparent)
                    HorizontalPager(pager, Modifier.width(columnWidth * columns + 18.dp * (columns - 1) + 24.dp), beyondViewportPageCount = 1) { page ->
                        // The padding leaves room for a focused cover's lift.
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(17.dp)) {
                            pages[page].chunked(columns).forEach { row ->
                                Row(horizontalArrangement = Arrangement.spacedBy(18.dp), verticalAlignment = Alignment.Top) {
                                    row.forEach { entry ->
                                        val mine = entry.book
                                        val isCurrent = entry.isFor(current)
                                        val position = positionLabel(entry.position)
                                        val unreleased = (entry.releaseYear ?: 0) > year
                                        Column(Modifier.width(columnWidth), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            CoverCard(mine ?: Book(entry.id, entry.title, author = "", coverUrl = entry.coverUrl), state, artwork, 108.dp,
                                                onClick = { mine?.let(open) }, onFocus = {}, columnWidth = 72.dp, onShelf = false,
                                                description = "$position, ${entry.title}${if (unreleased) ", not yet released" else ""}${if (mine == null) ", not in your library" else ""}",
                                                modifier = Modifier.testTag("series-book-${entry.id}")
                                                    .then(if (isCurrent || mine?.isFinished == true) Modifier else Modifier.graphicsLayer { alpha = .4f; compositingStrategy = CompositingStrategy.ModulateAlpha })
                                                    .then(if (entry === start) Modifier.focusRequester(initialFocus) else Modifier))
                                            // The pager composes covers as it lays out, so the starting one takes focus when it first appears.
                                            if (entry === start) LaunchedEffect(Unit) { if (!focusPlaced) { focusPlaced = true; initialFocus.requestFocus() } }
                                            // The release status shares this line so a truncated title can't hide it.
                                            Text(listOfNotNull(position, entry.releaseYear?.let { if (unreleased) "Out in $it" else it.toString() }).joinToString(" · "),
                                                style = MaterialTheme.typography.labelMedium, maxLines = 1)
                                            Text(if (isCurrent) "This book" else entry.title, style = MaterialTheme.typography.bodySmall, color = caption, textAlign = TextAlign.Center, minLines = 2, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                        }
                                    }
                                }
                            }
                        }
                    }
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = if (pager.currentPage < pages.size - 1) caption else Color.Transparent)
                }
            }
        }
    }
}
