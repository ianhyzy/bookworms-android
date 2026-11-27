package gay.ian.bookworms.ui

import gay.ian.bookworms.domain.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class BookwormsViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    /** A repository whose account connections and syncs run the given blocks. */
    private class Repository(
        val onCwa: suspend () -> Unit = {},
        val onLink: suspend () -> Unit = {},
        val onRefresh: suspend () -> Unit = {},
        val onShowExample: suspend Repository.() -> Boolean = { false },
    ) : LibraryRepository {
        override val state = MutableStateFlow(LibraryState(isLoading = false))
        override suspend fun initialize() = Unit
        override suspend fun refresh(manual: Boolean, socialOnly: Boolean) = onRefresh()
        override suspend fun updatePreferences(preferences: Preferences) = Unit
        override suspend fun connectHardcover(login: HardcoverLogin) = onLink()
        override suspend fun showExample() = onShowExample()
        override suspend fun connectCwa(server: String, username: String, password: String) = onCwa()
        override suspend fun setSourceEnabled(source: Source, enabled: Boolean) = Unit
        override suspend fun disconnect(source: Source) = Unit
    }

    private val approving = object : HardcoverLinkGateway {
        override suspend fun requestCode() = LinkCode("fictional-device-code", "BOOK-WORM", 5)
        override suspend fun poll(deviceCode: String) = LinkPoll.Approved(HardcoverLogin("fictional-access", "fictional-refresh"))
    }

    @Test fun aLinkThatFailsWhileConnectingEndsOnAStatusThatOffersANewCode() = runTest(dispatcher) {
        val failures = listOf(
            CancellationException("A stale connection") to "Hardcover could not be linked. Select New code to try again.",
            SourceFailure(SourceFailure.Kind.NETWORK, "Hardcover could not be reached.") to "Hardcover could not be reached.",
            IllegalStateException() to "Hardcover could not be linked. Select New code to try again.",
        )
        for ((failure, status) in failures) {
            val model = BookwormsViewModel(Repository(onLink = { throw failure }), approving)
            var completed = false
            model.startHardcoverLink { completed = true }
            advanceUntilIdle()
            assertEquals(HardcoverLinkState(null, status), model.link.value)
            assertFalse(model.busy.value)
            assertFalse(completed)
        }
    }

    @Test fun anAutomaticSyncNeverOpensADialogButSyncNowReportsItsOwnFailure() = runTest(dispatcher) {
        val model = BookwormsViewModel(Repository(onRefresh = { throw SourceFailure(SourceFailure.Kind.NETWORK, "Fixture source is offline.") }), FictionalHardcoverLink)
        model.foreground()
        advanceUntilIdle()
        assertNull(model.notice.value)
        model.refresh()
        advanceUntilIdle()
        assertEquals("Fixture source is offline.", model.notice.value)
    }

    @Test fun aRejectedSignInCodeAsksForANewCode() = runTest(dispatcher) {
        val denying = object : HardcoverLinkGateway {
            override suspend fun requestCode() = LinkCode("fictional-device-code", "BOOK-WORM", 5)
            override suspend fun poll(deviceCode: String) = LinkPoll.Denied
        }
        val model = BookwormsViewModel(Repository(), denying)
        model.startHardcoverLink {}
        advanceUntilIdle()
        assertEquals("Hardcover rejected this sign-in code. Select New code to try again.", model.link.value?.status)
    }

    @Test fun anApprovedLinkWaitsForAnotherConnectionToFinish() = runTest(dispatcher) {
        val cwaConnected = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()
        val model = BookwormsViewModel(Repository(onCwa = { events += "cwa"; cwaConnected.await() }, onLink = { events += "link" }), approving)
        var completed = false
        model.cwa("https://cwa.test", "fictional-reader", "fictional-password") {}
        model.startHardcoverLink { completed = true }
        advanceUntilIdle()
        assertEquals(listOf("cwa"), events)
        assertTrue(model.link.value?.connecting == true)
        cwaConnected.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf("cwa", "link"), events)
        assertNull(model.link.value)
        assertFalse(model.busy.value)
        assertTrue(completed)
    }

    @Test fun endingTheExampleForgetsTheYearAndShelfFilterChosenOnIt() = runTest(dispatcher) {
        val repository = Repository()
        repository.state.value = LibraryState(isLoading = false, example = true, books = SampleLibrary.books)
        val model = BookwormsViewModel(repository, FictionalHardcoverLink)
        model.selectReviewYear(2024)
        model.filterShelf(ShelfFilter.Author(SampleLibrary.books.first().author), SampleLibrary.books.first() to Destination.YEAR_IN_REVIEW)
        advanceUntilIdle()
        repository.state.value = LibraryState(isLoading = false, books = SampleLibrary.books)
        advanceUntilIdle()
        assertNull(model.reviewYear.value)
        assertNull(model.shelfFilter.value)
        assertNull(model.filterOrigin.value)
    }

    @Test fun onlyTheScreenWhoseExampleCouldntOpenSaysSo() = runTest(dispatcher) {
        val model = BookwormsViewModel(Repository(), FictionalHardcoverLink)
        model.showExample(ExampleEntry.SHELF)
        assertEquals(ExampleEntry.SHELF, model.openingExample.value)
        advanceUntilIdle()
        assertNull(model.openingExample.value)
        assertEquals(ExampleEntry.SHELF, model.exampleFailed.value)
        model.showExample(ExampleEntry.WELCOME)
        assertNull(model.exampleFailed.value)
        advanceUntilIdle()
        assertEquals(ExampleEntry.WELCOME, model.exampleFailed.value)
    }

    @Test fun aConnectionThatWinsDuringTheExampleReadIsNotAFailure() = runTest(dispatcher) {
        val model = BookwormsViewModel(Repository(onShowExample = {
            state.value = LibraryState(isLoading = false, books = SampleLibrary.books)
            false
        }), FictionalHardcoverLink)
        model.showExample(ExampleEntry.WELCOME)
        advanceUntilIdle()
        assertNull(model.exampleFailed.value)
    }
}
