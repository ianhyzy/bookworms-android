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
    /** Width/height of a prepared cover when already known, so layout never waits on file I/O. */
    fun cachedAspectRatio(path: String): Float? = null
    suspend fun invalidate(source: Source)
}
interface HardcoverGateway {
    suspend fun verify(token: String): Reader
    suspend fun library(token: String): List<Book>
    suspend fun following(token: String, ownerId: Long): List<Reader>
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
