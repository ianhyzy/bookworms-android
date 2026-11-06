@file:OptIn(androidx.tv.material3.ExperimentalTvMaterial3Api::class)

package gay.ian.bookworms.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.*
import gay.ian.bookworms.domain.*
import java.time.Month
import java.time.format.TextStyle
import java.util.Locale

/** Totals, a monthly chart and a cover shelf for one year of finished books. */
@Composable
internal fun YearInReviewScreen(state: LibraryState, years: List<YearInReview>, artwork: ArtworkRepository, model: BookwormsViewModel, open: (Book) -> Unit) {
    if (years.isEmpty()) {
        StatusPanel("No finished books yet", "Year in Review groups books by the date you finished them. Books without a finish date are left out.")
        return
    }
    val review = years.firstOrNull { it.year == state.preferences.reviewYear } ?: years.first()
    var picker by remember { mutableStateOf(false) }
    var selectedId by rememberSaveable(review.year) { mutableStateOf<Long?>(null) }
    val selected = review.shelf.firstOrNull { it.id == selectedId } ?: review.shelf.firstOrNull()
    val tabFocus = LocalSelectedTabFocus.current
    Column(Modifier.fillMaxSize().focusRestorer().focusGroup(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = { picker = true }, modifier = if (tabFocus != null) Modifier.focusProperties { up = tabFocus } else Modifier) { Text("Year: ${review.year}") }
            Text("Statistics include every book finished in ${review.year}; Settings shelf filters do not apply.", style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = .65f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            StatTile("Books read", "${review.books.size}", Modifier.weight(1f))
            StatTile("Pages", "%,d".format(review.pages), Modifier.weight(1f), "${review.booksWithPages} of ${review.books.size} books")
            StatTile("Average rating", review.averageRating?.let { "%.1f".format(Locale.ROOT, it) } ?: "—", Modifier.weight(1f), "${review.ratedBooks} rated")
            StatTile("Busiest month", review.busiestMonth?.let { monthName(it, TextStyle.FULL) } ?: "—", Modifier.weight(1f))
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            MonthlyChart(review, Modifier.weight(1.1f))
            Column(Modifier.weight(1f).background(MaterialTheme.colorScheme.surface, RoundedCornerShape(12.dp)).padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                FocusableParagraph(buildString {
                    append("Top genres: ").append(review.genres.joinToString { "${it.first} (${it.second})" }.ifBlank { "Not recorded" })
                    review.topAuthor?.let { append("\nMost-read author: ${it.first} (${it.second} books)") }
                    append("\nFormats: ").append(review.formats.joinToString { "${it.first} (${it.second})" }.ifBlank { "Not recorded" })
                    // Records share this panel, which has spare height beside the chart, so the shelf keeps its room.
                    recordsText(review)?.let { append("\n").append(it) }
                }, style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (review.shelf.isNotEmpty()) {
            BookShelf(review.shelf, state, artwork, onFocus = { selectedId = it.id }, open = open, modifier = Modifier.weight(1f), compact = true)
        }
        selected?.let {
            Text(it.title, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(it.author, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            BookCaptionLine(it, state.preferences.dateFormat)
        }
    }
    if (picker) YearDialog(years.map { it.year }, review.year, choose = { year -> model.preferences { it.copy(reviewYear = year) } }) { picker = false }
}

@Composable
private fun StatTile(label: String, value: String, modifier: Modifier, detail: String? = null) {
    Column(modifier.background(MaterialTheme.colorScheme.surface, RoundedCornerShape(12.dp)).padding(horizontal = 12.dp, vertical = 8.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        detail?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

/** Static bars; one focusable paragraph carries the counts as text for TalkBack. */
@Composable
private fun MonthlyChart(review: YearInReview, modifier: Modifier) {
    val peak = review.monthlyCounts.max().coerceAtLeast(1)
    Column(modifier.background(MaterialTheme.colorScheme.surface, RoundedCornerShape(12.dp)).padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Books per month", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(Modifier.fillMaxWidth().height(56.dp).clearAndSetSemantics {}, horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.Bottom) {
            review.monthlyCounts.forEach { count ->
                Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.BottomCenter) {
                    if (count > 0) Box(Modifier.fillMaxWidth().fillMaxHeight(count.toFloat() / peak).background(MaterialTheme.colorScheme.primary.copy(alpha = .78f), RoundedCornerShape(topStart = 3.dp, topEnd = 3.dp)))
                }
            }
        }
        Row(Modifier.fillMaxWidth().clearAndSetSemantics {}, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            (1..12).forEach { month ->
                Text(monthName(month, TextStyle.NARROW), Modifier.weight(1f), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
        }
        FocusableParagraph(review.monthlyCounts.mapIndexedNotNull { index, count -> if (count > 0) "${monthName(index + 1, TextStyle.SHORT)} $count" else null }.joinToString(" · "))
    }
}

@Composable
private fun YearDialog(years: List<Int>, selected: Int, choose: (Int) -> Unit, dismiss: () -> Unit) {
    val initialFocus = remember { FocusRequester() }
    TvDialog(dismiss) {
        Text("Choose a year", style = MaterialTheme.typography.headlineSmall)
        years.forEach { year ->
            Button(onClick = { choose(year); dismiss() }, modifier = Modifier.fillMaxWidth().then(if (year == selected) Modifier.focusRequester(initialFocus) else Modifier)) {
                Text("$year${if (year == selected) " ✓" else ""}")
            }
        }
    }
    LaunchedEffect(Unit) { initialFocus.requestFocus() }
}

/** The Records panel: the longest, shortest (when page counts differ) and highest-rated books. */
internal fun recordsText(review: YearInReview): String? = listOfNotNull(
    review.longest?.let { "Longest: ${it.title} (${"%,d".format(it.pageCount)} pages)" },
    review.shortest?.let { "Shortest: ${it.title} (${"%,d".format(it.pageCount)} pages)" },
    review.highestRated?.let { "Highest rated: ${it.title} (${it.personalRating?.score()} / 5)" },
).takeIf { it.isNotEmpty() }?.joinToString("\n", prefix = "Records: ")

internal fun monthName(month: Int, style: TextStyle) = Month.of(month).getDisplayName(style, Locale.getDefault())
