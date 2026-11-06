package gay.ian.bookworms.ui

import androidx.test.ext.junit.runners.AndroidJUnit4
import gay.ian.bookworms.domain.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class BookwormsInitializationTest {
    @Before fun mainDispatcher() { Dispatchers.setMain(StandardTestDispatcher()) }
    @After fun resetDispatcher() { Dispatchers.resetMain() }

    @Test fun failedOpeningPreservesDataAndDismissedNoticeStillAllowsRetry() = runTest {
        val repository = OpeningRepository()
        val saved = repository.state.value
        val model = BookwormsViewModel(repository)
        runCurrent()
        assertTrue(model.initializationFailed.value)
        assertEquals(saved, model.library.value)
        assertNotNull(model.notice.value)
        assertFalse(model.notice.value!!.contains("private fixture detail"))

        model.dismissMessage()
        assertNull(model.notice.value)
        assertTrue(model.initializationFailed.value)
        assertEquals(saved, model.library.value)

        repository.failure = null
        repository.release = CompletableDeferred()
        model.retryInitialization()
        runCurrent()
        assertTrue(model.busy.value)
        assertTrue(model.initializationFailed.value)
        model.retryInitialization()
        runCurrent()
        assertEquals(2, repository.openings)
        repository.release!!.complete(Unit)
        advanceUntilIdle()

        assertFalse(model.busy.value)
        assertFalse(model.initializationFailed.value)
        assertFalse(model.library.value.isLoading)
        assertEquals(saved.books, model.library.value.books)
        assertEquals(saved.configurations, model.library.value.configurations)
        assertEquals(1, repository.refreshes)
        assertNull(model.notice.value)
    }

    @Test fun successfulOpeningClearsRetryStateEvenWhenNetworkRefreshFails() = runTest {
        val repository = OpeningRepository()
        val model = BookwormsViewModel(repository)
        runCurrent()
        assertTrue(model.initializationFailed.value)
        repository.failure = null
        repository.refreshFailure = SourceFailure(SourceFailure.Kind.NETWORK, "Fixture source is offline.")
        model.retryInitialization()
        advanceUntilIdle()
        assertFalse(model.initializationFailed.value)
        assertFalse(model.library.value.isLoading)
        assertFalse(model.busy.value)
        assertEquals("Fixture source is offline.", model.notice.value)
        assertEquals(1, model.library.value.books.size)
    }

    private class OpeningRepository : LibraryRepository {
        override val state = MutableStateFlow(LibraryState(
            books = listOf(Book(1, "Saved fictional book")),
            configurations = listOf(SourceConfiguration(Source.HARDCOVER, "7")),
        ))
        var failure: Exception? = IllegalStateException("private fixture detail")
        var refreshFailure: Exception? = null
        var release: CompletableDeferred<Unit>? = null
        var openings = 0
        var refreshes = 0
        override suspend fun initialize() {
            openings++
            failure?.let { throw it }
            release?.await()
            state.value = state.value.copy(isLoading = false)
        }
        override suspend fun refresh(manual: Boolean, socialOnly: Boolean) {
            refreshes++
            refreshFailure?.let { throw it }
        }
        override fun clearMessage() = Unit
        override suspend fun updatePreferences(preferences: Preferences) = error("Unexpected mutation")
        override suspend fun connectHardcover(token: String) = error("Unexpected mutation")
        override suspend fun connectHardcoverOAuth(tokens: OAuthTokens) = error("Unexpected mutation")
        override suspend fun requestHardcoverDeviceAuth(): DeviceAuth = error("Unexpected mutation")
        override suspend fun pollHardcoverDeviceToken(deviceCode: String): OAuthPollResult = error("Unexpected mutation")
        override suspend fun connectCwa(server: String, username: String, password: String) = error("Unexpected mutation")
        override suspend fun setSourceEnabled(source: Source, enabled: Boolean) = error("Unexpected mutation")
        override suspend fun disconnect(source: Source) = error("Unexpected mutation")
        override suspend fun exportBackup(): ByteArray = error("Unexpected export")
        override suspend fun inspectBackup(bytes: ByteArray): BackupArchive = error("Unexpected import")
        override suspend fun restoreBackup(archive: BackupArchive) = error("Unexpected mutation")
    }
}
