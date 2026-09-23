package gay.ian.bookworms.domain

import kotlinx.coroutines.flow.StateFlow

interface LibraryRepository {
    val state: StateFlow<LibraryState>
    suspend fun initialize()
    suspend fun refresh(manual: Boolean = false, socialOnly: Boolean = false)
    suspend fun updatePreferences(preferences: Preferences)
    suspend fun connectHardcover(token: String)
    suspend fun connectCwa(server: String, username: String, password: String)
    suspend fun setSourceEnabled(source: Source, enabled: Boolean)
    suspend fun disconnect(source: Source)
    suspend fun exportBackup(): ByteArray
    suspend fun inspectBackup(bytes: ByteArray): BackupArchive
    suspend fun restoreBackup(archive: BackupArchive)
    fun clearMessage()
}
interface CredentialRepository {
    suspend fun read(source: Source): String?
    suspend fun write(source: Source, secret: String)
    suspend fun remove(source: Source)
}
interface PreferencesRepository {
    val preferences: StateFlow<Preferences>
    suspend fun update(preferences: Preferences)
}
interface ArtworkRepository {
    suspend fun prepare(books: List<Book>, configurations: List<SourceConfiguration>)
    fun cachedPath(book: Book, configurations: List<SourceConfiguration>): String?
    suspend fun invalidate(source: Source)
}
interface HardcoverGateway {
    suspend fun verify(token: String): Reader
    suspend fun library(token: String): List<Book>
    suspend fun following(token: String, ownerId: Long): List<Reader>
    /** The signed-in reader's public profile, for their name and photo; `null` when unavailable. */
    suspend fun owner(token: String): Reader? = null
    suspend fun activities(token: String, ownerId: Long): List<Activity>
    suspend fun ratedBooks(token: String, readerId: Long): List<RatedBook>
}
interface CwaGateway {
    suspend fun library(server: String, username: String, password: String): List<Book>
}
interface BackupRepository {
    fun encode(archive: BackupArchive): ByteArray
    fun decode(bytes: ByteArray): BackupArchive
}

/** A Hardcover device authorization. The device code is a polling secret and never leaves memory. */
class LinkCode(val deviceCode: String, val userCode: String, val intervalSeconds: Int) {
    override fun toString() = "LinkCode(userCode=$userCode)"
}
sealed interface LinkPoll {
    data object Pending : LinkPoll
    data object SlowDown : LinkPoll
    data object Expired : LinkPoll
    data object Denied : LinkPoll
    class Approved(val token: String) : LinkPoll { override fun toString() = "Approved" }
}
/** Hardcover's OAuth device authorization grant (RFC 8628), used by hardcover.app/link. */
interface HardcoverLinkGateway {
    suspend fun requestCode(): LinkCode
    suspend fun poll(deviceCode: String): LinkPoll
}
