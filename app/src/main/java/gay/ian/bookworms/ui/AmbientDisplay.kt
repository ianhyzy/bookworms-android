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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntOffset
import androidx.tv.material3.Button
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import gay.ian.bookworms.domain.*
import kotlinx.coroutines.delay

/** The Ambient drawer page. Timing choices live here, and only its button starts a presentation. */
@Composable
internal fun AmbientScreen(state: LibraryState, model: BookwormsViewModel, canStart: Boolean, start: () -> Unit) {
    val prefs = state.preferences
    // Two columns keep Start above the fold at TV resolutions and larger text sizes.
    Row(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(48.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            Text("Ambient mode", style = MaterialTheme.typography.headlineMedium)
            FocusableParagraph("Shows books from the views you choose here and changes them every minute. Press any remote button to return. Reviews with spoilers stay hidden, and TalkBack turns ambient mode off.")
            Button(onClick = start, enabled = canStart) {
                Icon(Icons.Default.PlayArrow, contentDescription = null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Start ambient mode")
            }
            if (!canStart) Text("Available when a chosen view has books and covers are ready.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("Views", style = MaterialTheme.typography.titleSmall)
            // Independent of the drawer; My Shelf is always included.
            listOf(Destination.FOLLOWING, Destination.COMPARISON, Destination.SHARED).forEach { view ->
                val included = view in prefs.ambientDestinations
                ToggleRow(view.title(), included) {
                    model.preferences { it.copy(ambientViews = if (included) it.ambientDestinations - view else it.ambientDestinations + view) }
                }
            }
            ChoiceRow("Switch views every", listOf(5, 10, 15), prefs.viewMinutes, { "$it minutes" }) { choice -> model.preferences { it.copy(viewMinutes = choice) } }
            ChoiceRow("Stop after", listOf(30, 60, 120, 0), prefs.sessionMinutes, { if (it == 0) "Until stopped" else if (it < 60) "$it minutes" else "${it / 60} hour${if (it > 60) "s" else ""}" }) { choice -> model.preferences { it.copy(sessionMinutes = choice) } }
        }
    }
}

/** A user-started presentation of already prepared data, with no repository or network actions. */
@Composable
internal fun AmbientDisplay(state: LibraryState, data: DisplayCollections, artwork: ArtworkRepository, animations: Boolean, stop: () -> Unit) {
    val focus = remember { FocusRequester() }
    var minute by remember { mutableIntStateOf(0) }
    val started = remember { SystemClock.elapsedRealtime() }
    val destinations = remember(state.preferences.ambientDestinations, data, state.social) {
        state.preferences.ambientDestinations.sortedBy { it.ordinal }.filter {
            when (it) {
                Destination.SHELF -> data.shelf.isNotEmpty()
                Destination.FOLLOWING -> !state.social?.activities.isNullOrEmpty()
                Destination.COMPARISON -> data.mine.isNotEmpty() || data.theirs.isNotEmpty()
                Destination.SHARED -> data.shared.isNotEmpty()
                Destination.AMBIENT, Destination.SETTINGS -> false
            }
        }
    }
    val drift = if (animations) {
        val transition = rememberInfiniteTransition(label = "Display drift")
        val value by transition.animateFloat(initialValue = -3f, targetValue = 3f, animationSpec = infiniteRepeatable(tween(60_000, easing = LinearEasing), RepeatMode.Reverse), label = "Horizontal display drift")
        value
    } else 0f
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
        Column(Modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = 32.dp).offset { IntOffset(drift.dp.roundToPx(), 0) }, verticalArrangement = Arrangement.spacedBy(12.dp)) {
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
                    AmbientBooks(data.mine.map { it.book }, state, artwork, minute, Modifier.weight(1f))
                    Text(state.readerName() ?: "Followed reader", color = Color(0xFFD9D0BF), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    AmbientBooks(data.theirs.map { it.book }, state, artwork, minute, Modifier.weight(1f))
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
            val base = shelfBaseInset(compact = false) + 8.dp
            val coverHeight = minOf(maxHeight - base, 292.dp, availableWidth * 1.5f)
            // Ambient mode is always dark, so its board uses the dark wood color.
            ShelfBoard(Modifier.align(Alignment.BottomCenter), color = shelfColor(dark = true, wood = true))
            Row(Modifier.align(Alignment.BottomCenter).padding(bottom = base), horizontalArrangement = Arrangement.spacedBy(gap), verticalAlignment = Alignment.Bottom) {
                repeat(count) { index ->
                    val book = books[(index + offset) % books.size]
                    BookArtwork(book, state, artwork, Modifier.width(coverHeight / 1.5f).height(coverHeight))
                }
            }
        }
    }
}
