package gay.ian.bookworms.ui

import android.content.ContentResolver
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import gay.ian.bookworms.domain.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Owns user operations without retaining activities, open documents, or credential entry text. */
class BookwormsViewModel(private val repository: LibraryRepository, private val linkGateway: HardcoverLinkGateway? = null) : ViewModel() {
    val library = repository.state
    private val mutableNotice = MutableStateFlow<String?>(null)
    val notice = mutableNotice.asStateFlow()
    private val mutableBackup = MutableStateFlow<BackupArchive?>(null)
    val pendingBackup = mutableBackup.asStateFlow()
    private val mutableBusy = MutableStateFlow(false)
    val busy = mutableBusy.asStateFlow()
    private val mutableInitializationFailed = MutableStateFlow(false)
    val initializationFailed = mutableInitializationFailed.asStateFlow()
    private val preferencesMutex = Mutex()
    private val mutableLink = MutableStateFlow<HardcoverLinkState?>(null)
    /** The visible device-link progress; the device code and approved token are never published. */
    val link = mutableLink.asStateFlow()
    val canLink get() = linkGateway != null
    private var linkJob: Job? = null
    var displaying: Boolean = false
        private set

    init { action { repository.initialize() } }

    fun foreground() { if (!displaying) action { repository.refresh() } }
    fun refresh() { if (!displaying) action { repository.refresh(manual = true) } }
    fun display(active: Boolean) { displaying = active }
    fun retryInitialization() {
        if (!library.value.isLoading) return
        exclusive {
            mutableNotice.value = null
            repository.initialize()
            if (!library.value.isLoading) mutableInitializationFailed.value = false
            if (!displaying) repository.refresh()
        }
    }
    fun preferences(transform: (Preferences) -> Preferences) = action {
        preferencesMutex.withLock { repository.updatePreferences(transform(library.value.preferences).validated()) }
    }
    fun enable(source: Source, enabled: Boolean) = action { repository.setSourceEnabled(source, enabled) }
    fun disconnect(source: Source) = action { repository.disconnect(source) }
    fun hardcover(token: String, complete: () -> Unit) = exclusive {
        repository.connectHardcover(token)
        complete()
    }
    /**
     * Requests a hardcover.app/link code and polls until the user approves, denies, or cancels.
     * Expired codes are replaced automatically. Approval connects through the same verified path
     * as a pasted token.
     */
    fun startHardcoverLink(complete: () -> Unit) {
        val gateway = linkGateway ?: return
        linkJob?.cancel()
        linkJob = viewModelScope.launch {
            try {
                while (true) {
                    mutableLink.value = HardcoverLinkState(null, "Requesting code…")
                    val code = gateway.requestCode()
                    mutableLink.value = HardcoverLinkState(code.userCode, "Waiting for authorization…")
                    var interval = code.intervalSeconds * 1000L
                    var outcome: LinkPoll
                    do {
                        delay(interval)
                        outcome = gateway.poll(code.deviceCode)
                        if (outcome == LinkPoll.SlowDown) interval += 5_000
                    } while (outcome == LinkPoll.Pending || outcome == LinkPoll.SlowDown)
                    when (outcome) {
                        LinkPoll.Expired -> continue
                        LinkPoll.Denied -> { mutableLink.value = HardcoverLinkState(null, "Hardcover authorization was denied. Request a new code to try again."); return@launch }
                        is LinkPoll.Approved -> {
                            mutableLink.value = HardcoverLinkState(null, "Connecting…")
                            mutableBusy.value = true
                            try { repository.connectHardcover(outcome.token) } finally { mutableBusy.value = false }
                            mutableLink.value = null
                            complete()
                            return@launch
                        }
                        else -> return@launch
                    }
                }
            } catch (cancel: CancellationException) { throw cancel }
            catch (error: SourceFailure) { mutableLink.value = HardcoverLinkState(null, error.message ?: "Hardcover could not be linked. Request a new code.") }
            catch (_: Exception) { mutableLink.value = HardcoverLinkState(null, "Hardcover could not be linked. Request a new code.") }
        }
    }
    fun cancelHardcoverLink() { linkJob?.cancel(); linkJob = null; mutableLink.value = null }
    fun cwa(server: String, username: String, password: String, complete: () -> Unit) = exclusive {
        repository.connectCwa(server, username, password)
        complete()
    }
    fun message(value: String) { mutableNotice.value = value }
    fun dismissMessage() { mutableNotice.value = null; repository.clearMessage() }
    fun discardImport() { mutableBackup.value = null }
    fun confirmImport() {
        val archive = mutableBackup.value ?: return
        exclusive {
            repository.restoreBackup(archive)
            mutableBackup.value = null
            message("Backup restored. Verify each source account before refreshing.")
        }
    }

    fun export(resolver: ContentResolver, uri: Uri?) {
        if (uri == null) { message("Export canceled."); return }
        exclusive {
            val bytes = repository.exportBackup()
            withContext(Dispatchers.IO) {
                val stream = resolver.openOutputStream(uri, "wt") ?: error("Document unavailable")
                stream.use { it.write(bytes); it.flush() }
            }
            message("Backup exported. Credentials and downloaded artwork were excluded.")
        }
    }

    fun inspectImport(resolver: ContentResolver, uri: Uri?) {
        if (uri == null) { message("Import canceled."); return }
        exclusive {
            val bytes = withContext(Dispatchers.IO) {
                val stream = resolver.openInputStream(uri) ?: error("Document unavailable")
                stream.use {
                    val buffer = java.io.ByteArrayOutputStream()
                    val chunk = ByteArray(8_192)
                    while (true) {
                        val count = it.read(chunk)
                        if (count < 0) break
                        require(buffer.size() + count <= MAX_BACKUP_BYTES) { "Backup exceeds 32 MB" }
                        buffer.write(chunk, 0, count)
                    }
                    buffer.toByteArray()
                }
            }
            mutableBackup.value = repository.inspectBackup(bytes)
        }
    }

    private fun action(block: suspend () -> Unit) { viewModelScope.launch { guarded(block) } }
    private fun exclusive(block: suspend () -> Unit) {
        if (mutableBusy.value) return
        mutableBusy.value = true
        viewModelScope.launch { try { guarded(block) } finally { mutableBusy.value = false } }
    }
    private suspend fun guarded(block: suspend () -> Unit) {
        try { block() }
        catch (cancel: CancellationException) { throw cancel }
        catch (error: SourceFailure) {
            if (library.value.isLoading) mutableInitializationFailed.value = true
            message(error.message ?: "The source could not complete this request.")
        }
        catch (error: Exception) {
            if (library.value.isLoading) mutableInitializationFailed.value = true
            // Local diagnostics deliberately omit exception messages and values, which can contain secrets.
            android.util.Log.e("BookwormsDiagnostic", buildString {
                append(error.javaClass.name)
                error.stackTrace.take(12).forEach { frame ->
                    append("\n  at ${frame.className}.${frame.methodName}(${frame.fileName}:${frame.lineNumber})")
                }
            })
            message("Could not complete this operation. Check the source or document and try again.")
        } finally {
            // Dismissing an alert does not repair storage; only a published library clears retry state.
            if (!library.value.isLoading) mutableInitializationFailed.value = false
        }
    }

    companion object {
        private const val MAX_BACKUP_BYTES = 32 * 1024 * 1024
        fun factory(repository: LibraryRepository, link: HardcoverLinkGateway?) = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = BookwormsViewModel(repository, link) as T
        }
    }
}

data class HardcoverLinkState(val userCode: String?, val status: String)
