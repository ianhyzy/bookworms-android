package gay.ian.bookworms.domain

import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

interface LibraryRepository {
    val state: StateFlow<LibraryState>
    suspend fun initialize()
    suspend fun refresh(manual: Boolean = false, socialOnly: Boolean = false)
    suspend fun updatePreferences(preferences: Preferences)
    /**
     * Applies `transform` to the current preferences and saves the [Preferences.validated] result;
     * implementations make the read and write atomic.
     */
    suspend fun updatePreferences(transform: (Preferences) -> Preferences) = updatePreferences(transform(state.value.preferences))
    /** Connects a hardcover.app/link login, whose refresh token keeps the TV signed in. */
    suspend fun connectHardcover(login: HardcoverLogin)
    suspend fun connectCwa(server: String, username: String, password: String)
    suspend fun setSourceEnabled(source: Source, enabled: Boolean)
    suspend fun disconnect(source: Source)
    /** Prepares covers for the Year in Review year the user chose; `null` selects the most recent year. */
    suspend fun selectReviewYear(year: Int?) = Unit
    /** Prepares covers for the My Shelf filter the user chose, as well as the unfiltered shelf; `null` clears it. */
    suspend fun filterShelf(filter: ShelfFilter?) = Unit
    /**
     * Fetches up to 50 Hardcover community reviews of `book`, most liked first. Call only on an
     * explicit request, never while browsing.
     */
    suspend fun communityReviews(book: Book): List<CommunityReview> = emptyList()
    /**
     * Shows the bundled example profile while [LibraryState.offersExample] allows it, until a
     * source connects. Returns whether it shows; `false` when it can't be read.
     */
    suspend fun showExample(): Boolean = false
}
/** What details show when [LibraryRepository.communityReviews] fails for a reason other than a missing login, as on tvOS. */
const val REVIEWS_FAILED = "Hardcover couldn't load reviews. Try again later."

interface CredentialRepository {
    /**
     * The saved secret, or `null` when none is saved. Throws when the vault is unreadable for a
     * reason that may pass; the secret stays saved.
     */
    suspend fun read(source: Source): String?
    suspend fun write(source: Source, secret: String)
    suspend fun remove(source: Source)
    /**
     * Saves `secret` only while the saved secret still equals `expected`, so a renewed login never
     * replaces a newer connection or restores a removed one. Implementations make this atomic.
     */
    suspend fun replace(source: Source, expected: String, secret: String): Boolean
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
    /**
     * The signed-in reader's library. `previous` holds the account's books from its last sync,
     * whose covers stay unless a sharper copy of a low-quality cover arrives.
     */
    suspend fun library(token: String, previous: List<Book>): List<Book>
    /**
     * Readers `ownerId` follows, leaving out readers they blocked and readers whose profile
     * Hardcover withholds; a block-list failure fails the request.
     */
    suspend fun following(token: String, ownerId: Long): List<Reader>
    /** The signed-in reader's public profile, for their name and photo; `null` when unavailable. */
    suspend fun owner(token: String): Reader?
    /**
     * The newest feed event per book from `readers`, newest first. Callers pass [following]'s
     * readers, which already leave out blocked readers. Events without a book, and events whose
     * reader's profile Hardcover withholds, are left out.
     */
    suspend fun activities(token: String, readers: List<Long>): List<Activity>
    suspend fun ratedBooks(token: String, readerId: Long): List<RatedBook>
    /** IDs of the books on `ownerId`'s Ignored shelf, which Friends' Picks never recommends. */
    suspend fun ignoredBooks(token: String, ownerId: Long): Set<Long>
    /** Community reviews of `bookId`, leaving out readers `ownerId` blocked; a block-list failure fails the request. */
    suspend fun reviews(token: String, bookId: Long, ownerId: Long): List<CommunityReview>
    /**
     * The series with these IDs and their main books, fetched in batches during a library sync.
     * When a batch fails after earlier ones succeeded, the fetched series come back with
     * `previous`'s copies of the series still to fetch; a failed first batch throws.
     */
    suspend fun series(token: String, ids: Set<Long>, previous: List<SeriesInfo>?): List<SeriesInfo>
}
interface CwaGateway {
    suspend fun library(server: String, username: String, password: String): List<Book>
}
/**
 * A Hardcover device authorization. The device code is a polling secret and never leaves memory.
 * `pageUrl` is Hardcover's link page with the user code filled in, when Hardcover provides one on
 * its own site; the sign-in card shows it as a QR code.
 */
class LinkCode(val deviceCode: String, val userCode: String, val intervalSeconds: Int, val pageUrl: String? = null) {
    override fun toString() = "LinkCode(userCode=$userCode)"
}

/**
 * A saved hardcover.app/link login: its access token, and the refresh token and the access token's
 * expiry and issue time in epoch milliseconds when Hardcover returned them. A login without a
 * refresh token needs reconnecting once Hardcover rejects it.
 */
@Serializable
data class HardcoverLogin(val accessToken: String, val refreshToken: String? = null, val expiresAt: Long? = null, val issuedAt: Long? = null) {
    override fun toString() = "HardcoverLogin"

    /** The vault form, JSON. */
    fun encoded(): String = json.encodeToString(this)

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        /**
         * Reads [encoded] output. A saved login that cannot be read, such as the bare token that
         * builds with token entry saved, must be signed in again.
         */
        fun decode(saved: String): HardcoverLogin =
            runCatching { json.decodeFromString<HardcoverLogin>(saved) }.getOrElse {
                throw SourceFailure(SourceFailure.Kind.AUTHENTICATION, SourceFailure.REJECTED_HARDCOVER_LOGIN)
            }
    }
}
sealed interface LinkPoll {
    data object Pending : LinkPoll
    data object SlowDown : LinkPoll
    data object Expired : LinkPoll
    data object Denied : LinkPoll
    class Approved(val login: HardcoverLogin) : LinkPoll { override fun toString() = "Approved" }
}
/** Hardcover's OAuth device authorization grant (RFC 8628), used by hardcover.app/link. */
interface HardcoverLinkGateway {
    suspend fun requestCode(): LinkCode
    suspend fun poll(deviceCode: String): LinkPoll
}
