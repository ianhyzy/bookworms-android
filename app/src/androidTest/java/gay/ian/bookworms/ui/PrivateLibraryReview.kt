package gay.ian.bookworms.ui

import android.graphics.BitmapFactory
import android.os.Build
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import gay.ian.bookworms.domain.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Explicitly requested private review of a host-prepared, credential-free snapshot. Only test
 * code reads the ignored fixture; every app repository and artwork operation stays offline.
 */
internal class PrivateLibraryReview(
    private val compose: ComposeContentTestRule,
    private val device: UiDevice,
    private val runId: String,
) {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val output = File(checkNotNull(context.getExternalFilesDir("ui-review")), "$runId/api-${Build.VERSION.SDK_INT}")
    private val persistentOutput = "/sdcard/bookworms-ui-review/$runId/api-${Build.VERSION.SDK_INT}"
    private val fontScale = mutableFloatStateOf(1f)
    private val captures = mutableListOf<JSONObject>()
    private lateinit var repository: PrivateFixtureRepository

    fun capture() {
        require(runId.matches(Regex("[A-Za-z0-9_-]{1,80}"))) { "Invalid private fixture run ID" }
        require(InstrumentationRegistry.getArguments().getString("uiReviewRunId") == runId) {
            "Private fixture and capture run IDs must match"
        }
        check(device.executeShellCommand("ls -d $persistentOutput").trim() != persistentOutput) {
            "Private capture output already exists; supply a fresh run ID"
        }
        val fixture = loadFixture()
        repository = PrivateFixtureRepository(fixture)
        val artwork = loadArtwork(fixture)
        check(output.mkdirs() || output.isDirectory)
        device.executeShellCommand("mkdir -p $persistentOutput")
        check(device.executeShellCommand("stat -c %F $persistentOutput").trim() == "directory")
        File(output, "captures.txt").writeText("PRIVATE local library review · Android API ${Build.VERSION.SDK_INT}\n")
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
        focusShelf(first)
        captureDetails("private-03-book-details", "Private book details", first)

        destination("Feed")
        val activity = fixture.social.activities.firstOrNull()
        val feedMatcher = if (activity == null) hasText("Feed") else hasText("Latest from your readers")
        if (activity != null) {
            val description = activity.book?.let { "${activity.reader.name}: ${activity.summary}, ${it.title}. Open details" }
            if (description != null) compose.onNodeWithContentDescription(description).focus()
            else compose.onNodeWithText("${activity.reader.name}: ${activity.summary}").focus()
        }
        assertSourceStatus(Destination.FOLLOWING)
        assertSpoilersHidden(listOf(activity?.review))
        capture("private-04-feed", "Private feed · spoilers hidden", feedMatcher)

        destination("Compare Shelves")
        val mine = LibraryRules.comparison(fixture.social.ownBooks, repository.state.value.preferences)
        val theirs = LibraryRules.comparison(fixture.social.readerBooks[fixture.preferences.readerId].orEmpty(), repository.state.value.preferences)
        val comparisonMatcher = if (mine.isEmpty() && theirs.isEmpty()) hasText("Compare your shelves") else hasText("You")
        if (mine.isNotEmpty()) compose.onAllNodesWithContentDescription(description(mine.first().book)).onFirst().focus()
        else if (theirs.isNotEmpty()) compose.onNodeWithContentDescription(description(theirs.first().book)).focus()
        assertSourceStatus(Destination.COMPARISON)
        capture("private-05-side-by-side", "Private comparison", comparisonMatcher)

        destination("Book Club")
        val shared = LibraryRules.shared(fixture.social.ownBooks, fixture.social.readerBooks[fixture.preferences.readerId].orEmpty(), fixture.preferences.comparisonCount)
        val sharedMatcher = shared.firstOrNull()?.let { hasContentDescription(description(it.book)) } ?: hasText("Find your Book Club")
        shared.firstOrNull()?.let { compose.onNodeWithContentDescription(description(it.book)).focus() }
        assertSourceStatus(Destination.SHARED)
        assertSpoilersHidden(listOf(shared.firstOrNull()?.mine?.review, shared.firstOrNull()?.theirs?.review))
        capture("private-06-shared-reads", "Private Book Club · spoilers hidden", sharedMatcher)

        destination("Friends' Picks")
        // Each pick's cover names its fans and average after the title and author.
        val pickMatcher = LibraryRules.friendPicks(fixture.social).firstOrNull()
            ?.let { hasContentDescription("${it.book.title}, ${it.book.author}. Loved by", substring = true) }
        pickMatcher?.let { compose.onAllNodes(it).onFirst().focus() }
        assertSourceStatus(Destination.FRIENDS_PICKS)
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
        captureSeries(first)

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
        val manifest = File(output, "manifest.json")
        manifest.writeText(JSONObject()
            .put("schemaVersion", 1)
            .put("dataset", "private")
            .put("runId", runId)
            .put("apiLevel", Build.VERSION.SDK_INT)
            .put("captures", JSONArray(captures))
            .toString(2))
        persist(manifest)
    }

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

    /** Opens the series pop-up of the first shelf book in a series, moving to it with the D-pad because the row composes only visible covers. */
    private fun captureSeries(first: Book?) {
        val state = repository.state.value
        val shelf = LibraryRules.select(state.books, state.preferences)
        val index = shelf.indexOfFirst { state.seriesOf(it)?.books.orEmpty().size > 1 }
        if (first == null || index < 0) {
            capture("private-14-series", "Private series unavailable · no shelf book in a series", shelfMatcher(first))
            return
        }
        focusShelf(first)
        repeat(index) { device.pressDPadRight(); compose.waitForIdle() }
        compose.onNode(hasContentDescription(description(shelf[index])) and isFocused()).assertExists()
        device.pressDPadCenter()
        compose.waitForIdle()
        compose.onNodeWithTag("detail-series").remoteSelect()
        capture("private-14-series", "Private series pop-up", hasTestTag("series-book-${shelf[index].id}"))
        device.pressBack()
        compose.waitForIdle()
        compose.onNodeWithText("Back to shelf").remoteSelect()
    }

    private fun assertSourceStatus(destination: Destination) {
        repository.state.value.socialErrors[destination]?.let { compose.onNodeWithText(it, substring = true).assertIsDisplayed() }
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

    private fun shelfMatcher(book: Book?) = book?.let { hasContentDescription(description(it)) } ?: hasText("No books in this collection")
    private fun description(book: Book) = "${book.title}, ${book.author}. Open details"
    private fun destination(label: String) { compose.onNodeWithContentDescription(label).remoteSelect() }

    private fun updatePresentation(appearance: Appearance, scale: Float) {
        compose.runOnIdle {
            repository.state.value = repository.state.value.let { it.copy(preferences = it.preferences.copy(appearance = appearance)) }
            fontScale.floatValue = scale
        }
        compose.waitForIdle()
    }

    private fun assertTextScale(label: String, expectedScale: Float) {
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(label, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        check(layouts.isNotEmpty() && layouts.all { it.layoutInput.density.fontScale == expectedScale }) {
            "Private review text did not use the requested font scale"
        }
    }

    private fun capture(name: String, label: String, expected: SemanticsMatcher) {
        compose.waitForIdle()
        val nodes = compose.onAllNodes(expected)
        check(nodes.fetchSemanticsNodes().indices.any { runCatching { nodes[it].assertIsDisplayed() }.isSuccess }) {
            "Private review screen is not visible: $name"
        }
        device.waitForIdle(3_000)
        val image = File(output, "$name.png")
        check(device.takeScreenshot(image)) { "Private screenshot capture failed: $name" }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(image.absolutePath, bounds)
        check(bounds.outWidth > 0 && bounds.outHeight > 0)
        persist(image)
        val index = File(output, "captures.txt")
        index.appendText("${image.name} · $label\n")
        persist(index)
        captures += JSONObject().put("file", image.name).put("label", label)
            .put("width", bounds.outWidth).put("height", bounds.outHeight)
    }

    private fun persist(file: File) {
        val target = "$persistentOutput/${file.name}"
        require(file.absolutePath.matches(Regex("[A-Za-z0-9_./-]+")) && target.matches(Regex("[A-Za-z0-9_./-]+")))
        device.executeShellCommand("cp ${file.absolutePath} $target")
        check(device.executeShellCommand("stat -c %s $target").trim().toLongOrNull() == file.length()) {
            "Private review evidence copy is incomplete"
        }
    }

    private fun SemanticsNodeInteraction.focus(): SemanticsNodeInteraction {
        performSemanticsAction(SemanticsActions.RequestFocus)
        compose.waitForIdle()
        return this
    }

    private fun SemanticsNodeInteraction.remoteSelect() {
        focus()
        device.pressDPadCenter()
        compose.waitForIdle()
    }
}

@Serializable
private data class PrivateReviewFixture(
    val schemaVersion: Int,
    val preparedAt: Long,
    val owner: Reader,
    val preferences: Preferences,
    val books: List<Book>,
    /** Absent from snapshots prepared before series were saved. */
    val series: List<SeriesInfo> = emptyList(),
    val social: SocialSnapshot,
    val artwork: Map<String, String>,
    val warnings: List<String> = emptyList(),
)

private class PrivateFixtureRepository(fixture: PrivateReviewFixture) : LibraryRepository {
    override val state = MutableStateFlow(LibraryState(
        books = fixture.books,
        social = fixture.social,
        socialErrors = privateSocialErrors(fixture.warnings),
        snapshots = listOf(SourceSnapshot(Source.HARDCOVER, fixture.owner.id.toString(), fixture.books, fixture.preparedAt, fixture.series)),
        series = fixture.series.associateBy { it.id },
        configurations = listOf(SourceConfiguration(Source.HARDCOVER, fixture.owner.id.toString(), username = fixture.owner.username, requiresVerification = true)),
        preferences = fixture.preferences.validated().copy(
            appearance = Appearance.DARK,
            enabledViews = Destination.entries.filter { it != Destination.SETTINGS }.toSet(),
        ),
        sample = false,
        isLoading = false,
        requests = listOf(RequestRecord("Hardcover", "Private offline snapshot; no device credentials", 0, fixture.preparedAt)) +
            fixture.warnings.mapNotNull(::privateWarning).distinct().map { RequestRecord("Hardcover", it, 0, fixture.preparedAt) },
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
    override fun clearMessage() { state.value = state.value.copy(message = null) }
}

/** Translate only known status codes; never render arbitrary host diagnostic text in the app. */
private fun privateWarning(warning: String): String? {
    val parts = warning.split(':')
    val label = when (parts.firstOrNull()) {
        "following" -> "Followed readers"
        "activities" -> "Reading activity"
        "ownBooks" -> "Your rated books"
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

private fun privateSocialErrors(warnings: List<String>): Map<Destination, String> {
    val dependencies = mapOf(
        Destination.FOLLOWING to setOf("activities"),
        Destination.COMPARISON to setOf("following", "ownBooks", "readerBooks"),
        Destination.SHARED to setOf("following", "ownBooks", "readerBooks"),
        Destination.FRIENDS_PICKS to setOf("following", "activities", "ownBooks", "readerBooks", "pickReaderBooks"),
    )
    return dependencies.mapNotNull { (destination, datasets) ->
        val issues = warnings.filter { it.substringBefore(':') in datasets }.mapNotNull(::privateWarning).distinct()
        if (issues.isEmpty()) null else destination to (issues.joinToString(" ") + " Prepare a new host snapshot to retry.")
    }.toMap()
}
