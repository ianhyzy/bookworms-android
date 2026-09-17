package gay.ian.bookworms.ui

import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import gay.ian.bookworms.domain.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Optional visual review, with fictional accounts and no network or credential access.
 * Run this class with instrumentation argument captureUiReview=true. PNGs and an index are
 * written to the target app's external files directory under ui-review/api-<level> and
 * copied by the test shell to /sdcard/bookworms-ui-review/api-<level> to survive uninstall.
 */
@RunWith(AndroidJUnit4::class)
class UiReviewCaptureTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val repository = ReviewFixtureRepository()
    private val device get() = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    private val artwork = object : ArtworkRepository {
        override suspend fun prepare(books: List<Book>, configurations: List<SourceConfiguration>) = Unit
        override fun cachedPath(book: Book, configurations: List<SourceConfiguration>): String? = null
        override suspend fun invalidate(source: Source) = Unit
    }
    private lateinit var output: File
    private val persistentOutput = "/sdcard/bookworms-ui-review/api-${Build.VERSION.SDK_INT}"

    @Test fun captureEveryScreenForVisualReview() {
        assumeTrue("Enable this optional capture with captureUiReview=true", InstrumentationRegistry.getArguments().getString("captureUiReview") == "true")
        output = File(checkNotNull(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir("ui-review")), "api-${Build.VERSION.SDK_INT}")
        check(output.isDirectory || output.mkdirs())
        device.executeShellCommand("mkdir -p $persistentOutput")
        File(output, "captures.txt").writeText("Bookworms fictional fixture review · Android API ${Build.VERSION.SDK_INT}\n")
        compose.setContent {
            // Stable frames still exercise the production disabled-animation behavior.
            CompositionLocalProvider(LocalAccessibilityPreferences provides AccessibilityPreferences(talkBack = false, animations = false)) {
                BookwormsApp(repository, artwork)
            }
        }
        compose.waitUntil { compose.onAllNodesWithContentDescription(FIRST_BOOK).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription(FIRST_BOOK).focus()
        capture("01-my-shelf", hasContentDescription(FIRST_BOOK))

        compose.onNodeWithContentDescription("My Shelf").focus()
        capture("02-expanded-drawer", hasText("Shared Reads"))

        compose.onNodeWithContentDescription(FIRST_BOOK).remoteSelect()
        capture("03-book-details", hasText("Back to shelf"))
        compose.onNodeWithTag("rating-summary").assertExists()
        compose.onNodeWithText("Mystery", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Literary fiction", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Back to shelf").remoteSelect()

        destination("Following")
        compose.onNodeWithText("Reveal spoilers").focus()
        capture("04-following", hasText("This review contains spoilers."))
        compose.onNodeWithText("Reveal spoilers").remoteSelect()
        capture("05-spoiler-review", hasText(SPOILER_REVIEW))
        compose.onNodeWithText("Hide spoilers").remoteSelect()
        compose.onNodeWithText(SPOILER_REVIEW).assertDoesNotExist()

        destination("Side by Side")
        compose.onAllNodesWithContentDescription(FIRST_BOOK).onFirst().focus()
        capture("06-side-by-side", hasText("Your shelf"))
        compose.onNode(hasText("Morgan") and hasClickAction()).remoteSelect()
        capture("07-reader-picker", hasText("Choose a followed reader"))
        compose.onNodeWithText("Cancel").remoteSelect()

        destination("Shared Reads")
        compose.onNodeWithContentDescription(FIRST_BOOK).focus()
        capture("08-shared-reads", hasText("You: 5 / 5"))
        compose.onNodeWithText("Read review").remoteSelect()
        compose.onNodeWithText("Close review").assertIsDisplayed()
        capture("09-written-review", hasText(MY_REVIEW))
        compose.onNodeWithText("Close review").remoteSelect()

        destination("Settings")
        compose.onAllNodesWithText("Connect").onFirst().focus()
        capture("10-settings-sources", hasText("Hardcover"))
        compose.onAllNodesWithText("Connect").onFirst().remoteSelect()
        capture("11-hardcover-qr", hasTestTag("hardcover-create-help"))
        compose.onNodeWithContentDescription("QR code: open hardcover.app/account/api on your phone").assertIsDisplayed()
        compose.onNodeWithText("Enter token").remoteSelect()
        capture("12-hardcover-entry", hasTestTag("hardcover-phone-help"))
        compose.onNodeWithText("Cancel").remoteSelect()

        compose.onAllNodesWithText("Connect").onLast().remoteSelect()
        dismissKeyboardIfVisible()
        capture("13-cwa-entry", hasContentDescription("Server URL"))
        compose.onNodeWithText("Cancel").remoteSelect()

        compose.onAllNodesWithText("Connect").onLast().focus()
        reachWithDpad("Read ✓").focus()
        capture("14-settings-shelf", hasText("Read ✓"))
        reachWithDpad("Following: Enabled").focus()
        capture("15-settings-social", hasText("Following: Enabled"))
        reachWithDpad("System").focus()
        capture("16-settings-appearance", hasText("System"))
        reachWithDpad("Export backup").focus()
        capture("17-settings-storage", hasText("Export backup"))
        reachWithDpad("Hardcover · Fictional fixture loaded · 12 ms").focus()
        capture("18-settings-status", hasText("Hardcover · Fictional fixture loaded · 12 ms"))

        destination("My Shelf")
        compose.onNodeWithText("Start display").remoteSelect()
        capture("19-ambient-display", hasText("Press a direction, Select, or Back to return"))
        device.pressDPadCenter()
        compose.waitForIdle()
        compose.onNodeWithText("Back to shelf").assertDoesNotExist()
        compose.onNodeWithContentDescription(FIRST_BOOK).focus()

        compose.runOnIdle {
            repository.state.value = repository.state.value.let { it.copy(preferences = it.preferences.copy(appearance = Appearance.LIGHT)) }
        }
        capture("20-light-shelf", hasContentDescription(FIRST_BOOK))
        compose.onNodeWithContentDescription(FIRST_BOOK).remoteSelect()
        capture("21-light-details", hasText("Back to shelf"))
        Log.i("BookwormsUiReview", "Review captures retained at $persistentOutput")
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

    private fun reachWithDpad(label: String): SemanticsNodeInteraction {
        repeat(80) {
            val node = compose.onNodeWithText(label)
            if (runCatching { node.assertIsDisplayed() }.isSuccess) return node
            device.pressDPadDown()
            compose.waitForIdle()
        }
        error("D-pad did not reach $label")
    }

    private fun dismissKeyboardIfVisible() {
        val keyboard = Settings.Secure.getString(compose.activity.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)?.substringBefore('/') ?: return
        if (device.wait(Until.hasObject(By.pkg(keyboard)), 3_000)) {
            device.pressBack()
            check(device.wait(Until.gone(By.pkg(keyboard)), 3_000)) { "The native keyboard did not close" }
            compose.waitForIdle()
        }
        compose.onNodeWithContentDescription("Server URL").assertExists()
    }

    companion object {
        private const val FIRST_BOOK = "The Orchard at Night, Alex Rowan. Open details"
        private const val SPOILER_REVIEW = "The final chapter reveals why the orchard only blooms at night. A fictional spoiler used for this review."
        private const val MY_REVIEW = "Warm, thoughtful and beautifully paced. The town and its orchard stayed with me long after the last page. This is a fictional review."
    }

    private class ReviewFixtureRepository : LibraryRepository {
        private val reader = Reader(42L, "morgan", "Morgan")
        private val books = SampleLibrary.books.mapIndexed { index, book ->
            if (index == 0) book.copy(genres = listOf("Fantasy", "Mystery", "Historical fiction", "Adventure", "Literary fiction"), communityRating = 4.23, ratingsCount = 1_240,
                ratingDistribution = listOf(2, 5, 8, 12, 18, 105, 150, 260, 330, 350)) else book
        }
        override val state = MutableStateFlow(LibraryState(
            books = books,
            sample = true,
            isLoading = false,
            preferences = Preferences(readerId = reader.id, appearance = Appearance.DARK),
            requests = listOf(RequestRecord("Hardcover", "Fictional fixture loaded", 12, 0)),
            social = SocialSnapshot(
                ownerId = "7",
                following = listOf(reader, Reader(43L, "alex", "Alex")),
                activities = listOf(
                    Activity(91L, reader, books.first(), "Finished a book", "2026-09-17", 4.0, 3, Review(SPOILER_REVIEW, spoiler = true)),
                    Activity(92L, Reader(43L, "alex", "Alex"), books[1], "Started reading", "2026-09-16", null, 1, Review("A promising beginning to another fictional adventure.")),
                    Activity(93L, reader, books[2], "Rated a book", "2026-09-15", 4.5, 8),
                ),
                ownBooks = books.mapIndexed { index, book -> RatedBook(book, 5.0 - index * .1, if (index == 0) Review(MY_REVIEW) else null, book.finishedDate) },
                readerBooks = mapOf(reader.id to books.mapIndexed { index, book -> RatedBook(book, 4.0, if (index == 0) Review(SPOILER_REVIEW, spoiler = true) else null, book.finishedDate) }),
            ),
        ))
        override suspend fun initialize() = Unit
        override suspend fun refresh(manual: Boolean, socialOnly: Boolean) = Unit
        override suspend fun updatePreferences(preferences: Preferences) { state.value = state.value.copy(preferences = preferences) }
        override suspend fun connectHardcover(token: String) = error("Capture fixtures never connect accounts")
        override suspend fun connectCwa(server: String, username: String, password: String) = error("Capture fixtures never connect accounts")
        override suspend fun setSourceEnabled(source: Source, enabled: Boolean) = Unit
        override suspend fun disconnect(source: Source) = Unit
        override suspend fun exportBackup(): ByteArray = error("Capture fixtures never export data")
        override suspend fun inspectBackup(bytes: ByteArray): BackupArchive = error("Capture fixtures never import data")
        override suspend fun restoreBackup(archive: BackupArchive) = error("Capture fixtures never replace data")
        override fun clearMessage() { state.value = state.value.copy(message = null) }
    }
}
