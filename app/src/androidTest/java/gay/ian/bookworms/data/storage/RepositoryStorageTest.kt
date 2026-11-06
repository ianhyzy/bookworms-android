package gay.ian.bookworms.data.storage

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import gay.ian.bookworms.data.DefaultLibraryRepository
import gay.ian.bookworms.domain.*
import kotlinx.coroutines.*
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
    // Ambient views default to every view, which would make social datasets active; offered views skip migration.
    private val shelfOnly = Preferences(enabledViews = setOf(Destination.SHELF), ambientViews = setOf(Destination.SHELF),
        offeredViews = Destination.entries.toSet() - Destination.SETTINGS)
    private val json = Json { encodeDefaults = true }

    @Before fun setup() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, BookwormsDatabase::class.java).build()
        preferences = DataStorePreferencesRepository(context)
        preferences.update(shelfOnly)
        repository = createRepository()
        repository.initialize()
    }
    @After fun close() { database.close() }
    private fun createRepository() = DefaultLibraryRepository(database, preferences, credentials, source,
        object : CwaGateway { override suspend fun library(server: String, username: String, password: String): List<Book> { cwaCalls++; return emptyList() } },
        artwork, now = { time })

    @Test fun sampleSocialDataDoesNotPersistOrLeakIntoConnectedAccount() = runBlocking {
        assertTrue(repository.state.value.sample)
        assertEquals(SampleLibrary.reader.id, repository.state.value.preferences.readerId)
        assertFalse(repository.state.value.social!!.activities.isEmpty())
        assertNull(database.records().social())
        repository.connectHardcover("fixture")
        assertFalse(repository.state.value.sample)
        assertNull(repository.state.value.social)
        assertNull(repository.state.value.preferences.readerId)
        assertEquals(0, source.socialCalls)
    }
    @Test fun failedRefreshKeepsWholeSnapshotAndBacksOff() = runBlocking {
        repository.connectHardcover("fixture")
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
    @Test fun foregroundFreshnessAndManualCooldownAreDifferent() = runBlocking {
        repository.connectHardcover("fixture")
        repository.refresh()
        assertEquals(1, source.libraryCalls)
        repository.refresh(manual = true)
        repository.refresh(manual = true)
        assertEquals(2, source.libraryCalls)
    }
    @Test fun simultaneousRefreshesShareOneRequest() = runBlocking {
        repository.connectHardcover("fixture")
        time += DefaultLibraryRepository.FRESHNESS
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        source.beforeLibrary = { started.complete(Unit); release.await() }
        val first = async { repository.refresh() }
        started.await()
        val second = async { repository.refresh() }
        yield()
        release.complete(Unit)
        first.await(); second.await()
        assertEquals(2, source.libraryCalls)
    }
    @Test fun disconnectCancelsOldRefreshWithoutRepopulatingAccount() = runBlocking {
        repository.connectHardcover("fixture")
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
    @Test fun restoredAccountRequiresIdentityMatchAndContainsNoCredential() = runBlocking {
        repository.connectHardcover("fixture")
        val archive = repository.inspectBackup(repository.exportBackup())
        repository.restoreBackup(archive)
        assertTrue(repository.state.value.configurations.single().requiresVerification)
        assertNull(credentials.read(Source.HARDCOVER))
        val before = source.libraryCalls
        repository.refresh(manual = true)
        assertEquals(before, source.libraryCalls)
        source.reader = Reader(99, "different")
        try { repository.connectHardcover("different fixture"); fail("Expected account mismatch") }
        catch (_: SourceFailure) { }
        assertEquals("7", repository.state.value.configurations.single().accountId)
        assertTrue(repository.state.value.message!!.contains("different account"))
        source.reader = Reader(7, "same")
        repository.connectHardcover("same fixture")
        assertFalse(repository.state.value.configurations.single().requiresVerification)
    }
    @Test fun pendingRestoreRollsBackBothStoresOnRestart() = runBlocking {
        repository.connectHardcover("fixture")
        val oldRows = database.records().sources()
        val previous = buildJsonObject {
            put("preferences", json.encodeToJsonElement(shelfOnly))
            put("sources", json.encodeToJsonElement(oldRows))
            put("social", JsonNull)
        }
        database.records().putJournal(RestoreJournal(previous = previous.toString()))
        database.records().clearSources()
        preferences.update(Preferences(count = 3))
        val restarted = createRepository()
        restarted.initialize()
        assertEquals("7", restarted.state.value.configurations.single().accountId)
        assertEquals(shelfOnly, restarted.state.value.preferences)
        assertNull(database.records().journal())
    }
    @Test fun socialIsFetchedOnlyWhenEnabled() = runBlocking {
        repository.connectHardcover("fixture")
        assertEquals(0, source.socialCalls)
        repository.updatePreferences(shelfOnly.copy(enabledViews = setOf(Destination.SHELF, Destination.FOLLOWING)))
        assertEquals(2, source.socialCalls)
        assertNotNull(repository.state.value.social)
    }
    @Test fun changedAccountDuringRefreshRequiresReconnectAndSkipsSocial() = runBlocking {
        repository.connectHardcover("fixture")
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
        repository.connectHardcover("fixture")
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
        repository.connectHardcover("fixture")
        source.failure = SourceFailure(SourceFailure.Kind.AUTHENTICATION, "private fixture detail")
        source.reader = Reader(99, "replacement")
        try { repository.connectHardcover("replacement fixture"); fail("Expected connection failure") }
        catch (failure: SourceFailure) { assertFalse(failure.message!!.contains("private fixture detail")) }
        assertEquals("7", repository.state.value.configurations.single().accountId)
        assertEquals("fixture", credentials.read(Source.HARDCOVER))
    }
    @Test fun unfollowedReaderIsRemovedFromSelectionAndSocialSnapshots() = runBlocking {
        repository.connectHardcover("fixture")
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
    @Test fun readerSelectionCancelsOldResponseBeforePublishing() = runBlocking {
        repository.connectHardcover("fixture")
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
        repository.connectHardcover("fixture")
        source.activitiesFailure = SourceFailure(SourceFailure.Kind.NETWORK, "private fixture detail")
        repository.updatePreferences(Preferences(readerId = 8))
        val state = repository.state.value
        assertEquals(listOf(7L, 8L), source.ratedCalls)
        assertEquals(1, state.social!!.ownBooks.size)
        assertEquals(1, state.social.readerBooks[8]!!.size)
        assertEquals(setOf(Destination.FOLLOWING, Destination.FRIENDS_PICKS), state.socialErrors.keys)
        assertFalse(state.socialErrors.toString().contains("private fixture detail"))
        repository.refresh()
        assertEquals(1, source.activitiesCalls)
        assertEquals(listOf(7L, 8L), source.ratedCalls)
    }
    @Test fun deniedFeedDoesNotRemovePermittedComparisonData() = runBlocking {
        repository.connectHardcover("fixture")
        repository.updatePreferences(Preferences(readerId = 8))
        source.activitiesFailure = SourceFailure(SourceFailure.Kind.PERMISSION, "private fixture detail")
        time += DefaultLibraryRepository.FRESHNESS
        repository.refresh()
        val state = repository.state.value
        assertTrue(state.social!!.activities.isEmpty())
        assertEquals(0L, state.social.activitiesSyncedAt)
        assertFalse(state.social.ownBooks.isEmpty())
        assertFalse(state.social.readerBooks[8]!!.isEmpty())
        assertEquals(setOf(Destination.FOLLOWING, Destination.FRIENDS_PICKS), state.socialErrors.keys)
    }
    @Test fun newReaderDoesNotInheritPreviousReadersFailureBackoff() = runBlocking {
        repository.connectHardcover("fixture")
        source.readers = listOf(Reader(8, "old"), Reader(9, "new"))
        source.ratedFailures[8] = SourceFailure(SourceFailure.Kind.NETWORK, "private fixture detail")
        val selection = shelfOnly.copy(enabledViews = setOf(Destination.SHELF, Destination.COMPARISON, Destination.SHARED), readerId = 8)
        repository.updatePreferences(selection)
        assertEquals(setOf(Destination.COMPARISON, Destination.SHARED), repository.state.value.socialErrors.keys)
        repository.updatePreferences(selection.copy(readerId = 9))
        val state = repository.state.value
        assertEquals(listOf(7L, 8L, 9L), source.ratedCalls)
        assertFalse(state.social!!.readerBooks.containsKey(8))
        assertFalse(state.social.readerBooks[9]!!.isEmpty())
        assertTrue(state.socialErrors.isEmpty())
    }
    @Test fun failedReaderRefreshPreservesCompleteSharedLibrary() = runBlocking {
        repository.connectHardcover("fixture")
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
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var observed: Pair<String, String?>? = null
        var first = true
        artwork.beforePrepare = { configurations ->
            val config = configurations.firstOrNull { it.source == Source.CWA }
            if (first && config?.server == "https://old.example.org") {
                first = false
                started.complete(Unit)
                release.await()
                observed = config.server to credentials.read(Source.CWA)
            }
        }
        val preparing = async { repository.updatePreferences(shelfOnly.copy(count = 19)) }
        started.await()
        val replacing = async { repository.connectCwa("https://new.example.org", "new-reader", "new-password") }
        yield()
        assertEquals("old-password", credentials.read(Source.CWA))
        release.complete(Unit)
        preparing.await(); replacing.await()
        assertEquals("https://old.example.org" to "old-password", observed)
        assertEquals("new-password", credentials.read(Source.CWA))
        assertEquals("https://new.example.org", repository.state.value.configurations.single().server)
    }
    @Test fun interruptedCredentialReplacementCannotRequestTheOldServer() = runBlocking {
        repository.connectCwa("https://old.example.org", "reader", "old-password")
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
        var guarded = false
        credentials.afterWrite = {
            val row = database.records().sources().single()
            guarded = json.decodeFromString<SourceConfiguration>(row.configuration).requiresVerification
        }
        repository.connectCwa("https://new.example.org", "reader", "new-password")
        assertTrue(guarded)
        assertFalse(repository.state.value.configurations.single().requiresVerification)
    }
    @Test fun oversizedStoredPayloadsReadWithoutCursorWindowTruncation() = runBlocking {
        val payload = "Fictional 🪱📚 é ".repeat(220_000)
        assertTrue(payload.toByteArray().size > 4 * 1024 * 1024)
        val row = SourceRow("HARDCOVER", "{}", payload)
        database.records().putSource(row)
        database.records().putSocial(SocialRow(payload = payload))
        database.records().putJournal(RestoreJournal(previous = payload))
        assertEquals(row, database.records().sources().single())
        assertEquals(payload, database.records().social()!!.payload)
        assertEquals(payload, database.records().journal()!!.previous)
    }
    @Test fun largeLibraryAndSocialSnapshotsSurviveOfflineRestart() = runBlocking {
        repository.connectHardcover("fixture")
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
    @Test fun invalidRestoreCannotChangeCurrentData() = runBlocking {
        repository.connectHardcover("fixture")
        val before = repository.state.value.snapshots
        try {
            repository.restoreBackup(BackupArchive(schemaVersion = 99, exportedAt = time, preferences = Preferences(), configurations = emptyList(), snapshots = emptyList()))
            fail("Expected validation failure")
        } catch (_: IllegalArgumentException) { }
        assertEquals(before, repository.state.value.snapshots)
        assertEquals("fixture", credentials.read(Source.HARDCOVER))
    }

    @Test fun rejectedOAuthTokenRenewsOnceAndDisconnectRevokesTheRotatedLogin() = runBlocking {
        repository.connectHardcoverOAuth(OAuthTokens("hc_old", expiresIn = 7 * 86_400L, refreshToken = "hc_r1"))
        source.rejected = setOf("hc_old")
        time += DefaultLibraryRepository.FRESHNESS
        repository.refresh(manual = true)
        assertEquals(listOf("hc_r1"), source.refreshed)
        val saved = json.decodeFromString<OAuthTokens>(credentials.read(Source.HARDCOVER)!!)
        assertEquals("hc_new", saved.accessToken)
        assertEquals("hc_r2", saved.refreshToken)
        assertEquals(time, saved.createdAt)
        repository.disconnect(Source.HARDCOVER)
        assertEquals("hc_r2", withTimeout(5_000) { source.revoked.await() })
        assertNull(credentials.read(Source.HARDCOVER))
    }

    private class FakeCredentials : CredentialRepository {
        private val values = mutableMapOf<Source, String>()
        var afterWrite: suspend () -> Unit = {}
        override suspend fun read(source: Source) = values[source]
        override suspend fun write(source: Source, secret: String) { values[source] = secret; afterWrite() }
        override suspend fun remove(source: Source) { values.remove(source) }
    }
    private class FakeArtwork : ArtworkRepository {
        val invalidated = mutableListOf<Source>()
        var beforePrepare: suspend (List<SourceConfiguration>) -> Unit = {}
        override suspend fun prepare(books: List<Book>, configurations: List<SourceConfiguration>) { beforePrepare(configurations) }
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
        var beforeLibrary: suspend () -> Unit = {}
        var beforeRated: suspend (Long) -> Unit = {}
        var rejected = emptySet<String>()
        val refreshed = mutableListOf<String>()
        val revoked = kotlinx.coroutines.CompletableDeferred<String>()
        override suspend fun verify(token: String): Reader {
            if (token in rejected) throw SourceFailure(SourceFailure.Kind.AUTHENTICATION, "Rejected")
            return reader
        }
        override suspend fun revokeOAuthToken(clientId: String, refreshToken: String) { revoked.complete(refreshToken) }
        override suspend fun library(token: String): List<Book> {
            libraryCalls++
            beforeLibrary()
            failure?.let { throw it }
            return listOf(Book(1, "Fictional test book", isRead = true))
        }
        override suspend fun following(token: String, ownerId: Long): List<Reader> { socialCalls++; socialFailure?.let { throw it }; return readers }
        override suspend fun activities(token: String, ownerId: Long): List<Activity> {
            socialCalls++; activitiesCalls++
            activitiesFailure?.let { throw it }
            return emptyList()
        }
        override suspend fun ratedBooks(token: String, readerId: Long): List<RatedBook> {
            socialCalls++; ratedCalls += readerId
            beforeRated(readerId)
            ratedFailures[readerId]?.let { throw it }
            return listOf(RatedBook(Book(1, "Fictional shared book"), rating = 4.0))
        }
        override suspend fun requestDeviceCode(clientId: String): DeviceAuth =
            DeviceAuth("fake-device-code", "FAKE-USER", "https://hardcover.app/link", "https://hardcover.app/link?c=FAKE-USER", 300, 5)
        override suspend fun pollDeviceToken(clientId: String, deviceCode: String): OAuthPollResult =
            OAuthPollResult.Pending
        override suspend fun refreshOAuthToken(clientId: String, refreshToken: String): OAuthTokens {
            refreshed += refreshToken
            return OAuthTokens("hc_new", expiresIn = 7 * 86_400L, refreshToken = "hc_r2")
        }
    }
}
