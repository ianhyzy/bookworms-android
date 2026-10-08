package gay.ian.bookworms.domain

import kotlinx.coroutines.flow.StateFlow

interface LibraryRepository {
    val state: StateFlow<LibraryState>
    suspend fun initialize()
    suspend fun refresh(manual: Boolean = false, socialOnly: Boolean = false)
    suspend fun updatePreferences(preferences: Preferences)
    /** Applies `transform` to the current preferences; implementations make the read and write atomic. */
    suspend fun updatePreferences(transform: (Preferences) -> Preferences) = updatePreferences(transform(state.value.preferences))
    suspend fun connectHardcover(token: String)
    suspend fun connectCwa(server: String, username: String, password: String)
    suspend fun setSourceEnabled(source: Source, enabled: Boolean)
    suspend fun disconnect(source: Source)
    fun clearMessage()
    /** Prepares covers for the Year in Review year the user chose; `null` selects the most recent year. */
    suspend fun selectReviewYear(year: Int?) = Unit
    /** Prepares covers for the My Shelf filter the user chose, as well as the unfiltered shelf; `null` clears it. */
    suspend fun filterShelf(filter: ShelfFilter?) = Unit
    /**
     * Fetches up to 50 Hardcover community reviews of `book`, most liked first. Call only on an
     * explicit request, never while browsing.
     */
    suspend fun communityReviews(book: Book): List<CommunityReview> = emptyList()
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
/** A prepared cover file and its width-to-height ratio; `ratio` is `null` when it is not known yet. */
data class CachedCover(val path: String, val ratio: Float?)

interface ArtworkRepository {
    suspend fun prepare(books: List<Book>, configurations: List<SourceConfiguration>)
    fun cachedPath(book: Book, configurations: List<SourceConfiguration>): String?
    /**
     * The prepared cover for `book`, with its proportions when known. Composition calls this on the
     * main thread for every cover, so implementations answer from memory where they can.
     */
    fun cachedCover(book: Book, configurations: List<SourceConfiguration>): CachedCover? =
        cachedPath(book, configurations)?.let { CachedCover(it, ratio = null) }
    suspend fun invalidate(source: Source)
    /**
     * Downloads public Hardcover covers beyond the library, such as unowned series books, in
     * priority order into a separate browsing tier. Call only after library preparation, never
     * while browsing; [cachedPath] then finds them.
     */
    suspend fun prefetchBrowsing(urls: List<String>, configurations: List<SourceConfiguration>) = Unit
}
interface HardcoverGateway {
    suspend fun verify(token: String): Reader
    suspend fun library(token: String): List<Book>
    /** Readers `ownerId` follows, leaving out readers they blocked; a block-list failure fails the request. */
    suspend fun following(token: String, ownerId: Long): List<Reader>
    /** The signed-in reader's public profile, for their name and photo; `null` when unavailable. */
    suspend fun owner(token: String): Reader? = null
    /** The newest feed event per book from followed readers, newest first; events without a book are left out. */
    suspend fun activities(token: String, ownerId: Long): List<Activity>
    suspend fun ratedBooks(token: String, readerId: Long): List<RatedBook>
    /** Community reviews of `bookId`, leaving out readers `ownerId` blocked; a block-list failure fails the request. */
    suspend fun reviews(token: String, bookId: Long, ownerId: Long): List<CommunityReview> = emptyList()
    /** The series with these IDs and their main books, fetched in batches during a library sync. */
    suspend fun series(token: String, ids: Set<Long>): List<SeriesInfo> = emptyList()
}
interface CwaGateway {
    suspend fun library(server: String, username: String, password: String): List<Book>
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
