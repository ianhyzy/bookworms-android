@file:OptIn(androidx.tv.material3.ExperimentalTvMaterial3Api::class)

package gay.ian.bookworms.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.*
import gay.ian.bookworms.domain.*
import java.text.NumberFormat
import java.time.Month
import java.time.format.TextStyle
import java.util.Locale
import kotlin.random.Random

/**
 * One calendar year of reading: totals, books per month, top genres, the most-read author,
 * formats, and the longest, shortest, and highest-rated books, above a shelf of the year's covers with the My Shelf caption. The header's year button
 * switches years; statistics are prepared with the library, so this view only reads them. Focus
 * first enters at `entry`'s cover, or the stack holding it, not the year button. Two or more books
 * of one series stand as one stack; selecting it opens the stack's books in the series pop-up, and
 * selecting one there opens its details.
 */
@Composable
internal fun YearInReviewScreen(state: LibraryState, years: List<YearInReview>, artwork: ArtworkRepository, model: BookwormsViewModel, entry: Book? = null, open: (Book) -> Unit) {
    val chosen by model.reviewYear.collectAsStateWithLifecycle()
    val review = years.firstOrNull { it.year == chosen } ?: years.firstOrNull()
    var picking by remember { mutableStateOf(false) }
    if (review == null) {
        StatusPanel("Your year in books", "Finished books with a recorded date appear here, grouped by year.")
        return
    }
    // Statistics are text, not controls, so they take focus only for TalkBack.
    val talkBack = LocalAccessibilityPreferences.current?.talkBack == true
    val photo = remember { shelfPhotos(Random.nextInt(3)).first() }
    val covers = remember(review) { review.shelf.map { it.book } }
    val places = remember(review) { review.shelf.associateBy { it.book.key() } }
    val start = remember { review.shelf.firstOrNull { place -> place.books.any { it.isEntry(entry) } }?.book }
    val shelfFocus = remember { FocusRequester() }
    var selectedId by rememberSaveable(review.year) { mutableStateOf((start ?: covers.firstOrNull())?.id) }
    val selected = review.shelf.firstOrNull { it.book.id == selectedId } ?: review.shelf.firstOrNull()
    var stack by remember { mutableStateOf<ShelfItem?>(null) }
    Column(Modifier.fillMaxSize().entryFocus(shelfFocus.takeIf { start != null }), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("${review.year} in books", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            Button(onClick = { picking = true }, modifier = Modifier.semantics { contentDescription = "Year: ${review.year}" }) { Text("${review.year} ▾") }
        }
        Totals(review, Modifier.focusable(talkBack))
        // Tall enough for three labeled lines, as on tvOS; the shelf takes the rest.
        Row(Modifier.fillMaxWidth().height(136.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            MonthlyChart(review, Modifier.weight(1f).focusable(talkBack))
            Highlights(review, Modifier.width(if (review.longest == null) 310.dp else 270.dp).focusable(talkBack))
            if (review.longest != null) Records(review, Modifier.width(270.dp).focusable(talkBack))
        }
        // Another year's shelf doesn't hold `start`.
        BookShelf(covers, state, artwork, onFocus = { selectedId = it.id }, modifier = Modifier.weight(1f).focusRequester(shelfFocus), photo = photo,
            open = { book -> val place = places[book.key()]; if (place?.seriesName != null) stack = place else open(book) },
            entryKey = start?.key()?.takeIf { key -> covers.any { it.key() == key } },
            describe = { book -> places[book.key()]?.let { place -> place.seriesName?.let { "$it, ${bookCount(place.books.size)}. Open series" } } ?: coverDescription(book) },
            stackSize = { places[it.key()]?.books?.size ?: 1 })
        selected?.let { BookCaption(it.book, state, place = it) }
    }
    stack?.let { place ->
        SeriesPopup(place.asSeries(), null, state, artwork, dismiss = { stack = null }, subtitle = "${bookCount(place.books.size)} read in ${review.year}") { chosen ->
            stack = null
            open(chosen)
        }
    }
    if (picking) OptionDialog("Choose a year", years.map { it.year }, review.year, { it.toString() }, dismiss = { picking = false }) { model.selectReviewYear(it); picking = false }
}

/** A stack's books as a series for [SeriesPopup], in series order; an unknown position is NaN. */
private fun ShelfItem.asSeries() = SeriesInfo(book.seriesId ?: 0, seriesName.orEmpty(),
    books.map { SeriesInfo.SeriesBook(it.id, it.title, it.seriesPosition ?: Double.NaN, it.publicationYear, it.coverUrl) })

/** The four totals, each a title, value, and detail: books read, pages, average rating, and busiest month. */
internal fun YearInReview.totals(): List<Triple<String, String, String>> {
    val number = NumberFormat.getIntegerInstance()
    val pagesDetail = when (booksWithPages) {
        0 -> "No page counts recorded"
        books.size -> "Across every book"
        else -> "Across $booksWithPages of ${books.size} books"
    }
    return listOf(
        Triple("Books read", number.format(books.size), "Finished in $year"),
        Triple("Pages", if (pages > 0) number.format(pages) else "—", pagesDetail),
        Triple("Average rating", averageRating?.let { String.format(Locale.getDefault(), "%.1f", it) } ?: "—",
            if (ratedBooks > 0) "From ${bookCount(ratedBooks)} rated" else "No ratings recorded"),
        Triple("Busiest month", busiestMonth?.let(::monthName) ?: "—", busiestMonth?.let { bookCount(monthlyCounts[it - 1]) }.orEmpty()),
    )
}

@Composable
private fun Totals(review: YearInReview, modifier: Modifier) {
    val tiles = review.totals()
    Row(modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        tiles.forEach { (title, value, detail) ->
            Column(Modifier.weight(1f).background(MaterialTheme.colorScheme.surface.copy(alpha = .85f), RoundedCornerShape(14.dp)).padding(horizontal = 14.dp, vertical = 6.dp)) {
                Text(title, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(value, style = MaterialTheme.typography.headlineSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** Twelve bars with one spoken summary, so the chart has a text equivalent. */
@Composable
private fun MonthlyChart(review: YearInReview, modifier: Modifier) {
    val peak = review.monthlyCounts.max().coerceAtLeast(1)
    val summary = "Books by month: " + review.monthlyCounts.mapIndexed { index, count -> "${monthName(index + 1)} $count" }.joinToString(", ")
    Column(modifier.fillMaxHeight().background(MaterialTheme.colorScheme.surface.copy(alpha = .85f), RoundedCornerShape(14.dp)).padding(horizontal = 14.dp, vertical = 8.dp)
        .semantics(mergeDescendants = true) { contentDescription = summary }) {
        Text("Books by month", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(Modifier.fillMaxWidth().weight(1f).clearAndSetSemantics {}, horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.Bottom) {
            review.monthlyCounts.forEachIndexed { index, count ->
                Column(Modifier.weight(1f).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Bottom) {
                    // Two-digit counts are wider than a bar beside the records panel, so they extend into the gaps.
                    if (count > 0) Text("$count", style = MaterialTheme.typography.labelSmall, maxLines = 1, softWrap = false, modifier = Modifier.wrapContentWidth(unbounded = true))
                    Box(Modifier.fillMaxWidth().fillMaxHeight(.62f * count / peak).background(MaterialTheme.colorScheme.primary.copy(alpha = .8f), RoundedCornerShape(topStart = 3.dp, topEnd = 3.dp)))
                    Text(monthName(index + 1).take(1), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun Highlights(review: YearInReview, modifier: Modifier) {
    Panel(modifier.semantics(mergeDescendants = true) {}) {
        Labeled("Top genres") { Text(review.genres.joinToString(" · ") { it.name }.ifEmpty { "No genres recorded" }, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        review.topAuthor?.let { Labeled("Most-read author") { Text("${it.name} · ${bookCount(it.count)}", style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis) } }
        if (review.formats.isNotEmpty()) Labeled("Formats") {
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                review.formats.forEach { format ->
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = "${format.name}: ${bookCount(format.count)}" }) {
                        Icon(formatIcon(format.name), contentDescription = null, modifier = Modifier.size(16.dp))
                        Text("${format.count}", style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
    }
}

/** The year's longest, shortest, and highest-rated books, each title under its label. */
@Composable
private fun Records(review: YearInReview, modifier: Modifier) {
    val number = NumberFormat.getIntegerInstance()
    val records = listOfNotNull(
        review.longest?.let { Record("Longest", it, "${number.format(it.pageCount ?: 0)} pages") },
        review.shortest?.let { Record("Shortest", it, "${number.format(it.pageCount ?: 0)} pages") },
        review.favorite?.let { book -> book.personalRating?.let { Record("Highest rated", book, "★ ${it.score()}", "${it.score()} out of 5 stars") } },
    )
    Panel(modifier.clearAndSetSemantics { contentDescription = records.joinToString(". ") { "${it.label}: ${it.book.title}, ${it.spoken}" } }) {
        records.forEach { record ->
            Labeled(record.label) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    // The title before any subtitle truncates first, so the detail stays whole.
                    BookText(record.book.title.substringBefore(':'), record.book, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(" · ${record.detail}", style = MaterialTheme.typography.bodyMedium, maxLines = 1, softWrap = false)
                }
            }
        }
    }
}

/** A Year in Review panel: up to three [Labeled] values. */
@Composable
private fun Panel(modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxHeight().background(MaterialTheme.colorScheme.surface.copy(alpha = .85f), RoundedCornerShape(14.dp)).padding(horizontal = 14.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp), content = content)
}

/** A caption-styled label above its value. */
@Composable
private fun Labeled(label: String, value: @Composable () -> Unit) {
    Column {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        value()
    }
}

/** One line of [Records]; `spoken` replaces symbols in `detail` for TalkBack. */
private class Record(val label: String, val book: Book, val detail: String, val spoken: String = detail)

internal fun monthName(month: Int) = Month.of(month).getDisplayName(TextStyle.FULL, Locale.getDefault())
internal fun bookCount(count: Int) = if (count == 1) "1 book" else "$count books"
