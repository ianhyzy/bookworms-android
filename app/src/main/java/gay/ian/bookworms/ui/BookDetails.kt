@file:OptIn(androidx.tv.material3.ExperimentalTvMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package gay.ian.bookworms.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Star
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.*
import gay.ian.bookworms.domain.*
import java.text.NumberFormat
import java.util.Locale

@Composable
internal fun BookDetails(
    book: Book, state: LibraryState, artwork: ArtworkRepository, model: BookwormsViewModel,
    onFilter: (ShelfFilter) -> Unit = {}, openBook: (Book) -> Unit = {}, dismiss: () -> Unit,
) {
    var reviews by remember(book.key()) { mutableStateOf(false) }
    var seriesOpen by remember(book.key()) { mutableStateOf(false) }
    val friends = remember(book.key(), state.social) { if (Source.HARDCOVER in book.sources) LibraryRules.friendsWhoRead(state.social, book.id) else emptyList() }
    // Only Hardcover books have community reviews; the sample library shows fictional ones.
    val canLoadReviews = state.sample || Source.HARDCOVER in book.sources
    val initialFocus = remember { FocusRequester() }
    val density = LocalDensity.current
    val coverColumnWidth = 196.dp * density.fontScale.coerceIn(1f, 1.25f)
    val paragraphs = remember(book.description) {
        (book.description?.takeIf { it.isNotBlank() } ?: "No description is available for this edition.").chunked(550)
    }
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground, LocalDensity provides density) {
            Row(
                Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
                    .padding(horizontal = 48.dp, vertical = 32.dp),
                horizontalArrangement = Arrangement.spacedBy(40.dp),
            ) {
                Column(Modifier.width(coverColumnWidth).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(24.dp)) {
                    Button(onClick = dismiss, modifier = Modifier.fillMaxWidth().focusRequester(initialFocus)) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Back to shelf", modifier = Modifier.weight(1f))
                    }
                    BookArtwork(book, state, artwork, Modifier.weight(1f, fill = false).aspectRatio(2f / 3f))
                }
                LazyColumn(
                    Modifier.weight(1f).fillMaxHeight(),
                    verticalArrangement = Arrangement.spacedBy(18.dp),
                    contentPadding = PaddingValues(bottom = 24.dp),
                ) {
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(book.title, style = MaterialTheme.typography.headlineMedium, modifier = Modifier.semantics { heading() })
                            Text(book.author, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onBackground.copy(alpha = .72f))
                        }
                    }
                    item {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            FormatIcons(book, 22.dp)
                            FocusableParagraph(infoLine(book, state.preferences.dateFormat), Modifier.weight(1f).testTag("book-metadata"))
                        }
                    }
                    item {
                        // Author and genre buttons show My Shelf narrowed to them over these details.
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            book.authorNames.take(3).forEach { name ->
                                Button(onClick = { onFilter(ShelfFilter(ShelfFilter.Kind.AUTHOR, name)) }) { Text("More by $name") }
                            }
                            book.englishGenres(3).forEach { genre ->
                                Button(onClick = { onFilter(ShelfFilter(ShelfFilter.Kind.GENRE, genre)) }, modifier = Modifier.semantics { contentDescription = "Genre: $genre. Show these books on My Shelf" }) { Text(genre) }
                            }
                        }
                    }
                    book.shownSeries?.let { series ->
                        item {
                            val label = listOfNotNull("Series: ${series.name}", series.place()).joinToString(" ")
                            val listed = state.snapshots.firstOrNull { it.source == Source.HARDCOVER }?.series?.firstOrNull { it.id == series.seriesId }
                            // As on the other apps, the label is a button only when there is more to browse.
                            if (book.seriesMemberships.size >= 2 || LibraryRules.seriesBooks(listed, series.seriesId, state.books).size >= 2)
                                Button(onClick = { seriesOpen = true }) { Text(label) }
                            else Text(label, style = MaterialTheme.typography.titleMedium)
                        }
                    }
                    if (friends.isNotEmpty()) item {
                        Text("Friends who read this: " + friends.joinToString(" · ") { (reader, rating) -> "${reader.name} ${rating?.let { "★${it.score()}" } ?: "Read"}" },
                            style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("friends-who-read"))
                    }
                    item { Ratings(book, onOpenReviews = if (canLoadReviews) ({ reviews = true }) else null) }
                    item { Text("About this book", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() }) }
                    itemsIndexed(paragraphs) { index, paragraph ->
                        FocusableParagraph(paragraph, Modifier.testTag("description-paragraph-$index"))
                    }
                    item {
                        Text("Source: ${book.sources.joinToString { it.label() }}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onBackground.copy(alpha = .6f))
                    }
                }
            }
        }
    }
    LaunchedEffect(book.key()) { initialFocus.requestFocus() }
    if (reviews) CommunityReviewsDialog(book, state, model) { reviews = false }
    if (seriesOpen) SeriesDialog(book, state, open = { seriesOpen = false; openBook(it) }) { seriesOpen = false }
}

/** Format, publication year, length, finish date and read count, each labeled. */
internal fun infoLine(book: Book, dateFormat: DateFormat): String = listOfNotNull(
    book.formatLabel?.let { "Format: $it" },
    book.publicationYear?.let { "Published: $it" },
    book.lengthLabel?.let { "Length: $it" },
    book.finishedDate?.let { "Finished: ${book.finishedLabel(dateFormat)}" },
    book.readCount.takeIf { it > 1 }?.let { "Read $it times" },
).joinToString(" · ").ifBlank { "Edition details not available" }

/**
 * Lists the book's series, or opens its one series directly. Books in your library open their
 * details; unread and unreleased books are dimmed. Back from a series returns to the list.
 */
@Composable
private fun SeriesDialog(book: Book, state: LibraryState, open: (Book) -> Unit, dismiss: () -> Unit) {
    val memberships = book.seriesMemberships
    var chosen by remember { mutableStateOf(memberships.singleOrNull()) }
    val focus = remember { FocusRequester() }
    val synced = state.snapshots.firstOrNull { it.source == Source.HARDCOVER }?.series.orEmpty()
    val current = chosen
    TvDialog(dismiss = { if (current != null && memberships.size > 1) chosen = null else dismiss() }, scrollResetKey = current) {
        if (current == null) {
            Text("Series", style = MaterialTheme.typography.headlineSmall)
            memberships.forEachIndexed { index, series ->
                val books = LibraryRules.seriesBooks(synced.firstOrNull { it.id == series.seriesId }, series.seriesId, state.books)
                val label = listOfNotNull(series.name, series.place()).joinToString(" · ")
                if (books.isEmpty()) Text(label, style = MaterialTheme.typography.bodyLarge)
                else Button(onClick = { chosen = series }, modifier = Modifier.fillMaxWidth().then(if (index == 0) Modifier.focusRequester(focus) else Modifier)) { Text(label) }
            }
            Button(onClick = dismiss, modifier = if (memberships.firstOrNull()?.let { m -> LibraryRules.seriesBooks(synced.firstOrNull { it.id == m.seriesId }, m.seriesId, state.books).isEmpty() } != false) Modifier.focusRequester(focus) else Modifier) { Text("Close") }
        } else {
            Text(current.name, style = MaterialTheme.typography.headlineSmall)
            val owned = state.books.associateBy { it.id }
            val year = java.time.Year.now().value
            LibraryRules.seriesBooks(synced.firstOrNull { it.id == current.seriesId }, current.seriesId, state.books).forEachIndexed { index, (position, item) ->
                val mine = owned[item.id]
                val released = item.publicationYear?.let { it <= year } ?: true
                val place = listOfNotNull(position?.let { "#${if (it % 1.0 == 0.0) it.toLong() else it}" },
                    item.publicationYear?.let { if (released) "$it" else "Out in $it" }).joinToString(" · ")
                val text = listOf(place, item.title).filter { it.isNotBlank() }.joinToString(" · ")
                val dim = mine == null || !(mine.isRead || mine.finishedDate != null) || !released
                if (mine != null) Button(onClick = { open(mine) }, modifier = Modifier.fillMaxWidth().then(if (index == 0) Modifier.focusRequester(focus) else Modifier)) {
                    Text(text, color = if (dim) LocalContentColor.current.copy(alpha = .6f) else LocalContentColor.current)
                } else Text(if (released) "$text · Not in your library" else text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface.copy(alpha = .6f))
            }
            Button(onClick = { if (memberships.size > 1) chosen = null else dismiss() }, modifier = if (owned[LibraryRules.seriesBooks(synced.firstOrNull { it.id == current.seriesId }, current.seriesId, state.books).firstOrNull()?.second?.id] == null) Modifier.focusRequester(focus) else Modifier) {
                Text(if (memberships.size > 1) "Back to series" else "Close")
            }
        }
    }
    LaunchedEffect(current) { runCatching { focus.requestFocus() } }
}

/** Fetches reviews only while open; browsing and opening details never request them. */
@Composable
private fun CommunityReviewsDialog(book: Book, state: LibraryState, model: BookwormsViewModel, dismiss: () -> Unit) {
    var result by remember(book.key()) { mutableStateOf<Result<List<CommunityReview>>?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    val closeFocus = remember { FocusRequester() }
    LaunchedEffect(book.key(), attempt) {
        result = null
        result = model.communityReviews(book)
    }
    TvDialog(dismiss, scrollResetKey = result) {
        Text("Reviews of ${book.title}", style = MaterialTheme.typography.headlineSmall)
        Button(onClick = dismiss, modifier = Modifier.focusRequester(closeFocus)) { Text("Close reviews") }
        when (val loaded = result) {
            null -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                LoadingSpinner(Modifier.size(24.dp)); Text("Loading Hardcover reviews…")
            }
            else -> loaded.fold(
                onSuccess = { list ->
                    if (list.isEmpty()) FocusableParagraph("No written reviews on Hardcover yet.")
                    list.forEach { item ->
                        Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background, RoundedCornerShape(12.dp)).padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(listOfNotNull(item.reader.name, item.rating?.let { "${it.score()} / 5" }, "${item.likes} ${if (item.likes == 1) "like" else "likes"}").joinToString(" · "), style = MaterialTheme.typography.titleSmall)
                            ReviewPreview(item.review.forReader(state.preferences, book.isRead), "${item.reader.name}'s review")
                        }
                    }
                },
                onFailure = { error ->
                    FocusableParagraph(error.message ?: "Reviews could not be loaded.")
                    Button(onClick = { attempt++ }) { Text("Try again") }
                },
            )
        }
    }
    LaunchedEffect(Unit) { closeFocus.requestFocus() }
}

@Composable
private fun Ratings(book: Book, onOpenReviews: (() -> Unit)?) {
    var focused by remember { mutableStateOf(false) }
    val personalWidth = 140.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.35f)
    val distribution = remember(book.ratingDistribution) {
        if (book.ratingDistribution.size == 5) {
            List(10) { index -> if (index % 2 == 1) book.ratingDistribution[index / 2] else 0 }
        } else {
            List(10) { book.ratingDistribution.getOrElse(it) { 0 } }
        }
    }
    val locale = LocalConfiguration.current.locales[0]
    val average = book.communityRating?.let { String.format(locale, "%.2f", it) }
    val count = book.ratingsCount?.let { "${NumberFormat.getIntegerInstance(locale).format(it)} ratings" }
    val summary = buildString {
        append("Your rating: ${book.personalRating?.let { "${it.score()} out of 5" } ?: "Not rated"}. ")
        append("Community rating: ${average?.let { "$it out of 5" } ?: "Not available"}.")
        count?.let { append(" $it.") }
        if (onOpenReviews != null) append(" Select to read community reviews.")
        if (book.ratingDistribution.isNotEmpty()) {
            append(" Rating distribution: ")
            append(distribution.mapIndexed { index, ratings -> "${((index + 1) / 2.0).score()} stars, $ratings ratings" }.joinToString("; "))
        }
    }
    Column(
        Modifier.fillMaxWidth().testTag("rating-summary")
            .border(2.dp, if (focused) MaterialTheme.colorScheme.primary else Color.Transparent, RoundedCornerShape(8.dp))
            .onFocusChanged { focused = it.isFocused }
            .then(if (onOpenReviews != null) Modifier.clickable(onClick = onOpenReviews) else Modifier.focusable())
            .semantics(mergeDescendants = true) { contentDescription = summary }
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Keep one accessible focus target while the compact visual chart omits verbose bin labels.
        FlowRow(Modifier.fillMaxWidth().clearAndSetSemantics {}, horizontalArrangement = Arrangement.spacedBy(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp), maxItemsInEachRow = 2) {
            Column(Modifier.width(personalWidth), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Your rating", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onBackground.copy(alpha = .7f))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (book.personalRating != null) Icon(Icons.Default.Star, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                    Text(book.personalRating?.let { "${it.score()} / 5" } ?: "Not rated", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f, fill = false))
                }
            }
            Column(Modifier.width(320.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Community", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onBackground.copy(alpha = .7f))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (average != null) Icon(Icons.Default.Star, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                    Text(average ?: "Not available", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f, fill = false))
                }
                count?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onBackground.copy(alpha = .7f)) }
                if (book.ratingDistribution.isNotEmpty()) RatingDistribution(distribution)
            }
        }
        if (onOpenReviews != null) Text("Select to read community reviews", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun RatingDistribution(distribution: List<Int>) {
    val peak = distribution.maxOrNull()?.coerceAtLeast(1) ?: 1
    Column(Modifier.widthIn(max = 220.dp).fillMaxWidth().testTag("rating-distribution"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth().height(48.dp), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.Bottom) {
            distribution.forEach { count ->
                Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.BottomCenter) {
                    if (count > 0) {
                        Box(Modifier.fillMaxWidth().fillMaxHeight(count.toFloat() / peak).background(MaterialTheme.colorScheme.primary.copy(alpha = .78f), RoundedCornerShape(topStart = 3.dp, topEnd = 3.dp)))
                    }
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(MaterialTheme.colorScheme.onBackground.copy(alpha = .15f)))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            distribution.indices.forEach { index ->
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    Text(if (index % 2 == 1) ((index + 1) / 2).toString() else "", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onBackground.copy(alpha = .7f))
                }
            }
        }
    }
}
