@file:OptIn(androidx.tv.material3.ExperimentalTvMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package gay.ian.bookworms.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
internal fun BookDetails(book: Book, state: LibraryState, artwork: ArtworkRepository, dismiss: () -> Unit) {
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
                        FocusableParagraph(listOfNotNull(
                            book.finishedDate?.let { "Finished ${state.preferences.dateStyle.format(it)}" },
                            book.format, book.pageCount?.let { "$it pages" }, book.publicationYear?.toString(),
                            book.genres.firstOrNull { it.isNotBlank() },
                        ).joinToString(" · ").ifBlank { "Edition details not available" }, Modifier.testTag("book-metadata"))
                    }
                    item { Ratings(book) }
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
}

@Composable
private fun Ratings(book: Book) {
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
        if (book.ratingDistribution.isNotEmpty()) {
            append(" Rating distribution: ")
            append(distribution.mapIndexed { index, ratings -> "${((index + 1) / 2.0).score()} stars, $ratings ratings" }.joinToString("; "))
        }
    }
    Column(
        Modifier.fillMaxWidth().testTag("rating-summary")
            .border(2.dp, if (focused) MaterialTheme.colorScheme.primary else Color.Transparent, RoundedCornerShape(8.dp))
            .onFocusChanged { focused = it.isFocused }.focusable()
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
