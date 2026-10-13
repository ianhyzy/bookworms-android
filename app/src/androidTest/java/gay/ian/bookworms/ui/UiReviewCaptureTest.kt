package gay.ian.bookworms.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import gay.ian.bookworms.domain.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Optional visual review with fictional accounts by default and no device network or credential access.
 * An explicit privateFixtureRunId instead loads a host-prepared, credential-free local snapshot.
 * Run this class with instrumentation argument captureUiReview=true. PNGs and an index are
 * written to the target app's external files directory and copied by the test shell to
 * /sdcard/bookworms-ui-review/[uiReviewRunId/]api-<level> to survive uninstall. A supplied
 * run ID must be new; manifest.json certifies only a complete capture sequence.
 */
@RunWith(AndroidJUnit4::class)
class UiReviewCaptureTest {
    // Queue composition continuations when background preparation returns to the test UI.
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val repository = ReviewFixtureRepository()
    private val device get() = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    /** A plain generated cover for the owner's current read, so its progress overlay shows; other books use substitute art. */
    private var progressCover: String? = null
    private val artwork = object : ArtworkRepository {
        override suspend fun prepare(books: List<Book>, configurations: List<SourceConfiguration>) = Unit
        override fun cachedPath(book: Book, configurations: List<SourceConfiguration>): String? = progressCover?.takeIf { book.isReading }
        override suspend fun invalidate(source: Source) = Unit
    }
    private lateinit var output: File
    private lateinit var persistentOutput: String
    private var runId = "manual"
    private val captures = mutableListOf<JSONObject>()
    private val fontScale = mutableFloatStateOf(1f)

    @Test fun captureEveryScreenForVisualReview() {
        assumeTrue("Enable this optional capture with captureUiReview=true", InstrumentationRegistry.getArguments().getString("captureUiReview") == "true")
        InstrumentationRegistry.getArguments().getString("privateFixtureRunId")?.let { privateRunId ->
            PrivateLibraryReview(compose, device, privateRunId).capture()
            return
        }
        prepareOutput()
        check(output.isDirectory || output.mkdirs())
        // In legacy manual mode, a failed new attempt must not leave an old completion marker.
        File(output, "manifest.json").delete()
        device.executeShellCommand("rm -f $persistentOutput/manifest.json")
        File(output, "captures.txt").writeText("Bookworms fictional fixture review · Android API ${Build.VERSION.SDK_INT}\n")
        progressCover = File(compose.activity.cacheDir, "ui-review-current-read.png").also { file ->
            val image = Bitmap.createBitmap(400, 600, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(62, 92, 112)) }
            file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
            image.recycle()
        }.absolutePath
        compose.setContent {
            // Stable frames still exercise the production disabled-animation behavior.
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalAccessibilityPreferences provides AccessibilityPreferences(talkBack = false, animations = false),
                LocalDensity provides Density(density.density, fontScale.floatValue),
            ) {
                BookwormsApp(repository, artwork)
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

        destination("Feed")
        compose.onNodeWithText("Reveal spoilers").focus()
        capture("04-feed", hasText("This review contains spoilers."))
        compose.onNodeWithText("Reveal spoilers").remoteSelect()
        capture("05-spoiler-review", hasText(SPOILER_REVIEW))
        device.pressBack()
        compose.waitForIdle()
        compose.onNodeWithText(SPOILER_REVIEW).assertDoesNotExist()

        destination("Compare Shelves")
        compose.onAllNodesWithContentDescription(FIRST_BOOK).onFirst().focus()
        capture("06-side-by-side", hasText("Select a book") or hasContentDescription("out of 5 stars", substring = true))
        compose.onNode(hasText("Morgan") and hasClickAction()).remoteSelect()
        capture("07-reader-picker", hasText("Choose a followed reader"))
        compose.onNodeWithText("Cancel").remoteSelect()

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
        compose.onNodeWithText("Connect Hardcover").focus()
        capture("10-settings-sources", hasText("Hardcover"))
        compose.onNodeWithText("Connect Hardcover").remoteSelect()
        capture("11-hardcover-qr", hasTestTag("hardcover-create-help"))
        compose.onNodeWithContentDescription("QR code: open hardcover.app/account/api on your phone").assertIsDisplayed()
        compose.onNodeWithText("Enter token").remoteSelect()
        capture("12-hardcover-entry", hasTestTag("hardcover-phone-help"))
        compose.onNodeWithText("Cancel").remoteSelect()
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

        captureLargeTextScreens()
        val manifest = File(output, "manifest.json")
        manifest.writeText(JSONObject()
            .put("schemaVersion", 1)
            .put("runId", runId)
            .put("apiLevel", Build.VERSION.SDK_INT)
            .put("captures", JSONArray(captures))
            .toString(2))
        persistForReview(manifest)
        Log.i("BookwormsUiReview", "Review captures retained at $persistentOutput")
    }

    private fun prepareOutput() {
        val requestedId = InstrumentationRegistry.getArguments().getString("uiReviewRunId")
        require(requestedId == null || requestedId.matches(Regex("[A-Za-z0-9_-]{1,80}"))) {
            "uiReviewRunId must contain 1–80 letters, digits, underscores, or hyphens"
        }
        runId = requestedId ?: "manual"
        val relativePath = (requestedId?.let { "$it/" } ?: "") + "api-${Build.VERSION.SDK_INT}"
        output = File(checkNotNull(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir("ui-review")), relativePath)
        persistentOutput = "/sdcard/bookworms-ui-review/$relativePath"
        // UiAutomation executes argument lists directly, so checks use single commands without shell operators.
        if (requestedId != null) {
            check(device.executeShellCommand("ls -d $persistentOutput").trim() != persistentOutput) {
                "Review output already exists; supply a fresh uiReviewRunId: $persistentOutput"
            }
        }
        device.executeShellCommand("mkdir -p $persistentOutput")
        check(device.executeShellCommand("stat -c %F $persistentOutput").trim() == "directory") {
            "Could not create review output: $persistentOutput"
        }
    }

    private fun captureLargeTextScreens() {
        val previousPreferences = repository.state.value.preferences
        val previousScale = fontScale.floatValue
        try {
            compose.runOnIdle {
                repository.state.value = repository.state.value.copy(preferences = previousPreferences.copy(appearance = Appearance.DARK))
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
            val remote = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
            repeat(5) {
                if (runCatching { compose.onNode(hasText("Connect Hardcover") and isFocused()).assertExists() }.isSuccess) return@repeat
                remote.pressDPadDown(); compose.waitForIdle()
            }
            // Enlarged text scrolls the panel heading away; the focused Connect Hardcover button stays visible.
            capture("25-large-text-settings", hasText("Connect Hardcover") and isFocused())
            compose.onNodeWithText("Connect Hardcover").remoteSelect()
            assertTextScale("Enter token", 1.5f)
            compose.onNodeWithContentDescription("QR code: open hardcover.app/account/api on your phone").assertIsDisplayed()
            capture("26-large-text-hardcover-qr", hasTestTag("hardcover-create-help"))
            compose.onNodeWithText("Cancel").remoteSelect()
        } finally {
            // Scaling is local to this composition; no persistent device setting is changed.
            compose.runOnIdle {
                fontScale.floatValue = previousScale
                repository.state.value = repository.state.value.copy(preferences = previousPreferences)
            }
            compose.waitForIdle()
        }
    }

    private fun assertTextScale(label: String, expectedScale: Float) {
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(label, useUnmergedTree = true).assertExists()
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        check(layouts.isNotEmpty() && layouts.all { it.layoutInput.density.fontScale == expectedScale }) {
            "The rendered $label text did not use font scale $expectedScale"
        }
    }

    /** Moves to a Settings tab with the D-pad: Up reaches the tab row, and focusing a tab selects it. */
    private fun settingsTab(label: String) {
        val order = listOf("Views", "Shelf", "Sources", "General")
        val remote = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        fun focusedIndex() = order.indexOfFirst { runCatching { compose.onNode(hasText(it) and isFocused()).assertExists() }.isSuccess }
        var attempts = 0
        while (focusedIndex() < 0 && attempts++ < 10) { remote.pressDPadUp(); compose.waitForIdle() }
        val start = focusedIndex()
        check(start >= 0) { "D-pad Up did not reach the Settings tabs" }
        val steps = order.indexOf(label) - start
        repeat(kotlin.math.abs(steps)) { if (steps > 0) remote.pressDPadRight() else remote.pressDPadLeft(); compose.waitForIdle() }
        compose.onNode(hasText(label) and isFocused()).assertExists()
    }

    private fun destination(label: String) {
        compose.onNodeWithContentDescription(label).remoteSelect()
    }

    private fun capture(name: String, expected: SemanticsMatcher) {
        compose.waitForIdle()
        val matches = compose.onAllNodes(expected)
        check(matches.fetchSemanticsNodes().indices.any { index -> runCatching { matches[index].assertIsDisplayed() }.isSuccess }) {
            "The expected review screen is not visible: ${expected.description}"
        }
        device.waitForIdle(3_000)
        val file = File(output, "$name.png")
        check(device.takeScreenshot(file)) { "Could not capture ${file.absolutePath}" }
        val index = File(output, "captures.txt")
        index.appendText("$name.png · ${expected.description}\n")
        persistForReview(file)
        persistForReview(index)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        check(bounds.outWidth > 0 && bounds.outHeight > 0) { "The screenshot is not a valid image: ${file.name}" }
        captures += JSONObject()
            .put("file", file.name)
            .put("label", name.substringAfter('-').replace('-', ' ').replaceFirstChar { it.uppercase() })
            .put("width", bounds.outWidth)
            .put("height", bounds.outHeight)
        Log.i("BookwormsUiReview", "Captured $persistentOutput/${file.name}")
    }

    private fun persistForReview(file: File) {
        // The instrumentation shell owns this copy; the app needs no shared-storage permission.
        val destination = "$persistentOutput/${file.name}"
        require(file.absolutePath.matches(Regex("[A-Za-z0-9_./-]+")) && destination.matches(Regex("[A-Za-z0-9_./-]+")))
        device.executeShellCommand("cp ${file.absolutePath} $destination")
        val copiedBytes = device.executeShellCommand("stat -c %s $destination").trim().toLongOrNull()
        check(copiedBytes == file.length()) { "The review copy was not written completely: $destination" }
    }

    private fun SemanticsNodeInteraction.focus(): SemanticsNodeInteraction {
        performSemanticsAction(SemanticsActions.RequestFocus)
        compose.waitForIdle()
        return this
    }

    private fun SemanticsNodeInteraction.remoteSelect(): SemanticsNodeInteraction {
        focus()
        device.pressDPadCenter()
        compose.waitForIdle()
        return this
    }

    companion object {
        private const val FIRST_BOOK = "The Orchard at Night, Alex Rowan. Open details"
        /** Sample book 8, the current read that All books pins first. */
        private const val CURRENT_READ = "Winter in the Orchard, Alex Rowan. Open details"
        private const val SPOILER_REVIEW = "The final chapter reveals why the orchard only blooms at night. A fictional spoiler used for this review."
        private const val MY_REVIEW = "Warm, thoughtful and beautifully paced. The town and its orchard stayed with me long after the last page. This is a fictional review."
    }

    private class ReviewFixtureRepository : LibraryRepository {
        private val reader = Reader(42L, "morgan", "Morgan")
        private val alex = Reader(43L, "alex", "Alex")
        private val books = SampleLibrary.books.mapIndexed { index, book ->
            if (index == 0) book.copy(genres = listOf("Fantasy", "Mystery", "Historical fiction", "Adventure", "Literary fiction"), communityRating = 4.23, ratingsCount = 1_240,
                ratingDistribution = listOf(2, 5, 8, 12, 18, 105, 150, 260, 330, 350)) else book
        }
        /** Followed readers' copies never carry the owner's current-read status. */
        private val theirs = books.map { it.copy(isReading = false, progress = null, startedDate = null) }
        /** A fictional book two followed readers loved and the owner hasn't read, for Friends' Picks. */
        private val pick = Book(201, "The Lantern Archive", "Rae Linden", publicationYear = 2024, pageCount = 336, genres = listOf("Mystery"), communityRating = 4.1, isRead = true)
        override val state = MutableStateFlow(LibraryState(
            books = books,
            series = mapOf(SampleLibrary.series.id to SampleLibrary.series),
            sample = true,
            isLoading = false,
            preferences = Preferences(readerId = reader.id, appearance = Appearance.DARK, signInOffered = true),
            requests = listOf(RequestRecord("Hardcover", "Fictional fixture loaded", 12, 0)),
            social = SocialSnapshot(
                ownerId = "7",
                following = listOf(reader, alex),
                activities = listOf(
                    Activity(91L, reader, books.first(), "Finished a book", "2026-09-17", 4.0, 3, Review(SPOILER_REVIEW, spoiler = true)),
                    Activity(92L, alex, books[1], "Started reading", "2026-09-16", null, 1, Review("A promising beginning to another fictional adventure.")),
                    Activity(93L, reader, books[2], "Rated a book", "2026-09-15", 4.5, 8),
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
        override suspend fun updatePreferences(preferences: Preferences) { state.value = state.value.copy(preferences = preferences) }
        override suspend fun connectHardcover(token: String) = error("Capture fixtures never connect accounts")
        override suspend fun connectCwa(server: String, username: String, password: String) = error("Capture fixtures never connect accounts")
        override suspend fun setSourceEnabled(source: Source, enabled: Boolean) = Unit
        override suspend fun disconnect(source: Source) = Unit
        override fun clearMessage() { state.value = state.value.copy(message = null) }
    }
}
