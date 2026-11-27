package gay.ian.bookworms.ui

import android.graphics.BitmapFactory
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.unit.Density
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import gay.ian.bookworms.domain.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Explicitly requested private review of a host-prepared, credential-free snapshot. Only test
 * code reads the ignored fixture; every app repository and artwork operation stays offline.
 */
internal class PrivateLibraryReview(
    override val compose: ComposeContentTestRule,
    override val device: UiDevice,
    private val runId: String,
) : ReviewSession() {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val fontScale = mutableFloatStateOf(1f)
    private lateinit var repository: PrivateFixtureRepository

    fun capture() {
        require(runId.matches(Regex("[A-Za-z0-9_-]{1,80}"))) { "Invalid private fixture run ID" }
        require(InstrumentationRegistry.getArguments().getString("uiReviewRunId") == runId) {
            "Private fixture and capture run IDs must match"
        }
        startCaptures(runId, "PRIVATE local library review")
        val fixture = loadFixture()
        repository = PrivateFixtureRepository(fixture)
        val artwork = loadArtwork(fixture)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalAccessibilityPreferences provides AccessibilityPreferences(talkBack = false, animations = false),
                LocalDensity provides Density(density.density, fontScale.floatValue),
            ) { BookwormsApp(repository, artwork) }
        }
        val first = LibraryRules.select(fixture.books, repository.state.value.preferences).firstOrNull()
        awaitShelf(first)
        focusShelf(first)
        capture("private-01-my-shelf", "Private shelf", shelfMatcher(first))

        compose.onNodeWithContentDescription("My Shelf").focus()
        capture("private-02-expanded-drawer", "Private expanded drawer", hasText("Book Club"))
        // The review has no credentials, so the drawer marks Hardcover as needing reconnecting.
        compose.onNodeWithContentDescription("Settings").focus()
        capture("private-20-reconnect-drawer", "Private drawer · Hardcover needs reconnecting", hasTestTag("drawer-header"))
        focusShelf(first)
        captureDetails("private-03-book-details", "Private book details", first)

        destination("Feed")
        val activity = fixture.social.activities.firstOrNull()
        val feedMatcher = if (activity == null) hasText("Your following feed") else hasText(activity.summary)
        if (activity != null) {
            val description = activity.book?.let { "${activity.reader.name}: ${activity.summary}, ${it.title}. Open details" }
            if (description != null) compose.onNodeWithContentDescription(description).focus()
            else compose.onNodeWithText("${activity.reader.name}: ${activity.summary}").focus()
        }
        assertSpoilersHidden(listOf(activity?.review))
        capture("private-04-feed", "Private feed · spoilers hidden", feedMatcher)

        destination("Compare Shelves")
        val mine = LibraryRules.comparison(fixture.social.ownBooks, repository.state.value.preferences)
        val theirs = LibraryRules.comparison(fixture.social.readerBooks[fixture.preferences.readerId].orEmpty(), repository.state.value.preferences)
        val comparisonMatcher = if (repository.state.value.selectedReader() == null) hasText("Compare Shelves") else hasText("You")
        if (mine.isNotEmpty()) compose.onAllNodesWithContentDescription(description(mine.first().book)).onFirst().focus()
        else if (theirs.isNotEmpty()) compose.onNodeWithContentDescription(description(theirs.first().book)).focus()
        capture("private-05-side-by-side", "Private comparison", comparisonMatcher)

        destination("Book Club")
        val shared = LibraryRules.shared(fixture.social.ownBooks, fixture.social.readerBooks[fixture.preferences.readerId].orEmpty(), fixture.preferences.comparisonCount)
        val sharedMatcher = shared.firstOrNull()?.let { hasContentDescription(description(it.book)) } ?: hasText("Book Club")
        shared.firstOrNull()?.let { compose.onNodeWithContentDescription(description(it.book)).focus() }
        assertSpoilersHidden(listOf(shared.firstOrNull()?.mine?.review, shared.firstOrNull()?.theirs?.review))
        capture("private-06-shared-reads", "Private Book Club · spoilers hidden", sharedMatcher)

        destination("Friends' Picks")
        // Each pick's cover names its fans and average after the title and author.
        val pickMatcher = LibraryRules.friendPicks(fixture.social).firstOrNull()
            ?.let { hasContentDescription("${it.book.title}, ${it.book.author}. Loved by", substring = true) }
        pickMatcher?.let { compose.onAllNodes(it).onFirst().focus() }
        capture("private-13-friends-picks", "Private Friends' Picks", pickMatcher ?: hasText("Friends' picks"))

        destination("Settings")
        compose.onNodeWithText("Sources").focus()
        compose.onNodeWithText("Reconnect Hardcover").focus()
        capture("private-07-settings-sources", "Private source · credentials absent", hasText("Reconnect Hardcover"))

        destination("Ambient")
        val start = compose.onNodeWithText("Start ambient mode")
        if (runCatching { start.assertIsEnabled() }.isSuccess) {
            start.remoteSelect()
            capture("private-08-ambient-display", "Private ambient display", hasText("Press a direction, Select, or Back to return"))
            device.pressDPadCenter()
            compose.waitForIdle()
            compose.onNodeWithText("Back to shelf").assertDoesNotExist()
        } else {
            capture("private-08-ambient-display", "Private ambient unavailable · no display content", hasText("Start ambient mode"))
        }
        destination("My Shelf")
        awaitShelf(first)
        captureDetailVariants(first)

        updatePresentation(Appearance.LIGHT, 1f)
        focusShelf(first)
        capture("private-09-light-shelf", "Private light shelf", shelfMatcher(first))
        captureDetails("private-10-light-details", "Private light details", first)

        updatePresentation(Appearance.DARK, 1.5f)
        try {
            focusShelf(first)
            repository.state.value.preferences.let { assertTextScale("${it.collection.label()} · ${it.sort.label()}", 1.5f) }
            capture("private-11-large-text-shelf", "Private shelf · 150% text", shelfMatcher(first))
            captureDetails("private-12-large-text-details", "Private details · 150% text", first, assertLargeText = true)
        } finally {
            updatePresentation(Appearance.DARK, 1f)
        }
        finishCaptures("private")
    }

    // The size and cover limits below are the snapshot limits in scripts/private_fixture.py.
    private fun loadFixture(): PrivateReviewFixture {
        val fixturePath = "/sdcard/bookworms-private-fixture/$runId/fixture.json"
        val bytes = device.executeShellCommand("stat -c %s $fixturePath").trim().toLongOrNull()
        require(bytes != null && bytes in 1..32L * 1024 * 1024) { "Private fixture is missing or exceeds 32 MiB" }
        val fixture = Json.decodeFromString<PrivateReviewFixture>(device.executeShellCommand("cat $fixturePath"))
        require(fixture.schemaVersion == 1) { "Unsupported private fixture version" }
        require(fixture.owner.id > 0 && fixture.social.ownerId == fixture.owner.id.toString()) { "Private fixture account identities differ" }
        require(fixture.artwork.size <= 200) { "Private artwork collection exceeds its review bound" }
        require(fixture.preferences.readerId == null || fixture.social.following.any { it.id == fixture.preferences.readerId }) {
            "Private comparison reader is not in the verified following list"
        }
        return fixture
    }

    private fun loadArtwork(fixture: PrivateReviewFixture): ArtworkRepository {
        val local = File(checkNotNull(context.getExternalFilesDir("private-review-artwork")), runId)
        check(local.mkdirs() || local.isDirectory)
        var totalBytes = 0L
        val paths = fixture.artwork.mapValues { (_, name) ->
            require(name.matches(Regex("[A-Za-z0-9][A-Za-z0-9_.-]{0,100}"))) { "Invalid private artwork file name" }
            val source = "/sdcard/bookworms-private-fixture/$runId/covers/$name"
            val target = File(local, name)
            val size = device.executeShellCommand("stat -c %s $source").trim().toLongOrNull()
            require(size != null && size in 1..8L * 1024 * 1024) { "Private artwork is missing or oversized" }
            totalBytes += size
            require(totalBytes <= 160L * 1024 * 1024) { "Private artwork exceeds 160 MiB" }
            device.executeShellCommand("cp $source ${target.absolutePath}")
            check(target.length() == size) { "Private artwork copy is incomplete" }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(target.absolutePath, bounds)
            check(bounds.outWidth > 0 && bounds.outHeight > 0) { "Private artwork is not a valid image" }
            target.absolutePath
        }
        return object : ArtworkRepository {
            override suspend fun prepare(books: List<Book>, configurations: List<SourceConfiguration>) = Unit
            override fun cachedPath(book: Book, configurations: List<SourceConfiguration>): String? = paths[book.coverUrl]
            override suspend fun invalidate(source: Source) = Unit
        }
    }

    private fun captureDetails(name: String, label: String, book: Book?, assertLargeText: Boolean = false) {
        if (book == null) {
            capture(name, "$label unavailable · empty collection", shelfMatcher(null))
            return
        }
        compose.onAllNodesWithContentDescription(description(book)).onFirst().remoteSelect()
        if (assertLargeText) assertTextScale("Back to shelf", 1.5f)
        capture(name, label, hasText("Back to shelf"))
        compose.onNodeWithText("Back to shelf").remoteSelect()
    }

    /**
     * Details variants from the first shelf book that has each: the series pop-up of a book in one
     * series, the list of a book's series, a series pop-up with an unreleased book on the current
     * book's page, a book read in print and on audio, an audiobook with a recorded length, and a
     * book with no ratings or description.
     */
    private fun captureDetailVariants(first: Book?) {
        val state = repository.state.value
        val year = java.time.Year.now().value
        // The pop-up starts on the book's entry, which can be a stand-in that keeps Hardcover's ID, else on the first book.
        fun start(book: Book, entries: List<SeriesEntry>) = entries[entries.startIndex(book)]
        captureShelfBook("private-14-series", "Private series pop-up", first, { state.shownSeries(it)?.let { shown -> shown.all.size == 1 && shown.opens } == true }) { book ->
            compose.onNodeWithTag("detail-series").remoteSelect()
            val shown = state.shownSeries(book)!!
            hasTestTag("series-book-${start(book, shown.listings.getValue(shown.membership.seriesId)).id}")
        }
        captureShelfBook("private-15-series-list", "Private series list", first, { (state.shownSeries(it)?.all?.size ?: 0) > 1 }) { book ->
            compose.onNodeWithTag("detail-series").remoteSelect()
            hasTestTag("series-row-${state.shownSeries(book)!!.membership.seriesId}")
        }
        // The pop-up opens on its starting book's page, so the unreleased book must share it.
        val pageSize = seriesPageSize(fontScale.floatValue)
        fun unreleased(book: Book) = state.shownSeries(book)?.let { shown ->
            shown.all.filter { shown.opens(it.seriesId) }.firstNotNullOfOrNull { membership ->
                val books = shown.listings[membership.seriesId].orEmpty()
                val page = books.startIndex(book) / pageSize
                books.withIndex().firstOrNull { (index, entry) -> (entry.releaseYear ?: 0) > year && index / pageSize == page }?.let { membership.seriesId to it.value.id }
            }?.takeIf { shown.opens }
        }
        captureShelfBook("private-16-series-unreleased", "Private series pop-up · unreleased book", first, { unreleased(it) != null }) { book ->
            val (seriesId, entry) = unreleased(book)!!
            compose.onNodeWithTag("detail-series").remoteSelect()
            if (state.shownSeries(book)!!.all.size > 1) compose.onNodeWithTag("series-row-$seriesId").remoteSelect()
            hasTestTag("series-book-$entry")
        }
        captureShelfBook("private-17-print-and-audio-details", "Private details · print and audio", first, { it.formatParts.size > 1 }) { hasTestTag("detail-fact-Format") }
        captureShelfBook("private-18-audiobook-details", "Private details · audiobook length", first, { it.formatLabel == "Audiobook" && (it.audioSeconds ?: 0) > 0 }) { hasTestTag("detail-fact-Length") }
        captureShelfBook("private-19-no-ratings-details", "Private details · no ratings or description", first,
            { it.personalRating == null && it.communityRating == null && it.description.isNullOrBlank() }) { hasText("Back to shelf") }
    }

    /**
     * Opens the details of the first shelf book that `matches`, moving to it with the D-pad because
     * the row composes only visible covers, and captures the screen `show` opens there. A snapshot
     * with no such book captures the shelf labeled unavailable, as the empty states do, so the
     * sequence stays complete. Back then closes any dialog and the details.
     */
    private fun captureShelfBook(name: String, label: String, first: Book?, matches: (Book) -> Boolean, show: (Book) -> SemanticsMatcher) {
        val state = repository.state.value
        val shelf = LibraryRules.select(state.books, state.preferences)
        val index = shelf.indexOfFirst(matches)
        if (first == null || index < 0) {
            capture(name, "$label unavailable · no such shelf book", shelfMatcher(first))
            return
        }
        focusShelf(first)
        repeat(index) { device.pressDPadRight(); compose.waitForIdle() }
        compose.onNode(hasContentDescription(description(shelf[index])) and isFocused()).assertExists()
        device.pressDPadCenter()
        compose.waitForIdle()
        capture(name, label, show(shelf[index]))
        // Back closes one layer at a time; the deepest is a series pop-up opened from the list, over the list, over details.
        var presses = 0
        while (compose.onAllNodesWithText("Back to shelf").fetchSemanticsNodes().isNotEmpty()) {
            check(presses++ < 3) { "Back did not close the details" }
            device.pressBack()
            compose.waitForIdle()
        }
        awaitShelf(first)
    }

    private fun assertSpoilersHidden(reviews: List<Review?>) {
        reviews.filterNotNull().filter { it.spoiler && it.text.isNotBlank() }.distinctBy { it.text }.forEach {
            compose.onNodeWithText(it.text).assertDoesNotExist()
        }
        compose.onNodeWithText("Hide spoilers").assertDoesNotExist()
        compose.onNodeWithText("Close review").assertDoesNotExist()
    }

    private fun awaitShelf(book: Book?) {
        compose.waitUntil(15_000) { compose.onAllNodes(shelfMatcher(book)).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun focusShelf(book: Book?) {
        awaitShelf(book)
        if (book != null) compose.onAllNodesWithContentDescription(description(book)).onFirst().focus()
    }

    private fun shelfMatcher(book: Book?) = book?.let { hasContentDescription(description(it)) } ?: hasText(repository.state.value.emptyShelfTitle(null))
    private fun description(book: Book) = "${book.title}, ${book.author}. Open details"

    private fun updatePresentation(appearance: Appearance, scale: Float) {
        compose.runOnIdle {
            repository.state.value = repository.state.value.let { it.copy(preferences = it.preferences.copy(appearance = appearance)) }
            fontScale.floatValue = scale
        }
        compose.waitForIdle()
    }
}

@Serializable
private data class PrivateReviewFixture(
    val schemaVersion: Int,
    val preparedAt: Long,
    val owner: Reader,
    /** The account's profile, for the drawer's photo and name; fixtures prepared before it was saved have none. */
    val profile: Reader? = null,
    val preferences: Preferences,
    val books: List<Book>,
    val series: List<SeriesInfo>,
    val social: SocialSnapshot,
    val artwork: Map<String, String>,
    val warnings: List<String> = emptyList(),
)

private class PrivateFixtureRepository(fixture: PrivateReviewFixture) : LibraryRepository {
    override val state = MutableStateFlow(LibraryState(
        books = fixture.books,
        social = fixture.social,
        socialFailures = privateSocialFailures(fixture.warnings),
        // As in the app, Feed and the comparison views say they couldn't load only when Following or the feed failed for a reason other than access.
        socialLoadFailed = fixture.warnings.any { it.substringBefore(':') in setOf("following", "activities") && it.split(':').getOrNull(1) !in setOf("AUTHENTICATION", "PERMISSION") },
        snapshots = listOf(SourceSnapshot(Source.HARDCOVER, fixture.owner.id.toString(), fixture.books, fixture.preparedAt, fixture.series)),
        series = fixture.series.associateBy { it.id },
        configurations = listOf(SourceConfiguration(Source.HARDCOVER, fixture.owner.id.toString(), username = fixture.owner.username, requiresVerification = true,
            profile = fixture.profile?.takeIf { it.id == fixture.owner.id })),
        preferences = fixture.preferences.validated().copy(
            appearance = Appearance.DARK,
            enabledViews = BROWSING_VIEWS.toSet(),
        ),
        sample = false,
        isLoading = false,
    ))
    override suspend fun initialize() = Unit
    override suspend fun refresh(manual: Boolean, socialOnly: Boolean) {
        if (manual) state.value = state.value.copy(message = "This private review is offline. Refresh the host fixture to load newer data.")
    }
    override suspend fun updatePreferences(preferences: Preferences) { state.value = state.value.copy(preferences = preferences.validated()) }
    override suspend fun connectHardcover(token: String) = error("Private review cannot connect accounts")
    override suspend fun connectCwa(server: String, username: String, password: String) = error("Private review cannot connect accounts")
    override suspend fun setSourceEnabled(source: Source, enabled: Boolean) = Unit
    override suspend fun disconnect(source: Source) = Unit
}

/** Translate only known status codes; never render arbitrary host diagnostic text in the app. */
private fun privateWarning(warning: String): String? {
    val parts = warning.split(':')
    val label = when (parts.firstOrNull()) {
        "following" -> "Followed readers"
        "activities" -> "Reading activity"
        "ownBooks" -> "Your rated books"
        "ignoredBooks" -> "Your Ignored shelf"
        "readerBooks" -> "Followed readers' rated books"
        "pickReaderBooks" -> "Friends' Picks readers' rated books"
        "series" -> "Book series"
        "artwork" -> "Some cover artwork"
        else -> return null
    }
    val reason = when (parts.getOrNull(1)) {
        "AUTHENTICATION" -> "account authentication failed"
        "PERMISSION" -> "access was denied"
        "NETWORK" -> "network request failed"
        "RATE_LIMIT" -> "request limit reached"
        "INVALID_DATA", "INVALID_INPUT" -> "response could not be used"
        "BYTE_BUDGET_REACHED" -> "local artwork limit reached"
        else -> "request did not complete"
    }
    return "$label unavailable: $reason."
}

/** The social warnings Settings → Sources shows, as the app shows failed social datasets there. */
private fun privateSocialFailures(warnings: List<String>): List<String> {
    val datasets = setOf("following", "activities", "ownBooks", "ignoredBooks", "readerBooks", "pickReaderBooks")
    val issues = warnings.filter { it.substringBefore(':') in datasets }.mapNotNull(::privateWarning).distinct()
    return if (issues.isEmpty()) emptyList() else listOf(issues.joinToString(" ") + " Prepare a new host snapshot to retry.")
}
