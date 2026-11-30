package gay.ian.bookworms.data.storage

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import gay.ian.bookworms.data.DefaultLibraryRepository
import gay.ian.bookworms.data.ExampleProfile
import gay.ian.bookworms.data.HardcoverSession
import gay.ian.bookworms.domain.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RepositoryStorageTest {
    private lateinit var database: BookwormsDatabase
    private lateinit var preferences: DataStorePreferencesRepository
    private lateinit var repository: DefaultLibraryRepository
    private val credentials = FakeCredentials()
    private val source = FakeHardcover()
    private val artwork = FakeArtwork()
    private var time = 1_000_000L
    private var cwaCalls = 0
    /** Runs before each CWA library request, with the server it asks. */
    private var beforeCwa: suspend (String) -> Unit = {}
    /** Refresh tokens the repository asked Hardcover to revoke, recorded as soon as it asks. */
    private val revoked = mutableListOf<String>()
    // Already offered Year in Review and Friends' Picks, so saving it does not add those views.
    private val shelfOnly = Preferences(enabledViews = setOf(Destination.SHELF), yearInReviewOffered = true, friendsPicksOffered = true)
    private val json = Json { encodeDefaults = true }
    /** A fictional example profile, which the repository reads in place of the bundled one. */
    private val example = ExampleProfile(listOf(Book(501, "The Moth Cartographer", "Wren Halloway", finishedDate = "2025-03-04", isRead = true)), emptyList())
    /** Reads the example profile; replace it to fail or hold the read. */
    private var readExample: suspend () -> ExampleProfile? = { example }

    @Before fun setup() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, BookwormsDatabase::class.java).build()
        preferences = DataStorePreferencesRepository(context)
        preferences.update(shelfOnly)
        repository = createRepository()
        repository.initialize()
    }
    @After fun close() { database.close() }
    /** `exchange` spends a refresh token; by default every renewal fails as an ended login. */
    private fun createRepository(
        exampleProfile: (suspend () -> ExampleProfile?)? = { readExample() },
        exchange: suspend (String) -> HardcoverLogin = { throw SourceFailure(SourceFailure.Kind.AUTHENTICATION, "Fixture login ended") },
    ) = DefaultLibraryRepository(database, preferences, credentials, source,
            object : CwaGateway { override suspend fun library(server: String, username: String, password: String): List<Book> { cwaCalls++; beforeCwa(server); return emptyList() } },
            artwork, now = { time }, session = HardcoverSession(credentials, exchange, now = { time },
                revoke = { revoked += it }, scope = CoroutineScope(Dispatchers.Unconfined)), exampleProfile = exampleProfile)

    /** Connects Hardcover with `login`, then waits for the covers and social sync that follow the connection. */
    private suspend fun DefaultLibraryRepository.connectAndSettle(login: HardcoverLogin) {
        connectHardcover(login)
        settle()
    }

    /** Waits until no connection, refresh task, or cover preparation is under way; an indicator left on fails the test. */
    private suspend fun DefaultLibraryRepository.settle() {
        withTimeout(10_000) { state.first { !it.isRefreshing && !it.isPreparingArtwork } }
    }

    @Test fun communityReviewsCannotReturnAfterDisconnect() = runBlocking {
        repository.connectAndSettle(HardcoverLogin("fixture"))
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        source.beforeReviews = { started.complete(Unit); release.await() }
        val reviews = async { runCatching { repository.communityReviews(repository.state.value.books.first()) } }
        started.await()
        repository.disconnect(Source.HARDCOVER)
        release.complete(Unit)
        val failure = reviews.await().exceptionOrNull()
        assertTrue("Reviews from the disconnected account must be discarded", failure is SourceFailure)
        assertEquals(SourceFailure.Kind.AUTHENTICATION, (failure as SourceFailure).kind)
    }

    @Test fun communityReviewsWithoutASavedLoginAskToConnect() = runBlocking {
        repository.connectAndSettle(HardcoverLogin("fixture"))
        credentials.values.remove(Source.HARDCOVER)
        val failure = runCatching { repository.communityReviews(repository.state.value.books.first()) }.exceptionOrNull()
        assertTrue(failure is SourceFailure && failure.message!!.contains("to read community reviews"))
    }

    @Test fun exampleProfileShowsInMemoryWithoutSocialDataUntilAConnectionEndsIt() = runBlocking {
        assertTrue(repository.state.value.offersExample)
        assertTrue(repository.state.value.books.isEmpty())
        assertTrue(repository.showExample())
        val shown = repository.state.value
        assertTrue(shown.example)
        assertFalse(shown.offersExample)
        assertEquals(example.books, shown.books)
        assertTrue(shown.preferences.welcomeCompleted)
        assertNull(shown.social)
        assertTrue(database.records().sources().isEmpty())
        assertNull(database.records().social())
        // It never syncs, and a second request changes nothing.
        repository.refresh(manual = true)
        assertFalse(repository.showExample())
        assertEquals(0, source.libraryCalls + source.socialCalls)
        repository.connectAndSettle(HardcoverLogin("fixture"))
        val connected = repository.state.value
        assertFalse(connected.example)
        assertFalse(connected.offersExample)
        assertEquals(source.books, connected.books)
        // Disconnecting offers the example again rather than restoring it.
        repository.disconnect(Source.HARDCOVER)
        assertFalse(repository.state.value.example)
        assertTrue(repository.state.value.offersExample)
        assertTrue(repository.state.value.books.isEmpty())
    }

    @Test fun exampleProfileThatCantBeReadDoesNotShow() = runBlocking {
        readExample = { null }
        assertFalse(repository.showExample())
        assertFalse(repository.state.value.example)
        assertTrue(repository.state.value.offersExample)
    }

    @Test fun buildsWithoutTheExampleProfileAndSavedSourcesDontOfferIt() = runBlocking {
        val without = createRepository(exampleProfile = null).also { it.initialize() }
        assertFalse(without.state.value.offersExample)
        assertFalse(without.showExample())
        // A saved source, even a turned-off one, rules the example out.
        repository.connectAndSettle(HardcoverLogin("fixture"))
        repository.setSourceEnabled(Source.HARDCOVER, false)
        assertFalse(repository.state.value.offersExample)
        assertFalse(repository.showExample())
    }

    @Test fun aConnectionDuringTheExampleReadWins() = runBlocking {
        val reading = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        readExample = { reading.complete(Unit); release.await(); example }
        val shown = async(Dispatchers.IO) { repository.showExample() }
        reading.await()
        repository.connectAndSettle(HardcoverLogin("fixture"))
        release.complete(Unit)
        assertFalse(shown.await())
        assertFalse(repository.state.value.example)
        assertEquals(source.books, repository.state.value.books)
    }
    @Test fun failedRefreshKeepsWholeSnapshotAndBacksOff() = runBlocking {
        repository.connectAndSettle(HardcoverLogin("fixture"))
        val previous = repository.state.value.books
        time += DefaultLibraryRepository.FRESHNESS
        source.failure = SourceFailure(SourceFailure.Kind.RATE_LIMIT, "Do not display this request detail")
        repository.refresh()
        repository.refresh()
        assertEquals(2, source.libraryCalls)
        repository.refresh(manual = true)
        assertEquals(previous, repository.state.value.books)
        assertEquals(3, source.libraryCalls)
        assertTrue(repository.state.value.message!!.contains("five minutes"))
        assertFalse(repository.state.value.message!!.contains("request detail"))
    }
    @Test fun theNextCheckFollowsTheRefreshGates() = runBlocking {
        repository.connectAndSettle(HardcoverLogin("fixture"))
        assertEquals(time + DefaultLibraryRepository.FRESHNESS, repository.state.value.nextSyncs[Source.HARDCOVER])
        // A failed sync a day later waits five minutes for the next one.
        time += DefaultLibraryRepository.FRESHNESS
        source.failure = SourceFailure(SourceFailure.Kind.NETWORK, "Fixture offline")
        repository.refresh()
        assertEquals(time + DefaultLibraryRepository.FAILURE_BACKOFF, repository.state.value.nextSyncs[Source.HARDCOVER])
        // A source that is off never syncs on its own.
        repository.setSourceEnabled(Source.HARDCOVER, false)
        assertNull(repository.state.value.nextSyncs[Source.HARDCOVER])
    }
    @Test fun foregroundFreshnessAndManualCooldownAreDifferent() = runBlocking {
        repository.connectAndSettle(HardcoverLogin("fixture"))
        repository.refresh()
        assertEquals(1, source.libraryCalls)
        repository.refresh(manual = true)
        repository.refresh(manual = true)
        assertEquals(2, source.libraryCalls)
    }
    @Test fun simultaneousRefreshesShareOneRequest() = runBlocking {
        repository.connectAndSettle(HardcoverLogin("fixture"))
        time += DefaultLibraryRepository.FRESHNESS
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        source.beforeLibrary = { started.complete(Unit); release.await() }
        val first = async { repository.refresh() }
        started.await()
        // Starting on the repository's own dispatcher without a dispatch, the second refresh reaches
        // the shared task before this call returns. As a manual refresh it would fetch again on its own.
        val second = async(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) { repository.refresh(manual = true) }
        assertFalse("The second refresh waits for the shared one", second.isCompleted)
        release.complete(Unit)
        first.await(); second.await()
        assertEquals(2, source.libraryCalls)
    }
    @Test fun aReaderChangeDuringALibrarySyncKeepsTheSyncAndSyncsTheNewReader() = runBlocking {
        repository.connectAndSettle(HardcoverLogin("fixture"))
        source.readers = listOf(Reader(8, "first"), Reader(9, "second"))
        val selection = shelfOnly.copy(enabledViews = setOf(Destination.SHELF, Destination.COMPARISON), readerId = 8)
        repository.updatePreferences(selection)
        time += DefaultLibraryRepository.FRESHNESS
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        source.beforeLibrary = { started.complete(Unit); release.await() }
        source.books = listOf(Book(2, "Fictional newer book", isRead = true))
        val refresh = async { repository.refresh() }
        started.await()
        // Undispatched, the change applies before the library request is released.
        val change = async(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) { repository.updatePreferences(selection.copy(readerId = 9)) }
        release.complete(Unit)
        refresh.await(); change.await()
        assertEquals(listOf(2L), repository.state.value.books.map { it.id })
        assertEquals(9L, repository.state.value.preferences.readerId)
        assertTrue(repository.state.value.social!!.readerBooks.containsKey(9))
    }
    @Test fun aConnectionReturnsOnceTheLibraryIsSavedAndItsCoversAndSocialDataFollow() = runBlocking {
        repository.updatePreferences(shelfOnly.copy(enabledViews = setOf(Destination.SHELF, Destination.COMPARISON), readerId = 8))
        val social = CompletableDeferred<Unit>()
        val covers = CompletableDeferred<Unit>()
        val coversStarted = CompletableDeferred<List<Book>>()
        source.beforeRated = { reader -> if (reader == 8L) social.await() }
        artwork.beforePrepare = { configurations ->
            if (configurations.isNotEmpty()) { coversStarted.complete(artwork.prepared.last()); covers.await() }
        }
        assertNotNull("The connection returns before the social sync and covers end",
            withTimeoutOrNull(5_000) { repository.connectHardcover(HardcoverLogin("fixture")) })
        val connected = repository.state.value
        assertEquals(source.books, connected.books)
        assertTrue(connected.isRefreshing)
        assertTrue(connected.isPreparingArtwork)
        // The covers start beside the social sync, as on tvOS, rather than after it.
        assertTrue(withTimeout(5_000) { coversStarted.await() }.any { it.id == source.books.single().id })
        covers.complete(Unit)
        social.complete(Unit)
        repository.settle()
        assertTrue(repository.state.value.social!!.readerBooks.containsKey(8))
    }
    @Test fun aCwaConnectionReturnsOnceTheLibraryIsSavedAndItsCoversFollow() = runBlocking {
        val covers = CompletableDeferred<Unit>()
        artwork.beforePrepare = { configurations -> if (configurations.isNotEmpty()) covers.await() }
        assertNotNull("The connection returns before its covers end",
            withTimeoutOrNull(5_000) { repository.connectCwa("https://cwa.example.org", "reader", "password") })
        assertTrue(repository.state.value.isPreparingArtwork)
        assertFalse(repository.state.value.isRefreshing)
        covers.complete(Unit)
        repository.settle()
    }
    @Test fun aReaderChangeDuringAConnectionsSocialSyncSyncsTheNewReader() = runBlocking {
        source.readers = listOf(Reader(8, "first"), Reader(9, "second"))
        val selection = shelfOnly.copy(enabledViews = setOf(Destination.SHELF, Destination.COMPARISON), readerId = 8)
        repository.updatePreferences(selection)
        val started = CompletableDeferred<Unit>()
        source.beforeRated = { reader -> if (reader == 8L && started.complete(Unit)) awaitCancellation() }
        repository.connectHardcover(HardcoverLogin("fixture"))
        started.await()
        // The change cancels the old reader's request instead of waiting for it.
        repository.updatePreferences(selection.copy(readerId = 9))
        repository.settle()
        assertFalse(repository.state.value.configurations.single().requiresVerification)
        assertTrue(repository.state.value.social!!.readerBooks.containsKey(9))
    }
    @Test fun socialRequestThatRejectsTheLoginAsksToReconnect() = runBlocking {
        repository.connectAndSettle(HardcoverLogin("fixture"))
        repository.updatePreferences(shelfOnly.copy(enabledViews = setOf(Destination.SHELF, Destination.FOLLOWING)))
        assertNotNull(repository.state.value.social)
        source.socialFailure = SourceFailure(SourceFailure.Kind.AUTHENTICATION, "private fixture detail")
        time += DefaultLibraryRepository.FRESHNESS
        repository.refresh()
        assertTrue(repository.state.value.configurations.single().requiresVerification)
        assertNull(repository.state.value.social)
        assertFalse(repository.state.value.message!!.contains("private fixture detail"))
        assertEquals(HardcoverLogin("fixture").encoded(), credentials.values[Source.HARDCOVER])
        // The source now skips syncs until the same account reconnects.
        val calls = source.libraryCalls
        time += DefaultLibraryRepository.FRESHNESS
        repository.refresh()
        assertEquals(calls, source.libraryCalls)
    }
    @Test fun disconnectCancelsOldRefreshWithoutRepopulatingAccount() = runBlocking {
        repository.connectAndSettle(HardcoverLogin("fixture"))
        time += DefaultLibraryRepository.FRESHNESS
        val started = CompletableDeferred<Unit>()
        source.beforeLibrary = { started.complete(Unit); awaitCancellation() }
        val refresh = async { repository.refresh() }
        started.await()
        repository.disconnect(Source.HARDCOVER)
        refresh.await()
        assertTrue(repository.state.value.configurations.isEmpty())
        assertNull(credentials.read(Source.HARDCOVER))
        assertTrue(Source.HARDCOVER in artwork.invalidated)
    }
    @Test fun disconnectStopsABlockedSocialRequestAndTheRefreshQueuedBehindIt() = runBlocking {
        repository.connectAndSettle(HardcoverLogin("fixture"))
        repository.updatePreferences(shelfOnly.copy(enabledViews = setOf(Destination.SHELF, Destination.COMPARISON), readerId = 8))
        val started = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        source.beforeRated = { reader ->
            if (reader == 8L) { started.complete(Unit); try { awaitCancellation() } finally { stopped.complete(Unit) } }
        }
        val refresh = async { repository.refresh(manual = true) }
        started.await()
        // The running task's social sync has started, so this one is queued behind it.
        val queued = async(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) { repository.refresh(socialOnly = true) }
        repository.disconnect(Source.HARDCOVER)
        assertNotNull("The old account's reader request stops", withTimeoutOrNull(5_000) { stopped.await() })
        refresh.await(); queued.await()
        assertTrue(repository.state.value.configurations.isEmpty())
    }
    @Test fun disconnectStopsCoverPreparationsInsteadOfWaitingForThem() = runBlocking {
        repository.connectAndSettle(HardcoverLogin("fixture"))
        // A relaunch whose first preparation downloads the account's covers, as after Android
        // cleared the app's cache; the downloads last until something cancels them.
        val downloading = CompletableDeferred<Unit>()
        artwork.beforePrepare = { configurations ->
            if (configurations.any { it.source == Source.HARDCOVER }) { downloading.complete(Unit); awaitCancellation() }
        }
        val restarted = createRepository()
        val opening = async(Dispatchers.IO) { restarted.initialize() }
        downloading.await()
        // A year chosen meanwhile starts a second preparation behind that one: undispatched on the
        // same dispatcher, the call launches it before `async` returns.
        val choosing = async(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) { restarted.selectReviewYear(2024) }
        assertNotNull("Disconnect stops the cover downloads instead of waiting for them",
            withTimeoutOrNull(5_000) { restarted.disconnect(Source.HARDCOVER) })
        opening.await(); choosing.await()
        assertTrue(restarted.state.value.configurations.isEmpty())
        // The waiting preparation ended before it started, which turns the indicator off too.
        assertFalse(restarted.state.value.isPreparingArtwork)
    }
    @Test fun anAccountChangeCancelsEveryRefreshTaskAndWaitsForThemToEnd() = runBlocking {
        repository.connectAndSettle(HardcoverLogin("fixture"))
        repository.updatePreferences(shelfOnly.copy(enabledViews = setOf(Destination.SHELF, Destination.COMPARISON), readerId = 8))
        time += DefaultLibraryRepository.FRESHNESS
        val held = HeldRequest()
        source.beforeRated = { reader -> if (reader == 8L) held.hold() }
        val running = async { repository.refresh() }
        held.started.await()
        // The running task's social sync has started, so this task waits for that task to end.
        val queued = async(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) { repository.refresh(socialOnly = true) }
        val requests = source.ratedCalls.size
        // Turning on a source that is on changes no data, so only the change's cancellation stops the tasks.
        val change = async(Dispatchers.IO) { repository.setSourceEnabled(Source.HARDCOVER, true) }
        held.assertCancelledAndAwaitedBy(change)
        running.await(); queued.await()
        assertEquals("The queued task never syncs", requests, source.ratedCalls.size)
        // The queued task ended before it started, which turns the indicator off too.
        assertFalse(repository.state.value.isRefreshing)
    }
    @Test fun aLaterAccountChangeStopsAConnectionsSocialSyncAndWaitsForIt() = runBlocking {
        repository.updatePreferences(shelfOnly.copy(enabledViews = setOf(Destination.SHELF, Destination.COMPARISON), readerId = 8))
        val held = HeldRequest()
        source.beforeRated = { reader -> if (reader == 8L) held.hold() }
        repository.connectHardcover(HardcoverLogin("fixture"))
        held.started.await()
        // A refresh meanwhile shares the connection's social sync rather than starting another.
        val refresh = async(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) { repository.refresh() }
        held.assertCancelledAndAwaitedBy(async(Dispatchers.IO) { repository.disconnect(Source.HARDCOVER) })
        refresh.await()
        assertEquals(listOf(7L, 8L), source.ratedCalls)
        assertTrue(repository.state.value.configurations.isEmpty())
        assertFalse(repository.state.value.isRefreshing)
    }

    /** A request that the first [hold] keeps open until cancelled, and that then takes until [end] to finish. */
    private class HeldRequest {
        val started = CompletableDeferred<Unit>()
        private val stopping = CompletableDeferred<Unit>()
        private val end = CompletableDeferred<Unit>()
        suspend fun hold() {
            if (!started.complete(Unit)) return
            try { awaitCancellation() } finally { stopping.complete(Unit); withContext(NonCancellable) { end.await() } }
        }
        /** Asserts that `change` cancels the held request and returns only after the request has finished. */
        suspend fun assertCancelledAndAwaitedBy(change: Deferred<Unit>) {
            try {
                assertNotNull("The change cancels the held request", withTimeoutOrNull(5_000) { stopping.await() })
                assertNull("The change waits for the request to finish", withTimeoutOrNull(500) { change.await() })
            } finally {
                // Also after a failure, so the test's other coroutines can end.
                end.complete(Unit)
            }
            change.await()
        }
    }
    @Test fun disconnectThatCannotRemoveTheLoginStillRevokesItAndInvalidatesArtwork() = runBlocking {
        repository.connectAndSettle(HardcoverLogin("fixture-access-1", "fixture-refresh-1", time + 7 * DAY))
        credentials.removeFailure = java.io.IOException("Fixture vault file stays")
        repository.disconnect(Source.HARDCOVER)
        assertEquals("The saved Hardcover login could not be removed.", repository.state.value.message)
        assertEquals(listOf("fixture-refresh-1"), revoked)
        assertTrue(Source.HARDCOVER in artwork.invalidated)
        assertTrue(repository.state.value.configurations.isEmpty())
        // With no source left, the example profile is offered again; the saved reader is cleared.
        assertTrue(repository.state.value.offersExample)
        assertNull(preferences.preferences.value.readerId)
    }
    @Test fun syncsPassTheAccountsLastBooksSoTheirCoversStay() = runBlocking {
        repository.connectAndSettle(HardcoverLogin("fixture"))
        assertEquals(listOf(emptyList<Book>()), source.previousLibraries)
        time += DefaultLibraryRepository.FRESHNESS
        repository.refresh()
        assertEquals(source.books.map { it.id }, source.previousLibraries.last().map { it.id })
        assertEquals(source.books.map { it.coverUrl }, source.previousLibraries.last().map { it.coverUrl })
    }
    @Test fun keptCoversStayWithTheirOwnAccount() = runBlocking {
        // Another account replacing a saved one, whose snapshot is still there, starts without its covers, as on tvOS.
        repository.connectAndSettle(HardcoverLogin("fixture"))
        source.reader = Reader(99, "another")
        repository.connectAndSettle(HardcoverLogin("fixture-another"))
        assertEquals(emptyList<Book>(), source.previousLibraries.last())
        // So does a connection that ends the example profile, whose covers are never the account's.
        repository.disconnect(Source.HARDCOVER)
        readExample = { ExampleProfile(listOf(Book(501, "The Moth Cartographer", coverUrl = "https://covers.test/moth.jpg", isRead = true)), emptyList()) }
        assertTrue(repository.showExample())
        repository.connectAndSettle(HardcoverLogin("fixture"))
        assertEquals(emptyList<Book>(), source.previousLibraries.last())
    }
    @Test fun reconnectingTheSameAccountKeepsItsCoversAndAnotherAccountDeletesThem() = runBlocking {
        repository.connectAndSettle(HardcoverLogin("fixture"))
        repository.connectCwa("https://books.example.org", "reader", "password")
        repository.settle()
        artwork.invalidated.clear()
        // Hardcover rejects the login, and the reader signs in again with the same account.
        source.failure = SourceFailure(SourceFailure.Kind.AUTHENTICATION, "Fixture login ended")
        time += DefaultLibraryRepository.FRESHNESS
        repository.refresh()
        assertTrue(repository.state.value.hardcoverNeedsReconnect)
        source.failure = null
        repository.connectAndSettle(HardcoverLogin("same fixture"))
        repository.connectCwa("https://books.example.org", "reader", "new-password")
        repository.settle()
        assertEquals(emptyList<Source>(), artwork.invalidated)
        // Another account's connection deletes the previous account's covers, protected CWA covers included.
        source.reader = Reader(99, "another")
        repository.connectAndSettle(HardcoverLogin("another fixture"))
        repository.connectCwa("https://books.example.org", "another-reader", "password")
        repository.settle()
        assertEquals(listOf(Source.HARDCOVER, Source.CWA), artwork.invalidated)
    }
    @Test fun endingTheExampleForgetsTheYearAndShelfFilterItsCoversFollowed() = runBlocking {
        val newer = Book(1, "Fictional newer book", "Rae Linden", finishedDate = "2025-05-01", isRead = true)
        val older = Book(2, "Fictional older book", "Wren Halloway", finishedDate = "2024-05-01", isRead = true)
        source.books = listOf(newer, older)
        repository.updatePreferences(shelfOnly.copy(enabledViews = setOf(Destination.SHELF, Destination.YEAR_IN_REVIEW), count = 1))
        readExample = { ExampleProfile(listOf(Book(501, "The Moth Cartographer", "Wren Halloway", finishedDate = "2024-03-04", isRead = true)), emptyList()) }
        assertTrue(repository.showExample())
        repository.filterShelf(ShelfFilter.Author("Wren Halloway"))
        repository.selectReviewYear(2024)
        repository.connectAndSettle(HardcoverLogin("fixture"))
        // The one-book shelf and the latest year hold only the newer book; the example's author and year would add the older one.
        assertEquals(listOf(newer.id), artwork.prepared.last().map { it.id }.filter { it in setOf(newer.id, older.id) })
    }
    @Test fun linksTheTvNoLongerKeepsAreRevoked() = runBlocking {
        repository.connectAndSettle(HardcoverLogin("fixture-access-1", "fixture-refresh-1", time + 7 * DAY))
        assertTrue(revoked.isEmpty())
        // Reconnecting the same account replaces the saved link.
        repository.connectAndSettle(HardcoverLogin("fixture-access-2", "fixture-refresh-2", time + 7 * DAY))
        assertEquals(listOf("fixture-refresh-1"), revoked)
        repository.disconnect(Source.HARDCOVER)
        assertEquals(listOf("fixture-refresh-1", "fixture-refresh-2"), revoked)
        // A link whose sync fails is never installed, so nothing keeps it.
        source.failure = SourceFailure(SourceFailure.Kind.NETWORK, "Fixture offline")
        try { repository.connectHardcover(HardcoverLogin("fixture-access-3", "fixture-refresh-3", time + 7 * DAY)); fail("Expected the connection to fail") }
        catch (_: SourceFailure) { }
        assertEquals("fixture-refresh-3", revoked.last())
        assertNull(credentials.read(Source.HARDCOVER))
    }

    /** Connects a renewable login whose access token expires in a week, then moves the clock until it is due for renewal. */
    private suspend fun connectRenewableLogin(repository: DefaultLibraryRepository) {
        repository.initialize()
        repository.connectAndSettle(HardcoverLogin("fixture-access-1", "fixture-refresh-1", time + 7 * DAY))
        time += 6 * DAY
    }

    @Test fun syncRenewsADueLoginSavesItAndUsesTheNewToken() = runBlocking {
        val spent = mutableListOf<String>()
        val renewing = createRepository { refresh -> spent += refresh; HardcoverLogin("fixture-access-2", "fixture-refresh-2", time + 7 * DAY) }
        connectRenewableLogin(renewing)
        renewing.refresh()
        assertEquals(listOf("fixture-refresh-1"), spent)
        assertEquals(listOf("fixture-access-1", "fixture-access-2"), source.libraryTokens)
        assertEquals(HardcoverLogin("fixture-access-2", "fixture-refresh-2", time + 7 * DAY), HardcoverLogin.decode(credentials.values.getValue(Source.HARDCOVER)))
        assertFalse(renewing.state.value.configurations.single().requiresVerification)
    }

    @Test fun anEndedLoginAsksToReconnectAndStaysSaved() = runBlocking {
        val renewing = createRepository()
        connectRenewableLogin(renewing)
        val saved = credentials.values.getValue(Source.HARDCOVER)
        renewing.refresh()
        assertTrue(renewing.state.value.configurations.single().requiresVerification)
        assertEquals(listOf("fixture-access-1"), source.libraryTokens)
        assertEquals(saved, credentials.values[Source.HARDCOVER])
    }

    @Test fun aRenewalThatFailsOnTheNetworkKeepsSyncingWithTheCurrentToken() = runBlocking {
        val renewing = createRepository { throw SourceFailure(SourceFailure.Kind.NETWORK, "Fixture network failure") }
        connectRenewableLogin(renewing)
        renewing.refresh()
        assertEquals(listOf("fixture-access-1", "fixture-access-1"), source.libraryTokens)
        assertFalse(renewing.state.value.configurations.single().requiresVerification)
        assertNull(renewing.state.value.message)
    }

    @Test fun vaultThatStaysUnreadableAsksToReconnectAndTheNewLoginReplacesIt() = runBlocking {
        repository.connectAndSettle(HardcoverLogin("fixture"))
        credentials.readFailure = java.io.IOException("Fictional vault failure")
        time += DefaultLibraryRepository.FRESHNESS
        repository.refresh()
        // One failure may pass, such as right after boot, so the source keeps syncing and its login stays saved.
        assertFalse(repository.state.value.configurations.single().requiresVerification)
        assertTrue(repository.state.value.message!!.contains("couldn't read the saved Hardcover login"))
        time += DefaultLibraryRepository.FAILURE_BACKOFF
        repository.refresh()
        assertTrue(repository.state.value.configurations.single().requiresVerification)
        assertEquals(HardcoverLogin("fixture").encoded(), credentials.values[Source.HARDCOVER])
        // Reconnecting reads the old login for rollback; an unreadable one doesn't stop the new login.
        repository.connectAndSettle(HardcoverLogin("same fixture"))
        assertFalse(repository.state.value.configurations.single().requiresVerification)
        assertEquals(HardcoverLogin("same fixture").encoded(), credentials.values[Source.HARDCOVER])
        // The new login starts a new count, so one failed read doesn't ask again.
        credentials.readFailure = java.io.IOException("Fictional vault failure")
        time += DefaultLibraryRepository.FRESHNESS
        repository.refresh()
        assertFalse(repository.state.value.configurations.single().requiresVerification)
    }
    @Test fun socialSyncAsksToReconnectWhenTheVaultStaysUnreadable() = runBlocking {
        repository.connectAndSettle(HardcoverLogin("fixture"))
        repository.updatePreferences(shelfOnly.copy(enabledViews = setOf(Destination.SHELF, Destination.FOLLOWING)))
        assertNotNull(repository.state.value.social)
        credentials.readFailure = java.io.IOException("Fictional vault failure")
        time += DefaultLibraryRepository.FRESHNESS
        // The library and social syncs of one refresh count as one failed read.
        repository.refresh()
        assertFalse(repository.state.value.configurations.single().requiresVerification)
        // A social-only refresh, such as after a view change, is the next sync.
        repository.refresh(socialOnly = true)
        assertTrue(repository.state.value.configurations.single().requiresVerification)
        assertNull(repository.state.value.social)
        assertEquals(HardcoverLogin("fixture").encoded(), credentials.values[Source.HARDCOVER])
    }
    @Test fun socialSyncAsksToReconnectWhenHardcoverEndedTheLogin() = runBlocking {
        val renewing = createRepository()
        connectRenewableLogin(renewing)
        val saved = credentials.values.getValue(Source.HARDCOVER)
        // Turning on a view syncs only social data, with the library still fresh.
        renewing.updatePreferences(shelfOnly.copy(enabledViews = setOf(Destination.SHELF, Destination.FOLLOWING)))
        assertTrue(renewing.state.value.configurations.single().requiresVerification)
        assertEquals(listOf("fixture-access-1"), source.libraryTokens)
        assertEquals(0, source.socialCalls)
        assertEquals(saved, credentials.values[Source.HARDCOVER])
    }
    @Test fun loginNeedingVerificationReconnectsOnlyItsOwnAccount() = runBlocking {
        repository.connectAndSettle(HardcoverLogin("fixture"))
        // The saved login now belongs to another reader, so sync marks the source for verification.
        source.reader = Reader(99, "different")
        repository.refresh(manual = true)
        assertTrue(repository.state.value.configurations.single().requiresVerification)
        // Sync skips it, even after the manual cooldown and with its own reader signed in again.
        source.reader = Reader(7, "fictional")
        time += DefaultLibraryRepository.MANUAL_COOLDOWN
        val before = source.libraryCalls
        repository.refresh(manual = true)
        assertEquals(before, source.libraryCalls)
        assertTrue(repository.state.value.configurations.single().requiresVerification)
        source.reader = Reader(99, "different")
        // The sign-in shows the connection's own failure where the reader asked to connect.
        val mismatch = try { repository.connectHardcover(HardcoverLogin("different fixture")); null } catch (failure: SourceFailure) { failure }
        assertTrue("Expected account mismatch", mismatch?.message.orEmpty().contains("different account"))
        assertEquals("7", repository.state.value.configurations.single().accountId)
        source.reader = Reader(7, "same")
        repository.connectAndSettle(HardcoverLogin("same fixture"))
        assertFalse(repository.state.value.configurations.single().requiresVerification)
    }
    @Test fun socialIsFetchedOnlyWhenEnabled() = runBlocking {
        repository.connectAndSettle(HardcoverLogin("fixture"))
        assertEquals(0, source.socialCalls)
        repository.updatePreferences(shelfOnly.copy(enabledViews = setOf(Destination.SHELF, Destination.FOLLOWING)))
        assertEquals(2, source.socialCalls)
        assertNotNull(repository.state.value.social)
    }
    @Test fun changedAccountDuringRefreshRequiresReconnectAndSkipsSocial() = runBlocking {
        repository.connectAndSettle(HardcoverLogin("fixture"))
        val before = repository.state.value.books
        source.reader = Reader(99, "unexpected")
        time += DefaultLibraryRepository.FRESHNESS
        repository.refresh()
        assertTrue(repository.state.value.configurations.single().requiresVerification)
        assertEquals(before, repository.state.value.books)
        assertEquals(1, source.libraryCalls)
        assertNull(repository.state.value.social)
    }
    @Test fun permissionRevocationDropsPreviouslyCachedSocialData() = runBlocking {
        repository.connectAndSettle(HardcoverLogin("fixture"))
        repository.updatePreferences(shelfOnly.copy(enabledViews = setOf(Destination.SHELF, Destination.FOLLOWING)))
        assertNotNull(repository.state.value.social)
        source.socialFailure = SourceFailure(SourceFailure.Kind.PERMISSION, "private response detail")
        time += DefaultLibraryRepository.FRESHNESS
        repository.refresh()
        assertNull(repository.state.value.social)
        assertFalse(repository.state.value.books.isEmpty())
        val calls = source.socialCalls
        repository.refresh()
        assertEquals(calls, source.socialCalls)
        assertNull(repository.state.value.social)
    }
    @Test fun failedReplacementPreservesPreviousAccountAndCredentials() = runBlocking {
        repository.connectAndSettle(HardcoverLogin("fixture"))
        source.failure = SourceFailure(SourceFailure.Kind.AUTHENTICATION, "private fixture detail")
        source.reader = Reader(99, "replacement")
        try { repository.connectHardcover(HardcoverLogin("replacement fixture")); fail("Expected connection failure") }
        catch (failure: SourceFailure) { assertFalse(failure.message!!.contains("private fixture detail")) }
        assertEquals("7", repository.state.value.configurations.single().accountId)
        assertEquals(HardcoverLogin("fixture").encoded(), credentials.read(Source.HARDCOVER))
        // A failed connection starts no follow-up work, so both indicators turn off.
        assertFalse(repository.state.value.isRefreshing)
        assertFalse(repository.state.value.isPreparingArtwork)
    }
    @Test fun cancellationWhileReadingTheOldLoginStopsTheReplacement() = runBlocking {
        repository.connectAndSettle(HardcoverLogin("fixture"))
        credentials.readFailure = CancellationException("Fictional cancellation")
        try { repository.connectHardcover(HardcoverLogin("same fixture")); fail("Expected cancellation") }
        catch (_: CancellationException) { }
        assertEquals(HardcoverLogin("fixture").encoded(), credentials.values[Source.HARDCOVER])
        assertFalse(repository.state.value.configurations.single().requiresVerification)
    }
    @Test fun unfollowedReaderIsRemovedFromSelectionAndSocialSnapshots() = runBlocking {
        repository.connectAndSettle(HardcoverLogin("fixture"))
        val selection = shelfOnly.copy(enabledViews = setOf(Destination.SHELF, Destination.COMPARISON), readerId = 8)
        repository.updatePreferences(selection)
        assertTrue(repository.state.value.social!!.readerBooks.containsKey(8))
        source.readers = emptyList()
        time += DefaultLibraryRepository.FRESHNESS
        repository.refresh()
        assertNull(repository.state.value.preferences.readerId)
        assertTrue(repository.state.value.social!!.readerBooks.isEmpty())
        assertTrue(repository.state.value.social!!.readerSyncedAt.isEmpty())
    }
    @Test fun comparisonViewsDefaultToTheFirstFollowedReader() = runBlocking {
        repository.connectAndSettle(HardcoverLogin("fixture"))
        source.readers = listOf(Reader(8, "first"), Reader(9, "second"))
        repository.updatePreferences(shelfOnly.copy(enabledViews = setOf(Destination.SHELF, Destination.SHARED)))
        assertEquals(8L, repository.state.value.preferences.readerId)
        assertEquals(listOf(7L, 8L), source.ratedCalls)
        assertTrue(repository.state.value.social!!.readerBooks.containsKey(8))
    }
    @Test fun ownerPhotoLoadsOnlyForTheVerifiedAccount() = runBlocking {
        repository.connectAndSettle(HardcoverLogin("fixture"))
        repository.updatePreferences(shelfOnly.copy(enabledViews = setOf(Destination.SHELF, Destination.FOLLOWING)))
        assertEquals("https://images.test/owner.jpg", repository.state.value.owner?.avatarUrl)
        source.owner = Reader(99, "someone-else")
        time += DefaultLibraryRepository.FRESHNESS
        repository.refresh()
        assertNull(repository.state.value.owner)
    }
    @Test fun theSavedProfileOutlivesARejectedLoginAndRelaunchUntilDisconnect() = runBlocking {
        repository.connectAndSettle(HardcoverLogin("fixture"))
        repository.updatePreferences(shelfOnly.copy(enabledViews = setOf(Destination.SHELF, Destination.FOLLOWING)))
        source.failure = SourceFailure(SourceFailure.Kind.AUTHENTICATION, "private fixture detail")
        time += DefaultLibraryRepository.FRESHNESS
        repository.refresh()
        val rejected = repository.state.value
        assertTrue(rejected.hardcoverNeedsReconnect)
        assertNull(rejected.social)
        assertEquals("https://images.test/owner.jpg", rejected.owner?.avatarUrl)
        assertEquals("The Hardcover login is invalid or expired.", rejected.message)
        val restarted = createRepository()
        restarted.initialize()
        assertEquals(rejected.owner, restarted.state.value.owner)
        assertTrue(restarted.state.value.hardcoverNeedsReconnect)
        repository.disconnect(Source.HARDCOVER)
        assertNull(repository.state.value.owner)
        assertFalse(repository.state.value.hardcoverNeedsReconnect)
    }
    @Test fun readerSelectionCancelsOldResponseBeforePublishing() = runBlocking {
        repository.connectAndSettle(HardcoverLogin("fixture"))
        source.readers = listOf(Reader(8, "old"), Reader(9, "new"))
        val started = CompletableDeferred<Unit>()
        source.beforeRated = { reader -> if (reader == 8L) { started.complete(Unit); awaitCancellation() } }
        val selection = shelfOnly.copy(enabledViews = setOf(Destination.SHELF, Destination.COMPARISON), readerId = 8)
        val first = async { repository.updatePreferences(selection) }
        started.await()
        repository.updatePreferences(selection.copy(readerId = 9))
        first.await()
        assertEquals(9L, repository.state.value.preferences.readerId)
        assertFalse(repository.state.value.social!!.readerBooks.containsKey(8))
        assertTrue(repository.state.value.social!!.readerBooks.containsKey(9))
    }
    @Test fun feedFailureDoesNotBlockComparisonLibraries() = runBlocking {
        repository.connectAndSettle(HardcoverLogin("fixture"))
        source.activitiesFailure = SourceFailure(SourceFailure.Kind.NETWORK, "private fixture detail")
        repository.updatePreferences(Preferences(readerId = 8))
        val state = repository.state.value
        assertEquals(listOf(7L, 8L), source.ratedCalls)
        assertEquals(1, state.social!!.ownBooks.size)
        assertEquals(1, state.social.readerBooks[8]!!.size)
        // A failed feed shows in Settings → Sources and makes Feed say it couldn't load, never a dialog.
        assertEquals(1, state.socialFailures.size)
        assertFalse(state.socialFailures.toString().contains("private fixture detail"))
        assertTrue(state.socialLoadFailed)
        assertNull(state.message)
        repository.refresh()
        assertEquals(1, source.activitiesCalls)
        assertEquals(listOf(7L, 8L), source.ratedCalls)
    }
    @Test fun deniedFeedDoesNotRemovePermittedComparisonData() = runBlocking {
        repository.connectAndSettle(HardcoverLogin("fixture"))
        repository.updatePreferences(Preferences(readerId = 8))
        source.activitiesFailure = SourceFailure(SourceFailure.Kind.PERMISSION, "private fixture detail")
        time += DefaultLibraryRepository.FRESHNESS
        repository.refresh()
        val state = repository.state.value
        assertTrue(state.social!!.activities.isEmpty())
        assertEquals(0L, state.social.activitiesSyncedAt)
        assertFalse(state.social.ownBooks.isEmpty())
        assertFalse(state.social.readerBooks[8]!!.isEmpty())
        assertEquals(listOf("Bookworms needs permission to see the readers you follow. Disconnect Hardcover, then connect it again to allow it."), state.socialFailures)
        // A missing permission is a connection problem, not a failed load.
        assertFalse(state.socialLoadFailed)
    }
    @Test fun deniedReaderLibrarySavesAsEmptyWithoutAMessage() = runBlocking {
        repository.connectAndSettle(HardcoverLogin("fixture"))
        repository.updatePreferences(Preferences(readerId = 8))
        assertFalse(repository.state.value.social!!.readerBooks[8]!!.isEmpty())
        source.ratedFailures[8] = SourceFailure(SourceFailure.Kind.PERMISSION, "private fixture detail")
        time += DefaultLibraryRepository.FRESHNESS
        repository.refresh()
        val state = repository.state.value
        assertEquals(emptyList<RatedBook>(), state.social!!.readerBooks[8])
        assertEquals(time, state.social.readerSyncedAt[8])
        assertTrue(state.socialFailures.isEmpty())
        assertNull(state.message)
        // The empty library waits for its daily gate instead of the failure backoff.
        val calls = source.ratedCalls.size
        time += DefaultLibraryRepository.FAILURE_BACKOFF
        repository.refresh()
        assertEquals(calls, source.ratedCalls.size)
    }
    @Test fun friendsPicksSyncsUpToTenReadersAndTurningItOffPrunesThemWithoutADownload() = runBlocking {
        repository.connectAndSettle(HardcoverLogin("fixture"))
        source.readers = (8L..19L).map { Reader(it, "reader$it") }
        val views = setOf(Destination.SHELF, Destination.COMPARISON, Destination.FRIENDS_PICKS)
        repository.updatePreferences(shelfOnly.copy(enabledViews = views, readerId = 8))
        // Following, the feed, the reader's own library, then the selected reader and the first ten followed readers without feed activity.
        assertEquals(1, source.activitiesCalls)
        assertEquals(listOf(7L) + (8L..17L), source.ratedCalls)
        assertEquals((8L..17L).toSet(), repository.state.value.social!!.readerBooks.keys)
        // Reader 8 is still fresh, so turning Friends' Picks off only drops the other libraries.
        repository.updatePreferences(shelfOnly.copy(enabledViews = views - Destination.FRIENDS_PICKS, readerId = 8))
        assertEquals(listOf(7L) + (8L..17L), source.ratedCalls)
        assertEquals(setOf(8L), repository.state.value.social!!.readerBooks.keys)
        assertEquals(setOf(8L), repository.state.value.social!!.readerSyncedAt.keys)
        // With no social view on, no reader library remains.
        repository.updatePreferences(shelfOnly.copy(readerId = 8))
        assertTrue(repository.state.value.social!!.readerBooks.isEmpty())
        assertTrue(repository.state.value.social!!.readerSyncedAt.isEmpty())
    }
    @Test fun picksOnlyReaderKeepsHighRatingsAndComparisonDownloadsItsFullLibrary() = runBlocking {
        repository.connectAndSettle(HardcoverLogin("fixture"))
        source.rated = listOf(
            RatedBook(Book(1, "Fictional loved book"), rating = 4.5, review = Review("A fictional review.")),
            RatedBook(Book(2, "Fictional middling book"), rating = 3.0),
        )
        repository.updatePreferences(shelfOnly.copy(enabledViews = setOf(Destination.SHELF, Destination.FRIENDS_PICKS)))
        val picksOnly = repository.state.value.social!!
        assertEquals(listOf(1L), picksOnly.readerBooks.getValue(8).map { it.book.id })
        assertNull(picksOnly.readerBooks.getValue(8).single().review)
        assertEquals(setOf(8L), picksOnly.pickOnlyReaders)
        // Reader 8's daily gate is fresh, but Compare Shelves needs every rating.
        repository.updatePreferences(shelfOnly.copy(enabledViews = setOf(Destination.SHELF, Destination.COMPARISON, Destination.FRIENDS_PICKS), readerId = 8))
        assertEquals(listOf(7L, 8L, 8L), source.ratedCalls)
        val full = repository.state.value.social!!
        assertEquals(listOf(1L, 2L), full.readerBooks.getValue(8).map { it.book.id })
        assertTrue(full.pickOnlyReaders.isEmpty())
    }
    @Test fun pickReaderFailureClearsWhenThatReaderLeavesTheSyncedSet() = runBlocking {
        repository.connectAndSettle(HardcoverLogin("fixture"))
        source.readers = listOf(Reader(8, "kept"), Reader(9, "unfollowed"))
        source.ratedFailures[9] = SourceFailure(SourceFailure.Kind.NETWORK, "private fixture detail")
        repository.updatePreferences(shelfOnly.copy(enabledViews = setOf(Destination.SHELF, Destination.FRIENDS_PICKS)))
        assertEquals(1, repository.state.value.socialFailures.size)
        assertFalse(repository.state.value.socialLoadFailed)
        source.readers = listOf(Reader(8, "kept"))
        time += DefaultLibraryRepository.FRESHNESS
        repository.refresh()
        assertTrue(repository.state.value.socialFailures.isEmpty())
    }
    @Test fun failedIgnoredShelfFailsTheOwnLibraryInsteadOfReadingAsEmpty() = runBlocking {
        repository.connectAndSettle(HardcoverLogin("fixture"))
        source.ignoredFailure = SourceFailure(SourceFailure.Kind.NETWORK, "private fixture detail")
        repository.updatePreferences(shelfOnly.copy(enabledViews = setOf(Destination.SHELF, Destination.FRIENDS_PICKS)))
        // Reader 8 rated book 1 highly, but without the Ignored shelf no pick can show.
        assertEquals(0L, repository.state.value.social!!.ownBooksSyncedAt)
        assertTrue(LibraryRules.friendPicks(repository.state.value.social!!).isEmpty())
        assertEquals(1, repository.state.value.socialFailures.size)
        source.ignoredFailure = null
        source.ignored = setOf(1)
        time += DefaultLibraryRepository.FRESHNESS
        repository.refresh()
        val synced = repository.state.value.social!!
        assertEquals(setOf(1L), synced.ignoredBooks)
        // A later failure keeps the previous library and Ignored shelf together.
        source.ignoredFailure = SourceFailure(SourceFailure.Kind.NETWORK, "private fixture detail")
        time += DefaultLibraryRepository.FRESHNESS
        repository.refresh()
        assertEquals(synced.ownBooksSyncedAt, repository.state.value.social!!.ownBooksSyncedAt)
        assertEquals(setOf(1L), repository.state.value.social!!.ignoredBooks)
        assertTrue(LibraryRules.friendPicks(repository.state.value.social!!).isEmpty())
    }
    @Test fun failedSeriesRequestKeepsTheSameAccountsSeriesQuietly() = runBlocking {
        source.books = listOf(Book(1, "Fictional series book", isRead = true, seriesMemberships = listOf(SeriesMembership(5, "Fictional cycle", 1.0))))
        source.series = listOf(SeriesInfo(5, "Fictional cycle", listOf(SeriesInfo.SeriesBook(1, "Fictional series book", 1.0), SeriesInfo.SeriesBook(2, "Fictional sequel", 2.0))))
        repository.connectAndSettle(HardcoverLogin("fixture"))
        assertEquals(setOf(5L), repository.state.value.series.keys)
        source.seriesFailure = SourceFailure(SourceFailure.Kind.NETWORK, "private fixture detail")
        time += DefaultLibraryRepository.FRESHNESS
        repository.refresh()
        assertEquals(2, source.libraryCalls)
        assertNull(repository.state.value.message)
        val restarted = createRepository()
        restarted.initialize()
        assertEquals(source.series, restarted.state.value.series.values.toList())
        // Another account never inherits the previous account's series.
        source.reader = Reader(99, "another")
        repository.connectAndSettle(HardcoverLogin("another fixture"))
        assertTrue(repository.state.value.series.isEmpty())
    }
    @Test fun newReaderDoesNotInheritPreviousReadersFailureBackoff() = runBlocking {
        repository.connectAndSettle(HardcoverLogin("fixture"))
        source.readers = listOf(Reader(8, "old"), Reader(9, "new"))
        source.ratedFailures[8] = SourceFailure(SourceFailure.Kind.NETWORK, "private fixture detail")
        val selection = shelfOnly.copy(enabledViews = setOf(Destination.SHELF, Destination.COMPARISON, Destination.SHARED), readerId = 8)
        repository.updatePreferences(selection)
        assertEquals(1, repository.state.value.socialFailures.size)
        repository.updatePreferences(selection.copy(readerId = 9))
        val state = repository.state.value
        assertEquals(listOf(7L, 8L, 9L), source.ratedCalls)
        assertFalse(state.social!!.readerBooks.containsKey(8))
        assertFalse(state.social.readerBooks[9]!!.isEmpty())
        assertTrue(state.socialFailures.isEmpty())
    }
    @Test fun failedReaderRefreshPreservesCompleteSharedLibrary() = runBlocking {
        repository.connectAndSettle(HardcoverLogin("fixture"))
        repository.updatePreferences(Preferences(readerId = 8))
        val before = repository.state.value.social!!.readerBooks[8]
        source.ratedFailures[8] = SourceFailure(SourceFailure.Kind.INVALID_DATA, "private fixture detail")
        time += DefaultLibraryRepository.FRESHNESS
        repository.refresh()
        assertEquals(before, repository.state.value.social!!.readerBooks[8])
        assertEquals(1, LibraryRules.shared(repository.state.value.social!!.ownBooks, before!!).size)
    }
    @Test fun artworkPreparationCannotMixOldServerWithNewCredential() = runBlocking {
        repository.connectCwa("https://old.example.org", "old-reader", "old-password")
        repository.settle()
        val started = CompletableDeferred<Unit>()
        var observed: Pair<String, String?>? = null
        var first = true
        artwork.beforePrepare = { configurations ->
            val config = configurations.firstOrNull { it.source == Source.CWA }
            if (first && config?.server == "https://old.example.org") {
                first = false
                started.complete(Unit)
                // The account change cancels this preparation, then waits for it to end before replacing the vault.
                try { awaitCancellation() } finally { observed = config.server to credentials.read(Source.CWA) }
            }
        }
        val preparing = async { repository.updatePreferences(shelfOnly.copy(count = 19)) }
        started.await()
        val replacing = async { repository.connectCwa("https://new.example.org", "new-reader", "new-password") }
        preparing.await(); replacing.await()
        assertEquals("https://old.example.org" to "old-password", observed)
        assertEquals("new-password", credentials.read(Source.CWA))
        assertEquals("https://new.example.org", repository.state.value.configurations.single().server)
    }
    @Test fun interruptedCredentialReplacementCannotRequestTheOldServer() = runBlocking {
        repository.connectCwa("https://old.example.org", "reader", "old-password")
        repository.settle()
        val row = database.records().sources().single()
        val config = json.decodeFromString<SourceConfiguration>(row.configuration)
        database.records().putSource(row.copy(configuration = json.encodeToString(config.copy(requiresVerification = true))))
        credentials.write(Source.CWA, "new-password")
        val restarted = createRepository()
        restarted.initialize()
        restarted.refresh(manual = true)
        assertEquals(1, cwaCalls)
        assertTrue(restarted.state.value.configurations.single().requiresVerification)
    }
    @Test fun replacementPersistsVerificationGuardBeforeWritingVault() = runBlocking {
        repository.connectCwa("https://old.example.org", "reader", "old-password")
        repository.settle()
        var guarded = false
        credentials.afterWrite = {
            val row = database.records().sources().single()
            guarded = json.decodeFromString<SourceConfiguration>(row.configuration).requiresVerification
        }
        repository.connectCwa("https://new.example.org", "reader", "new-password")
        repository.settle()
        assertTrue(guarded)
        assertFalse(repository.state.value.configurations.single().requiresVerification)
    }
    @Test fun aRefreshThatBeganDuringAConnectionNeverSavesThePreviousAccount() = runBlocking {
        repository.connectCwa("https://old.example.org", "reader", "old-password")
        repository.settle()
        val connecting = CompletableDeferred<Unit>()
        val connect = CompletableDeferred<Unit>()
        val syncing = CompletableDeferred<Unit>()
        val answer = CompletableDeferred<Unit>()
        beforeCwa = { server ->
            if (server == "https://new.example.org") { connecting.complete(Unit); connect.await() }
            else { syncing.complete(Unit); answer.await() }
        }
        val replacing = async { repository.connectCwa("https://new.example.org", "reader", "new-password") }
        connecting.await()
        // Starting after the replacement began, the refresh reads the old account and asks its server.
        val refresh = async { repository.refresh(manual = true) }
        syncing.await()
        connect.complete(Unit)
        replacing.await()
        // The old server answers once the new account is saved.
        answer.complete(Unit)
        refresh.await()
        val config = repository.state.value.configurations.single()
        assertEquals("https://new.example.org", config.server)
        assertFalse(config.requiresVerification)
        assertEquals("new-password", credentials.read(Source.CWA))
    }
    @Test fun oversizedStoredPayloadsReadWithoutCursorWindowTruncation() = runBlocking {
        val payload = "Fictional 🪱📚 é ".repeat(220_000)
        assertTrue(payload.toByteArray().size > 4 * 1024 * 1024)
        val row = SourceRow("HARDCOVER", "{}", payload)
        database.records().putSource(row)
        database.records().putSocial(SocialRow(payload = payload))
        assertEquals(row, database.records().sources().single())
        assertEquals(payload, database.records().social()!!.payload)
    }
    @Test fun largeLibraryAndSocialSnapshotsSurviveOfflineRestart() = runBlocking {
        repository.connectAndSettle(HardcoverLogin("fixture"))
        val books = (1..320).map { Book(it.toLong(), "Fictional book $it", description = "Sample text. ".repeat(1_600), isRead = true) }
        val snapshot = SourceSnapshot(Source.HARDCOVER, "7", books, time)
        val row = database.records().sources().single()
        database.records().putSource(row.copy(snapshot = json.encodeToString(snapshot)))
        val social = SocialSnapshot("7", ownBooks = books.take(180).map { RatedBook(it, rating = 4.0) }, ownBooksSyncedAt = time)
        database.records().putSocial(SocialRow(payload = json.encodeToString(social)))
        val restarted = createRepository()
        restarted.initialize()
        assertFalse(restarted.state.value.isLoading)
        assertEquals(320, restarted.state.value.books.size)
        assertEquals(180, restarted.state.value.social!!.ownBooks.size)
        assertEquals(1, source.libraryCalls)
        assertEquals(books.first().description, restarted.state.value.books.first { it.id == 1L }.description)
    }
    private companion object { const val DAY = 24 * 60 * 60 * 1000L }
    private class FakeCredentials : CredentialRepository {
        val values = mutableMapOf<Source, String>()
        var afterWrite: suspend () -> Unit = {}
        /** Thrown by every read until a write replaces the secret, like a vault whose key no longer opens it. */
        var readFailure: Exception? = null
        override suspend fun read(source: Source) = readFailure?.let { throw it } ?: values[source]
        override suspend fun write(source: Source, secret: String) { values[source] = secret; readFailure = null; afterWrite() }
        /** Thrown by [remove], which then keeps the secret, like a vault file that can't be deleted. */
        var removeFailure: Exception? = null
        override suspend fun remove(source: Source) { removeFailure?.let { throw it }; values.remove(source) }
        override suspend fun replace(source: Source, expected: String, secret: String) =
            (read(source) == expected).also { if (it) write(source, secret) }
    }
    private class FakeArtwork : ArtworkRepository {
        val invalidated = mutableListOf<Source>()
        var beforePrepare: suspend (List<SourceConfiguration>) -> Unit = {}
        /** The books of each preparation, in order. */
        val prepared = mutableListOf<List<Book>>()
        override suspend fun prepare(books: List<Book>, configurations: List<SourceConfiguration>) { prepared += books; beforePrepare(configurations) }
        override fun cachedPath(book: Book, configurations: List<SourceConfiguration>): String? = null
        override suspend fun invalidate(source: Source) { invalidated += source }
    }
    private class FakeHardcover : HardcoverGateway {
        var reader = Reader(7, "fictional")
        var libraryCalls = 0
        var socialCalls = 0
        var failure: Exception? = null
        var socialFailure: Exception? = null
        var activitiesFailure: Exception? = null
        var activitiesCalls = 0
        val ratedCalls = mutableListOf<Long>()
        val ratedFailures = mutableMapOf<Long, Exception>()
        var readers = listOf(Reader(8, "reader"))
        var rated = listOf(RatedBook(Book(1, "Fictional shared book"), rating = 4.0))
        var books = listOf(Book(1, "Fictional test book", coverUrl = "https://covers.test/fictional.jpg", isRead = true))
        var series = emptyList<SeriesInfo>()
        var seriesFailure: Exception? = null
        var beforeReviews: suspend () -> Unit = {}
        override suspend fun reviews(token: String, bookId: Long, ownerId: Long): List<CommunityReview> {
            beforeReviews()
            return SampleLibrary.reviews
        }
        var beforeLibrary: suspend () -> Unit = {}
        var beforeRated: suspend (Long) -> Unit = {}
        override suspend fun verify(token: String) = reader
        /** The token each library request used. */
        val libraryTokens = mutableListOf<String>()
        /** The previous books each library request passed, whose covers stay. */
        val previousLibraries = mutableListOf<List<Book>>()
        override suspend fun library(token: String, previous: List<Book>): List<Book> {
            libraryCalls++
            libraryTokens += token
            previousLibraries += previous
            beforeLibrary()
            failure?.let { throw it }
            return books
        }
        override suspend fun series(token: String, ids: Set<Long>, previous: List<SeriesInfo>?): List<SeriesInfo> {
            seriesFailure?.let { throw it }
            return series.filter { it.id in ids }
        }
        var owner: Reader? = Reader(7, "fictional", avatarUrl = "https://images.test/owner.jpg")
        override suspend fun owner(token: String): Reader? = owner
        override suspend fun following(token: String, ownerId: Long): List<Reader> { socialCalls++; socialFailure?.let { throw it }; return readers }
        override suspend fun activities(token: String, readers: List<Long>): List<Activity> {
            socialCalls++; activitiesCalls++
            activitiesFailure?.let { throw it }
            return emptyList()
        }
        override suspend fun ratedBooks(token: String, readerId: Long): List<RatedBook> {
            socialCalls++; ratedCalls += readerId
            beforeRated(readerId)
            ratedFailures[readerId]?.let { throw it }
            return rated
        }
        var ignored = emptySet<Long>()
        var ignoredFailure: Exception? = null
        override suspend fun ignoredBooks(token: String, ownerId: Long): Set<Long> { ignoredFailure?.let { throw it }; return ignored }
    }
}
