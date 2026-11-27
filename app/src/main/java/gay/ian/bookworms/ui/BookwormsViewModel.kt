package gay.ian.bookworms.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import gay.ian.bookworms.domain.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Owns user operations without retaining activities or credential entry text. */
class BookwormsViewModel(private val repository: LibraryRepository, private val linkGateway: HardcoverLinkGateway) : ViewModel() {
    val library = repository.state
    private val mutableNotice = MutableStateFlow<String?>(null)
    /**
     * The result of an action the reader took that has no place of its own on screen, shown in a
     * dialog. Automatic syncs never set it; their messages wait in Settings → Sources.
     */
    val notice = mutableNotice.asStateFlow()
    private val mutableBusy = MutableStateFlow(false)
    val busy = mutableBusy.asStateFlow()
    private val mutableInitializationFailed = MutableStateFlow(false)
    val initializationFailed = mutableInitializationFailed.asStateFlow()
    private val mutableLink = MutableStateFlow<HardcoverLinkState?>(null)
    /** The visible device-link progress; the device code and approved token are never published. */
    val link = mutableLink.asStateFlow()
    private var linkJob: Job? = null
    private val mutableReviewYear = MutableStateFlow<Int?>(null)
    /** The Year in Review year chosen this session; `null` shows the most recent year. */
    val reviewYear = mutableReviewYear.asStateFlow()
    fun selectReviewYear(year: Int) {
        mutableReviewYear.value = year
        action { repository.selectReviewYear(year) }
    }
    private val mutableShelfFilter = MutableStateFlow<ShelfFilter?>(null)
    /** The author or genre My Shelf shows, chosen in details; it lasts for this session and never changes saved shelf choices. */
    val shelfFilter = mutableShelfFilter.asStateFlow()
    private val mutableFilterOrigin = MutableStateFlow<Pair<Book, Destination>?>(null)
    /** The book whose details set [shelfFilter] and the view they opened over; Back on the filtered shelf returns there once. */
    val filterOrigin = mutableFilterOrigin.asStateFlow()
    fun filterShelf(filter: ShelfFilter?, origin: Pair<Book, Destination>? = null) {
        mutableShelfFilter.value = filter
        mutableFilterOrigin.value = origin
        action { repository.filterShelf(filter) }
    }
    private val mutableOpeningExample = MutableStateFlow<ExampleEntry?>(null)
    /** Where View example profile is loading the example, so that screen waits for its books. */
    val openingExample = mutableOpeningExample.asStateFlow()
    private val mutableExampleFailed = MutableStateFlow<ExampleEntry?>(null)
    /**
     * Where the latest View example profile couldn't open the profile. Only that screen says so, as
     * tvOS's welcome and shelf each keep their own failure.
     */
    val exampleFailed = mutableExampleFailed.asStateFlow()
    /**
     * Shows the example profile; a connection that wins meanwhile doesn't count as a failure.
     * `done` runs once when the read ends, whether or not the example shows.
     */
    fun showExample(entry: ExampleEntry, done: () -> Unit = {}) {
        mutableExampleFailed.value = null
        mutableOpeningExample.value = entry
        action {
            try { if (!repository.showExample() && library.value.books.isEmpty()) mutableExampleFailed.value = entry }
            finally { mutableOpeningExample.value = null; done() }
        }
    }
    /** Loads community reviews on explicit request; failures surface as [SourceFailure]. */
    suspend fun communityReviews(book: Book) = repository.communityReviews(book)
    var displaying: Boolean = false
        private set

    init {
        action { repository.initialize() }
        // The chosen year and shelf filter can name the example profile's books, so they go when it
        // ends, as on tvOS; the repository forgets its own copies when it ends the example.
        viewModelScope.launch {
            library.map { it.example }.distinctUntilChanged().collect { shown ->
                if (!shown) {
                    mutableReviewYear.value = null
                    mutableShelfFilter.value = null
                    mutableFilterOrigin.value = null
                }
            }
        }
    }

    /** Starts the automatic sync, whose failures wait in Settings → Sources instead of a dialog. */
    fun foreground() { if (!displaying) action(reports = false) { repository.refresh() } }
    fun refresh() { if (!displaying) action { repository.refresh(manual = true) } }
    fun display(active: Boolean) { displaying = active }
    fun retryInitialization() {
        if (!library.value.isLoading) return
        exclusive {
            mutableNotice.value = null
            repository.initialize()
            if (!displaying) repository.refresh()
        }
    }
    fun preferences(transform: (Preferences) -> Preferences) = action {
        repository.updatePreferences(transform)
    }
    fun enable(source: Source, enabled: Boolean) = action { repository.setSourceEnabled(source, enabled) }
    fun disconnect(source: Source) = action { repository.disconnect(source) }
    /**
     * Requests a hardcover.app/link code and polls until the user approves, denies, or cancels.
     * Expired codes are replaced automatically. Approval connects the login as the one account
     * operation in flight. Every failure, including one while connecting, ends on a status that
     * offers a new code.
     */
    fun startHardcoverLink(complete: () -> Unit) {
        linkJob?.cancel()
        linkJob = viewModelScope.launch {
            try {
                while (true) {
                    mutableLink.value = HardcoverLinkState(null, "Requesting code…")
                    val code = linkGateway.requestCode()
                    mutableLink.value = HardcoverLinkState(code.userCode, "Waiting for approval…", pageUrl = code.pageUrl)
                    var interval = code.intervalSeconds * 1000L
                    while (true) {
                        delay(interval)
                        when (val outcome = linkGateway.poll(code.deviceCode)) {
                            LinkPoll.Pending -> continue
                            LinkPoll.SlowDown -> interval += 5_000
                            LinkPoll.Expired -> break
                            LinkPoll.Denied -> {
                                mutableLink.value = HardcoverLinkState(null, "Hardcover rejected this sign-in code. Select New code to try again.")
                                return@launch
                            }
                            is LinkPoll.Approved -> {
                                mutableLink.value = HardcoverLinkState(null, "Approved. Loading your Hardcover library…", connecting = true)
                                // The approved login waits for any other account operation, then claims busy atomically,
                                // rather than being dropped, which would leave it live at Hardcover.
                                mutableBusy.first { busy -> !busy && mutableBusy.compareAndSet(false, true) }
                                try { repository.connectHardcover(outcome.login) } finally { mutableBusy.value = false }
                                mutableLink.value = null
                                complete()
                                return@launch
                            }
                        }
                    }
                }
            } catch (error: Exception) {
                // Only this job's own cancellation ends quietly; cancelHardcoverLink clears the card.
                currentCoroutineContext().ensureActive()
                mutableLink.value = HardcoverLinkState(null, (error as? SourceFailure)?.message ?: LINK_FAILED)
            }
        }
    }
    fun cancelHardcoverLink() { linkJob?.cancel(); linkJob = null; mutableLink.value = null }
    fun cwa(server: String, username: String, password: String, complete: () -> Unit) = exclusive {
        repository.connectCwa(server, username, password)
        complete()
    }
    fun message(value: String) { mutableNotice.value = value }
    fun dismissMessage() { mutableNotice.value = null }
    private fun action(reports: Boolean = true, block: suspend () -> Unit) { viewModelScope.launch { guarded(reports, block) } }
    private fun exclusive(block: suspend () -> Unit) {
        if (mutableBusy.value) return
        mutableBusy.value = true
        viewModelScope.launch { try { guarded(true, block) } finally { mutableBusy.value = false } }
    }
    /** Runs `block`; with `reports`, a failure becomes the [notice]. */
    private suspend fun guarded(reports: Boolean, block: suspend () -> Unit) {
        try { block() }
        catch (cancel: CancellationException) { throw cancel }
        catch (error: Exception) {
            if (library.value.isLoading) mutableInitializationFailed.value = true
            val text = if (error is SourceFailure) error.message ?: "The source could not complete this request." else {
                // Local diagnostics deliberately omit exception messages and values, which can contain secrets.
                android.util.Log.e("BookwormsDiagnostic", buildString {
                    append(error.javaClass.name)
                    error.stackTrace.take(12).forEach { frame ->
                        append("\n  at ${frame.className}.${frame.methodName}(${frame.fileName}:${frame.lineNumber})")
                    }
                })
                "Could not complete this operation. Check the source and try again."
            }
            if (reports) message(text)
        } finally {
            // Dismissing an alert does not repair storage; only a published library clears retry state.
            if (!library.value.isLoading) mutableInitializationFailed.value = false
        }
    }

    companion object {
        private const val LINK_FAILED = "Hardcover could not be linked. Select New code to try again."
        fun factory(repository: LibraryRepository, link: HardcoverLinkGateway) = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = BookwormsViewModel(repository, link) as T
        }
    }
}

/** The screen whose View example profile opened the example: the welcome or the empty My Shelf. */
enum class ExampleEntry { WELCOME, SHELF }

/**
 * Device-link progress; `connecting` means Hardcover approved the link and the library is loading.
 * `pageUrl` opens Hardcover's link page with the code filled in, when Hardcover provides one.
 */
data class HardcoverLinkState(val userCode: String?, val status: String, val connecting: Boolean = false, val pageUrl: String? = null)
