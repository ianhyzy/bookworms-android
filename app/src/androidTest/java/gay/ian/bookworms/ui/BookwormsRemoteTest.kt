package gay.ian.bookworms.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.core.app.ActivityOptionsCompat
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
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import gay.ian.bookworms.domain.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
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

    private fun launch(fontScale: Float? = null) {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale ?: density.fontScale)) {
                BookwormsApp(repository, artwork)
            }
        }
        compose.waitUntil { compose.onAllNodesWithContentDescription(firstBook).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun coldLaunchSupportsRealDpadNavigationAcrossContentAndDrawer() {
        launch()
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        fun press(action: UiDevice.() -> Boolean) {
            // Window-change event waits can return false even when Back dismisses a Compose dialog.
            // Each key is verified by its resulting focus or screen state below.
            device.action()
            compose.waitForIdle()
        }
        fun focusedCover(): String {
            val descriptions = compose.onNode(isFocused()).fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
            return checkNotNull(descriptions.singleOrNull { it.endsWith(". Open details") }) { "D-pad movement did not focus a book: $descriptions" }
        }
        // Android grants window focus separately from the first Compose content frame.
        compose.waitUntil(timeoutMillis = 5_000) {
            runCatching { compose.onNodeWithContentDescription(firstBook).assertIsFocused() }.isSuccess
        }
        compose.onNodeWithContentDescription(firstBook).assertIsFocused()
        press { pressDPadUp() }
        val topDestinationOrAction = SemanticsMatcher("top navigation tab or action") { node ->
            // Header buttons beside the tabs show only icons and carry their names as content descriptions.
            val text = node.config.getOrNull(SemanticsProperties.Text)?.map { it.text }.orEmpty() +
                node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
            text.any { it in listOf("My Shelf", "Year in Review", "Feed", "Compare Shelves", "Book Club", "Friends' Picks", "Settings", "Refresh", "Start display") }
        }
        compose.onNode(isFocused()).assert(topDestinationOrAction)
        press { pressDPadDown() }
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
            if (runCatching { compose.onNodeWithContentDescription(firstBook).assertIsFocused() }.isSuccess) break
            press { pressDPadLeft() }
        }
        compose.onNodeWithContentDescription(firstBook).assertIsFocused()
        press { pressDPadUp() }
        val destinations = listOf("My Shelf", "Year in Review", "Feed", "Compare Shelves", "Book Club", "Friends' Picks", "Settings")
        val navigationItem = SemanticsMatcher("a top navigation tab destination") { node ->
            node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { it in destinations }
        }
        if (!runCatching { compose.onNode(isFocused()).assert(navigationItem) }.isSuccess) {
            press { pressDPadLeft() }
        }
        compose.onNode(isFocused()).assert(navigationItem)
        compose.onNodeWithContentDescription("My Shelf").assertIsSelected()
        press { pressDPadDown() }
        compose.onNode(isFocused()).assert(!navigationItem).assert(hasClickAction())
    }

    @Test fun remoteSelectOpensDetailsAndRestoresTheFocusedBook() {
        launch()
        compose.onNodeWithContentDescription(firstBook).performSemanticsAction(SemanticsActions.RequestFocus)
        compose.onRoot().performKeyInput { pressKey(Key.DirectionCenter) }
        compose.onNodeWithText("Back to shelf").assertIsDisplayed()
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        device.pressDPadRight()
        compose.waitForIdle()
        val lastParagraph = (SampleLibrary.books.first().description.orEmpty().length - 1) / 550
        repeat(14) {
            if (!runCatching { compose.onNodeWithTag("description-paragraph-$lastParagraph").assertIsFocused() }.isSuccess) {
                device.pressDPadDown()
                compose.waitForIdle()
            }
        }
        compose.onNodeWithTag("description-paragraph-$lastParagraph").assertIsDisplayed().assertIsFocused()
        compose.onNodeWithText("Back to shelf").performSemanticsAction(SemanticsActions.RequestFocus)
        compose.onNodeWithText("Back to shelf").performKeyInput { pressKey(Key.DirectionCenter) }
        compose.onNodeWithText("Back to shelf").assertDoesNotExist()
        compose.onNodeWithContentDescription(firstBook).assertIsFocused()
        compose.onRoot().performKeyInput { pressKey(Key.DirectionRight) }
        compose.onNodeWithContentDescription("A Field Guide to Elsewhere, Morgan Vale. Open details").assertIsFocused()
    }

    @Test fun topTabsKeepLargeLabelsVisibleAndSupportFocusTransitions() {
        repository.state.value = repository.state.value.copy(isRefreshing = true, isPreparingArtwork = true)
        launch(fontScale = 1.5f)
        fun navigationLabel(label: String) = compose.onNode(hasText(label) and hasAnyAncestor(hasClickAction()), useUnmergedTree = true)
        listOf("My Shelf", "Year in Review", "Feed", "Compare Shelves", "Book Club", "Friends' Picks", "Settings").forEach { label ->
            val node = navigationLabel(label).assertIsDisplayed()
            val layouts = mutableListOf<TextLayoutResult>()
            node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            assertTrue("The top navigation tab must not clip $label at larger text sizes", layouts.isNotEmpty() && layouts.none { it.hasVisualOverflow })
        }
        val settings = compose.onNodeWithContentDescription("Settings")
        settings.performSemanticsAction(SemanticsActions.RequestFocus)
        compose.waitForIdle()
        settings.assertIsSelected().assertIsFocused()
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        device.pressDPadDown()
        compose.waitForIdle()
        settings.assertIsNotFocused()
        compose.onNodeWithText("Hardcover").assertIsDisplayed()
        compose.onNodeWithContentDescription("Syncing…").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Start display").assertIsNotEnabled()
        compose.onNode(hasText("Connect") and isFocused()).assertIsDisplayed()

        compose.onNodeWithContentDescription("Feed").performSemanticsAction(SemanticsActions.RequestFocus)
        compose.waitForIdle()
        navigationLabel("Feed").assertIsDisplayed()
        device.pressBack()
        compose.waitForIdle()
        compose.onNodeWithContentDescription("My Shelf").assertIsSelected()
    }

    @Test fun largerTextDetailsShowOneGenreAndExposeAllRatingBinsToAccessibility() {
        val first = SampleLibrary.books.first().copy(genres = listOf("Fantasy", "Mystery", "Historical fiction", "Adventure", "Literary fiction"))
        repository.state.value = repository.state.value.copy(books = listOf(first) + SampleLibrary.books.drop(1))
        launch(fontScale = 1.5f)
        compose.onNodeWithText("Fantasy", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Mystery", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Literary fiction", substring = true).assertDoesNotExist()
        compose.onNodeWithContentDescription(firstBook).remoteSelect()
        compose.onNodeWithText("Back to shelf").assertIsDisplayed().assertIsFocused()
        compose.onNodeWithTag("book-metadata").performSemanticsAction(SemanticsActions.RequestFocus)
        compose.onNodeWithTag("book-metadata").assertIsDisplayed()
        // Details show up to three English genres, as buttons that narrow My Shelf.
        compose.onNodeWithText("Fantasy").assertExists()
        compose.onNodeWithText("Mystery").assertExists()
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
        UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).pressDPadDown()
        compose.waitForIdle()
        compose.onNodeWithTag("description-paragraph-0").assertIsDisplayed().assertIsFocused()
        compose.onNodeWithText("Back to shelf").remoteSelect()
        compose.onNodeWithContentDescription(firstBook).assertIsFocused()
    }

    @Test fun ambientExitConsumesTheSelectPressWithoutOpeningABook() {
        launch()
        compose.onNodeWithContentDescription("Start display").remoteSelect()
        compose.onNodeWithText("Press a direction, Select, or Back to return").assertIsDisplayed()
        val refreshes = repository.refreshes
        compose.onRoot().performKeyInput { keyDown(Key.DirectionCenter) }
        compose.waitForIdle()
        compose.onRoot().performKeyInput { keyUp(Key.DirectionCenter) }
        compose.onNodeWithText("Press a direction, Select, or Back to return").assertDoesNotExist()
        compose.onNodeWithText("Back to shelf").assertDoesNotExist()
        assertEquals(refreshes, repository.refreshes)
    }

    @Test fun spoilerReviewsRequireExplicitReveal() {
        launch()
        compose.onNodeWithContentDescription("Feed").remoteSelect()
        compose.onNodeWithText("The ending is a surprise.").assertDoesNotExist()
        compose.onNodeWithText("Reveal spoilers").remoteSelect()
        compose.onNodeWithText("The ending is a surprise.").assertIsDisplayed()
        compose.onNodeWithText("Hide spoilers").remoteSelect()
        compose.onNodeWithText("The ending is a surprise.").assertDoesNotExist()
    }

    @Test fun settingsPermitRemoteNavigationToNativeCredentialEntry() {
        launch()
        compose.onNodeWithContentDescription("Settings").remoteSelect()
        compose.onAllNodesWithText("Connect").onFirst().remoteSelect()
        compose.onNodeWithTag("hardcover-create-help").assertIsFocused()
        compose.onNodeWithContentDescription("Personal access token").assertDoesNotExist()
        compose.onNodeWithText("Enter token").remoteSelect()
        compose.onNodeWithContentDescription("Personal access token").assertIsDisplayed().assertIsNotFocused().performTextInput("fixture-token")
        compose.onNodeWithText("Verify and connect").assertIsEnabled()
        compose.onNodeWithText("Cancel").remoteSelect()
        compose.onAllNodesWithText("Connect").onFirst().remoteSelect()
        compose.onNodeWithTag("hardcover-create-help").assertIsFocused()
        compose.onNodeWithText("Enter token").remoteSelect()
        compose.onNodeWithContentDescription("Personal access token")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("")))
        compose.onNodeWithText("Verify and connect").assertIsNotEnabled()
    }

    @Test fun hardcoverSetupSupportsDpadNavigationWithIncreasedTextSize() {
        launch(fontScale = 1.5f)
        compose.onNodeWithContentDescription("Settings").remoteSelect()
        compose.onAllNodesWithText("Connect").onFirst().remoteSelect()
        compose.onNodeWithTag("hardcover-create-help").assertIsDisplayed().assertIsFocused()
        compose.onNodeWithContentDescription("QR code: open hardcover.app/link on your phone").assertIsDisplayed()
        listOf("read:me:content", "read:library", "read:catalog:data", "read:social", "read:users").forEach {
            compose.onNodeWithText(it, useUnmergedTree = true).assertExists()
        }
        // The instruction column is above Cancel; Left crosses the action row to Enter token.
        reachFocusWithDpad(hasText("Enter token"), leftFrom = hasText("Cancel"))
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        device.pressDPadCenter()
        compose.waitForIdle()
        compose.onNodeWithTag("hardcover-phone-help").assertIsDisplayed().assertIsFocused()
        compose.onNodeWithContentDescription("Personal access token").assertIsNotFocused()
        reachFocusWithDpad(hasTestTag("hardcover-paste-help")).assertIsDisplayed()
        reachFocusWithDpad(hasContentDescription("Personal access token")).assertIsDisplayed()
        dismissKeyboardIfVisible()
        reachFocusWithDpad(hasText("Setup instructions"))
        device.pressDPadCenter()
        compose.waitForIdle()
        compose.onNodeWithTag("hardcover-create-help").assertIsDisplayed().assertIsFocused()
        compose.onNodeWithContentDescription("QR code: open hardcover.app/link on your phone").assertIsDisplayed()
        compose.onNodeWithContentDescription("Personal access token").assertDoesNotExist()
    }

    @Test fun cwaCredentialsSupportDpadNavigationAfterClosingTheKeyboard() {
        // New CWA connections aren't offered while OFFERS_CWA is false; an existing one stays manageable.
        repository.state.value = repository.state.value.copy(configurations = listOf(SourceConfiguration(Source.CWA, "cwa", server = "https://cwa.example.test", username = "reader")))
        launch()
        compose.onNodeWithContentDescription("Settings").remoteSelect()
        compose.onNodeWithText("Replace credentials").remoteSelect()
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        listOf("Server URL", "Username", "Password").forEach { label ->
            compose.onNodeWithContentDescription(label).assertIsDisplayed().assertIsFocused()
            dismissKeyboardIfVisible(label)
            device.pressDPadDown()
            compose.waitForIdle()
        }
        compose.onNodeWithText("Verify and connect").assertIsNotEnabled()
        compose.onNode((hasText("Show secret") or hasText("Cancel")) and isFocused()).assertIsDisplayed()
        if (runCatching { compose.onNodeWithText("Cancel").assertIsFocused() }.isFailure) {
            device.pressDPadRight()
            compose.waitForIdle()
        }
        compose.onNodeWithText("Cancel").assertIsFocused()
        device.pressDPadCenter()
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Server URL").assertDoesNotExist()
        compose.onNodeWithText("Replace credentials").assertIsDisplayed()
    }

    @Test fun detailsAndDestinationSurviveSavedStateRestoration() {
        val restoration = StateRestorationTester(compose)
        restoration.setContent { BookwormsApp(repository, artwork) }
        compose.waitUntil { compose.onAllNodesWithContentDescription(firstBook).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription(firstBook).remoteSelect()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("Back to shelf").assertIsDisplayed().remoteSelect()
        compose.onNodeWithContentDescription("Settings").remoteSelect()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithContentDescription("Settings").assertIsSelected()
        compose.onNodeWithText("Hardcover").assertIsDisplayed()
    }

    @Test fun yearInReviewOpensBooksAndTheYearPickerWithTheRemote() {
        launch()
        compose.onNodeWithContentDescription("Year in Review").remoteSelect()
        compose.onNodeWithText("Books per month").assertIsDisplayed()
        // Sample books finish in September 2026; the shelf runs earliest first.
        val earliest = compose.onAllNodesWithContentDescription("Across the Amber Sea, Taylor Reed. Open details").onFirst()
        earliest.remoteSelect()
        compose.onNodeWithText("Back to shelf").assertIsDisplayed()
        UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).pressBack()
        compose.waitForIdle()
        compose.onNodeWithText("Back to shelf").assertDoesNotExist()
        earliest.assertIsFocused()
        compose.onNodeWithText("Year: 2026").remoteSelect()
        compose.onNodeWithText("Choose a year").assertIsDisplayed()
        compose.onNodeWithText("2026 ✓").assertIsFocused()
        UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).pressBack()
        compose.waitForIdle()
        compose.onNodeWithText("Choose a year").assertDoesNotExist()
    }

    @Test fun ratingsBoxOpensCommunityReviewsWithSpoilersHidden() {
        launch()
        compose.onNodeWithContentDescription(firstBook).remoteSelect()
        compose.onNodeWithTag("rating-summary").remoteSelect()
        compose.onNodeWithText("Reviews of The Orchard at Night").assertIsDisplayed()
        compose.onNodeWithText("Close reviews").assertIsFocused()
        compose.onNodeWithText("Sam Ellery · 4.5 / 5 · 14 likes").assertExists()
        compose.onNodeWithText("This review contains spoilers.").assertExists()
        compose.onNodeWithText("Close reviews").remoteSelect()
        compose.onNodeWithText("Reviews of The Orchard at Night").assertDoesNotExist()
        compose.onNodeWithTag("rating-summary").assertIsFocused()
    }

    @Test fun spoilerPolicyRevealsReviewsOfBooksTheUserRead() {
        repository.state.value = repository.state.value.let { it.copy(preferences = it.preferences.copy(showSpoilersForRead = true)) }
        launch()
        compose.onNodeWithContentDescription("Feed").remoteSelect()
        compose.onNodeWithText("The ending is a surprise.").assertIsDisplayed()
        compose.onNodeWithText("Reveal spoilers").assertDoesNotExist()
    }

    @Test fun hiddenMyShelfStartsOnTheFirstVisibleView() {
        repository.state.value = repository.state.value.let { it.copy(preferences = it.preferences.copy(enabledViews = setOf(Destination.FOLLOWING, Destination.SHARED))) }
        compose.setContent { BookwormsApp(repository, artwork) }
        compose.waitUntil { compose.onAllNodesWithContentDescription("Feed").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Feed").assertIsSelected()
        compose.onAllNodesWithContentDescription("My Shelf").assertCountEquals(0)
        compose.onNodeWithContentDescription("Book Club").remoteSelect()
        // Back from another view returns to the first visible view rather than a hidden My Shelf.
        UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).pressBack()
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Feed").assertIsSelected()
    }

    @Test fun comparisonRowsBrowseIndependentlyAndSharedReadsShowBothScores() {
        launch()
        compose.onNodeWithContentDescription("Compare Shelves").remoteSelect()
        compose.onNodeWithText("Your shelf").assertIsDisplayed()
        compose.onAllNodesWithContentDescription(firstBook).onFirst().performSemanticsAction(SemanticsActions.RequestFocus)
        compose.onRoot().performKeyInput { pressKey(Key.DirectionRight) }
        compose.onAllNodesWithContentDescription("A Field Guide to Elsewhere, Morgan Vale. Open details").onFirst().assertIsFocused()
        // The reader's equal ratings use alphabetical order; the user's unequal ratings do not.
        compose.onAllNodesWithContentDescription("A Field Guide to Elsewhere, Morgan Vale. Open details").onLast().performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
        UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).pressDPadRight()
        compose.waitForIdle()
        compose.onAllNodesWithContentDescription("Across the Amber Sea, Taylor Reed. Open details").onLast().assertIsFocused()
        compose.onRoot().performKeyInput { pressKey(Key.DirectionUp) }
        compose.onAllNodesWithContentDescription("A Field Guide to Elsewhere, Morgan Vale. Open details").onFirst().assertIsFocused()
        compose.onNodeWithContentDescription("Book Club").remoteSelect()
        compose.onNodeWithText("You: 5 / 5").assertIsDisplayed()
        compose.onNodeWithText("Morgan: 4 / 5").assertIsDisplayed()
        compose.onAllNodesWithText("No written review").assertCountEquals(2)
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
        compose.onNodeWithTag("book-metadata").assert(hasText("Finished: Sep 01, 2026", substring = true))
        compose.onNodeWithText("Back to shelf").remoteSelect()

        compose.onNodeWithContentDescription("Feed").remoteSelect()
        compose.onNodeWithContentDescription("Morgan: Finished a book, The Orchard at Night. Open details").remoteSelect()
        compose.onNodeWithTag("rating-summary").assert(hasContentDescription("Your rating: 4.5 out of 5", substring = true))
        compose.onNodeWithTag("book-metadata").assert(hasText("Finished: Sep 01, 2026", substring = true))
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
        compose.onNodeWithTag("rating-summary").assert(hasContentDescription("Your rating: Not rated", substring = true))
        compose.onNodeWithTag("book-metadata").assert(!hasText("Finished", substring = true))
    }

    @Test fun missingDocumentPickerPreservesTheLibraryAndReportsTheFailure() {
        val picker = fixturePicker(unavailable = true)
        compose.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) { BookwormsApp(repository, artwork) }
        }
        compose.waitUntil { compose.onAllNodesWithContentDescription(firstBook).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Settings").remoteSelect()
        compose.onAllNodesWithText("Connect").onFirst().performSemanticsAction(SemanticsActions.RequestFocus)
        reachWithDpad("Show advanced settings").remoteSelect()
        reachWithDpad("Export backup").remoteSelect()
        compose.onNodeWithText("No document picker is installed. Install a compatible file manager to export a backup.").assertIsDisplayed()
        assertEquals(0, repository.exports)
        assertEquals(SampleLibrary.books, repository.state.value.books)
    }

    @Test fun canceledDocumentPickerDoesNotClaimAnExportSucceeded() {
        val picker = fixturePicker(unavailable = false)
        compose.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) { BookwormsApp(repository, artwork) }
        }
        compose.waitUntil { compose.onAllNodesWithContentDescription(firstBook).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Settings").remoteSelect()
        compose.onAllNodesWithText("Connect").onFirst().performSemanticsAction(SemanticsActions.RequestFocus)
        reachWithDpad("Show advanced settings").remoteSelect()
        reachWithDpad("Export backup").remoteSelect()
        compose.onNodeWithText("Export canceled.").assertIsDisplayed()
        assertEquals(0, repository.exports)
    }

    @Test fun backgroundingStopsDisplayAndClearsTheScreenOnFlag() {
        launch()
        compose.onNodeWithContentDescription("Start display").remoteSelect()
        compose.runOnIdle { assertEquals(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON, compose.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
        val activity = compose.activity
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            assertEquals(0, activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.onNodeWithText("Press a direction, Select, or Back to return").assertDoesNotExist()
        compose.onNodeWithContentDescription("Start display").assertIsDisplayed()
    }

    @Test fun enablingAScreenReaderEndsDisplayAndBlocksAutomaticPresentation() {
        val accessibility = mutableStateOf(AccessibilityPreferences(talkBack = false, animations = true))
        compose.setContent {
            CompositionLocalProvider(LocalAccessibilityPreferences provides accessibility.value) { BookwormsApp(repository, artwork) }
        }
        compose.waitUntil { compose.onAllNodesWithContentDescription(firstBook).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Start display").remoteSelect()
        compose.runOnIdle { accessibility.value = AccessibilityPreferences(talkBack = true, animations = true) }
        compose.onNodeWithText("Press a direction, Select, or Back to return").assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, compose.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
        compose.onNodeWithContentDescription("Start display").remoteSelect()
        compose.onNodeWithText("Display mode is unavailable while TalkBack is active.").assertIsDisplayed()
    }

    @Test fun authorFilterOpensItsShelfAndBackRestoresEachLayer() {
        launch()
        compose.onNodeWithContentDescription(firstBook).remoteSelect()
        compose.onNodeWithText("More by Alex Rowan").remoteSelect()
        compose.onNodeWithText("My Shelf · Alex Rowan").assertIsDisplayed()
        // The filtered shelf takes focus itself so Select works without pointing the remote first.
        // Each window keeps its own focus: My Shelf's copy below the dialogs stays focused too.
        compose.waitUntil(5_000) { runCatching { compose.onAllNodesWithContentDescription(firstBook).filter(isFocused()).assertCountEquals(2) }.isSuccess }
        // Only My Shelf behind the dialog holds Morgan Vale's book; the author's shelf leaves it out.
        compose.onAllNodesWithContentDescription("A Field Guide to Elsewhere, Morgan Vale. Open details").assertCountEquals(1)
        val device = device()
        device.pressDPadCenter()
        compose.waitForIdle()
        compose.onAllNodesWithText("Back to shelf").assertCountEquals(2)
        device.pressBack()
        compose.waitForIdle()
        compose.onAllNodesWithText("Back to shelf").assertCountEquals(1)
        compose.onNodeWithText("My Shelf · Alex Rowan").assertIsDisplayed()
        compose.onAllNodesWithContentDescription(firstBook).filter(isFocused()).assertCountEquals(2)
        device.pressBack()
        compose.waitForIdle()
        compose.onNodeWithText("My Shelf · Alex Rowan").assertDoesNotExist()
        compose.onNodeWithText("Back to shelf").assertIsDisplayed()
        device.pressBack()
        compose.waitForIdle()
        compose.onNodeWithText("Back to shelf").assertDoesNotExist()
        compose.onNodeWithContentDescription(firstBook).assertIsFocused()
    }

    @Test fun genreFilterShowsOnlyThatGenreAndClearReturnsToMyShelf() {
        launch()
        compose.onNodeWithContentDescription(firstBook).remoteSelect()
        compose.onNodeWithContentDescription("Genre: Fantasy. Show these books on My Shelf").remoteSelect()
        compose.onNodeWithText("My Shelf · Genre: Fantasy").assertIsDisplayed()
        // Sample books alternate Fantasy and Adventure; the Adventure book must not appear in the dialog.
        compose.onAllNodesWithContentDescription("The Last Lightkeeper, Sam River. Open details").assertCountEquals(2)
        compose.onAllNodesWithContentDescription("A Field Guide to Elsewhere, Morgan Vale. Open details").assertCountEquals(1)
        compose.onNodeWithContentDescription("Clear Fantasy and show all of My Shelf").remoteSelect()
        compose.onNodeWithText("My Shelf · Genre: Fantasy").assertDoesNotExist()
        compose.onNodeWithText("Back to shelf").assertDoesNotExist()
        compose.onNodeWithContentDescription("My Shelf").assertIsSelected()
    }

    @Test fun seriesDialogOpensAnotherBookInTheSeriesWithTheRemote() {
        val books = SampleLibrary.books.mapIndexed { index, book ->
            if (index < 2) book.copy(seriesMemberships = listOf(SeriesMembership(500L, "Orchard Cycle", position = index + 1.0, size = 3))) else book
        }
        repository.state.value = repository.state.value.copy(books = books)
        launch()
        compose.onNodeWithContentDescription(firstBook).remoteSelect()
        compose.onNodeWithText("Series: Orchard Cycle", substring = true).remoteSelect()
        compose.onNodeWithText("Orchard Cycle").assertIsDisplayed()
        // The first listed book is in the library, so it takes focus.
        compose.waitUntil(5_000) { runCatching { compose.onNode(hasText("#1 · 2026 · The Orchard at Night") and isFocused()).assertExists() }.isSuccess }
        val device = device()
        device.pressDPadDown()
        compose.waitForIdle()
        compose.onNode(hasText("A Field Guide to Elsewhere", substring = true) and isFocused()).assertExists()
        device.pressDPadCenter()
        compose.waitForIdle()
        compose.onNodeWithText("Orchard Cycle").assertDoesNotExist()
        compose.onNodeWithTag("book-metadata").assertIsDisplayed()
        compose.onNodeWithText("More by Morgan Vale").assertExists()
        device.pressBack()
        compose.waitForIdle()
        compose.onNodeWithText("Back to shelf").assertDoesNotExist()
    }

    @Test fun friendsPicksOpenDetailsThatNameTheReadersWhoRatedTheBook() {
        val initial = repository.state.value
        val social = checkNotNull(initial.social)
        val reader = social.following.first()
        val pick = SampleLibrary.books.first().copy(id = 99L, title = "The Borrowed Orchard", isRead = false, finishedDate = null, personalRating = null)
        repository.state.value = initial.copy(social = social.copy(
            readerBooks = mapOf(reader.id to social.readerBooks.getValue(reader.id) + RatedBook(pick, 4.5, readAt = "2026-08-20")),
        ))
        launch()
        compose.onNodeWithContentDescription("Friends' Picks").remoteSelect()
        compose.onNodeWithText("Loved by Morgan").assertIsDisplayed()
        val cover = compose.onNodeWithContentDescription("The Borrowed Orchard, Alex Rowan. Open details")
        cover.remoteSelect()
        compose.onNodeWithTag("friends-who-read").assert(hasText("Friends who read this: Morgan ★4.5"))
        compose.onNodeWithTag("rating-summary").assert(hasContentDescription("Your rating: Not rated", substring = true))
        device().pressBack()
        compose.waitForIdle()
        compose.onNodeWithText("Back to shelf").assertDoesNotExist()
        cover.assertIsFocused()

        // A book the user read shows the followed readers who rated it.
        compose.onNodeWithContentDescription("My Shelf").remoteSelect()
        compose.onNodeWithContentDescription(firstBook).remoteSelect()
        compose.onNodeWithTag("friends-who-read").assert(hasText("Friends who read this: Morgan ★4"))
    }

    @Test fun welcomeOffersBothChoicesAndExploringCompletesIt() {
        repository.state.value = repository.state.value.let { it.copy(preferences = it.preferences.copy(welcomeCompleted = false)) }
        launch()
        compose.onNodeWithText("Welcome to Bookworms").assertIsDisplayed()
        compose.waitUntil(5_000) { runCatching { compose.onNodeWithText("Connect Hardcover").assertIsFocused() }.isSuccess }
        val device = device()
        device.pressDPadDown()
        compose.waitForIdle()
        compose.onNodeWithText("Explore the sample library").assertIsFocused()
        device.pressDPadCenter()
        compose.waitForIdle()
        compose.onNodeWithText("Welcome to Bookworms").assertDoesNotExist()
        assertTrue(repository.state.value.preferences.welcomeCompleted)
        compose.waitUntil(5_000) { runCatching { compose.onNode(isFocused()).assertExists() }.isSuccess }
    }

    @Test fun welcomeConnectShowsPreparationAndBackFromChoicesDefersIt() {
        repository.state.value = repository.state.value.let { it.copy(preferences = it.preferences.copy(welcomeCompleted = false)) }
        launch()
        compose.onNodeWithText("Connect Hardcover").remoteSelect()
        compose.onNodeWithTag("hardcover-create-help").assertIsFocused()
        compose.onNodeWithText("Welcome to Bookworms").assertDoesNotExist()
        compose.onNodeWithText("Cancel").remoteSelect()
        // Canceling setup returns to the choices; Back closes them without completing the welcome.
        compose.onNodeWithText("Welcome to Bookworms").assertIsDisplayed()
        compose.waitUntil(5_000) { runCatching { compose.onNodeWithText("Connect Hardcover").assertIsFocused() }.isSuccess }
        device().pressBack()
        compose.waitForIdle()
        compose.onNodeWithText("Welcome to Bookworms").assertDoesNotExist()
        assertTrue(!repository.state.value.preferences.welcomeCompleted)
    }

    @Test fun welcomePreparationFollowsAConnectionAndCompletesWhenTheShelfIsReady() {
        repository.state.value = repository.state.value.let { it.copy(preferences = it.preferences.copy(welcomeCompleted = false)) }
        launch()
        compose.onNodeWithText("Connect Hardcover").remoteSelect()
        compose.onNodeWithTag("hardcover-create-help").assertIsFocused()
        // The fixture account connects while setup is open, as a successful link code would.
        compose.runOnIdle {
            repository.state.value = repository.state.value.copy(configurations = listOf(SourceConfiguration(Source.HARDCOVER, "7", username = "fixture-reader")), isRefreshing = true)
        }
        compose.onNodeWithText("Cancel").remoteSelect()
        compose.onNodeWithText("Preparing the shelf").assertIsDisplayed()
        compose.waitUntil(5_000) { runCatching { compose.onNodeWithText("Continue in the background").assertIsFocused() }.isSuccess }
        compose.runOnIdle { repository.state.value = repository.state.value.copy(isRefreshing = false) }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Preparing the shelf").fetchSemanticsNodes().isEmpty() }
        assertTrue(repository.state.value.preferences.welcomeCompleted)
    }

    @Test fun ambientShelfShowsYearsAgoTodayAndTheProfileCode() {
        val today = java.time.LocalDate.now()
        val books = SampleLibrary.books.mapIndexed { index, book -> if (index == 2) book.copy(finishedDate = today.minusYears(2).toString()) else book }
        repository.state.value = repository.state.value.let { state ->
            state.copy(
                books = books,
                configurations = listOf(SourceConfiguration(Source.HARDCOVER, "7", username = "fixture-reader")),
                preferences = state.preferences.copy(ambientViews = setOf(Destination.SHELF), profileQrAccount = "7"),
            )
        }
        launch()
        compose.onNodeWithContentDescription("Start display").remoteSelect()
        compose.onNodeWithText("2 years ago today").assertIsDisplayed()
        // The placeholder cover also prints the title.
        compose.onAllNodesWithText("The Last Lightkeeper").onFirst().assertIsDisplayed()
        compose.onNodeWithText("Follow me on Hardcover").assertIsDisplayed()
        compose.onNodeWithText("@fixture-reader").assertIsDisplayed()
        device().pressBack()
        compose.waitForIdle()
        compose.onNodeWithText("Press a direction, Select, or Back to return").assertDoesNotExist()
        compose.onNodeWithText("Follow me on Hardcover").assertDoesNotExist()
    }

    private fun device() = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())

    private fun reachWithDpad(label: String): SemanticsNodeInteraction {
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        repeat(50) {
            val node = compose.onNodeWithText(label)
            if (runCatching { node.assertIsDisplayed() }.isSuccess) return node
            device.pressDPadDown()
            compose.waitForIdle()
        }
        error("D-pad navigation did not reach $label")
    }

    private fun dismissKeyboardIfVisible(fieldLabel: String = "Personal access token") {
        val keyboard = Settings.Secure.getString(compose.activity.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
            ?.substringBefore('/') ?: return
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        if (device.wait(Until.hasObject(By.pkg(keyboard)), 3_000)) {
            // Back belongs to the native keyboard first; never dismiss a dialog without a visible IME.
            device.pressBack()
            check(device.wait(Until.gone(By.pkg(keyboard)), 3_000)) { "The native keyboard did not close after Back" }
            compose.waitForIdle()
        }
        compose.onNodeWithContentDescription(fieldLabel).assertExists()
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

    private fun fixturePicker(unavailable: Boolean) = object : ActivityResultRegistryOwner {
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                if (unavailable) throw ActivityNotFoundException("Fixture: no document picker")
                dispatchResult(requestCode, Activity.RESULT_CANCELED, null as Intent?)
            }
        }
    }

    private fun SemanticsNodeInteraction.remoteSelect(): SemanticsNodeInteraction {
        performSemanticsAction(SemanticsActions.RequestFocus)
        UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).pressDPadCenter()
        compose.waitForIdle()
        return this
    }

    companion object { private const val firstBook = "The Orchard at Night, Alex Rowan. Open details" }
}

private class FixtureRepository : LibraryRepository {
    private val reader = Reader(42L, "morgan", "Morgan")
    override val state = MutableStateFlow(LibraryState(
        books = SampleLibrary.books,
        sample = true, isLoading = false,
        preferences = Preferences(readerId = reader.id, welcomeCompleted = true),
        social = SocialSnapshot(
            ownerId = "7", following = listOf(reader),
            activities = listOf(Activity(91L, reader, SampleLibrary.books.first(), "Finished a book", "2026-09-17", 4.0, 3, Review("The ending is a surprise.", spoiler = true))),
            ownBooks = SampleLibrary.books.mapIndexed { index, book -> RatedBook(book, 5.0 - index * .1, readAt = book.finishedDate) },
            readerBooks = mapOf(reader.id to SampleLibrary.books.map { RatedBook(it, 4.0, readAt = it.finishedDate) }),
        ),
    ))
    var refreshes = 0
    var exports = 0
    override suspend fun initialize() = Unit
    override suspend fun refresh(manual: Boolean, socialOnly: Boolean) { refreshes++ }
    override suspend fun updatePreferences(preferences: Preferences) { state.value = state.value.copy(preferences = preferences) }
    override suspend fun connectHardcover(token: String) = Unit
    override suspend fun connectHardcoverOAuth(tokens: OAuthTokens) = Unit
    override suspend fun requestHardcoverDeviceAuth(): DeviceAuth = DeviceAuth("fixture-device", "FIXT-CODE", "https://hardcover.app/link", "https://hardcover.app/link?c=FIXT-CODE", 300, 5)
    override suspend fun pollHardcoverDeviceToken(deviceCode: String): OAuthPollResult = OAuthPollResult.Pending
    override suspend fun connectCwa(server: String, username: String, password: String) = Unit
    override suspend fun setSourceEnabled(source: Source, enabled: Boolean) = Unit
    override suspend fun disconnect(source: Source) = Unit
    override suspend fun exportBackup(): ByteArray { exports++; return ByteArray(0) }
    override suspend fun communityReviews(book: Book): List<CommunityReview> = SampleLibrary.reviews
    override suspend fun inspectBackup(bytes: ByteArray): BackupArchive = error("Not used")
    override suspend fun restoreBackup(archive: BackupArchive) = Unit
    override fun clearMessage() { state.value = state.value.copy(message = null) }
}
