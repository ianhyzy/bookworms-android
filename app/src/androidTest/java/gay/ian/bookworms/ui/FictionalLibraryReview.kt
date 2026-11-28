package gay.ian.bookworms.ui

import android.graphics.Bitmap
import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.unit.Density
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import gay.ian.bookworms.domain.*
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File

/** The fictional screenshot sequence that [UiReviewCaptureTest] runs by default. */
internal class FictionalLibraryReview(
    override val compose: AndroidComposeTestRule<*, ComponentActivity>,
    override val device: UiDevice,
) : ReviewSession() {
    private val repository = ReviewFixtureRepository()
    /** A plain generated cover for the owner's current read, so its progress overlay shows; other books use substitute art. */
    private var progressCover: String? = null
    /** A plain generated photo for the signed-in reader's saved profile, which the drawer keeps after a rejected login. */
    private var ownerPhoto: String? = null
    private val artwork = object : ArtworkRepository {
        override suspend fun prepare(books: List<Book>, configurations: List<SourceConfiguration>) = Unit
        override fun cachedPath(book: Book, configurations: List<SourceConfiguration>): String? =
            progressCover?.takeIf { book.isReading } ?: ownerPhoto?.takeIf { book.coverUrl == OWNER.avatarUrl }
        override suspend fun invalidate(source: Source) = Unit
    }
    private val fontScale = mutableFloatStateOf(1f)

    fun capture() {
        startCaptures(InstrumentationRegistry.getArguments().getString("uiReviewRunId"), "Bookworms fictional fixture review")
        progressCover = plainImage("ui-review-current-read.png", 400, 600, Color.rgb(62, 92, 112))
        ownerPhoto = plainImage("ui-review-owner-photo.png", 200, 200, Color.rgb(176, 112, 74))
        compose.setContent {
            // Stable frames still exercise the production disabled-animation behavior.
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalAccessibilityPreferences provides AccessibilityPreferences(talkBack = false, animations = false),
                LocalDensity provides Density(density.density, fontScale.floatValue),
            ) {
                BookwormsApp(repository, artwork, FictionalHardcoverLink)
            }
        }
        compose.waitUntil { compose.onAllNodesWithContentDescription(FIRST_BOOK).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription(FIRST_BOOK).focus()
        capture("01-my-shelf", hasContentDescription(FIRST_BOOK))

        compose.onNodeWithContentDescription("My Shelf").focus()
        capture("02-expanded-drawer", hasText("Book Club"))

        compose.onNodeWithContentDescription(FIRST_BOOK).remoteSelect()
        capture("03-book-details", hasText("Back to shelf"))
        compose.onNodeWithTag("rating-summary").assertExists()
        compose.onNodeWithTag("detail-fact-Length").assertExists()
        // Details list up to three genres.
        compose.onNodeWithText("Adventure", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Literary fiction", substring = true).assertDoesNotExist()
        compose.onNodeWithTag("detail-series").remoteSelect()
        capture("29-series-popup", hasTestTag("series-book-1"))
        device.pressBack()
        compose.waitForIdle()
        compose.onNodeWithTag("detail-author").remoteSelect()
        // The filtered shelf is prepared off the main thread before it shows.
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("clear-shelf-filter").fetchSemanticsNodes().isNotEmpty() }
        capture("30-filtered-shelf", hasTestTag("clear-shelf-filter"))
        // Back clears the filter and reopens the details that set it.
        device.pressBack()
        compose.waitForIdle()
        compose.onNodeWithText("Back to shelf").remoteSelect()
        captureDetailVariants()

        destination("Feed")
        compose.onNodeWithText("Reveal review").focus()
        capture("04-feed", hasText("Review contains spoilers"))
        compose.onNodeWithText("Reveal review").remoteSelect()
        capture("05-spoiler-review", hasText(SPOILER_REVIEW))
        device.pressBack()
        compose.waitForIdle()
        compose.onNodeWithText(SPOILER_REVIEW).assertDoesNotExist()

        destination("Compare Shelves")
        compose.onAllNodesWithContentDescription(FIRST_BOOK).onFirst().focus()
        capture("06-side-by-side", hasText("Select a book") or hasContentDescription("out of 5 stars", substring = true))
        compose.onNode(hasText("Morgan") and hasClickAction()).remoteSelect()
        capture("07-reader-picker", hasText("Random reader"))
        // The menu has no Cancel button, as on the Apple TV; Back closes it.
        device.pressBack()
        compose.waitForIdle()
        captureWithoutReader()

        destination("Book Club")
        compose.onNodeWithContentDescription(FIRST_BOOK).focus()
        capture("08-shared-reads", hasContentDescription("5 out of 5 stars"))
        compose.onNodeWithText("Read review").remoteSelect()
        capture("09-written-review", hasText(MY_REVIEW))
        device.pressBack()
        compose.waitForIdle()

        destination("Friends' Picks")
        compose.onAllNodes(hasContentDescription("Loved by", substring = true)).onFirst().focus()
        capture("28-friends-picks", hasContentDescription("Loved by", substring = true))

        destination("Year in Review")
        capture("27-year-in-review", hasText("Books read"))

        destination("Settings")
        settingsTab("Sources")
        compose.onNodeWithText("Disconnect Hardcover").focus()
        capture("10-settings-sources", hasText("Next check:", substring = true))
        // Disconnect acts at once and keeps focus on the account button, which now connects.
        val connected = repository.state.value
        compose.onNodeWithText("Disconnect Hardcover").remoteSelect()
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("Connect Hardcover") and isFocused()).fetchSemanticsNodes().isNotEmpty() }
        capture("41-sources-after-disconnect", hasText("Connect Hardcover") and isFocused())
        compose.onNodeWithText("Connect Hardcover").remoteSelect()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("BOOK-WORM").fetchSemanticsNodes().isNotEmpty() }
        capture("40-hardcover-link", hasText("BOOK-WORM"))
        closeSignIn()
        compose.runOnIdle { repository.state.value = repository.state.value.copy(configurations = connected.configurations, nextSyncs = connected.nextSyncs) }
        settingsTab("Shelf")
        capture("14-settings-shelf", hasText("Books shown"))
        settingsTab("Views")
        capture("15-settings-social", hasText("Comparison limit"))
        settingsTab("General")
        capture("16-settings-appearance", hasText("Wood background"))
        settingsTab("Sources")
        compose.onNodeWithText("Request status").assertDoesNotExist()

        destination("Ambient")
        compose.onNodeWithText("Start ambient mode").remoteSelect()
        capture("19-ambient-display", hasText("Press a direction, Select, or Back to return"))
        device.pressDPadCenter()
        compose.waitForIdle()
        compose.onNodeWithText("Back to shelf").assertDoesNotExist()
        captureAmbientView(Destination.SHARED, "42-ambient-book-club", hasText("You · ", substring = true))
        captureAmbientView(Destination.FOLLOWING, "43-ambient-feed-spoiler", hasText(SPOILER_TEXT))
        destination("My Shelf")
        compose.onNodeWithContentDescription(FIRST_BOOK).focus()

        compose.runOnIdle {
            repository.state.value = repository.state.value.let { it.copy(preferences = it.preferences.copy(appearance = Appearance.LIGHT)) }
        }
        capture("20-light-shelf", hasContentDescription(FIRST_BOOK))
        compose.onNodeWithContentDescription(FIRST_BOOK).remoteSelect()
        capture("21-light-details", hasText("Back to shelf"))
        compose.onNodeWithText("Back to shelf").remoteSelect()

        compose.runOnIdle {
            repository.state.value = repository.state.value.let { it.copy(preferences = it.preferences.copy(appearance = Appearance.DARK, progressStyle = ProgressStyle.HORIZONTAL)) }
        }
        compose.onNodeWithContentDescription(CURRENT_READ).focus()
        capture("31-horizontal-progress", hasContentDescription(CURRENT_READ))
        compose.runOnIdle {
            repository.state.value = repository.state.value.let { it.copy(preferences = it.preferences.copy(progressStyle = ProgressStyle.VERTICAL)) }
        }

        captureSyncStates()
        captureLargeTextScreens()
        captureExampleProfile()
        finishCaptures("fictional")
    }

    /** The reader button with followed readers and none selected, on Compare Shelves. */
    private fun captureWithoutReader() {
        val previous = repository.state.value
        compose.runOnIdle { repository.state.value = previous.copy(preferences = previous.preferences.copy(readerId = null)) }
        capture("44-select-reader", hasText("Select reader"))
        compose.runOnIdle { repository.state.value = previous }
        compose.waitForIdle()
    }

    /** Ambient mode showing `view` alone, from the Ambient page, which it returns to. */
    private fun captureAmbientView(view: Destination, name: String, expected: SemanticsMatcher) {
        val previous = repository.state.value
        compose.runOnIdle { repository.state.value = previous.copy(preferences = previous.preferences.copy(ambientViews = setOf(view))) }
        compose.onNodeWithText("Start ambient mode").remoteSelect()
        capture(name, expected)
        device.pressDPadCenter()
        compose.waitForIdle()
        compose.runOnIdle { repository.state.value = previous }
        compose.waitForIdle()
    }

    /**
     * A fresh install without a source: the welcome, then a fictional example profile's shelf,
     * Settings while it shows, and the sign-in its Connect Hardcover opens. It runs last, because
     * it replaces the fixture's library.
     */
    private fun captureExampleProfile() {
        destination("My Shelf")
        compose.runOnIdle { repository.state.value = LibraryState(isLoading = false, offersExample = true, preferences = Preferences(appearance = Appearance.DARK)) }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("library-welcome").fetchSemanticsNodes().isNotEmpty() }
        capture("45-welcome", hasTestTag("welcome-example-profile"))
        compose.onNodeWithTag("welcome-example-profile").remoteSelect()
        compose.waitUntil(5_000) { compose.onAllNodesWithContentDescription(FIRST_BOOK).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("library-welcome").assertDoesNotExist()
        compose.onNodeWithContentDescription(FIRST_BOOK).focus()
        capture("46-example-shelf", hasTestTag("example-label"))
        destination("Settings")
        settingsTab("Views")
        capture("47-example-settings", hasText("Comparison limit"))
        destination("My Shelf")
        compose.onNodeWithTag("example-connect-hardcover").remoteSelect()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("BOOK-WORM").fetchSemanticsNodes().isNotEmpty() }
        capture("48-example-sign-in", hasText("BOOK-WORM"))
        closeSignIn()
    }

    /** Writes a plain image of `color` to the cache, for fixture artwork; returns its path. */
    private fun plainImage(name: String, width: Int, height: Int, color: Int) = File(compose.activity.cacheDir, name).also { file ->
        val image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        image.recycle()
    }.absolutePath

    /**
     * A Hardcover login that needs reconnecting, with its saved profile: the drawer with its mark
     * and Settings → Sources. Then a feed that failed to load and an empty Following list, on Feed
     * and Compare Shelves. Starts and ends on My Shelf with the drawer closed, because the drawer
     * takes a new mark only while closed.
     */
    private fun captureSyncStates() {
        val previous = repository.state.value
        try {
            compose.runOnIdle {
                repository.state.value = previous.copy(configurations = listOf(
                    SourceConfiguration(Source.HARDCOVER, OWNER.id.toString(), username = OWNER.username, requiresVerification = true, profile = OWNER)))
            }
            compose.waitForIdle()
            compose.onNodeWithContentDescription("Settings").focus()
            capture("36-reconnect-drawer", hasTestTag("drawer-header"))
            destination("Settings")
            settingsTab("Sources")
            capture("37-reconnect-sources", hasText("The Hardcover login is invalid or expired."))
            destination("My Shelf")
            compose.onNodeWithContentDescription(FIRST_BOOK).focus()

            compose.runOnIdle {
                repository.state.value = previous.copy(social = SocialSnapshot(OWNER.id.toString(), followingSyncedAt = 1), socialLoadFailed = true,
                    socialFailures = listOf("Hardcover could not refresh. Check the connection; previously saved books remain available."))
            }
            destination("Feed")
            capture("38-feed-failed", hasText("Activity from people you follow couldn't load. Try again later."))
            destination("Compare Shelves")
            capture("39-compare-no-readers", hasText("Follow readers on Hardcover to compare your books with theirs."))
        } finally {
            compose.runOnIdle { repository.state.value = previous }
            compose.waitForIdle()
        }
        destination("My Shelf")
        compose.onNodeWithContentDescription(FIRST_BOOK).focus()
    }

    /**
     * Details of a book read in print and on audio in two series, with its series list; of the
     * current audiobook with its listening time; and of a book with no ratings or description.
     * 29-series-popup already shows an unreleased book.
     */
    private fun captureDetailVariants() {
        compose.onNodeWithContentDescription(PRINT_AND_AUDIO).remoteSelect()
        capture("32-print-and-audio-details", hasTestTag("detail-fact-Format"))
        compose.onNodeWithTag("detail-series").remoteSelect()
        capture("33-series-list", hasTestTag("series-row-$GUIDES"))
        device.pressBack()
        compose.waitForIdle()
        compose.onNodeWithText("Back to shelf").remoteSelect()

        compose.onNodeWithContentDescription(CURRENT_READ).remoteSelect()
        capture("34-audiobook-details", hasText("Length: 12 hr, 22 min"))
        compose.onNodeWithText("Back to shelf").remoteSelect()

        compose.onNodeWithContentDescription(UNRATED).remoteSelect()
        compose.onNodeWithTag("rating-summary").assertDoesNotExist()
        compose.onNodeWithText("About this book").assertDoesNotExist()
        capture("35-no-ratings-details", hasTestTag("community-reviews"))
        compose.onNodeWithText("Back to shelf").remoteSelect()
    }

    private fun captureLargeTextScreens() {
        val previousPreferences = repository.state.value.preferences
        val previousConfigurations = repository.state.value.configurations
        val previousNextSyncs = repository.state.value.nextSyncs
        val previousScale = fontScale.floatValue
        try {
            // No source, so Settings → Sources offers Connect Hardcover.
            compose.runOnIdle {
                repository.state.value = repository.state.value.copy(preferences = previousPreferences.copy(appearance = Appearance.DARK), configurations = emptyList(), nextSyncs = emptyMap())
                fontScale.floatValue = 1.5f
            }
            compose.onNodeWithContentDescription(FIRST_BOOK).focus()
            assertTextScale(previousPreferences.let { "${it.collection.label()} · ${it.sort.label()}" }, 1.5f)
            capture("22-large-text-shelf", hasContentDescription(FIRST_BOOK))
            compose.onNodeWithContentDescription("My Shelf").focus()
            capture("23-large-text-drawer", hasText("Book Club"))
            compose.onNodeWithContentDescription(FIRST_BOOK).remoteSelect()
            assertTextScale("Back to shelf", 1.5f)
            capture("24-large-text-details", hasText("Back to shelf"))
            compose.onNodeWithText("Back to shelf").remoteSelect()
            destination("Settings")
            settingsTab("Sources")
            repeat(5) {
                if (runCatching { compose.onNode(hasText("Connect Hardcover") and isFocused()).assertExists() }.isSuccess) return@repeat
                device.pressDPadDown(); compose.waitForIdle()
            }
            // Enlarged text scrolls the panel heading away; the focused Connect Hardcover button stays visible.
            capture("25-large-text-settings", hasText("Connect Hardcover") and isFocused())
            compose.onNodeWithText("Connect Hardcover").remoteSelect()
            compose.waitUntil(5_000) { compose.onAllNodesWithText("BOOK-WORM").fetchSemanticsNodes().isNotEmpty() }
            assertTextScale("New code", 1.5f)
            compose.onNodeWithContentDescription("QR code that opens hardcover.app/link").assertIsDisplayed()
            capture("26-large-text-hardcover-link", hasText("BOOK-WORM"))
            closeSignIn()
        } finally {
            // Scaling is local to this composition; no persistent device setting is changed.
            compose.runOnIdle {
                fontScale.floatValue = previousScale
                repository.state.value = repository.state.value.copy(preferences = previousPreferences, configurations = previousConfigurations, nextSyncs = previousNextSyncs)
            }
            compose.waitForIdle()
        }
    }

    /** Back closes the sign-in card. */
    private fun closeSignIn() {
        device.pressBack(); compose.waitForIdle()
        compose.onNodeWithText("Sign in to Hardcover").assertDoesNotExist()
    }

    /** Moves to a Settings tab with the D-pad: Up reaches the tab row, and focusing a tab selects it. */
    private fun settingsTab(label: String) {
        val order = listOf("Views", "Shelf", "Sources", "General")
        fun focusedIndex() = order.indexOfFirst { runCatching { compose.onNode(hasText(it) and isFocused()).assertExists() }.isSuccess }
        var attempts = 0
        while (focusedIndex() < 0 && attempts++ < 10) { device.pressDPadUp(); compose.waitForIdle() }
        val start = focusedIndex()
        check(start >= 0) { "D-pad Up did not reach the Settings tabs" }
        val steps = order.indexOf(label) - start
        repeat(kotlin.math.abs(steps)) { if (steps > 0) device.pressDPadRight() else device.pressDPadLeft(); compose.waitForIdle() }
        compose.onNode(hasText(label) and isFocused()).assertExists()
    }

    /** Captures with a label taken from the name, such as "My shelf" for 01-my-shelf. */
    private fun capture(name: String, expected: SemanticsMatcher) =
        capture(name, name.substringAfter('-').replace('-', ' ').replaceFirstChar { it.uppercase() }, expected)

    companion object {
        private const val FIRST_BOOK = "The Orchard at Night, Alex Rowan. Open details"
        /** Sample book 8, the current read that All books pins first. */
        private const val CURRENT_READ = "Winter in the Orchard, Alex Rowan. Open details"
        /** Sample book 2, which the fixture makes a print and audio read in two series. */
        private const val PRINT_AND_AUDIO = "A Field Guide to Elsewhere, Morgan Vale. Open details"
        /** Sample book 3, which the fixture leaves with no ratings or description. */
        private const val UNRATED = "The Last Lightkeeper, Sam River. Open details"
        /** The invented signed-in reader whose saved profile the reconnect captures show. */
        private val OWNER = Reader(7L, "robinash", "Robin Ash", "https://images.test/fictional-owner.jpg")
        /** The owner's working Hardcover login, without the saved profile that only the reconnect captures show. */
        private val CONNECTED = SourceConfiguration(Source.HARDCOVER, OWNER.id.toString(), username = OWNER.username)
        /**
         * When the connected source next syncs on its own: 18 September 2036, 3:30 p.m. UTC. Sources
         * hides a time the TV's clock has passed, so this one stays ahead of the emulator's clock.
         */
        private const val NEXT_SYNC = 2_105_364_600_000L
        private const val GUIDES = 2L
        private const val ATLASES = 3L
        private const val SPOILER_REVIEW = "The final chapter reveals why the orchard only blooms at night. A fictional spoiler used for this review."
        private const val MY_REVIEW = "Warm, thoughtful and beautifully paced. The town and its orchard stayed with me long after the last page. This is a fictional review."
    }

    private class ReviewFixtureRepository : LibraryRepository {
        private val reader = Reader(42L, "morgan", "Morgan")
        private val alex = Reader(43L, "alex", "Alex")
        /** A followed reader with no name on Hardcover, whom the views show by username. */
        private val quiet = Reader(44L, "quietpages")
        private val books = SampleLibrary.books.mapIndexed { index, book ->
            when (index) {
                0 -> book.copy(genres = listOf("Fantasy", "Mystery", "Historical fiction", "Adventure", "Literary fiction"), communityRating = 4.23, ratingsCount = 1_240,
                    ratingDistribution = listOf(2, 5, 8, 12, 18, 105, 150, 260, 330, 350))
                1 -> book.copy(format = "Both", seriesMemberships = listOf(
                    SeriesMembership(ATLASES, "The Vale Atlases", 3.0, size = 4), SeriesMembership(GUIDES, "The Elsewhere Guides", 1.0, featured = true, size = 2)))
                2 -> book.copy(personalRating = null, communityRating = null, ratingsCount = null, ratingDistribution = emptyList(), description = null)
                else -> book
            }
        }
        /** Invented series for sample book 2, so details open the list of its series. */
        private val guides = SeriesInfo(GUIDES, "The Elsewhere Guides", listOf(
            SeriesInfo.SeriesBook(2, "A Field Guide to Elsewhere", 1.0, 2025), SeriesInfo.SeriesBook(302, "A Pocket Guide to Nowhere", 2.0, 2026)))
        private val atlases = SeriesInfo(ATLASES, "The Vale Atlases", (1..4).map { SeriesInfo.SeriesBook(if (it == 3) 2L else 310L + it, if (it == 3) "A Field Guide to Elsewhere" else "Vale Atlas $it", it.toDouble(), 2020 + it) })
        /** Followed readers' copies never carry the owner's current-read status. */
        private val theirs = books.map { it.copy(isReading = false, progress = null, startedDate = null) }
        /** A fictional book two followed readers loved and the owner hasn't read, for Friends' Picks. */
        private val pick = Book(201, "The Lantern Archive", "Rae Linden", publicationYear = 2024, pageCount = 336, genres = listOf("Mystery"), communityRating = 4.1, isRead = true)
        override val state = MutableStateFlow(LibraryState(
            books = books,
            series = listOf(SampleLibrary.series, guides, atlases).associateBy { it.id },
            configurations = listOf(CONNECTED),
            nextSyncs = mapOf(Source.HARDCOVER to NEXT_SYNC),
            isLoading = false,
            preferences = Preferences(readerId = reader.id, appearance = Appearance.DARK, welcomeCompleted = true),
            social = SocialSnapshot(
                ownerId = "7",
                following = listOf(reader, alex, quiet),
                activities = listOf(
                    Activity(91L, reader, books.first(), "Finished a book", "2026-09-17", 4.0, 3, Review(SPOILER_REVIEW, spoiler = true)),
                    Activity(92L, alex, books[1], "Started reading", "2026-09-16", null, 1, Review("A promising beginning to another fictional adventure.")),
                    Activity(93L, reader, books[2], "Rated a book", "2026-09-15", 4.5, 8),
                    Activity(94L, quiet, books[3], "Started reading", "2026-09-14", null, 0),
                ),
                ownBooks = books.mapIndexed { index, book -> RatedBook(book, 5.0 - index * .1, if (index == 0) Review(MY_REVIEW) else null, book.finishedDate) },
                readerBooks = mapOf(
                    reader.id to theirs.mapIndexed { index, book -> RatedBook(book, 4.0, if (index == 0) Review(SPOILER_REVIEW, spoiler = true) else null, book.finishedDate) } + RatedBook(pick, 4.5),
                    alex.id to listOf(RatedBook(pick, 5.0)),
                ),
                ownBooksSyncedAt = 1,
            ),
        ))
        override suspend fun initialize() = Unit
        override suspend fun refresh(manual: Boolean, socialOnly: Boolean) = Unit
        override suspend fun updatePreferences(preferences: Preferences) { state.value = state.value.copy(preferences = preferences.validated()) }
        override suspend fun connectHardcover(login: HardcoverLogin) = error("Capture fixtures never connect accounts")
        override suspend fun connectCwa(server: String, username: String, password: String) = error("Capture fixtures never connect accounts")
        override suspend fun setSourceEnabled(source: Source, enabled: Boolean) = Unit
        override suspend fun disconnect(source: Source) {
            state.value = state.value.copy(configurations = state.value.configurations.filter { it.source != source }, nextSyncs = state.value.nextSyncs - source)
        }
        /** Shows the fixture's own fictional books as the example profile. */
        override suspend fun showExample(): Boolean {
            state.value = state.value.copy(books = books, series = listOf(SampleLibrary.series, guides, atlases).associateBy { it.id }, example = true, offersExample = false)
            return true
        }
    }
}
