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
        compose.onNode(isFocused()).assert(hasText("Refresh"))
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
        press { pressDPadLeft() }
        val destinations = listOf("My Shelf", "Following", "Side by Side", "Shared Reads", "Ambient", "Settings")
        val navigationItem = SemanticsMatcher("a navigation drawer destination") { node ->
            node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { it in destinations }
        }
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

    @Test fun expandedDrawerKeepsLargeLabelsVisibleAndReturnsFocusToContent() {
        repository.state.value = repository.state.value.copy(isRefreshing = true, isPreparingArtwork = true)
        launch(fontScale = 1.5f)
        fun navigationLabel(label: String) = compose.onNode(hasText(label) and hasAnyAncestor(hasClickAction()), useUnmergedTree = true)
        val settings = compose.onNodeWithContentDescription("Settings")
        settings.performSemanticsAction(SemanticsActions.RequestFocus)
        compose.waitForIdle()
        listOf("My Shelf", "Following", "Side by Side", "Shared Reads", "Ambient", "Settings").forEach { label ->
            val node = navigationLabel(label).assertIsDisplayed()
            val layouts = mutableListOf<TextLayoutResult>()
            node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            assertTrue("The expanded drawer must not clip $label at larger text sizes", layouts.isNotEmpty() && layouts.none { it.hasVisualOverflow })
        }
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        device.pressDPadCenter()
        compose.waitForIdle()
        settings.assertIsSelected().assertIsNotFocused()
        compose.onNodeWithText("Refreshing…").assertIsNotEnabled()
        compose.onNode(focusedTab("Shelf")).assertIsDisplayed()
        navigationLabel("Following").assertIsNotDisplayed()

        compose.onNodeWithContentDescription("Following").performSemanticsAction(SemanticsActions.RequestFocus)
        compose.waitForIdle()
        navigationLabel("Following").assertIsDisplayed()
        device.pressBack()
        compose.waitForIdle()
        navigationLabel("Following").assertIsNotDisplayed()
        settings.assertIsSelected().assertIsNotFocused()
        compose.onNode(focusedTab("Shelf")).assertIsDisplayed()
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
        compose.onNodeWithTag("book-metadata").assertIsDisplayed().assert(hasText("Fantasy", substring = true))
        compose.onNodeWithText("Mystery", substring = true).assertDoesNotExist()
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

    @Test fun spoilerReviewsRequireExplicitReveal() {
        launch()
        compose.onNodeWithContentDescription("Following").remoteSelect()
        compose.onNodeWithText("The ending is a surprise.").assertDoesNotExist()
        compose.onNodeWithText("Reveal spoilers").remoteSelect()
        compose.onNodeWithText("The ending is a surprise.").assertIsDisplayed()
        compose.onNodeWithText("Hide spoilers").remoteSelect()
        compose.onNodeWithText("The ending is a surprise.").assertDoesNotExist()
    }

    @Test fun settingsPermitRemoteNavigationToNativeCredentialEntry() {
        launch()
        openSettingsSection("Sources")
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
        openSettingsSection("Sources")
        compose.onAllNodesWithText("Connect").onFirst().remoteSelect()
        compose.onNodeWithTag("hardcover-create-help").assertIsDisplayed().assertIsFocused()
        compose.onNodeWithContentDescription("QR code: open hardcover.app/account/api on your phone").assertIsDisplayed()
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
        compose.onNodeWithContentDescription("QR code: open hardcover.app/account/api on your phone").assertIsDisplayed()
        compose.onNodeWithContentDescription("Personal access token").assertDoesNotExist()
    }

    @Test fun cwaCredentialsSupportDpadNavigationAfterClosingTheKeyboard() {
        launch()
        openSettingsSection("Sources")
        compose.onAllNodesWithText("Connect").onLast().remoteSelect()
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
        compose.onAllNodesWithText("Connect").onLast().assertIsDisplayed()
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
        compose.onNodeWithText("Books shown").assertIsDisplayed()
    }

    @Test fun mostlyEmptyShelfShowsAPhotoAndFullShelfDoesNot() {
        repository.state.value = repository.state.value.copy(books = SampleLibrary.books.take(2))
        launch()
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("shelf-photo").fetchSemanticsNodes().isNotEmpty() }
        compose.runOnIdle { repository.state.value = repository.state.value.copy(books = SampleLibrary.books) }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("shelf-photo").fetchSemanticsNodes().isEmpty() }
    }

    @Test fun comparisonRowsBrowseIndependentlyAndSharedReadsShowBothScores() {
        launch()
        compose.onNodeWithContentDescription("Side by Side").remoteSelect()
        compose.onAllNodesWithText("You").onFirst().assertIsDisplayed()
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
        compose.onNodeWithContentDescription("Shared Reads").remoteSelect()
        compose.onNodeWithContentDescription("5 out of 5 stars").assertIsDisplayed()
        compose.onNodeWithContentDescription("4 out of 5 stars").assertIsDisplayed()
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
        compose.onNodeWithContentDescription("Side by Side").remoteSelect()
        compose.onAllNodesWithContentDescription(firstBook).assertCountEquals(2).onLast().remoteSelect()
        compose.onNodeWithTag("rating-summary").assert(hasContentDescription("Your rating: 4.5 out of 5", substring = true))
        compose.onNodeWithTag("book-metadata").assert(hasText("Finished Sep 01, 2026", substring = true))
        compose.onNodeWithText("Back to shelf").remoteSelect()

        compose.onNodeWithContentDescription("Following").remoteSelect()
        compose.onNodeWithContentDescription("Morgan: Finished a book, The Orchard at Night. Open details").remoteSelect()
        compose.onNodeWithTag("rating-summary").assert(hasContentDescription("Your rating: 4.5 out of 5", substring = true))
        compose.onNodeWithTag("book-metadata").assert(hasText("Finished Sep 01, 2026", substring = true))
    }

    @Test fun unreadFollowingBooksDoNotBorrowAnotherReadersPersonalMetadata() {
        val initial = repository.state.value
        val social = checkNotNull(initial.social)
        val readerBook = SampleLibrary.books.first().copy(id = 99L, title = "The Borrowed Orchard", personalRating = 1.5, finishedDate = "2026-08-20")
        repository.state.value = initial.copy(social = social.copy(
            activities = listOf(Activity(92L, social.following.first(), readerBook, "Finished a book", "2026-08-20", 1.5)),
        ))
        launch()
        compose.onNodeWithContentDescription("Following").remoteSelect()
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
        openSettingsSection("Sources")
        compose.onAllNodesWithText("Connect").onFirst().performSemanticsAction(SemanticsActions.RequestFocus)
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
        openSettingsSection("Sources")
        compose.onAllNodesWithText("Connect").onFirst().performSemanticsAction(SemanticsActions.RequestFocus)
        reachWithDpad("Export backup").remoteSelect()
        compose.onNodeWithText("Export canceled.").assertIsDisplayed()
        assertEquals(0, repository.exports)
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

    @Test fun enablingAScreenReaderEndsDisplayAndBlocksAutomaticPresentation() {
        val accessibility = mutableStateOf(AccessibilityPreferences(talkBack = false, animations = true))
        compose.setContent {
            CompositionLocalProvider(LocalAccessibilityPreferences provides accessibility.value) { BookwormsApp(repository, artwork) }
        }
        compose.waitUntil { compose.onAllNodesWithContentDescription(firstBook).fetchSemanticsNodes().isNotEmpty() }
        startAmbient()
        compose.runOnIdle { accessibility.value = AccessibilityPreferences(talkBack = true, animations = true) }
        compose.onNodeWithText("Press a direction, Select, or Back to return").assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, compose.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
        compose.onNodeWithText("Start ambient mode").remoteSelect()
        compose.onNodeWithText("Ambient mode is unavailable while TalkBack is active.").assertIsDisplayed()
    }

    private fun focusedTab(label: String) = (hasText(label) or hasAnyDescendant(hasText(label))) and isFocused()

    /** Opens Settings and moves along the section tabs with the D-pad; focusing a tab selects it. */
    private fun openSettingsSection(section: String) {
        compose.onNodeWithContentDescription("Settings").remoteSelect()
        compose.onNode(focusedTab("Shelf")).assertExists()
        val order = listOf("Views", "Shelf", "Sources", "General")
        val steps = order.indexOf(section) - order.indexOf("Shelf")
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
        preferences = Preferences(readerId = reader.id),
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
    override suspend fun connectCwa(server: String, username: String, password: String) = Unit
    override suspend fun setSourceEnabled(source: Source, enabled: Boolean) = Unit
    override suspend fun disconnect(source: Source) = Unit
    override suspend fun exportBackup(): ByteArray { exports++; return ByteArray(0) }
    override suspend fun inspectBackup(bytes: ByteArray): BackupArchive = error("Not used")
    override suspend fun restoreBackup(archive: BackupArchive) = Unit
    override fun clearMessage() { state.value = state.value.copy(message = null) }
}
