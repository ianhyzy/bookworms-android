package gay.ian.bookworms.ui

import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import gay.ian.bookworms.domain.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Remote interaction tests use local fixtures and never contact source services. */
@RunWith(AndroidJUnit4::class)
class BookwormsRemoteTest {
    // Queue composition continuations when background preparation returns to the test UI.
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val repository = FixtureRepository()
    private val artwork = object : ArtworkRepository {
        override suspend fun prepare(books: List<Book>, configurations: List<SourceConfiguration>) = Unit
        override fun cachedPath(book: Book, configurations: List<SourceConfiguration>): String? = null
        override suspend fun invalidate(source: Source) = Unit
    }


    /** Shows the app and waits until `ready` appears, by default the first book's cover. */
    private fun launch(fontScale: Float? = null, ready: SemanticsMatcher = hasContentDescription(firstBook)) {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale ?: density.fontScale)) {
                BookwormsApp(repository, artwork, FictionalHardcoverLink)
            }
        }
        compose.waitUntil { compose.onAllNodes(ready).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun shelfBoardStaysFixedAcrossCoverShapesAndMissingRatings() = assertFixedShelf(1f)

    @Test fun largeTextShelfBoardStaysFixedAcrossCoverShapesAndMissingRatings() = assertFixedShelf(1.5f)

    private fun assertFixedShelf(fontScale: Float) {
        val books = listOf(
            SampleLibrary.books.first().copy(id = 1001, title = "Tall rated book", personalRating = 4.0, format = "Ebook"),
            SampleLibrary.books.first().copy(id = 1002, title = "Square unrated book", personalRating = null, format = null),
        )
        val directory = java.nio.file.Files.createTempDirectory(compose.activity.cacheDir.toPath(), "fixed-shelf").toFile()
        val paths = books.mapIndexed { index, book ->
            val image = android.graphics.Bitmap.createBitmap(if (index == 0) 120 else 360, 360, android.graphics.Bitmap.Config.ARGB_8888)
            val file = java.io.File(directory, "${book.id}.png")
            file.outputStream().use { image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            image.recycle()
            book.id to file.absolutePath
        }.toMap()
        val cachedArtwork = object : ArtworkRepository {
            override suspend fun prepare(books: List<Book>, configurations: List<SourceConfiguration>) = Unit
            override fun cachedPath(book: Book, configurations: List<SourceConfiguration>) = paths[book.id]
            override suspend fun invalidate(source: Source) = Unit
        }
        val shelfState = repository.state.value
        try {
            compose.setContent {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale), LocalMotionEnabled provides false) {
                    androidx.tv.material3.MaterialTheme {
                        ShelfScreen(shelfState, books, cachedArtwork) { }
                    }
                }
            }
            fun cover(book: Book) = compose.onNodeWithContentDescription("${book.title}, ${book.author}. Open details")
            // Wait for cached-image dimensions, not a timer, before measuring shelf geometry.
            compose.waitUntil {
                val tall = cover(books.first()).fetchSemanticsNode().boundsInRoot
                val square = cover(books.last()).fetchSemanticsNode().boundsInRoot
                tall.width / tall.height < .4f && square.width / square.height > .95f
            }
            cover(books.first()).performSemanticsAction(SemanticsActions.RequestFocus)
            compose.waitForIdle()
            val board = compose.onNodeWithTag("shelf-board", useUnmergedTree = true)
            val original = board.fetchSemanticsNode().boundsInRoot
            val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
            device.pressDPadRight()
            compose.waitForIdle()
            cover(books.last()).assertIsFocused()
            assertEquals(original, board.fetchSemanticsNode().boundsInRoot)
            device.pressDPadLeft()
            compose.waitForIdle()
            cover(books.first()).assertIsFocused()
            assertEquals(original, board.fetchSemanticsNode().boundsInRoot)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun coldLaunchSupportsRealDpadNavigationAcrossContentAndDrawer() {
        launch()
        awaitInitialFocus()
        // All books leads with the current read, which reports its progress.
        compose.onNodeWithContentDescription(currentRead).assertIsFocused()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "42 percent read"))
        // Nothing is focusable above My Shelf's row, so Up keeps the cover focused.
        press { pressDPadUp() }
        val firstSelection = focusedCover()
        press { pressDPadRight() }
        val secondSelection = focusedCover()
        assertTrue("Right must advance to another cover", firstSelection != secondSelection)
        press { pressDPadCenter() }
        compose.onNodeWithText("Back to shelf").assertIsDisplayed().assertIsFocused()
        press { pressBack() }
        compose.onNodeWithText("Back to shelf").assertDoesNotExist()
        compose.onNodeWithContentDescription(secondSelection).assertIsFocused()

        for (index in SampleLibrary.books.indices) {
            if (runCatching { compose.onNodeWithContentDescription(currentRead).assertIsFocused() }.isSuccess) break
            press { pressDPadLeft() }
        }
        compose.onNodeWithContentDescription(currentRead).assertIsFocused()
        press { pressDPadLeft() }
        compose.onNode(isFocused()).assert(navigationItem)
        press { pressDPadRight() }
        compose.onNode(isFocused()).assert(!navigationItem).assert(hasClickAction())
        compose.onNodeWithContentDescription("My Shelf").assertIsSelected()
    }

    @Test fun remoteSelectOpensDetailsAndRestoresTheFocusedBook() {
        launch()
        compose.onNodeWithContentDescription(firstBook).performSemanticsAction(SemanticsActions.RequestFocus)
        compose.onRoot().performKeyInput { pressKey(Key.DirectionCenter) }
        compose.onNodeWithText("Back to shelf").assertIsDisplayed()
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        device.pressDPadRight()
        compose.waitForIdle()
        // Show more opens the full description in a dialog as one focused text; Down only scrolls
        // it, and Back returns focus to Show more. The button behind the dialog still reports
        // focus, so Select is pressed once.
        var opened = false
        repeat(20) {
            if (!opened) {
                if (runCatching { compose.onNode(hasText("Show more") and isFocused()).assertExists() }.isSuccess) {
                    device.pressDPadCenter()
                    opened = true
                } else device.pressDPadDown()
                compose.waitForIdle()
            }
        }
        val fullText = compose.onNodeWithTag("description-text").assertIsDisplayed().assertIsFocused()
        fullText.assert(hasText(SampleLibrary.books.first().description.orEmpty().trim()))
        device.pressDPadDown()
        compose.waitForIdle()
        fullText.assertIsFocused()
        device.pressBack()
        compose.waitForIdle()
        compose.onNode(hasText("Show more") and isFocused()).assertExists()
        compose.onNodeWithText("Back to shelf").performSemanticsAction(SemanticsActions.RequestFocus)
        compose.onNodeWithText("Back to shelf").performKeyInput { pressKey(Key.DirectionCenter) }
        compose.onNodeWithText("Back to shelf").assertDoesNotExist()
        compose.onNodeWithContentDescription(firstBook).assertIsFocused()
        compose.onRoot().performKeyInput { pressKey(Key.DirectionRight) }
        compose.onNodeWithContentDescription("A Field Guide to Elsewhere, Morgan Vale. Open details").assertIsFocused()
    }

    @Test fun expandedDrawerKeepsLargeLabelsVisibleAndReturnsFocusToContent() {
        repository.state.value = repository.state.value.copy(isRefreshing = true, isPreparingArtwork = true)
        launch(fontScale = 1.5f)
        // Settings has view toggles with the same labels; only drawer descendants show expansion.
        fun navigationLabel(label: String) = compose.onNode(
            hasText(label) and hasAnyAncestor(hasTestTag("navigation-drawer")), useUnmergedTree = true,
        )
        val settings = compose.onNodeWithContentDescription("Settings")
        settings.performSemanticsAction(SemanticsActions.RequestFocus)
        compose.waitForIdle()
        destinations.forEach { label ->
            // Enlarged items can exceed the screen height; the drawer scrolls to each one.
            val node = navigationLabel(label).performScrollTo().assertIsDisplayed()
            val layouts = mutableListOf<TextLayoutResult>()
            node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            assertTrue("The expanded drawer must not clip $label at larger text sizes", layouts.isNotEmpty() && layouts.none { it.hasVisualOverflow })
        }
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        device.pressDPadCenter()
        compose.waitForIdle()
        settings.assertIsSelected().assertIsNotFocused()
        compose.onNode(focusedTab("Views")).assertIsDisplayed()
        navigationLabel("Feed").assertIsNotDisplayed()

        compose.onNodeWithContentDescription("Feed").performSemanticsAction(SemanticsActions.RequestFocus)
        compose.waitForIdle()
        navigationLabel("Feed").assertIsDisplayed()
        device.pressBack()
        compose.waitForIdle()
        navigationLabel("Feed").assertIsNotDisplayed()
        settings.assertIsSelected().assertIsNotFocused()
        compose.onNode(focusedTab("Views")).assertIsDisplayed()
    }

    @Test fun largerTextShelfShowsOneGenreDetailsShowThreeAndRatingBinsAreAccessible() {
        val first = SampleLibrary.books.first().copy(genres = listOf("Fantasy", "Mystery", "Historical fiction", "Adventure", "Literary fiction"))
        repository.state.value = repository.state.value.copy(books = listOf(first) + SampleLibrary.books.drop(1))
        launch(fontScale = 1.5f)
        // The caption follows the focused book; the current read leads the shelf.
        compose.onNodeWithContentDescription(firstBook).performSemanticsAction(SemanticsActions.RequestFocus)
        compose.onNodeWithText("Fantasy", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Mystery", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Literary fiction", substring = true).assertDoesNotExist()
        compose.onNodeWithContentDescription(firstBook).remoteSelect()
        compose.onNodeWithText("Back to shelf").assertIsDisplayed().assertIsFocused()
        compose.onNodeWithText("Source:", substring = true).assertDoesNotExist()
        listOf("Fantasy", "Mystery", "Historical fiction").forEach { compose.onNodeWithTag("detail-genre-$it").performScrollTo().assertIsDisplayed() }
        compose.onNodeWithText("Adventure", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Literary fiction", substring = true).assertDoesNotExist()

        val ratings = compose.onNodeWithTag("rating-summary")
        ratings.performSemanticsAction(SemanticsActions.RequestFocus)
        ratings.assertIsDisplayed().assertIsFocused()
        ratings.assert(hasContentDescription("Your rating: 5 out of 5", substring = true))
        ratings.assert(hasContentDescription("100 ratings", substring = true))
        listOf(
            "0.5 stars, 0 ratings", "1 stars, 0 ratings", "1.5 stars, 0 ratings",
            "2 stars, 0 ratings", "2.5 stars, 0 ratings", "3 stars, 5 ratings",
            "3.5 stars, 10 ratings", "4 stars, 25 ratings", "4.5 stars, 35 ratings", "5 stars, 25 ratings",
        ).forEach { bucket -> ratings.assert(hasContentDescription(bucket, substring = true)) }
        compose.onNodeWithText("Rating distribution:", substring = true).assertDoesNotExist()
        // The followed reader who read the book sits between the ratings and the description. At this
        // text size the heading can start below the screen, so the list scrolls to it without moving focus.
        compose.onNodeWithTag("book-details-list").performScrollToNode(hasText("Friends who read this"))
        compose.onNodeWithText("Friends who read this").assertIsDisplayed()
        ratings.assertIsFocused()
        UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).pressDPadDown()
        compose.waitForIdle()
        compose.onNodeWithTag("friend-42").assertIsDisplayed().assertIsFocused()
        UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).pressDPadDown()
        compose.waitForIdle()
        compose.onNodeWithTag("description-preview").assertIsDisplayed().assertIsFocused()
        compose.onNodeWithText("Back to shelf").remoteSelect()
        compose.onNodeWithContentDescription(firstBook).assertIsFocused()
    }

    @Test fun ambientExitConsumesTheSelectPressWithoutOpeningABook() {
        launch()
        startAmbient()
        compose.onNodeWithText("Press a direction, Select, or Back to return").assertIsDisplayed()
        val refreshes = repository.refreshes
        compose.onRoot().performKeyInput { keyDown(Key.DirectionCenter) }
        compose.waitForIdle()
        compose.onRoot().performKeyInput { keyUp(Key.DirectionCenter) }
        compose.onNodeWithText("Press a direction, Select, or Back to return").assertDoesNotExist()
        compose.onNodeWithText("Back to shelf").assertDoesNotExist()
        assertEquals(refreshes, repository.refreshes)
    }

    @Test fun ambientFeedFollowsTheSpoilerSetting() {
        val read = SampleLibrary.books.first { it.isRead }
        repository.state.value = repository.state.value.let { state ->
            state.copy(preferences = state.preferences.copy(ambientViews = setOf(Destination.FOLLOWING), spoilersForRead = true),
                social = state.social?.let { social -> social.copy(activities = social.activities.map { it.copy(book = read) }) })
        }
        launch()
        startAmbient()
        compose.onNodeWithText("The ending is a surprise.").assertIsDisplayed()
        press { pressBack() }
        compose.runOnIdle { repository.state.value = repository.state.value.let { it.copy(preferences = it.preferences.copy(spoilersForRead = false)) } }
        compose.onNodeWithText("Start ambient mode").remoteSelect()
        compose.onNodeWithText("The ending is a surprise.").assertDoesNotExist()
        compose.onNodeWithText("Review contains spoilers").assertIsDisplayed()
    }

    @Test fun spoilerReviewsRequireExplicitReveal() {
        launch()
        compose.onNodeWithContentDescription("Feed").remoteSelect()
        compose.onNodeWithText("The ending is a surprise.").assertDoesNotExist()
        compose.onNodeWithText("Review contains spoilers").assertIsDisplayed()
        compose.onNodeWithText("Reveal review").remoteSelect()
        compose.onNodeWithText("The ending is a surprise.").assertIsDisplayed().assertIsFocused()
        // The review dialog has no close button; Back closes it.
        UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).pressBack()
        compose.waitForIdle()
        compose.onNodeWithText("The ending is a surprise.").assertDoesNotExist()
    }

    @Test fun hardcoverSignInSupportsDpadNavigationWithIncreasedTextSize() {
        launch(fontScale = 1.5f)
        openSettingsSection("Sources")
        compose.onNodeWithText("Connect Hardcover").remoteSelect()
        compose.onNodeWithTag("hardcover-instructions").assertIsDisplayed().assertIsFocused()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("BOOK-WORM").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("QR code that opens hardcover.app/link").assertIsDisplayed()
        reachFocusWithDpad(hasText("New code")).assertIsDisplayed()
        compose.onNodeWithText("Use an access token instead").assertDoesNotExist()
        press { pressBack() }
        compose.onNodeWithText("Sign in to Hardcover").assertDoesNotExist()
        compose.onNode(hasText("Connect Hardcover") and isFocused()).assertExists()
    }

    @Test fun hiddenCwaSourceIsNotOffered() {
        launch()
        openSettingsSection("Sources")
        compose.onNodeWithText("Calibre-Web Automated").assertDoesNotExist()
        // A CWA panel would add its own Connect CWA button.
        compose.onAllNodesWithText("Connect CWA").assertCountEquals(0)
        compose.onAllNodesWithText("Connect Hardcover").assertCountEquals(1)
    }

    @Test fun detailsAndDestinationSurviveSavedStateRestoration() {
        val restoration = StateRestorationTester(compose)
        restoration.setContent { BookwormsApp(repository, artwork, FictionalHardcoverLink) }
        compose.waitUntil { compose.onAllNodesWithContentDescription(firstBook).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription(firstBook).remoteSelect()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("Back to shelf").assertIsDisplayed().remoteSelect()
        compose.onNodeWithContentDescription("Settings").remoteSelect()
        compose.onNodeWithText("Comparison limit").assertIsDisplayed()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithContentDescription("Settings").assertIsSelected()
        compose.onNodeWithText("Comparison limit").assertIsDisplayed()
        compose.onNodeWithText("Books shown").assertDoesNotExist()

        // A chosen tab must survive restoration as well as the default Views tab.
        // Restoration clears focus, so focus the selected Views tab, then press Right as a remote would.
        compose.onNode(hasText("Views") and SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.Role, androidx.compose.ui.semantics.Role.Tab)).performSemanticsAction(SemanticsActions.RequestFocus)
        compose.onNode(focusedTab("Views")).assertExists()
        UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).pressDPadRight()
        compose.waitForIdle()
        compose.onNodeWithText("Books shown").assertIsDisplayed()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithContentDescription("Settings").assertIsSelected()
        compose.onNodeWithText("Books shown").assertIsDisplayed()
    }

    @Test fun switchingYearsEntersTheNewYearsShelfAtItsFirstBook() {
        launch()
        compose.onNodeWithContentDescription("Year in Review").remoteSelect()
        compose.onNodeWithContentDescription("Year: 2026").assertIsDisplayed()
        // The 2026 shelf starts with Small Wonders. The Last Lightkeeper, its fifth book, was also
        // reread in 2025, where it's the third book, so a shelf that kept its focus would return there.
        compose.onNodeWithContentDescription("Small Wonders, Jamie Brook. Open details").performSemanticsAction(SemanticsActions.RequestFocus)
        repeat(4) { press { pressDPadRight() } }
        compose.onNodeWithContentDescription(lightkeeper).assertIsFocused()
        enterTheYear2025()
    }

    @Test fun switchingYearsAfterEnteringAtABookStartsTheNewYearAtItsFirstBook() {
        launch()
        compose.onNodeWithContentDescription("Year in Review").remoteSelect()
        compose.onNodeWithContentDescription("Small Wonders, Jamie Brook. Open details").performSemanticsAction(SemanticsActions.RequestFocus)
        repeat(4) { press { pressDPadRight() } }
        press { pressDPadCenter() }
        compose.onNodeWithText("Back to shelf").assertIsFocused()
        press { pressDPadRight() }
        compose.onNodeWithTag("detail-author").assertIsFocused()
        pressWithoutDrawerFocus({ pressDPadCenter() }) { compose.onAllNodesWithTag("clear-shelf-filter").fetchSemanticsNodes().isNotEmpty() }
        awaitFocus(lightkeeper)
        // Back reopens the details over Year in Review, and closing them enters the view at the book.
        pressWithoutDrawerFocus({ pressBack() }) { compose.onAllNodesWithTag("book-details").fetchSemanticsNodes().isNotEmpty() }
        pressWithoutDrawerFocus({ pressBack() }) { compose.onAllNodesWithTag("book-details").fetchSemanticsNodes().isEmpty() }
        awaitFocus(lightkeeper)
        compose.onNodeWithContentDescription("Year: 2026").assertIsDisplayed()
        // 2025's shelf also holds the entry book, but starts at its own first book.
        enterTheYear2025()
    }

    /** Switches Year in Review to 2025 with the remote and checks that Down enters its shelf at its first book. */
    private fun enterTheYear2025() {
        compose.onNodeWithContentDescription("Year: 2026").remoteSelect()
        compose.onNode(hasText("2026 ✓") and isFocused()).assertExists()
        press { pressDPadDown() }
        press { pressDPadCenter() }
        compose.onNodeWithContentDescription("Year: 2025").assertIsDisplayed()
        press { pressDPadDown() }
        val first = "The Glass Meadow, Noor Ashby. Open details"
        awaitFocus(first)
        compose.onNodeWithContentDescription(first).assertIsDisplayed()
        compose.onNode(hasText("The Glass Meadow") and !hasContentDescription(first)).assertIsDisplayed()
    }

    @Test fun yearInReviewSummarizesTheYearAndOpensDetails() {
        launch()
        compose.onNodeWithContentDescription("Year in Review").remoteSelect()
        compose.onNodeWithText("Books read").assertIsDisplayed()
        compose.onNodeWithContentDescription("Year: 2026").assertIsDisplayed()
        compose.onAllNodesWithContentDescription(firstBook).onFirst().remoteSelect()
        compose.onNodeWithText("Back to shelf").assertIsDisplayed().assertIsFocused()
    }

    @Test fun detailsPlaceMetadataBesideHistogramAboveDescription() {
        launch()
        compose.onNodeWithContentDescription(firstBook).remoteSelect()
        val row = compose.onNodeWithTag("book-metadata").fetchSemanticsNode().boundsInRoot
        val genres = compose.onNodeWithTag("detail-genres").fetchSemanticsNode().boundsInRoot
        val ratings = compose.onNodeWithTag("rating-summary").fetchSemanticsNode().boundsInRoot
        val description = compose.onNodeWithTag("description-preview").fetchSemanticsNode().boundsInRoot
        assertTrue("Genres and ratings must not overlap", genres.right <= ratings.left)
        assertEquals("The ratings start at the top of the metadata row", row.top, ratings.top, 1f)
        assertEquals("The genres and ratings cards have equal heights", genres.height, ratings.height, 1f)
        assertTrue("Description follows the overview", description.top >= maxOf(row.bottom, ratings.bottom))
        compose.onNodeWithTag("detail-fact-Length").assert(hasText("Length: 240 pages"))
        compose.onNodeWithTag("detail-fact-Finished").assert(hasText("Finished: Sep 16, 2026"))
        compose.onNodeWithText("Source:", substring = true).assertDoesNotExist()
    }

    @Test fun aBookWithoutRatingsOrDescriptionOffersReviewsAndDownEntersThem() {
        val unrated = SampleLibrary.books[1].copy(personalRating = null, communityRating = null, ratingDistribution = emptyList(), description = null, genres = emptyList())
        repository.state.value = repository.state.value.let { state -> state.copy(books = state.books.map { if (it.id == unrated.id) unrated else it }, configurations = listOf(connected)) }
        launch()
        compose.onNodeWithContentDescription("A Field Guide to Elsewhere, Morgan Vale. Open details").remoteSelect()
        compose.onNodeWithTag("rating-summary").assertDoesNotExist()
        compose.onNodeWithText("No ratings yet", substring = true).assertDoesNotExist()
        compose.onNodeWithText("About this book").assertDoesNotExist()
        compose.onNodeWithTag("description-preview").assertDoesNotExist()
        press { pressDPadRight() }
        compose.onNodeWithTag("detail-author").assertIsFocused()
        press { pressDPadDown() }
        compose.onNodeWithTag("community-reviews").assertIsFocused().assert(hasText("Reviews"))
        press { pressDPadCenter() }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Sam Ellery").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun selectingTheRatingsLoadsCommunityReviewsOnRequest() {
        repository.state.value = repository.state.value.copy(configurations = listOf(connected))
        launch()
        compose.onNodeWithContentDescription(firstBook).remoteSelect()
        compose.onNodeWithText("Sam Ellery").assertDoesNotExist()
        compose.onNodeWithTag("rating-summary").remoteSelect()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Sam Ellery").fetchSemanticsNodes().isNotEmpty() }
        // Reviews load right below the ratings, above the followed reader's card, so they show without scrolling.
        compose.onNode(hasText("Reviews") and isHeading()).assertIsDisplayed()
        compose.onNodeWithTag("book-details-list").performScrollToNode(hasText("Jo Park"))
        compose.onNodeWithText("Review contains spoilers").assertIsDisplayed()
        compose.onNodeWithText("The archive belonged to the narrator all along.").assertDoesNotExist()
    }

    @Test fun compareShelvesMovesWithinColumnsAndBookClubShowsBothScores() {
        launch()
        compose.onNodeWithContentDescription("Compare Shelves").remoteSelect()
        compose.onAllNodesWithText("You").onFirst().assertIsDisplayed()
        val prefs = repository.state.value.preferences
        val social = repository.state.value.social!!
        val mine = LibraryRules.comparison(social.ownBooks, prefs)
        val theirs = LibraryRules.comparison(social.readerBooks.getValue(prefs.readerId!!), prefs)
        fun description(rated: RatedBook) = "${rated.book.title}, ${rated.book.author}. Open details"
        fun focused() = compose.onNode(isFocused()).fetchSemanticsNode()
        fun press(key: Key) { compose.onRoot().performKeyInput { pressKey(key) }; compose.waitForIdle() }
        compose.onAllNodesWithContentDescription(description(mine[0])).onFirst().performSemanticsAction(SemanticsActions.RequestFocus)
        val topRow = focused().boundsInRoot.top
        // The rows form a grid: Down and Up stay in the same column.
        press(Key.DirectionDown)
        assertTrue(focused().config[SemanticsProperties.ContentDescription].contains(description(theirs[0])))
        assertTrue(focused().boundsInRoot.top > topRow)
        press(Key.DirectionRight)
        assertTrue(focused().config[SemanticsProperties.ContentDescription].contains(description(theirs[1])))
        press(Key.DirectionUp)
        assertTrue(focused().config[SemanticsProperties.ContentDescription].contains(description(mine[1])))
        assertEquals(topRow, focused().boundsInRoot.top, 1f)
        compose.onNodeWithContentDescription("Book Club").remoteSelect()
        compose.onNodeWithContentDescription("5 out of 5 stars").assertIsDisplayed()
        compose.onNodeWithContentDescription("4 out of 5 stars").assertIsDisplayed()
        compose.onAllNodesWithText("No written review").assertCountEquals(2)
    }

    @Test fun bookClubDownReachesTheReviewAndUpReturnsToTheCover() {
        repository.state.value = repository.state.value.let { state ->
            state.copy(social = state.social!!.copy(ownBooks = state.social.ownBooks.map { it.copy(review = Review("A fictional written review.")) }))
        }
        launch()
        compose.onNodeWithContentDescription("Book Club").remoteSelect()
        compose.onAllNodesWithText("Read review").onFirst().assertIsDisplayed()
        val cover = compose.onAllNodes(hasContentDescription(". Open details", substring = true)).onFirst()
        cover.performSemanticsAction(SemanticsActions.RequestFocus)
        val selected = compose.onNode(isFocused()).fetchSemanticsNode().config[SemanticsProperties.ContentDescription]
        compose.onRoot().performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNode(hasText("Read review") and isFocused()).assertExists()
        compose.onRoot().performKeyInput { pressKey(Key.DirectionUp) }
        assertEquals(selected, compose.onNode(isFocused()).fetchSemanticsNode().config[SemanticsProperties.ContentDescription])
    }

    @Test fun followedReaderBooksOpenWithTheUsersRatingAndCompletionDate() {
        val ownBook = SampleLibrary.books.first().copy(personalRating = 4.5, finishedDate = "2026-09-01")
        val readerBook = ownBook.copy(personalRating = 1.0, finishedDate = "2026-08-20")
        val initial = repository.state.value
        val social = checkNotNull(initial.social)
        val reader = social.following.first()
        repository.state.value = initial.copy(
            books = listOf(ownBook),
            social = social.copy(
                activities = listOf(Activity(91L, reader, readerBook, "Finished a book", "2026-08-20", 1.0)),
                ownBooks = listOf(RatedBook(ownBook, 2.5, readAt = "2026-08-01")),
                readerBooks = mapOf(reader.id to listOf(RatedBook(readerBook, 1.0, readAt = "2026-08-20"))),
            ),
        )
        launch()
        compose.onNodeWithContentDescription("Compare Shelves").remoteSelect()
        compose.onAllNodesWithContentDescription(firstBook).assertCountEquals(2).onLast().remoteSelect()
        compose.onNodeWithTag("rating-summary").assert(hasContentDescription("Your rating: 4.5 out of 5", substring = true))
        compose.onNodeWithTag("detail-fact-Finished").assert(hasText("Finished: Sep 01, 2026")).assertIsDisplayed()
        compose.onNodeWithText("Back to shelf").remoteSelect()

        compose.onNodeWithContentDescription("Feed").remoteSelect()
        compose.onNodeWithContentDescription("Morgan: Finished a book, The Orchard at Night. Open details").remoteSelect()
        compose.onNodeWithTag("rating-summary").assert(hasContentDescription("Your rating: 4.5 out of 5", substring = true))
        compose.onNodeWithTag("detail-fact-Finished").assert(hasText("Finished: Sep 01, 2026")).assertIsDisplayed()
    }

    @Test fun unreadFollowingBooksDoNotBorrowAnotherReadersPersonalMetadata() {
        val initial = repository.state.value
        val social = checkNotNull(initial.social)
        val readerBook = SampleLibrary.books.first().copy(id = 99L, title = "The Borrowed Orchard", personalRating = 1.5, finishedDate = "2026-08-20")
        repository.state.value = initial.copy(social = social.copy(
            activities = listOf(Activity(92L, social.following.first(), readerBook, "Finished a book", "2026-08-20", 1.5)),
        ))
        launch()
        compose.onNodeWithContentDescription("Feed").remoteSelect()
        compose.onNodeWithContentDescription("Morgan: Finished a book, The Borrowed Orchard. Open details").remoteSelect()
        compose.onNodeWithTag("rating-summary").assert(!hasContentDescription("Your rating", substring = true))
            .assert(hasContentDescription("Community rating: 4.2 out of 5", substring = true))
        compose.onNodeWithTag("detail-fact-Finished").assertDoesNotExist()
    }

    @Test fun backgroundingStopsDisplayAndClearsTheScreenOnFlag() {
        launch()
        startAmbient()
        compose.runOnIdle { assertEquals(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON, compose.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
        val activity = compose.activity
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            assertEquals(0, activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.onNodeWithText("Press a direction, Select, or Back to return").assertDoesNotExist()
        compose.onNodeWithText("Start ambient mode").assertIsDisplayed()
    }

    @Test fun ambientKeepsTheScreenOnWithAnimationsOff() {
        compose.setContent {
            CompositionLocalProvider(LocalAccessibilityPreferences provides AccessibilityPreferences(talkBack = false, animations = false)) { BookwormsApp(repository, artwork, FictionalHardcoverLink) }
        }
        compose.waitUntil { compose.onAllNodesWithContentDescription(firstBook).fetchSemanticsNodes().isNotEmpty() }
        startAmbient()
        compose.runOnIdle { assertEquals(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON, compose.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
        press { pressBack() }
        compose.runOnIdle { assertEquals(0, compose.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }

    @Test fun enablingAScreenReaderEndsDisplayAndRefusesToStartWhileTalkBackIsOn() {
        val accessibility = mutableStateOf(AccessibilityPreferences(talkBack = false, animations = true))
        compose.setContent {
            CompositionLocalProvider(LocalAccessibilityPreferences provides accessibility.value) { BookwormsApp(repository, artwork, FictionalHardcoverLink) }
        }
        compose.waitUntil { compose.onAllNodesWithContentDescription(firstBook).fetchSemanticsNodes().isNotEmpty() }
        startAmbient()
        compose.runOnIdle { accessibility.value = AccessibilityPreferences(talkBack = true, animations = true) }
        compose.onNodeWithText("Press a direction, Select, or Back to return").assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, compose.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
        compose.onNodeWithText("Start ambient mode").remoteSelect()
        compose.onNodeWithText("Ambient mode is unavailable while TalkBack is active.").assertIsDisplayed()
    }

    @Test fun friendsPicksIsReachableFromTheDrawerAndReturnsWithLeftAndBack() {
        launch()
        awaitInitialFocus()
        selectInDrawer("Friends' Picks")
        val first = focusedCover()
        assertTrue("Picks speak their fans", first.contains("Loved by Morgan"))
        press { pressDPadRight() }
        val second = focusedCover()
        assertTrue("Right must advance to another pick", first != second)
        press { pressDPadCenter() }
        compose.onNodeWithText("Back to shelf").assertIsDisplayed().assertIsFocused()
        press { pressBack() }
        compose.onNodeWithContentDescription(second).assertIsFocused()
        press { pressDPadLeft() }
        compose.onNodeWithContentDescription(first).assertIsFocused()
        // One Left from the first pick reaches the drawer, and Back returns to the same pick.
        press { pressDPadLeft() }
        compose.onNode(isFocused()).assert(navigationItem)
        press { pressBack() }
        compose.onNodeWithContentDescription(first).assertIsFocused()
        press { pressBack() }
        compose.onNodeWithContentDescription("My Shelf").assertIsSelected()
    }

    @Test fun backFromAFilteredShelfReturnsFocusToTheBookOnItsView() {
        launch()
        awaitInitialFocus()
        selectInDrawer("Friends' Picks")
        press { pressDPadRight() }
        val second = focusedCover()
        press { pressDPadCenter() }
        press { pressDPadRight() }
        compose.onNodeWithTag("detail-author").assertIsFocused()
        press { pressDPadCenter() }
        // The pick's author has no books on My Shelf; the filtered shelf is prepared off the main thread.
        compose.waitUntil(5_000) { compose.onAllNodesWithText("No books on your shelf match").fetchSemanticsNodes().isNotEmpty() }
        // Back reopens the details on the author button that set the filter.
        press { pressBack() }
        compose.onNodeWithText("Back to shelf").assertIsDisplayed()
        compose.onNodeWithTag("detail-author").assertIsFocused()
        compose.onNodeWithContentDescription("Friends' Picks").assertIsSelected()
        // Friends' Picks composed again under the details; closing them focuses the same pick.
        press { pressBack() }
        awaitFocus(second)
    }

    @Test fun leftFromTheFirstSettingsTabReachesTheDrawer() {
        launch()
        openSettingsSection("Views")
        press { pressDPadLeft() }
        compose.onNode(isFocused()).assert(navigationItem)
        compose.onNodeWithContentDescription("Settings").assertIsSelected()
    }

    @Test fun detailsAuthorFilterReachesItsClearButtonAndBackReopensTheDetails() {
        launch()
        awaitInitialFocus()
        press { pressDPadRight() }
        compose.onNodeWithContentDescription(firstBook).assertIsFocused()
        press { pressDPadCenter() }
        press { pressDPadRight() }
        compose.onNodeWithTag("detail-author").assertIsFocused()
        pressWithoutDrawerFocus({ pressDPadCenter() }) { compose.onAllNodesWithTag("clear-shelf-filter").fetchSemanticsNodes().isNotEmpty() }
        // The filtered shelf focuses the opened book and leaves out other authors.
        awaitFocus(firstBook)
        compose.onNodeWithTag("clear-shelf-filter").assertExists()
        compose.onNodeWithContentDescription("A Field Guide to Elsewhere, Morgan Vale. Open details").assertDoesNotExist()
        press { pressDPadDown() }
        compose.onNodeWithTag("clear-shelf-filter").assertIsFocused().assert(hasContentDescription("Clear filter: Alex Rowan"))
        press { pressDPadUp() }
        compose.onNodeWithContentDescription(firstBook).assertIsFocused()
        press { pressBack() }
        compose.onNodeWithText("Back to shelf").assertIsDisplayed()
        compose.onNodeWithTag("detail-author").assertIsFocused()
        pressWithoutDrawerFocus({ pressBack() }) { compose.onAllNodesWithText("Back to shelf").fetchSemanticsNodes().isEmpty() }
        awaitFocus(firstBook)
        compose.onNodeWithContentDescription("A Field Guide to Elsewhere, Morgan Vale. Open details").assertExists()
        compose.onNodeWithTag("clear-shelf-filter").assertDoesNotExist()
    }

    @Test fun openDetailsKeepRemoteMovesOnThePageAndHideTheViewBeneath() {
        launch()
        awaitInitialFocus()
        press { pressDPadRight() }
        press { pressDPadCenter() }
        compose.onNodeWithText("Back to shelf").assertIsFocused()
        val onPage = isFocused() and hasAnyAncestor(hasTestTag("book-details"))
        // Left from Back, and Down or Right past the last item, would reach the drawer or a cover beneath without containment.
        pressWithoutDrawerFocus({ pressDPadLeft() }) { true }
        compose.onNodeWithText("Back to shelf").assertIsFocused()
        repeat(12) {
            press { pressDPadDown() }
            compose.onNode(onPage).assertExists()
        }
        pressWithoutDrawerFocus({ pressDPadRight() }) { true }
        compose.onNode(onPage).assertExists()
        // TalkBack reads the accessibility tree, where the covers under the page are not visible.
        assertFalse(device.hasObject(By.desc(firstBook)))
        press { pressBack() }
        compose.onNodeWithContentDescription(firstBook).assertIsFocused()
    }

    @Test fun closingDetailsOnAFilteredShelfReturnsToTheCoverThatOpenedThem() {
        launch()
        awaitInitialFocus()
        press { pressDPadRight() }
        press { pressDPadCenter() }
        press { pressDPadRight() }
        press { pressDPadDown() }
        compose.onNodeWithTag("detail-genre-Fantasy").assertIsFocused()
        pressWithoutDrawerFocus({ pressDPadCenter() }) { compose.onAllNodesWithTag("clear-shelf-filter").fetchSemanticsNodes().isNotEmpty() }
        // The filtered shelf enters at the opened book, its first cover. The third cover is neither that
        // entry nor where focus would enter the row by default, so only the opening cover can explain a return there.
        awaitFocus(firstBook)
        press { pressDPadRight() }
        press { pressDPadRight() }
        val opened = focusedCover()
        assertNotEquals(firstBook, opened)
        press { pressDPadCenter() }
        compose.onNodeWithText("Back to shelf").assertIsFocused()
        press { pressBack() }
        compose.onNodeWithContentDescription(opened).assertIsFocused()
    }

    @Test fun detailsGenreFilterClearsFromTheShelf() {
        launch()
        awaitInitialFocus()
        press { pressDPadRight() }
        press { pressDPadCenter() }
        press { pressDPadRight() }
        // Down from the author enters the metadata row at its first genre.
        press { pressDPadDown() }
        compose.onNodeWithTag("detail-genre-Fantasy").assertIsFocused()
        press { pressDPadCenter() }
        awaitFocus(firstBook)
        compose.onNodeWithTag("clear-shelf-filter").assertExists()
        compose.onNodeWithContentDescription(currentRead).assertDoesNotExist()
        press { pressDPadDown() }
        compose.onNodeWithTag("clear-shelf-filter").assertIsFocused().assert(hasContentDescription("Clear filter: Fantasy"))
        press { pressDPadCenter() }
        awaitFocus(firstBook)
        compose.onNodeWithContentDescription(currentRead).assertExists()
        compose.onNodeWithTag("clear-shelf-filter").assertDoesNotExist()
    }

    @Test fun backFromAGenreFilteredShelfFocusesTheGenreThatSetIt() {
        launch()
        awaitInitialFocus()
        press { pressDPadRight() }
        press { pressDPadCenter() }
        press { pressDPadRight() }
        press { pressDPadDown() }
        compose.onNodeWithTag("detail-genre-Fantasy").assertIsFocused()
        pressWithoutDrawerFocus({ pressDPadCenter() }) { compose.onAllNodesWithTag("clear-shelf-filter").fetchSemanticsNodes().isNotEmpty() }
        awaitFocus(firstBook)
        pressWithoutDrawerFocus({ pressBack() }) { compose.onAllNodesWithTag("book-details").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("detail-genre-Fantasy").assertIsFocused()
        // Closing the details enters the unfiltered shelf at the book.
        pressWithoutDrawerFocus({ pressBack() }) { compose.onAllNodesWithTag("book-details").fetchSemanticsNodes().isEmpty() }
        awaitFocus(firstBook)
        compose.onNodeWithTag("clear-shelf-filter").assertDoesNotExist()
    }

    @Test fun emptyFilteredShelfOffersAllBooksAndBackReopensDetailsOverTheirView() {
        repository.state.value = repository.state.value.let { it.copy(preferences = it.preferences.copy(collection = gay.ian.bookworms.domain.Collection.OWNED)) }
        launch()
        compose.onNodeWithContentDescription("Compare Shelves").remoteSelect()
        // Morgan Vale's book is on the followed reader's row but not on the Owned shelf.
        compose.onAllNodesWithContentDescription("A Field Guide to Elsewhere, Morgan Vale. Open details").onLast().remoteSelect()
        press { pressDPadRight() }
        compose.onNodeWithTag("detail-author").assertIsFocused()
        press { pressDPadCenter() }
        // The filtered shelf is prepared off the main thread before it shows.
        compose.waitUntil(5_000) { compose.onAllNodesWithText("No books on your shelf match").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("No books on your shelf match").assertIsDisplayed()
        // Focus enters at Show all books; the hint above it takes no focus, as on tvOS.
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("Show all books") and isFocused()).fetchSemanticsNodes().isNotEmpty() }
        press { pressBack() }
        compose.onNodeWithText("Back to shelf").assertIsDisplayed()
        compose.onNodeWithTag("detail-author").assertIsFocused()
        compose.onNodeWithContentDescription("Compare Shelves").assertIsSelected()
        press { pressBack() }
        compose.onNodeWithText("Back to shelf").assertDoesNotExist()
        compose.onNodeWithContentDescription("Compare Shelves").assertIsSelected()
        press { pressBack() }
        compose.onNodeWithContentDescription("My Shelf").assertIsSelected()
        compose.onNodeWithText("No books on your shelf match").assertDoesNotExist()
    }

    @Test fun seriesPopupStartsOnThisBookOpensOnlyOwnedBooksAndReturnsFocus() {
        launch()
        awaitInitialFocus()
        press { pressDPadRight() }
        press { pressDPadCenter() }
        press { pressDPadRight() }
        press { pressDPadRight() }
        compose.onNodeWithTag("detail-series").assertIsFocused().assert(hasText("The Island Cycle 1 of 3"))
        press { pressDPadCenter() }
        compose.onNodeWithText("1 of 3 read").assertIsDisplayed()
        compose.onNodeWithTag("series-book-1").assertIsFocused()
        press { pressDPadRight() }
        compose.onNodeWithTag("series-book-8").assertIsFocused()
        press { pressDPadRight() }
        compose.onNodeWithTag("series-book-9").assertIsFocused().assert(hasContentDescription("#3, The Last Harvest, not yet released, not in your library"))
        val release = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("#3 · Out in ${java.time.Year.now().value + 1}").assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(release) }
        assertTrue("The release line fits its column", release.isNotEmpty() && release.none { it.hasVisualOverflow })
        // The stand-in cover letters the title too; the line under it is the one outside the cover.
        compose.onNode(hasText("The Last Harvest") and !hasTestTag("series-book-9") and !hasAnyAncestor(hasTestTag("series-book-9"))).assertIsDisplayed()
        // A book outside the library has no details to open.
        press { pressDPadCenter() }
        compose.onNodeWithTag("series-book-9").assertIsFocused()
        press { pressBack() }
        compose.onNodeWithTag("series-book-9").assertDoesNotExist()
        compose.onNodeWithTag("detail-series").assertIsFocused()
        press { pressDPadCenter() }
        compose.onNodeWithTag("series-book-1").assertIsFocused()
        press { pressDPadRight() }
        press { pressDPadCenter() }
        compose.onNodeWithTag("series-book-8").assertDoesNotExist()
        compose.onNode(hasText("Winter in the Orchard") and isHeading()).assertIsDisplayed()
        compose.onNodeWithText("Back to shelf").assertIsFocused()
        compose.onNodeWithTag("detail-fact-Length").assert(hasText("Length: 12 hr, 22 min"))
        press { pressBack() }
        compose.onNodeWithContentDescription(firstBook).assertIsFocused()
    }

    @Test fun aBookInSeveralSeriesListsThemAndBackReturnsThroughTheList() {
        val lantern = SeriesInfo(2, "Tales of the Lantern Coast", listOf(SeriesInfo.SeriesBook(301, "The Harbor Lamps", 1.0), SeriesInfo.SeriesBook(1, "The Orchard at Night", 2.0)))
        val first = SampleLibrary.books.first().let { book ->
            book.copy(seriesMemberships = book.seriesMemberships + SeriesMembership(2, lantern.name, 2.0, size = 4) + SeriesMembership(3, "A Fictional Omnibus", size = 5))
        }
        repository.state.value = repository.state.value.let { state ->
            state.copy(books = listOf(first) + state.books.drop(1), series = state.series + (lantern.id to lantern))
        }
        launch()
        awaitInitialFocus()
        press { pressDPadRight() }
        press { pressDPadCenter() }
        press { pressDPadRight() }
        press { pressDPadRight() }
        // The label names the shortest series and opens the list of all three.
        compose.onNodeWithTag("detail-series").assertIsFocused().assert(hasText("The Island Cycle 1 of 3"))
        press { pressDPadCenter() }
        compose.onNodeWithTag("series-row-1").assertIsFocused()
        compose.onNodeWithText("2 of 4").assertIsDisplayed()
        press { pressDPadDown() }
        compose.onNodeWithTag("series-row-2").assertIsFocused()
        // The omnibus wasn't fetched and gives this book no place, so it lists nothing and its row is text that focus skips.
        press { pressDPadDown() }
        compose.onNodeWithTag("series-row-2").assertIsFocused()
        compose.onNodeWithTag("series-row-3").assertIsDisplayed()
        press { pressDPadCenter() }
        compose.onNode(hasText("Tales of the Lantern Coast") and isHeading()).assertIsDisplayed()
        compose.onNodeWithTag("series-book-1").assertIsFocused()
        press { pressBack() }
        compose.onNodeWithTag("series-book-1").assertDoesNotExist()
        compose.onNodeWithTag("series-row-2").assertIsFocused()
        press { pressBack() }
        compose.onNodeWithTag("series-row-2").assertDoesNotExist()
        compose.onNodeWithTag("detail-series").assertIsFocused()
    }

    @Test fun aSeriesThatGivesThisBookNoPlaceStartsOnItsFirstBook() {
        val guides = SeriesInfo(4, "The Elsewhere Guides", listOf(SeriesInfo.SeriesBook(401, "A Guide to the Harbor", 1.0), SeriesInfo.SeriesBook(402, "A Guide to the Hills", 2.0)))
        val first = SampleLibrary.books.first().let { book -> book.copy(seriesMemberships = book.seriesMemberships + SeriesMembership(4, guides.name, size = 5)) }
        repository.state.value = repository.state.value.let { state ->
            state.copy(books = listOf(first) + state.books.drop(1), series = state.series + (guides.id to guides))
        }
        launch()
        awaitInitialFocus()
        press { pressDPadRight() }
        press { pressDPadCenter() }
        press { pressDPadRight() }
        press { pressDPadRight() }
        compose.onNodeWithTag("detail-series").assertIsFocused()
        press { pressDPadCenter() }
        compose.onNodeWithTag("series-row-1").assertIsFocused()
        press { pressDPadDown() }
        compose.onNodeWithTag("series-row-4").assertIsFocused()
        press { pressDPadCenter() }
        compose.onNode(hasText("The Elsewhere Guides") and isHeading()).assertIsDisplayed()
        compose.onNodeWithTag("series-book-401").assertIsFocused()
        press { pressDPadRight() }
        compose.onNodeWithTag("series-book-402").assertIsFocused()
    }

    @Test fun aSeriesWithNothingToListIsTextThatFocusSkips() {
        // Without a fetched list, a series lists the reader's own books in it; here that's this book alone.
        repository.state.value = repository.state.value.let { state ->
            state.copy(series = emptyMap(), books = state.books.take(1) + state.books.drop(1).map { it.copy(seriesMemberships = emptyList()) })
        }
        launch()
        compose.onNodeWithContentDescription(firstBook).remoteSelect()
        compose.onNodeWithTag("detail-series").assertDoesNotExist()
        compose.onNodeWithTag("detail-series-label").assert(hasText("The Island Cycle 1 of 3", substring = true))
        press { pressDPadRight() }
        press { pressDPadRight() }
        compose.onNodeWithTag("detail-author").assertIsFocused()
    }

    @Test fun shelfProgressBarChoicesAreReachableFromReverseOrder() {
        launch()
        openSettingsSection("Shelf")
        reachFocusWithDpad(hasText("Reverse order"))
        press { pressDPadDown() }
        val chips = listOf("Don't show", "Horizontal", "Vertical")
        val focused = chips.single { runCatching { compose.onNode(hasText(it) and isFocused()).assertExists() }.isSuccess }
        // The chips share one row; move along it to Horizontal.
        if (focused != "Horizontal") press { if (focused == "Vertical") pressDPadLeft() else pressDPadRight() }
        compose.onNode(hasText("Horizontal") and isFocused()).assertExists()
        press { pressDPadCenter() }
        compose.waitUntil(5_000) { repository.state.value.preferences.progressStyle == ProgressStyle.HORIZONTAL }
    }

    @Test fun choosingAllBooksKeepsFocusWhenTheEmptyOwnedChipDisappears() {
        repository.state.value = repository.state.value.let { state ->
            state.copy(books = state.books.map { it.copy(isOwned = false) }, preferences = state.preferences.copy(collection = gay.ian.bookworms.domain.Collection.OWNED))
        }
        // Nothing is owned, so My Shelf opens empty rather than on a cover.
        launch(ready = hasText("Make room for your books"))
        openSettingsSection("Shelf")
        val chips = listOf("Read books", "Owned books", "All books")
        reachFocusWithDpad(chips.map { hasText(it) }.reduce { any, next -> any or next } and isFocused())
        val focused = chips.single { runCatching { compose.onNode(hasText(it) and isFocused()).assertExists() }.isSuccess }
        repeat(chips.lastIndex - chips.indexOf(focused)) { press { pressDPadRight() } }
        compose.onNode(hasText("All books") and isFocused()).assertExists()
        press { pressDPadCenter() }
        compose.waitUntil(5_000) { repository.state.value.preferences.collection == gay.ian.bookworms.domain.Collection.ALL }
        compose.waitForIdle()
        // Owned can only be empty now, so it leaves the row; the chosen chip keeps focus.
        compose.onNodeWithText("Owned books").assertDoesNotExist()
        compose.onNode(hasText("All books") and isFocused()).assertExists()
    }

    @Test fun sourcesDisconnectHardcoverActsAtOnceAndKeepsFocusOnTheAccountButton() {
        repository.state.value = repository.state.value.copy(configurations = listOf(connected))
        launch()
        openSettingsSection("Sources")
        reachFocusWithDpad(hasText("Disconnect Hardcover"))
        press { pressDPadCenter() }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Connect Hardcover").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(listOf(Source.HARDCOVER), repository.disconnects)
        compose.onNode(hasText("Connect Hardcover") and isFocused()).assertExists()
    }

    @Test fun firstLaunchWithoutSourcesOffersWelcomePopupAndSupportsChoiceNavigation() {
        repository.state.value = repository.state.value.let { it.copy(books = emptyList(), offersExample = true, preferences = it.preferences.copy(welcomeCompleted = false)) }
        compose.setContent { BookwormsApp(repository, artwork, FictionalHardcoverLink) }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("library-welcome").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("welcome-connect-hardcover").assertIsFocused()
        press { pressDPadLeft() }
        compose.onNodeWithTag("welcome-connect-hardcover").assertIsFocused()
        press { pressDPadRight() }
        compose.onNodeWithTag("welcome-connect-hardcover").assertIsFocused()
        press { pressDPadUp() }
        compose.onNodeWithTag("welcome-connect-hardcover").assertIsFocused()
        press { pressDPadDown() }
        compose.onNodeWithTag("welcome-example-profile").assertIsFocused()
        press { pressDPadDown() }
        compose.onNodeWithTag("welcome-example-profile").assertIsFocused()
        press { pressDPadLeft() }
        compose.onNodeWithTag("welcome-example-profile").assertIsFocused()
        press { pressDPadRight() }
        compose.onNodeWithTag("welcome-example-profile").assertIsFocused()
        press { pressDPadUp() }
        compose.onNodeWithTag("welcome-connect-hardcover").assertIsFocused()
        press { pressDPadCenter() }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Sign in to Hardcover").fetchSemanticsNodes().isNotEmpty() }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("BOOK-WORM").fetchSemanticsNodes().isNotEmpty() }
        press { pressBack() }
        compose.onNodeWithTag("welcome-connect-hardcover").assertExists()
        press { pressBack() }
        compose.onNodeWithTag("library-welcome").assertDoesNotExist()
        assertFalse(repository.state.value.preferences.welcomeCompleted)
        // Back from the choices lands on the empty shelf's View example profile, never the drawer.
        awaitEmptyShelf()
    }

    @Test fun welcomeViewExampleProfilePreparesTheExampleShelfAndCompletesWelcome() {
        repository.state.value = repository.state.value.let { it.copy(books = emptyList(), offersExample = true, preferences = it.preferences.copy(welcomeCompleted = false)) }
        compose.setContent { BookwormsApp(repository, artwork, FictionalHardcoverLink) }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("library-welcome").fetchSemanticsNodes().isNotEmpty() }
        press { pressDPadDown() }
        compose.onNodeWithTag("welcome-example-profile").assertIsFocused()
        press { pressDPadCenter() }
        compose.waitUntil(5_000) { repository.state.value.preferences.welcomeCompleted }
        compose.onNodeWithTag("library-welcome").assertDoesNotExist()
        compose.waitUntil(5_000) { compose.onAllNodes(hasContentDescription(currentRead) and isFocused()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("example-label").assertIsDisplayed()
    }

    @Test fun welcomeConnectionOpensTheShelfOnceItsCoversAreReadyWithoutWaitingForTheSocialSync() {
        repository.state.value = repository.state.value.let { it.copy(books = emptyList(), offersExample = true, preferences = it.preferences.copy(welcomeCompleted = false)) }
        compose.setContent { BookwormsApp(repository, artwork, approving) }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("library-welcome").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("welcome-connect-hardcover").assertIsFocused()
        press { pressDPadCenter() }
        // Hardcover approves at once, and the connection returns while the covers prepare.
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("welcome-preparing-library").fetchSemanticsNodes().isNotEmpty() }
        assertFalse(repository.state.value.preferences.welcomeCompleted)
        repository.state.value = repository.state.value.copy(isPreparingArtwork = false)
        compose.waitUntil(5_000) { repository.state.value.preferences.welcomeCompleted }
        compose.onNodeWithTag("library-welcome").assertDoesNotExist()
        assertTrue("The social sync is still under way", repository.state.value.isRefreshing)
        compose.waitUntil(5_000) { compose.onAllNodes(hasContentDescription(currentRead) and isFocused()).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun anExampleProfileThatCantBeOpenedReturnsToTheWelcomeChoices() {
        repository.exampleOpens = false
        repository.state.value = repository.state.value.let { it.copy(books = emptyList(), offersExample = true, preferences = it.preferences.copy(welcomeCompleted = false)) }
        compose.setContent { BookwormsApp(repository, artwork, FictionalHardcoverLink) }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("library-welcome").fetchSemanticsNodes().isNotEmpty() }
        press { pressDPadDown() }
        press { pressDPadCenter() }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("The example profile couldn't be opened.").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("welcome-connect-hardcover").assertIsFocused()
        assertFalse(repository.state.value.preferences.welcomeCompleted)
        // Back leaves the welcome for the empty shelf, which offers the example again without the
        // welcome's failure; its own press says so.
        press { pressBack() }
        awaitEmptyShelf()
        compose.onNodeWithTag("welcome-example-profile").assertDoesNotExist()
        compose.onNodeWithText("The example profile couldn't be opened.").assertDoesNotExist()
        press { pressDPadCenter() }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("The example profile couldn't be opened.").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("view-example-profile").assertIsFocused()
    }

    @Test fun viewExampleProfileOnTheEmptyShelfWaitsForTheExampleThenEntersItsShelf() {
        val read = CompletableDeferred<Unit>()
        repository.exampleRead = read
        repository.state.value = repository.state.value.copy(books = emptyList(), offersExample = true)
        compose.setContent { BookwormsApp(repository, artwork, FictionalHardcoverLink) }
        awaitEmptyShelf()
        press { pressDPadCenter() }
        // While the example loads, the button keeps focus and takes no second press.
        compose.onNodeWithTag("view-example-profile").assertIsFocused().assertIsNotEnabled()
        read.complete(Unit)
        // The example's shelf replaces the button, and the press enters it at the first cover.
        awaitInitialFocus()
        compose.onNodeWithTag("example-label").assertIsDisplayed()
    }

    @Test fun viewExampleProfileLeavesFocusWhereTheReaderMovedDuringTheRead() {
        val read = CompletableDeferred<Unit>()
        repository.exampleRead = read
        repository.state.value = repository.state.value.copy(books = emptyList(), offersExample = true)
        compose.setContent { BookwormsApp(repository, artwork, FictionalHardcoverLink) }
        awaitEmptyShelf()
        press { pressDPadCenter() }
        press { pressDPadLeft() }
        compose.waitUntil(5_000) { compose.onAllNodes(isFocused() and navigationItem).fetchSemanticsNodes().isNotEmpty() }
        read.complete(Unit)
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("example-label").fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(isFocused() and navigationItem).assertExists()
    }

    @Test fun connectingFromSettingsDuringTheExampleKeepsFocusInSettings() {
        repository.state.value = repository.state.value.copy(example = true, social = null)
        compose.setContent { BookwormsApp(repository, artwork, approving) }
        awaitInitialFocus()
        openSettingsSection("Sources")
        reachFocusWithDpad(hasText("Connect Hardcover"))
        press { pressDPadCenter() }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("example-label").fetchSemanticsNodes().isEmpty() }
        // Sources keeps focus on the account button, which now disconnects, as after Disconnect.
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("Disconnect Hardcover") and isFocused()).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun connectingFromTheExampleEntersTheAccountsShelf() {
        repository.state.value = repository.state.value.copy(example = true, social = null)
        compose.setContent { BookwormsApp(repository, artwork, approving) }
        awaitInitialFocus()
        press { pressDPadDown() }
        compose.onNodeWithTag("example-connect-hardcover").assertIsFocused()
        press { pressDPadCenter() }
        // The connection ends the example and its Connect Hardcover; closing the sign-in enters the account's shelf.
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("example-label").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithTag("example-connect-hardcover").assertDoesNotExist()
        awaitInitialFocus()
    }

    @Test fun theExampleProfileShowsItsViewsAndLabelLocksViewChoicesAndConnectsFromMyShelf() {
        repository.state.value = repository.state.value.copy(example = true, social = null)
        launch()
        // My Shelf enters at the covers, and Left from the first one reaches the drawer.
        awaitInitialFocus()
        press { pressDPadLeft() }
        compose.waitUntil(5_000) { compose.onAllNodes(isFocused() and navigationItem).fetchSemanticsNodes().isNotEmpty() }
        press { pressDPadRight() }
        awaitInitialFocus()
        compose.onNodeWithTag("example-label").assertIsDisplayed()
        // Every view without social data, whatever the reader chose.
        listOf("My Shelf", "Year in Review", "Ambient", "Settings").forEach { compose.onNodeWithContentDescription(it).assertExists() }
        listOf("Feed", "Compare Shelves", "Book Club", "Friends' Picks").forEach { compose.onNodeWithContentDescription(it).assertDoesNotExist() }
        press { pressDPadDown() }
        compose.onNodeWithTag("example-connect-hardcover").assertIsFocused()
        press { pressDPadCenter() }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Sign in to Hardcover").fetchSemanticsNodes().isNotEmpty() }
        press { pressBack() }
        compose.onNodeWithText("Sign in to Hardcover").assertDoesNotExist()
        compose.onNodeWithTag("example-connect-hardcover").assertIsFocused()
        // The drawer stays reachable from the button, as from the covers.
        press { pressDPadLeft() }
        compose.waitUntil(5_000) { compose.onAllNodes(isFocused() and navigationItem).fetchSemanticsNodes().isNotEmpty() }
        press { pressDPadRight() }
        openSettingsSection("Views")
        compose.onNode(hasText("Feed") and hasClickAction()).assertIsNotEnabled()
        compose.onNode(hasText("My Shelf") and hasClickAction()).assertIsNotEnabled()
    }

    @Test fun rejectedHardcoverLoginOffersReconnectAndDisconnectAndDisablesSync() {
        repository.state.value = repository.state.value.copy(
            configurations = listOf(SourceConfiguration(Source.HARDCOVER, "7", username = "fictional-reader", requiresVerification = true)))
        compose.setContent { BookwormsApp(repository, artwork, FictionalHardcoverLink) }
        // A rejected login still opens on the first book, with the drawer closed.
        awaitInitialFocus()
        compose.onNodeWithTag("drawer-header").assertDoesNotExist()
        openSettingsSection("Sources")
        compose.onNodeWithText("Sync now").assertIsNotEnabled()
        reachFocusWithDpad(hasText("Reconnect Hardcover"))
        // The buttons share a row when they fit and wrap otherwise; move the way the panel lays them out.
        val wrapped = compose.onNodeWithText("Disconnect Hardcover").fetchSemanticsNode().boundsInRoot.top >=
            compose.onNodeWithText("Reconnect Hardcover").fetchSemanticsNode().boundsInRoot.bottom
        press { if (wrapped) pressDPadDown() else pressDPadRight() }
        compose.onNode(hasText("Disconnect Hardcover") and isFocused()).assertExists()
        press { if (wrapped) pressDPadUp() else pressDPadLeft() }
        compose.onNode(hasText("Reconnect Hardcover") and isFocused()).assertExists()
        press { pressDPadCenter() }
        // The sign-in card asks for the same account; it has no Cancel button, and Back closes it.
        compose.onNodeWithText("Sign in to Hardcover").assertIsDisplayed()
        compose.onNodeWithText("Sign in again with the same Hardcover account to resume syncing.").assertIsDisplayed()
        compose.onNodeWithTag("hardcover-instructions").assertIsFocused()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("BOOK-WORM").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("QR code that opens hardcover.app/link").assertIsDisplayed()
        compose.onNodeWithText("Cancel").assertDoesNotExist()
        reachFocusWithDpad(hasText("New code"))
        press { pressBack() }
        compose.onNodeWithText("Sign in to Hardcover").assertDoesNotExist()
        compose.onNode(hasText("Reconnect Hardcover") and isFocused()).assertExists()
    }

    @Test fun aRejectedLoginMarksTheDrawerOnlyWhileItIsClosed() {
        launch()
        awaitInitialFocus()
        // Opening the drawer first: a login rejected meanwhile leaves the open drawer unchanged.
        press { pressDPadLeft() }
        compose.onNode(isFocused()).assert(navigationItem)
        compose.onNodeWithTag("drawer-header").assertDoesNotExist()
        compose.runOnIdle {
            repository.state.value = repository.state.value.copy(configurations = listOf(SourceConfiguration(Source.HARDCOVER, "7", username = "robin",
                requiresVerification = true, profile = Reader(7, "robin", "Robin Ash"))))
        }
        compose.waitForIdle()
        compose.onNodeWithTag("drawer-header").assertDoesNotExist()
        compose.onNode(hasStateDescription("Hardcover needs reconnecting")).assertDoesNotExist()
        press { pressBack() }
        compose.onNodeWithContentDescription(currentRead).assertIsFocused()
        // Closed, the drawer takes the mark; the header takes no focus, and the Settings item says why.
        focusInDrawer("Settings")
        compose.onNodeWithTag("drawer-header").assert(hasContentDescription("Robin Ash")).assert(hasStateDescription("Needs reconnecting")).assert(isNotFocusable())
        compose.onNode(hasStateDescription("Hardcover needs reconnecting")).assertIsFocused()
        press { pressDPadUp() }
        compose.onNode(hasStateDescription("Hardcover needs reconnecting")).assertExists()
        compose.onNode(isFocused()).assert(navigationItem)
    }

    private fun focusedTab(label: String) = (hasText(label) or hasAnyDescendant(hasText(label))) and isFocused()

    private val device get() = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    private val destinations = listOf("My Shelf", "Year in Review", "Feed", "Compare Shelves", "Book Club", "Friends' Picks", "Ambient", "Settings")
    private val navigationItem = SemanticsMatcher("a navigation drawer destination") { node ->
        node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { it in destinations }
    }

    /**
     * Presses one remote key. Window-change event waits can return false even when Back dismisses a
     * Compose dialog, so each key is verified by its resulting focus or screen state.
     */
    private fun press(action: UiDevice.() -> Boolean) {
        device.action()
        compose.waitForIdle()
    }

    /**
     * Presses one remote key, then steps frames until `done` and ten frames beyond, failing if a
     * drawer item has focus on any of them. Focus that falls to the drawer opens it, even briefly.
     */
    private fun pressWithoutDrawerFocus(action: UiDevice.() -> Boolean, done: () -> Boolean) {
        compose.mainClock.autoAdvance = false
        try {
            device.action()
            val deadline = android.os.SystemClock.uptimeMillis() + 5_000
            var after = 0
            while (after < 10) {
                assertTrue("The transition did not finish", android.os.SystemClock.uptimeMillis() < deadline)
                compose.mainClock.advanceTimeByFrame()
                assertTrue("A drawer item took focus during the transition", compose.onAllNodes(isFocused() and navigationItem).fetchSemanticsNodes().isEmpty())
                if (after > 0 || done()) after++
            }
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    /** Moves Left into the drawer, which opens near the focused item, then along it to `destination`, and selects it. */
    private fun selectInDrawer(destination: String) {
        focusInDrawer(destination)
        press { pressDPadCenter() }
        compose.onNodeWithContentDescription(destination).assertIsSelected()
    }

    /** Moves Left into the drawer, which opens near the focused item, then along it to `destination`. */
    private fun focusInDrawer(destination: String) {
        press { pressDPadLeft() }
        compose.onNode(isFocused()).assert(navigationItem)
        repeat(destinations.size) {
            val focused = compose.onNode(isFocused()).fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().first { it in destinations }
            val steps = destinations.indexOf(destination) - destinations.indexOf(focused)
            if (steps != 0) press { if (steps > 0) pressDPadDown() else pressDPadUp() }
        }
        compose.onNode(isFocused() and hasContentDescription(destination)).assertExists()
    }

    private fun focusedCover(): String {
        val descriptions = compose.onNode(isFocused()).fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
        return checkNotNull(descriptions.singleOrNull { it.endsWith(". Open details") }) { "D-pad movement did not focus a book: $descriptions" }
    }

    /** Waits for a cover to take focus after a shelf filter change, which prepares the shelf off the main thread first. */
    private fun awaitFocus(description: String) = compose.waitUntil(5_000) {
        runCatching { compose.onNodeWithContentDescription(description).assertIsFocused() }.isSuccess
    }

    /** A fictional device-link service that approves its first poll at once. */
    private val approving = object : HardcoverLinkGateway {
        override suspend fun requestCode() = LinkCode("fictional-device-code", "BOOK-WORM", 0)
        override suspend fun poll(deviceCode: String) = LinkPoll.Approved(HardcoverLogin("fictional-access", "fictional-refresh"))
    }

    /** Waits for focus to enter the empty shelf at View example profile; its hint text takes no focus, as on tvOS. */
    private fun awaitEmptyShelf() {
        compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("view-example-profile") and isFocused()).fetchSemanticsNodes().isNotEmpty() }
        press { pressDPadUp() }
        compose.onNodeWithTag("view-example-profile").assertIsFocused()
    }

    /** Android grants window focus separately from the first Compose content frame. */
    private fun awaitInitialFocus() = compose.waitUntil(timeoutMillis = 5_000) {
        runCatching { compose.onNodeWithContentDescription(currentRead).assertIsFocused() }.isSuccess
    }

    /** Opens Settings, which starts on Views, and moves along the section tabs with the D-pad; focusing a tab selects it. */
    private fun openSettingsSection(section: String) {
        compose.onNodeWithContentDescription("Settings").remoteSelect()
        compose.onNode(focusedTab("Views")).assertExists()
        val order = listOf("Views", "Shelf", "Sources", "General")
        val steps = order.indexOf(section)
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        repeat(kotlin.math.abs(steps)) {
            if (steps > 0) device.pressDPadRight() else device.pressDPadLeft()
            compose.waitForIdle()
        }
        compose.onNode(focusedTab(section)).assertExists()
    }

    private fun startAmbient() {
        compose.onNodeWithContentDescription("Ambient").remoteSelect()
        compose.onNodeWithText("Start ambient mode").remoteSelect()
    }

    private fun reachFocusWithDpad(matcher: SemanticsMatcher, leftFrom: SemanticsMatcher? = null): SemanticsNodeInteraction {
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        repeat(30) {
            val node = compose.onNode(matcher)
            if (runCatching { node.assertIsFocused() }.isSuccess) return node
            if (leftFrom != null && runCatching { compose.onNode(leftFrom).assertIsFocused() }.isSuccess) {
                device.pressDPadLeft()
            } else {
                device.pressDPadDown()
            }
            compose.waitForIdle()
        }
        val roots = compose.onAllNodes(isRoot())
        val tree = roots.fetchSemanticsNodes().indices.joinToString("\n") { roots[it].printToString(maxDepth = 10) }
        error("D-pad navigation did not focus ${matcher.description}. Semantics trees:\n$tree")
    }

    private fun SemanticsNodeInteraction.remoteSelect(): SemanticsNodeInteraction {
        performSemanticsAction(SemanticsActions.RequestFocus)
        UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).pressDPadCenter()
        compose.waitForIdle()
        return this
    }

    companion object {
        /** A working Hardcover login, for the views that need one, such as community reviews. */
        private val connected = SourceConfiguration(Source.HARDCOVER, "7", username = "fictional-reader")
        private const val firstBook = "The Orchard at Night, Alex Rowan. Open details"
        /** Sample book 3, finished in 2026 and reread in 2025. */
        private const val lightkeeper = "The Last Lightkeeper, Sam River. Open details"
        /** Sample book 8, the current read that All books pins first. */
        private const val currentRead = "Winter in the Orchard, Alex Rowan. Open details"
    }
}

private class FixtureRepository : LibraryRepository {
    private val reader = Reader(42L, "morgan", "Morgan")
    /** Fictional books only the followed reader read, so Friends' Picks has covers beside the unfinished current read. */
    private val picks = listOf(
        RatedBook(Book(201, "The Lantern Archive", "Rae Linden", isRead = true), 4.5),
        RatedBook(Book(202, "Salt and Lanterns", "Imogen Hale", isRead = true), 4.0),
    )
    override val state = MutableStateFlow(LibraryState(
        books = SampleLibrary.books,
        series = mapOf(SampleLibrary.series.id to SampleLibrary.series),
        isLoading = false,
        // Past the first-launch sign-in card, which its own test opens.
        preferences = Preferences(readerId = reader.id, welcomeCompleted = true),
        social = SocialSnapshot(
            ownerId = "7", following = listOf(reader),
            activities = listOf(Activity(91L, reader, SampleLibrary.books.first(), "Finished a book", "2026-09-17", 4.0, 3, Review("The ending is a surprise.", spoiler = true))),
            ownBooks = SampleLibrary.books.mapIndexed { index, book -> RatedBook(book, 5.0 - index * .1, readAt = book.finishedDate) },
            // Another reader's copies never carry the owner's current-read status.
            readerBooks = mapOf(reader.id to SampleLibrary.books.map { RatedBook(it.copy(isReading = false, progress = null, startedDate = null), 4.0, readAt = it.finishedDate) } + picks),
            ownBooksSyncedAt = 1,
        ),
    ))
    var refreshes = 0
    val disconnects = mutableListOf<Source>()
    override suspend fun initialize() = Unit
    override suspend fun refresh(manual: Boolean, socialOnly: Boolean) { refreshes++ }
    override suspend fun updatePreferences(preferences: Preferences) { state.value = state.value.copy(preferences = preferences.validated()) }
    /**
     * Connects a fictional account with the sample library, which ends the example as the app's
     * repository does, and returns as it does once the account is saved, with the account's social
     * sync and covers under way.
     */
    override suspend fun connectHardcover(login: HardcoverLogin) {
        state.value = state.value.copy(books = SampleLibrary.books, example = false, configurations = listOf(SourceConfiguration(Source.HARDCOVER, "7", username = "fictional-reader")),
            isRefreshing = true, isPreparingArtwork = true)
    }
    override suspend fun connectCwa(server: String, username: String, password: String) = Unit
    override suspend fun setSourceEnabled(source: Source, enabled: Boolean) = Unit
    override suspend fun disconnect(source: Source) {
        disconnects += source
        state.value = state.value.copy(configurations = state.value.configurations.filter { it.source != source })
    }
    override suspend fun communityReviews(book: Book) = SampleLibrary.reviews
    /** Whether [showExample] opens a fictional example: the fixture's own books, labeled as the example. */
    var exampleOpens = true
    /** Holds [showExample]'s read until it completes, when set. */
    var exampleRead: CompletableDeferred<Unit>? = null
    override suspend fun showExample(): Boolean {
        exampleRead?.await()
        if (exampleOpens) state.value = state.value.copy(books = SampleLibrary.books, example = true, offersExample = false)
        return exampleOpens
    }
}
