@file:OptIn(androidx.tv.material3.ExperimentalTvMaterial3Api::class)

package gay.ian.bookworms.ui

import android.os.SystemClock
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntOffset
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import gay.ian.bookworms.domain.*
import kotlinx.coroutines.delay

/** A user-started presentation of already prepared data, with no repository or network actions. */
@Composable
internal fun AmbientDisplay(state: LibraryState, data: DisplayCollections, artwork: ArtworkRepository, animations: Boolean, stop: () -> Unit) {
    val focus = remember { FocusRequester() }
    var minute by remember { mutableIntStateOf(0) }
    val started = remember { SystemClock.elapsedRealtime() }
    val destinations = remember(state.preferences.enabledViews, data, state.social) {
        state.preferences.enabledViews.sortedBy { it.ordinal }.filter {
            when (it) {
                Destination.SHELF -> data.shelf.isNotEmpty()
                Destination.FOLLOWING -> !state.social?.activities.isNullOrEmpty()
                Destination.COMPARISON -> data.mine.isNotEmpty() || data.theirs.isNotEmpty()
                Destination.SHARED -> data.shared.isNotEmpty()
                Destination.SETTINGS -> false
            }
        }
    }
    // Keep the State unread here: offset {} reads it in the layout phase, so drift never recomposes.
    val drift: State<Float> = if (animations) {
        rememberInfiniteTransition(label = "Display drift")
            .animateFloat(initialValue = -3f, targetValue = 3f, animationSpec = infiniteRepeatable(tween(60_000, easing = LinearEasing), RepeatMode.Reverse), label = "Horizontal display drift")
    } else remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) { focus.requestFocus() }
    LaunchedEffect(started, state.preferences.sessionMinutes) {
        while (true) {
            delay(60_000)
            val frame = DisplayTimeline.frame(SystemClock.elapsedRealtime() - started, state.preferences.viewMinutes, state.preferences.sessionMinutes, destinations.size)
            if (frame.expired) { stop(); break }
            minute = frame.contentIndex
        }
    }
    val frame = DisplayTimeline.frame(minute.toLong() * 60_000, state.preferences.viewMinutes, state.preferences.sessionMinutes, destinations.size)
    val destination = destinations.getOrNull(frame.viewIndex) ?: Destination.SHELF
    Box(Modifier.fillMaxSize().background(Color(0xFF151411)).focusRequester(focus).focusable()) {
        Column(Modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = 32.dp).offset { IntOffset(drift.value.dp.roundToPx(), 0) }, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (state.sample) Text("Fictional sample library", color = Color(0xFFBBAF9B), style = MaterialTheme.typography.labelMedium)
            when (destination) {
                Destination.FOLLOWING -> {
                    val entries = state.social?.activities.orEmpty()
                    val activity = entries.getOrNull(minute % entries.size.coerceAtLeast(1))
                    activity?.let {
                        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(32.dp), verticalAlignment = Alignment.CenterVertically) {
                            it.book?.let { book -> BookArtwork(book, state, artwork, Modifier.width(190.dp).heightIn(max = 300.dp).fillMaxHeight()) }
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Text(it.reader.name, color = Color(0xFFD9D0BF), style = MaterialTheme.typography.headlineSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(it.summary, color = Color(0xFFD9D0BF), style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                it.book?.let { book -> Text(book.title, color = Color(0xFFD9D0BF), style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                                it.review?.let { review -> Text(if (review.spoiler) "Review hidden because it contains spoilers" else review.text, color = Color(0xFFBBAF9B), style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis) }
                            }
                        }
                    }
                }
                Destination.COMPARISON -> {
                    Text("Your shelf", color = Color(0xFFD9D0BF), style = MaterialTheme.typography.titleSmall)
                    AmbientBooks(remember(data.mine) { data.mine.map { it.book } }, state, artwork, minute, Modifier.weight(1f))
                    Text(state.readerName() ?: "Followed reader", color = Color(0xFFD9D0BF), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    AmbientBooks(remember(data.theirs) { data.theirs.map { it.book } }, state, artwork, minute, Modifier.weight(1f))
                }
                Destination.SHARED -> {
                    val shared = data.shared.getOrNull(minute % data.shared.size.coerceAtLeast(1))
                    shared?.let {
                        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(32.dp), verticalAlignment = Alignment.CenterVertically) {
                            BookArtwork(it.book, state, artwork, Modifier.width(190.dp).heightIn(max = 300.dp).fillMaxHeight())
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Text(it.book.title, color = Color(0xFFD9D0BF), style = MaterialTheme.typography.headlineSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(it.book.author, color = Color(0xFFBBAF9B), style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text("You: ${it.mine.rating?.score() ?: "Unrated"} / 5", color = Color(0xFFD9D0BF))
                                Text("${state.readerName() ?: "Reader"}: ${it.theirs.rating?.score() ?: "Unrated"} / 5", color = Color(0xFFD9D0BF), maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text("Reviews remain hidden in display mode", color = Color(0xFFBBAF9B))
                            }
                        }
                    }
                }
                else -> {
                    AmbientBooks(data.shelf, state, artwork, minute, Modifier.weight(1f))
                    data.shelf.getOrNull(minute % data.shelf.size.coerceAtLeast(1))?.let {
                        Text(it.title, color = Color(0xFFD9D0BF), style = MaterialTheme.typography.headlineSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(it.author, color = Color(0xFFBBAF9B), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            Text("Press a direction, Select, or Back to return", color = Color(0xFF817A6E), style = MaterialTheme.typography.labelMedium)
        }
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .16f)))
    }
}

@Composable
private fun AmbientBooks(books: List<Book>, state: LibraryState, artwork: ArtworkRepository, offset: Int, modifier: Modifier) {
    BoxWithConstraints(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        if (books.isEmpty()) {
            Text("No rated books available", color = Color(0xFFBBAF9B))
        } else {
            val count = books.size.coerceAtMost(5)
            val gap = 24.dp
            val availableWidth = ((maxWidth - gap * (count - 1)) / count).coerceAtLeast(1.dp)
            val coverHeight = minOf(maxHeight, 292.dp, availableWidth * 1.5f)
            Row(horizontalArrangement = Arrangement.spacedBy(gap), verticalAlignment = Alignment.CenterVertically) {
                repeat(count) { index ->
                    val book = books[(index + offset) % books.size]
                    BookArtwork(book, state, artwork, Modifier.width(coverHeight / 1.5f).height(coverHeight))
                }
            }
        }
    }
}
