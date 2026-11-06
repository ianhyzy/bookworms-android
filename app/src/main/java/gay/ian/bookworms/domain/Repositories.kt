package gay.ian.bookworms.domain

import kotlinx.coroutines.flow.StateFlow

interface LibraryRepository {
    val state: StateFlow<LibraryState>
    suspend fun initialize()
    suspend fun refresh(manual: Boolean = false, socialOnly: Boolean = false)
    suspend fun updatePreferences(preferences: Preferences)
    suspend fun connectHardcover(token: String)
    suspend fun connectHardcoverOAuth(tokens: OAuthTokens)
    suspend fun requestHardcoverDeviceAuth(): DeviceAuth
    suspend fun pollHardcoverDeviceToken(deviceCode: String): OAuthPollResult
    suspend fun connectCwa(server: String, username: String, password: String)
    suspend fun setSourceEnabled(source: Source, enabled: Boolean)
    suspend fun disconnect(source: Source)
    suspend fun exportBackup(): ByteArray
    suspend fun inspectBackup(bytes: ByteArray): BackupArchive
    suspend fun restoreBackup(archive: BackupArchive)
    /** Hardcover community reviews for one book, fetched on explicit request and never cached. */
    suspend fun communityReviews(book: Book): List<CommunityReview> = emptyList()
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
    /**
     * Names and main books of [ids], in batches of 50. A batch that fails after earlier ones
     * succeeded keeps [previous]'s copies of the rest; a failed first batch throws.
     */
    suspend fun series(token: String, ids: Set<Long>, previous: List<SeriesInfo>): List<SeriesInfo> = previous
    /** Readers the account blocked on Hardcover. */
    suspend fun blocked(token: String, ownerId: Long): Set<Long> = emptySet()
    suspend fun following(token: String, ownerId: Long): List<Reader>
    suspend fun activities(token: String, ownerId: Long): List<Activity>
    suspend fun ratedBooks(token: String, readerId: Long): List<RatedBook>
    /** Up to 50 written reviews, most liked first; only an explicit details request calls this. */
    suspend fun reviews(token: String, bookId: Long, blocked: Set<Long> = emptySet()): List<CommunityReview> = emptyList()
    suspend fun requestDeviceCode(clientId: String): DeviceAuth
    suspend fun pollDeviceToken(clientId: String, deviceCode: String): OAuthPollResult
    suspend fun refreshOAuthToken(clientId: String, refreshToken: String): OAuthTokens
    /** Revokes an OAuth login at Hardcover; one request, never retried. */
    suspend fun revokeOAuthToken(clientId: String, refreshToken: String) {}
}
interface CwaGateway {
    suspend fun library(server: String, username: String, password: String): List<Book>
}
interface BackupRepository {
    fun encode(archive: BackupArchive): ByteArray
    fun decode(bytes: ByteArray): BackupArchive
}
