package gay.ian.bookworms.domain

import kotlinx.serialization.Serializable

@Serializable enum class Source { HARDCOVER, CWA }
@Serializable enum class Collection {
    READ, OWNED, ALL;

    fun label() = when (this) {
        READ -> "Read books"
        OWNED -> "Owned books"
        ALL -> "All books"
    }
}
@Serializable enum class Sort { DATE_READ, RATING, YEAR, TITLE, AUTHOR, LENGTH, HOT_TAKES }
/** How My Shelf shows a current read's progress on its cover. */
@Serializable enum class ProgressBars {
    HIDDEN, HORIZONTAL, VERTICAL;

    fun label() = when (this) {
        HIDDEN -> "Don't show"
        HORIZONTAL -> "Horizontal"
        VERTICAL -> "Vertical"
    }
}
@Serializable enum class Appearance { SYSTEM, LIGHT, DARK }
@Serializable enum class FontStyle {
    SERIF, SANS_SERIF;

    fun label() = when (this) {
        SERIF -> "Serif"
        SANS_SERIF -> "Sans-serif"
    }
}
@Serializable enum class DateFormat {
    MONTH_NAME, AMERICAN, INTERNATIONAL, ISO;

    fun label() = when (this) {
        MONTH_NAME -> "Jan 01, 2026"
        AMERICAN -> "01/31/2026"
        INTERNATIONAL -> "31/01/2026"
        ISO -> "2026-01-31"
    }
}
@Serializable enum class Destination {
    // FOLLOWING is shown as "Feed"; the stored name stays so saved preferences keep the view.
    SHELF, YEAR_IN_REVIEW, FOLLOWING, COMPARISON, SHARED, FRIENDS_PICKS, SETTINGS;

    val isSocial get() = this == FOLLOWING || this == COMPARISON || this == SHARED || this == FRIENDS_PICKS
    /** Settings is never presented in ambient mode. */
    val supportsAmbient get() = this != SETTINGS
}

/** Shelf, comparison and shared-read collections show at most this many books. */
const val BOOK_LIMIT = 40

/** CWA stays connected and syncs, but new connections are not offered while this is false. */
const val OFFERS_CWA = false
@Serializable enum class ComparisonOrder { RATING, RECENT }
@Serializable enum class SharedReadsOrder {
    REVIEWS_AGREED, REVIEWS_DISAGREED;

    fun label() = when (this) {
        REVIEWS_AGREED -> "Reviews (Agreed)"
        REVIEWS_DISAGREED -> "Reviews (Disagreed)"
    }
}

@Serializable
data class Book(
    val id: Long,
    val title: String,
    val author: String = "Unknown author",
    val description: String? = null,
    val coverUrl: String? = null,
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
    /** Every finished read's date, newest first; empty in snapshots saved before rereads were fetched. */
    val finishedDates: List<String> = emptyList(),
    /** Hardcover's shelf (`status_id`), such as [STATUS_READING]. */
    val statusId: Int? = null,
    /** Fraction of the latest unfinished read completed, 0–1, for a Currently Reading book. */
    val progress: Double? = null,
    /** When the latest unfinished read started, for a Currently Reading book. */
    val startedDate: String? = null,
    /** Listening time of the read edition, for audiobooks. */
    val audioSeconds: Int? = null,
    val seriesId: Long? = null,
    val seriesName: String? = null,
    val seriesPosition: Double? = null,
    /** Every Hardcover series the book belongs to. */
    val seriesMemberships: List<SeriesMembership> = emptyList(),
) {
    val isReading: Boolean get() = statusId == STATUS_READING
    /** How many times the book was finished; an older snapshot with a finish date counts one. */
    val readCount: Int get() = finishedDates.size.takeIf { it > 0 } ?: if (finishedDate != null) 1 else 0
    /** Each finished read's date; a book without the list uses its finish date alone. */
    val allFinishedDates: List<String> get() = finishedDates.ifEmpty { listOfNotNull(finishedDate) }

    fun finishedLabel(format: DateFormat = DateFormat.MONTH_NAME): String = LibraryRules.formatDate(finishedDate, format)

    /** Hardcover records reading formats as Read, Listened, Both or Ebook. */
    val formatLabel: String? get() = when (format?.lowercase()) {
        null -> null
        "read", "physical" -> "Physical"
        "listened", "audio", "audiobook" -> "Audiobook"
        "ebook", "e-book", "digital" -> "Ebook"
        "both" -> "Physical & audiobook"
        else -> format
    }
    /** Each format the book was read in; a book read in two formats counts toward both. */
    val formatParts: List<String> get() = formatLabel?.let { if (it == "Physical & audiobook") listOf("Physical", "Audiobook") else listOf(it) }.orEmpty()
    /** English genres in Hardcover's most-tagged-first order, each once by its display name. */
    fun englishGenres(limit: Int): List<String> = genres.filter(LibraryRules::isEnglishTag).map(LibraryRules::displayGenre)
        .distinctBy { it.lowercase(java.util.Locale.ROOT) }.take(limit)
    /** Listening time for an audiobook when Hardcover records it, such as "12 hr, 5 min"; otherwise pages, such as "1,024 pages". */
    val lengthLabel: String? get() {
        val seconds = audioSeconds?.takeIf { it > 0 && formatParts == listOf("Audiobook") }
        if (seconds != null) {
            val hours = seconds / 3600; val minutes = seconds % 3600 / 60
            return listOfNotNull(hours.takeIf { it > 0 }?.let { "$it hr" }, minutes.takeIf { it > 0 || hours == 0 }?.let { "$it min" }).joinToString(", ")
        }
        return pageCount?.takeIf { it > 0 }?.let { "%,d pages".format(java.util.Locale.US, it) }
    }
    /** Each author named on the book. */
    val authorNames: List<String> get() = author.split(", ").map { it.trim() }.filter { it.isNotEmpty() && it != "Unknown author" }
    /**
     * The series the details label names: the shortest of the book's series (featured first on a
     * tie), with the book's place, such as "Discworld 2 of 41", or "Book 2" without a size that includes it.
     */
    val shownSeries: SeriesMembership? get() = seriesMemberships.sortedWith(
        compareBy<SeriesMembership> { it.size ?: Int.MAX_VALUE }.thenByDescending { it.featured }.thenBy { it.name }).firstOrNull()
}

/** Hardcover `status_id` values. */
const val STATUS_READING = 2
const val STATUS_READ = 3
const val STATUS_IGNORED = 6

/** One of a book's Hardcover series, with the series' size: its primary book count, else its total. */
@Serializable
data class SeriesMembership(
    val seriesId: Long,
    val name: String,
    val position: Double? = null,
    val featured: Boolean = false,
    val compilation: Boolean = false,
    val size: Int? = null,
)

/** The book's place in the series, such as "2 of 3", or "Book 2" when no size includes it. */
fun SeriesMembership.place(): String? {
    val position = position ?: return null
    val number = if (position % 1.0 == 0.0) position.toLong().toString() else position.toString()
    return if (size != null && position <= size) "$number of $size" else "Book $number"
}

/** My Shelf narrowed from book details to one author or genre; never saved. */
@Serializable
data class ShelfFilter(val kind: Kind, val value: String) {
    enum class Kind { AUTHOR, GENRE }
    fun matches(book: Book) = when (kind) {
        Kind.AUTHOR -> value in book.authorNames
        Kind.GENRE -> book.englishGenres(Int.MAX_VALUE).any { it.equals(value, ignoreCase = true) }
    }
}

/** A series' name and main books, one per whole-number position, from the last sync. */
@Serializable
data class SeriesInfo(val id: Long, val name: String, val books: List<SeriesBook> = emptyList())
@Serializable
data class SeriesBook(val id: Long, val title: String, val position: Double, val releaseYear: Int? = null, val coverUrl: String? = null)

@Serializable
data class Preferences(
    val collection: Collection = Collection.ALL,
    val sort: Sort = Sort.DATE_READ,
    val reversed: Boolean = false,
    val count: Int = BOOK_LIMIT,
    val progressBars: ProgressBars = ProgressBars.VERTICAL,
    val appearance: Appearance = Appearance.SYSTEM,
    val fontStyle: FontStyle = FontStyle.SERIF,
    val dateFormat: DateFormat = DateFormat.MONTH_NAME,
    val enabledViews: Set<Destination> = Destination.entries.toSet() - Destination.SETTINGS,
    /** Views ambient mode cycles through, independent of navigation. `null` includes every ambient view. */
    val ambientViews: Set<Destination>? = null,
    /** Views already offered in navigation; `null` in preferences saved before Year in Review. */
    val offeredViews: Set<Destination>? = null,
    /** Reveal spoiler reviews automatically for books this account has read. */
    val showSpoilersForRead: Boolean = false,
    /** Year in Review's chosen year; `null` shows the most recent year. */
    val reviewYear: Int? = null,
    val readerId: Long? = null,
    val comparisonOrder: ComparisonOrder = ComparisonOrder.RATING,
    val comparisonCount: Int = BOOK_LIMIT,
    val sharedReadsOrder: SharedReadsOrder = SharedReadsOrder.REVIEWS_AGREED,
    val viewMinutes: Int = 10,
    val sessionMinutes: Int = 0,
    /** The Hardcover account that turned on the ambient profile QR code; another account sees it off. */
    val profileQrAccount: String? = null,
    /** Set once first-launch setup completes or is skipped during preparation. */
    val welcomeCompleted: Boolean = false,
) {
    /** Views in navigation order; at least one stays visible. */
    val orderedViews: List<Destination> get() = Destination.entries.filter { it in enabledViews && it != Destination.SETTINGS }.ifEmpty { listOf(Destination.SHELF) }
    val ambientOrderedViews: List<Destination> get() = Destination.entries.filter { it.supportsAmbient && ambientViews?.contains(it) ?: true }
    /** Views whose data and artwork must be prepared: those in navigation or ambient mode. */
    val activeViews: Set<Destination> get() = (orderedViews + ambientOrderedViews).toSet()

    /** Adds views introduced after these preferences were saved, once; turning them off later persists. */
    fun migrated(): Preferences {
        val offered = offeredViews ?: setOf(Destination.SHELF, Destination.FOLLOWING, Destination.COMPARISON, Destination.SHARED)
        val all = Destination.entries.toSet() - Destination.SETTINGS
        return copy(enabledViews = enabledViews + (all - offered), offeredViews = all)
    }

    fun validated() = copy(
        count = count.coerceIn(1, BOOK_LIMIT), comparisonCount = comparisonCount.coerceIn(1, BOOK_LIMIT),
        enabledViews = orderedViews.toSet(),
        ambientViews = ambientViews?.filter { it.supportsAmbient }?.toSet(),
        offeredViews = offeredViews?.filter { it != Destination.SETTINGS }?.toSet(),
        reviewYear = reviewYear?.takeIf { it in 1..9999 },
        viewMinutes = viewMinutes.takeIf { it in listOf(5, 10, 15) } ?: 10,
        sessionMinutes = sessionMinutes.takeIf { it in listOf(0, 30, 60, 120) } ?: 0,
    )
}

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
data class SourceSnapshot(
    val source: Source,
    val accountId: String,
    val books: List<Book>,
    val syncedAt: Long,
    /** Series the books belong to, for details; Hardcover only. */
    val series: List<SeriesInfo> = emptyList(),
)

@Serializable
data class Reader(val id: Long, val username: String, val name: String = username, val avatarUrl: String? = null)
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
/** A book followed readers loved, with those readers and their average rating. */
data class FriendPick(val book: Book, val readers: List<Reader>, val average: Double)
/** Another Hardcover member's written review, fetched only when details explicitly request it. */
data class CommunityReview(val id: Long, val reader: Reader, val rating: Double?, val review: Review, val likes: Int)

/** Spoiler reviews stay hidden unless the account has read the book and the policy reveals them. */
fun Review.forReader(preferences: Preferences, isRead: Boolean) = if (spoiler && preferences.showSpoilersForRead && isRead) copy(spoiler = false) else this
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

@Serializable
data class DeviceAuth(
    val deviceCode: String,
    val userCode: String,
    val verificationUri: String,
    val verificationUriComplete: String,
    val expiresIn: Int = 900,
    val interval: Int = 5,
)

@Serializable
data class OAuthTokens(
    val accessToken: String,
    val tokenType: String = "Bearer",
    val expiresIn: Long? = null,
    val refreshToken: String? = null,
    val scope: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
)

sealed interface OAuthPollResult {
    data class Success(val tokens: OAuthTokens) : OAuthPollResult
    data object Pending : OAuthPollResult
    data class SlowDown(val intervalSeconds: Int) : OAuthPollResult
    data object AccessDenied : OAuthPollResult
    data object ExpiredToken : OAuthPollResult
    data class Error(val message: String) : OAuthPollResult
}
