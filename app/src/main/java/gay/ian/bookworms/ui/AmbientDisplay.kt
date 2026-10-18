@file:OptIn(androidx.tv.material3.ExperimentalTvMaterial3Api::class)

package gay.ian.bookworms.ui

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.runtime.*
import java.io.File
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntOffset
import androidx.tv.material3.Button
import androidx.tv.material3.Icon
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.MaterialTheme
import gay.ian.bookworms.domain.*
import kotlinx.coroutines.delay

/**
 * The Ambient drawer page. View and timing choices live here, and only its button starts a
 * presentation. Like Settings, it uses the system font.
 */
@Composable
internal fun AmbientScreen(state: LibraryState, model: BookwormsViewModel, canStart: Boolean, systemTypography: androidx.tv.material3.Typography, start: () -> Unit) {
    MaterialTheme(colorScheme = MaterialTheme.colorScheme, typography = systemTypography) { AmbientPage(state, model, canStart, start) }
}

@Composable
private fun AmbientPage(state: LibraryState, model: BookwormsViewModel, canStart: Boolean, start: () -> Unit) {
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
            if (!canStart) Text("Available when a chosen view has books and covers are ready. Choose at least one view.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("Views", style = MaterialTheme.typography.titleSmall)
            // Independent of the drawer; hiding a view from the menu doesn't remove it here.
            AMBIENT_VIEWS.forEach { view ->
                val included = view in prefs.ambientDestinations
                ToggleRow(view.title(), included) {
                    model.preferences { it.copy(ambientViews = if (included) it.ambientDestinations - view else it.ambientDestinations + view) }
                }
            }
            ChoiceRow("Switch views every", listOf(5, 10, 15), prefs.viewMinutes, { "$it minutes" }) { choice -> model.preferences { it.copy(viewMinutes = choice) } }
            ChoiceRow("Stop after", listOf(30, 60, 120, 0), prefs.sessionMinutes, { if (it == 0) "Until stopped" else if (it < 60) "$it minutes" else "${it / 60} hour${if (it > 60) "s" else ""}" }) { choice -> model.preferences { it.copy(sessionMinutes = choice) } }
            ToggleRow("Show my Hardcover profile QR code", prefs.showsProfileCode) { model.preferences { it.copy(showsProfileCode = !it.showsProfileCode) } }
            Text(when {
                hardcoverProfileUrl(state.social?.owner?.username) != null -> "Guests can scan it to find you on Hardcover. It appears in ambient mode and the screensaver."
                state.sample -> "Connect Hardcover to show your profile."
                else -> "Appears after Bookworms loads your Hardcover profile, which needs Feed, Compare Shelves, Book Club, or Friends' Picks turned on."
            }, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** A user-started presentation of already prepared data, with no repository or network actions. */
@Composable
internal fun AmbientDisplay(state: LibraryState, data: DisplayCollections, artwork: ArtworkRepository, stop: () -> Unit) {
    val focus = remember { FocusRequester() }
    var minute by remember { mutableIntStateOf(0) }
    val started = remember { SystemClock.elapsedRealtime() }
    val destinations = remember(state.preferences.ambientDestinations, data, state.social) {
        state.preferences.ambientDestinations.sortedBy { it.ordinal }.filter {
            when (it) {
                Destination.SHELF -> data.shelf.isNotEmpty()
                Destination.YEAR_IN_REVIEW -> data.years.isNotEmpty()
                Destination.FOLLOWING -> !state.social?.activities.isNullOrEmpty()
                Destination.COMPARISON -> data.mine.isNotEmpty() || data.theirs.isNotEmpty()
                Destination.SHARED -> data.shared.isNotEmpty()
                Destination.FRIENDS_PICKS -> data.picks.isNotEmpty()
                Destination.AMBIENT, Destination.SETTINGS -> false
            }
        }
    }
    if (destinations.isEmpty()) {
        LaunchedEffect(Unit) { stop() }
        return
    }
    // OLED burn-in protection: shift everything a few dp once a minute, in the same frame as the
    // content change, instead of animating every frame. The screen is static between changes.
    val step = DRIFT_STEPS[minute % DRIFT_STEPS.size]
    val owner = state.social?.owner?.username
    val profile = if (state.preferences.showsProfileCode && !state.sample) hardcoverProfileUrl(owner) else null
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
    Box(Modifier.fillMaxSize().background(AMBIENT_BACKGROUND).focusRequester(focus).focusable()) {
      CompositionLocalProvider(LocalBookTextGround provides AMBIENT_BACKGROUND) {
        // The profile code takes a strip on the right, so it never covers a shelf or caption.
        Column(Modifier.fillMaxSize().padding(start = 48.dp, end = if (profile != null) 48.dp + PROFILE_CODE_SIZE + 32.dp else 48.dp, top = 32.dp, bottom = 32.dp)
            .offset { IntOffset(step.first.dp.roundToPx(), step.second.dp.roundToPx()) }, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (state.sample) Text("Fictional sample library", color = Color(0xFFBBAF9B), style = MaterialTheme.typography.labelMedium)
            when (destination) {
                Destination.YEAR_IN_REVIEW -> data.years.firstOrNull()?.let { AmbientYear(it, state, artwork, minute, Modifier.weight(1f)) }
                Destination.FOLLOWING -> {
                    val entries = state.social?.activities.orEmpty()
                    val activity = entries.getOrNull(minute % entries.size.coerceAtLeast(1))
                    activity?.let {
                        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(32.dp), verticalAlignment = Alignment.CenterVertically) {
                            it.book?.let { book -> BookArtwork(book, state, artwork, Modifier.width(190.dp).heightIn(max = 300.dp).fillMaxHeight()) }
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Text(it.reader.name, color = Color(0xFFD9D0BF), style = MaterialTheme.typography.headlineSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(it.summary, color = Color(0xFFD9D0BF), style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                it.book?.let { book -> BookText(book.title, book, color = Color(0xFFD9D0BF), style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                                it.review?.let { review -> BookText(if (review.spoiler) "Review hidden because it contains spoilers" else review.text, it.book, color = Color(0xFFBBAF9B), style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis) }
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
                // Covers only, as on tvOS; the browsing caption names the fans.
                Destination.FRIENDS_PICKS -> AmbientBooks(data.picks.map { it.book }, state, artwork, minute, Modifier.weight(1f))
                Destination.SHARED -> {
                    val shared = data.shared.getOrNull(minute % data.shared.size.coerceAtLeast(1))
                    shared?.let {
                        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(32.dp), verticalAlignment = Alignment.CenterVertically) {
                            BookArtwork(it.book, state, artwork, Modifier.width(190.dp).heightIn(max = 300.dp).fillMaxHeight())
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                BookText(it.book.title, it.book, color = Color(0xFFD9D0BF), style = MaterialTheme.typography.headlineSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(it.book.author, color = Color(0xFFBBAF9B), style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text("You: ${it.mine.rating?.score() ?: "Unrated"} / 5", color = Color(0xFFD9D0BF))
                                Text("${state.readerName() ?: "Reader"}: ${it.theirs.rating?.score() ?: "Unrated"} / 5", color = Color(0xFFD9D0BF), maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text("Reviews remain hidden in display mode", color = Color(0xFFBBAF9B))
                            }
                        }
                    }
                }
                else -> {
                    // Books finished on this date in earlier years lead each visit, one a minute. Only
                    // prepared covers lead: the date can change after the last preparation, and the
                    // presentation never downloads one. The file check covers a cache the system cleared.
                    val leads = remember(data.onThisDay, state.configurations) { data.onThisDay.filter { artwork.cachedPath(it, state.configurations)?.let { File(it).isFile } == true } }
                    val lead = leads.getOrNull(frame.visitIndex)
                    if (lead != null) OnThisDay(lead, data.onThisDayYear, state, artwork, Modifier.weight(1f))
                    else {
                        AmbientBooks(data.shelf, state, artwork, minute, Modifier.weight(1f))
                        data.shelf.getOrNull(minute % data.shelf.size.coerceAtLeast(1))?.let {
                            BookText(it.title, it, color = Color(0xFFD9D0BF), style = MaterialTheme.typography.headlineSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(it.author, color = Color(0xFFBBAF9B), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            Text("Press a direction, Select, or Back to return", color = Color(0xFF817A6E), style = MaterialTheme.typography.labelMedium)
        }
        // The white code is the brightest patch on screen, so it alternates between the top and bottom
        // of its strip each minute, with the content change, and drifts with the content.
        profile?.let { url ->
            ScanToOpen(url, "@$owner on Hardcover", "QR code that opens $owner's Hardcover profile",
                Modifier.align(if (minute % 2 == 0) Alignment.BottomEnd else Alignment.TopEnd).padding(end = 48.dp, top = 32.dp, bottom = 32.dp)
                    .offset { IntOffset(step.first.dp.roundToPx(), step.second.dp.roundToPx()) },
                size = PROFILE_CODE_SIZE, captionColor = Color(0xFFBBAF9B))
        }
      }
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .16f)))
    }
}

/**
 * Up to five covers standing on a dark board, starting at `offset`. Each cover takes its prepared
 * proportions, so it stands on the board.
 */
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
                    val cover = artwork.cachedCover(book, state.configurations)
                    val ratio = cover?.ratio ?: (2f / 3f)
                    val width = minOf(coverHeight * ratio, coverHeight / 1.5f)
                    // Only the owner's current reads carry progress, so comparison rows draw nothing.
                    BookArtwork(book, state, artwork, Modifier.width(width).height(width / ratio), state.preferences.progressStyle, cover?.path)
                }
            }
        }
    }
}

/** One book finished on this date in an earlier year, beside its cover; `year` is the current one. */
@Composable
private fun OnThisDay(book: Book, year: Int, state: LibraryState, artwork: ArtworkRepository, modifier: Modifier) {
    val years = year - (book.finishedYearMonth()?.first ?: 0)
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(48.dp), verticalAlignment = Alignment.CenterVertically) {
        BookArtwork(book, state, artwork, Modifier.fillMaxHeight(.8f).aspectRatio(2f / 3f, matchHeightConstraintsFirst = true))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(if (years == 1) "One year ago today" else "$years years ago today", color = Color(0xFFBBAF9B), style = MaterialTheme.typography.titleMedium)
            BookText(book.title, book, color = Color(0xFFD9D0BF), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold, maxLines = 3, overflow = TextOverflow.Ellipsis)
            Text(book.author, color = Color(0xFFD9D0BF), style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            // Stars take the surrounding text color, which outside ambient mode can be dark.
            CompositionLocalProvider(LocalContentColor provides Color(0xFFD9D0BF)) {
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("You finished it", color = Color(0xFFBBAF9B), style = MaterialTheme.typography.bodyLarge)
                    book.personalRating?.let { StarRating(it, size = 22.dp) }
                }
            }
        }
    }
}

/**
 * The most recent year in review for viewing from across the room: the year, its four totals in
 * large type, one highlight that changes each minute, and five covers of the year's shelf, which
 * move on by one a minute, above the first one's title. Everything comes from the prepared
 * review; nothing takes focus or animates.
 */
@Composable
private fun AmbientYear(review: YearInReview, state: LibraryState, artwork: ArtworkRepository, minute: Int, modifier: Modifier) {
    val totals = remember(review) { review.totals() }
    val highlights = remember(review) { review.highlights() }
    val cream = Color(0xFFD9D0BF)
    val muted = Color(0xFFBBAF9B)
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("${review.year} in books", color = cream, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(32.dp)) {
            totals.forEach { (title, value, _) ->
                Column(Modifier.weight(1f)) {
                    Text(title, color = muted, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(value, color = cream, style = MaterialTheme.typography.displaySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        highlights.getOrNull(minute % highlights.size.coerceAtLeast(1))?.let { (label, value, book) ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("$label: ", color = muted, style = MaterialTheme.typography.titleLarge, maxLines = 1, softWrap = false)
                BookText(value, book, color = cream, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        AmbientBooks(review.shelf, state, artwork, minute, Modifier.weight(1f))
        review.shelf.getOrNull(minute % review.shelf.size.coerceAtLeast(1))?.let { book ->
            BookText(book.title, book, color = cream, style = MaterialTheme.typography.headlineSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(book.author, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/**
 * The review's highlights as a label, a value, and the book the value names, if any: top genres,
 * the most-read author, formats, and the longest, shortest, and highest-rated books.
 */
private fun YearInReview.highlights(): List<Triple<String, String, Book?>> {
    val number = java.text.NumberFormat.getIntegerInstance()
    fun pages(book: Book) = "${book.title} · ${number.format(book.pageCount ?: 0)} pages"
    return listOfNotNull(
        genres.takeIf { it.isNotEmpty() }?.let { Triple("Top genres", it.joinToString(" · ") { genre -> genre.name }, null) },
        topAuthor?.let { Triple("Most-read author", "${it.name} · ${bookCount(it.count)}", null) },
        formats.takeIf { it.isNotEmpty() }?.let { Triple("Formats", it.joinToString(" · ") { format -> "${format.name} ${format.count}" }, null) },
        longest?.let { Triple("Longest", pages(it), it) },
        shortest?.let { Triple("Shortest", pages(it), it) },
        favorite?.let { book -> book.personalRating?.let { Triple("Highest rated", "${book.title} · ★${it.score()}", book) } },
    )
}

/** The width of the optional profile QR code in ambient mode. */
private val PROFILE_CODE_SIZE = 120.dp

/** Ambient mode's background, which is always dark. */
private val AMBIENT_BACKGROUND = Color(0xFF151411)

/** A loop of small offsets in dp (x to y), one per minute, so no pixel shows the same thing for long. */
private val DRIFT_STEPS = listOf(0 to 0, 2 to 1, 3 to -1, 1 to -2, -1 to -1, -3 to 1, -2 to 2, 0 to 1)
