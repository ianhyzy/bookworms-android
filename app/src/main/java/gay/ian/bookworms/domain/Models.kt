package gay.ian.bookworms.domain

import kotlinx.serialization.Serializable
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

@Serializable enum class Source { HARDCOVER, CWA }
@Serializable enum class Collection { READ, OWNED, ALL }
@Serializable enum class Sort { DATE_READ, RATING, YEAR, TITLE, AUTHOR, LENGTH }
@Serializable enum class Appearance { SYSTEM, LIGHT, DARK }
@Serializable enum class Destination { SHELF, FOLLOWING, COMPARISON, SHARED, AMBIENT, SETTINGS }
@Serializable enum class ComparisonOrder { RATING, RECENT }
@Serializable enum class SharedSort { AGREEMENT, DISAGREEMENT }
@Serializable enum class FontStyle { SERIF, SANS_SERIF }

/** Display-only date choices; stored source dates keep their ISO form. */
@Serializable
enum class DateStyle(val label: String, pattern: String) {
    MONTH_NAME("Jan 01, 2026", "MMM dd, yyyy"),
    MONTH_FIRST("01/31/2026", "MM/dd/yyyy"),
    DAY_FIRST("31/01/2026", "dd/MM/yyyy"),
    ISO("2026-01-31", "yyyy-MM-dd");

    private val formatter = DateTimeFormatter.ofPattern(pattern, Locale.US)

    /** Formats an ISO date or timestamp prefix; unparseable values are returned unchanged. */
    fun format(value: String): String =
        runCatching { formatter.format(LocalDate.parse(value.take(10))) }.getOrDefault(value)
}

@Serializable
data class Book(
    val id: Long,
    val title: String,
    val author: String = "Unknown author",
    val description: String? = null,
    val coverUrl: String? = null,
    /** Another candidate cover, tried when `coverUrl` cannot be prepared. */
    val alternateCoverUrl: String? = null,
    val finishedDate: String? = null,
    val personalRating: Double? = null,
    val communityRating: Double? = null,
    val ratingsCount: Int? = null,
    val ratingDistribution: List<Int> = emptyList(),
    val pageCount: Int? = null,
    val format: String? = null,
    val publicationYear: Int? = null,
    val genres: List<String> = emptyList(),
    val isRead: Boolean = false,
    val isOwned: Boolean = false,
    val sources: Set<Source> = setOf(Source.HARDCOVER),
    val coverSource: Source = Source.HARDCOVER,
) {
    /** The reading format's display name. Hardcover records Read, Listened, Both, or Ebook. */
    val formatLabel: String? get() = when (format?.lowercase()) {
        null -> null
        "read", "physical" -> "Physical"
        "listened", "audio", "audiobook" -> "Audiobook"
        "ebook", "e-book", "digital" -> "Ebook"
        "both" -> "Physical & audiobook"
        else -> format
    }

    /** The format and finish date, such as "Audiobook • Sep 17, 2026"; missing parts are left out. */
    fun readingSummary(dates: DateStyle) = listOfNotNull(formatLabel, finishedDate?.let(dates::format)).joinToString(" • ")
}

/** The most books a shelf, comparison row, or shared-reads view shows, and the default count. */
const val BOOK_LIMIT = 40

@Serializable
data class Preferences(
    val collection: Collection = Collection.READ,
    val sort: Sort = Sort.DATE_READ,
    val reversed: Boolean = false,
    val count: Int = BOOK_LIMIT,
    val appearance: Appearance = Appearance.SYSTEM,
    val enabledViews: Set<Destination> = setOf(Destination.SHELF, Destination.FOLLOWING, Destination.COMPARISON, Destination.SHARED),
    val readerId: Long? = null,
    val comparisonOrder: ComparisonOrder = ComparisonOrder.RATING,
    val comparisonCount: Int = BOOK_LIMIT,
    /**
     * Views ambient mode cycles through, chosen on the Ambient page. `null` follows the drawer, so
     * social data is never fetched for a view the user has not turned on somewhere.
     */
    val ambientViews: Set<Destination>? = null,
    val viewMinutes: Int = 10,
    val sessionMinutes: Int = 0,
    val sharedSort: SharedSort = SharedSort.AGREEMENT,
    val dateStyle: DateStyle = DateStyle.MONTH_NAME,
    val spoilersForRead: Boolean = false,
    val woodBackground: Boolean = true,
    val font: FontStyle = FontStyle.SERIF,
) {
    fun validated() = copy(
        count = count.coerceIn(1, BOOK_LIMIT), comparisonCount = comparisonCount.coerceIn(1, BOOK_LIMIT),
        ambientViews = ambientViews?.let { views -> views.filter { it in BROWSING_VIEWS }.toSet() + Destination.SHELF },
        enabledViews = enabledViews.filter { it != Destination.SETTINGS && it != Destination.AMBIENT }.toSet() + Destination.SHELF,
        viewMinutes = viewMinutes.takeIf { it in listOf(5, 10, 15) } ?: 10,
        sessionMinutes = sessionMinutes.takeIf { it in listOf(0, 30, 60, 120) } ?: 0,
    )

    /** Views ambient mode may show, independent of the drawer. My Shelf is always included. */
    val ambientDestinations: Set<Destination> get() = ambientViews ?: enabledViews

    /** Views whose data and artwork are prepared: those in the drawer or in ambient mode. */
    val activeViews: Set<Destination> get() = enabledViews + ambientDestinations
}

/** The four browsing views, in drawer order. */
val BROWSING_VIEWS = listOf(Destination.SHELF, Destination.FOLLOWING, Destination.COMPARISON, Destination.SHARED)

@Serializable
data class SourceConfiguration(
    val source: Source,
    val accountId: String,
    val enabled: Boolean = true,
    val server: String = "",
    val username: String = "",
    val requiresVerification: Boolean = false,
)

@Serializable
data class SourceSnapshot(val source: Source, val accountId: String, val books: List<Book>, val syncedAt: Long)

@Serializable
data class Reader(val id: Long, val username: String, val name: String = username, val avatarUrl: String? = null) {
    /** The profile photo as a Hardcover artwork entry, so it is prepared and cached like a cover. */
    fun avatarArtwork(): Book? = avatarUrl?.let { Book(id = id, title = name, coverUrl = it) }
}
@Serializable
data class Review(val text: String = "", val spoiler: Boolean = false)
@Serializable
data class RatedBook(val book: Book, val rating: Double? = null, val review: Review? = null, val readAt: String? = null)
@Serializable
data class Activity(
    val id: Long,
    val reader: Reader,
    val book: Book?,
    val summary: String,
    val createdAt: String,
    val rating: Double? = null,
    val likes: Int? = null,
    val review: Review? = null,
)
@Serializable
data class SocialSnapshot(
    val ownerId: String,
    /** The signed-in reader's profile, loaded with `following`. */
    val owner: Reader? = null,
    val following: List<Reader> = emptyList(),
    val activities: List<Activity> = emptyList(),
    val ownBooks: List<RatedBook> = emptyList(),
    val readerBooks: Map<Long, List<RatedBook>> = emptyMap(),
    val syncedAt: Long = 0,
    val followingSyncedAt: Long = 0,
    val activitiesSyncedAt: Long = 0,
    val ownBooksSyncedAt: Long = 0,
    val readerSyncedAt: Map<Long, Long> = emptyMap(),
)
data class SharedRead(val book: Book, val mine: RatedBook, val theirs: RatedBook)
@Serializable
data class RequestRecord(val service: String, val status: String, val durationMs: Long, val at: Long)

data class LibraryState(
    val preferences: Preferences = Preferences(),
    val configurations: List<SourceConfiguration> = emptyList(),
    val snapshots: List<SourceSnapshot> = emptyList(),
    val books: List<Book> = emptyList(),
    val social: SocialSnapshot? = null,
    val socialErrors: Map<Destination, String> = emptyMap(),
    val isLoading: Boolean = true,
    val isRefreshing: Boolean = false,
    val isPreparingArtwork: Boolean = false,
    val sample: Boolean = false,
    val message: String? = null,
    val requests: List<RequestRecord> = emptyList(),
)

/** A versioned, credential-free interchange document; never a database file copy. */
@Serializable
data class BackupArchive(
    val schemaVersion: Int = 1,
    val exportedAt: Long,
    val preferences: Preferences,
    val configurations: List<SourceConfiguration>,
    val snapshots: List<SourceSnapshot>,
)

class SourceFailure(val kind: Kind, message: String) : Exception(message) {
    enum class Kind { AUTHENTICATION, PERMISSION, NETWORK, RATE_LIMIT, INVALID_DATA, INVALID_INPUT }
}
