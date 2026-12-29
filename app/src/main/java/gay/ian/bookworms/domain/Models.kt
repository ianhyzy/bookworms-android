package gay.ian.bookworms.domain

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.SetSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import java.text.NumberFormat
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale
import kotlin.math.abs

@Serializable enum class Source { HARDCOVER, CWA }
/**
 * Shelf collections. [READ] is the Read books collection: up to [LibraryRules.READING_LIMIT] current reads,
 * then read books. It keeps the serialized name `READ` so saved preferences decode.
 */
@Serializable enum class Collection { READ, OWNED, ALL }
/** Shelf orders. [HOT_TAKES] puts the largest gap between the reader's and the community's rating first. */
@Serializable enum class Sort { DATE_READ, RATING, YEAR, TITLE, AUTHOR, LENGTH, HOT_TAKES }
/** How current reads show progress on My Shelf and its ambient shelf. */
@Serializable enum class ProgressStyle { HIDDEN, HORIZONTAL, VERTICAL }
@Serializable enum class Appearance { SYSTEM, LIGHT, DARK }
@Serializable enum class Destination { SHELF, YEAR_IN_REVIEW, FOLLOWING, COMPARISON, SHARED, FRIENDS_PICKS, AMBIENT, SETTINGS }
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
    fun format(value: String): String = isoDate(value)?.let { format(it) } ?: value

    fun format(date: LocalDate): String = formatter.format(date)
}

/** The calendar date a `yyyy-MM-dd` date or timestamp starts with, or `null` when it starts with no valid date. */
fun isoDate(value: String): LocalDate? =
    try { LocalDate.parse(value.take(10)) } catch (_: DateTimeParseException) { null }

/** The author name sources record when a book has none. */
const val UNKNOWN_AUTHOR = "Unknown author"

@Serializable
data class Book(
    val id: Long,
    val title: String,
    val author: String = UNKNOWN_AUTHOR,
    val description: String? = null,
    val coverUrl: String? = null,
    /** Another candidate cover, tried when `coverUrl` cannot be prepared. */
    val alternateCoverUrl: String? = null,
    /** The most recent finish, a `yyyy-MM-dd` date or a timestamp that starts with one. */
    val finishedDate: String? = null,
    /**
     * Every finished read's date, newest first, in [finishedDate]'s format; its first element is
     * [finishedDate]. `null` when only [finishedDate] is known, as in other readers' libraries.
     */
    val finishedDates: List<String>? = null,
    val personalRating: Double? = null,
    /** Hardcover's community average, above 0 to 5; `null` when nobody has rated the book. */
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
    /** The listening time of the audiobook edition read, when Hardcover records it. */
    val audioSeconds: Int? = null,
    /** Whether the book is on the reader's Hardcover Currently Reading shelf; CWA never sets it. */
    val isReading: Boolean = false,
    /** The fraction of the current read completed, from 0 to 1, when Hardcover records progress. */
    val progress: Double? = null,
    /** The current read's start date, `yyyy-MM-dd`. */
    val startedDate: String? = null,
    /**
     * Every Hardcover series the book belongs to, once each in Hardcover's order. Snapshots saved
     * before memberships were fetched decode it as empty until the next sync.
     */
    val seriesMemberships: List<SeriesMembership> = emptyList(),
) {
    /** The IDs of [seriesMemberships], which a sync downloads. */
    val seriesIds: List<Long> get() = seriesMemberships.map { it.seriesId }

    /**
     * The reading format's display name, or `null` unless the reader has read the book or is reading
     * it now, as on the Apple apps: any other book's [format] describes the edition on its library
     * entry, which the reader hasn't read. Hardcover records Read, Listened, Both, or Ebook.
     */
    val formatLabel: String? get() = when (format?.takeIf { isRead || finishedDate != null || isReading }?.lowercase()) {
        null -> null
        "read", "physical" -> "Physical"
        "listened", "audio", "audiobook" -> "Audiobook"
        "ebook", "e-book", "digital" -> "Ebook"
        "both" -> "Physical & audiobook"
        else -> format
    }

    /** Each format the book was read in, splitting "Physical & audiobook" into both. */
    val formatParts: List<String> get() = formatLabel?.let { if (it == "Physical & audiobook") listOf("Physical", "Audiobook") else listOf(it) }.orEmpty()

    /**
     * The length as the Apple apps write it: the listening time for an audiobook when Hardcover
     * records it, such as "12 hr, 5 min", otherwise the page count, such as "1,024 pages".
     */
    val lengthLabel: String? get() = audioSeconds?.takeIf { formatLabel == "Audiobook" && it > 0 }?.let(::listeningTime)
        ?: pageCount?.takeIf { it > 0 }?.let { "${NumberFormat.getIntegerInstance().format(it)} pages" }

    /** Every finish date, newest first: [finishedDates], or [finishedDate] alone when that is all that's known. */
    val finishes: List<String> get() = finishedDates ?: listOfNotNull(finishedDate)

    /** How many times the reader finished the book. */
    val readCount: Int get() = finishes.size

    /** The reader's rating, from above 0 to 5; a rating of 0 counts as no rating. */
    val validRating: Double? get() = personalRating?.takeIf { it > 0 && it <= 5 }

    /** The gap between the reader's and the community's rating, or `null` unless both exist. */
    val ratingGap: Double? get() = validRating?.let { mine -> communityRating?.let { abs(mine - it) } }

    /** The author's name, or `null` when the source recorded none. */
    val knownAuthor: String? get() = author.takeIf { it.isNotBlank() && it != UNKNOWN_AUTHOR }

    /** Whether the reader finished the book or marked it read, and isn't reading it again now. */
    val isFinished: Boolean get() = !isReading && (isRead || finishedDate != null)

    /** The format and finish date, such as "Audiobook • Sep 17, 2026"; missing parts are left out. */
    fun readingSummary(dates: DateStyle) = listOfNotNull(formatLabel, finishedDate?.let(dates::format)).joinToString(" • ")
}

/**
 * Abbreviated hours and minutes, such as "12 hr, 5 min", "2 hr", or "45 min". Seconds round to the
 * nearest minute, half to even, as Foundation's duration format does on the Apple apps.
 */
internal fun listeningTime(seconds: Int): String {
    val minutes = Math.rint(seconds / 60.0).toInt()
    val hours = minutes / 60
    return listOfNotNull("$hours hr".takeIf { hours > 0 }, "${minutes % 60} min".takeIf { hours == 0 || minutes % 60 > 0 }).joinToString(", ")
}

/** The most books a shelf, comparison row, or shared-reads view shows, and the default count. */
const val BOOK_LIMIT = 40

@Serializable
data class Preferences(
    val collection: Collection = Collection.ALL,
    val sort: Sort = Sort.DATE_READ,
    val reversed: Boolean = false,
    val count: Int = BOOK_LIMIT,
    val progressStyle: ProgressStyle = ProgressStyle.VERTICAL,
    val appearance: Appearance = Appearance.SYSTEM,
    @Serializable(with = KnownViews::class)
    val enabledViews: Set<Destination> = setOf(Destination.SHELF, Destination.YEAR_IN_REVIEW, Destination.FOLLOWING, Destination.COMPARISON, Destination.SHARED, Destination.FRIENDS_PICKS),
    /** Whether saved preferences have been offered Year in Review, so turning it off persists. */
    val yearInReviewOffered: Boolean = false,
    /** Whether saved preferences have been offered Friends' Picks, so turning it off persists. */
    val friendsPicksOffered: Boolean = false,
    /** Whether first-launch welcome has been completed. */
    val welcomeCompleted: Boolean = false,
    val readerId: Long? = null,
    val comparisonOrder: ComparisonOrder = ComparisonOrder.RATING,
    val comparisonCount: Int = BOOK_LIMIT,
    /**
     * Views ambient mode cycles through, chosen on the Ambient page. `null` follows the drawer, so
     * social data is never fetched for a view the user has not turned on somewhere.
     */
    @Serializable(with = KnownViews::class)
    val ambientViews: Set<Destination>? = null,
    val viewMinutes: Int = 10,
    val sessionMinutes: Int = 0,
    val sharedSort: SharedSort = SharedSort.AGREEMENT,
    val dateStyle: DateStyle = DateStyle.MONTH_NAME,
    val spoilersForRead: Boolean = false,
    val woodBackground: Boolean = true,
    val font: FontStyle = FontStyle.SERIF,
    /** Whether ambient mode and the screensaver show a QR code for the reader's Hardcover profile; off until the reader turns it on. */
    val showsProfileCode: Boolean = false,
) {
    fun validated() = copy(
        count = count.coerceIn(1, BOOK_LIMIT), comparisonCount = comparisonCount.coerceIn(1, BOOK_LIMIT),
        ambientViews = ambientViews?.filter { it in BROWSING_VIEWS }?.toSet(),
        // Any view can be hidden, but the drawer keeps at least one: My Shelf when none remain.
        enabledViews = enabledViews.filter { it in BROWSING_VIEWS }.toSet().ifEmpty { setOf(Destination.SHELF) },
        viewMinutes = viewMinutes.takeIf { it in listOf(5, 10, 15) } ?: 10,
        sessionMinutes = sessionMinutes.takeIf { it in listOf(0, 30, 60, 120) } ?: 0,
    )

    /**
     * Adds Year in Review and Friends' Picks once each to preferences saved before they existed;
     * turning one off afterward persists.
     */
    fun migrated() = copy(
        enabledViews = enabledViews + listOfNotNull(Destination.YEAR_IN_REVIEW.takeUnless { yearInReviewOffered }, Destination.FRIENDS_PICKS.takeUnless { friendsPicksOffered }),
        yearInReviewOffered = true, friendsPicksOffered = true,
    )

    /**
     * Views ambient mode may show, independent of the drawer; it can be empty, which disables Start.
     * [validated] keeps both sets to [BROWSING_VIEWS].
     */
    val ambientDestinations: Set<Destination> get() = ambientViews ?: enabledViews

    /** The drawer's views in drawer order; the first is where the app opens and Back returns. */
    val drawerViews: List<Destination> get() = Destination.entries.filter { it in enabledViews }

    /**
     * The views the reader saved for the drawer and ambient mode. Social syncs fetch data for these;
     * the example profile, which never syncs, doesn't change them.
     */
    val activeViews: Set<Destination> get() = enabledViews + ambientDestinations
}

/** A saved view set that drops views this version doesn't know, as after a downgrade, instead of failing to decode. */
internal object KnownViews : KSerializer<Set<Destination>> {
    private val names = SetSerializer(String.serializer())
    override val descriptor = names.descriptor
    override fun serialize(encoder: Encoder, value: Set<Destination>) = names.serialize(encoder, value.mapTo(linkedSetOf()) { it.name })
    override fun deserialize(decoder: Decoder): Set<Destination> =
        names.deserialize(decoder).mapNotNullTo(linkedSetOf()) { name -> Destination.entries.firstOrNull { it.name == name } }
}

/** The views that show books, in drawer order: the ones the drawer and ambient mode each choose from. */
val BROWSING_VIEWS = listOf(Destination.SHELF, Destination.YEAR_IN_REVIEW, Destination.FOLLOWING, Destination.COMPARISON, Destination.SHARED, Destination.FRIENDS_PICKS)

/** The drawer's views while the example profile shows, as on tvOS: every view without social data. */
val EXAMPLE_VIEWS = listOf(Destination.SHELF, Destination.YEAR_IN_REVIEW)

@Serializable
data class SourceConfiguration(
    val source: Source,
    val accountId: String,
    val enabled: Boolean = true,
    val server: String = "",
    val username: String = "",
    val requiresVerification: Boolean = false,
    /**
     * The signed-in reader's Hardcover profile, kept with the account outside the social snapshot,
     * so a rejected login, which clears social data, keeps the drawer's photo and name across
     * relaunches. A social sync downloads it; `null` until then, and for CWA.
     */
    val profile: Reader? = null,
)

@Serializable
data class SourceSnapshot(
    val source: Source, val accountId: String, val books: List<Book>, val syncedAt: Long,
    /** The series of a Hardcover snapshot's books; `null` for CWA. */
    val series: List<SeriesInfo>? = null,
)

/** One Hardcover series a book belongs to; the Apple apps keep the same fields. */
@Serializable
data class SeriesMembership(
    val seriesId: Long,
    val name: String,
    /** The book's position, such as 3, or 2.5 for a companion work. */
    val position: Double? = null,
    /** Whether Hardcover features this series for the book. */
    val featured: Boolean = false,
    /** Whether the book collects other books of the series, such as an omnibus. */
    val compilation: Boolean = false,
    /** The series' main books (Hardcover's primary book count, else its total), when known. */
    val size: Int? = null,
) {
    companion object {
        /**
         * The series a book's label names, by tvOS's `SeriesDesigns.shownSeries` rule, which the
         * Apple apps share: a compilation, such as an omnibus, last; then the fewest books, with an
         * unknown or one-book size last; then a featured series; then the lower series ID.
         */
        fun shortest(memberships: List<SeriesMembership>): SeriesMembership? = memberships.minWithOrNull(
            compareBy<SeriesMembership> { it.compilation }.thenBy { it.size?.takeIf { size -> size >= 2 } ?: Int.MAX_VALUE }
                .thenByDescending { it.featured }.thenBy { it.seriesId })
    }
}

/**
 * One book of a series as the series pop-up lists it, with [book], the library's copy, when the
 * reader has it. The Apple apps list a series the same way (`SeriesEntry`).
 */
data class SeriesEntry(val id: Long, val title: String, val position: Double, val releaseYear: Int?, val coverUrl: String?, val book: Book?) {
    /** Whether this entry is `book`'s: Hardcover's entry for it, or the library's copy standing in at its position. */
    fun isFor(book: Book): Boolean = id == book.id || this.book?.id == book.id

    companion object {
        /**
         * The books of each series in `ids` in reading order, as tvOS's `SeriesEntry.listings`: a
         * series with nothing to list has no entry. `infos`, Hardcover's lists from the last sync,
         * give one main book per whole-number position; the library book with the entry's ID, else
         * a library book at that position, stands in for it, and library books at other positions,
         * such as a novella at 2.5, join in order. Without a list, the library's own books in the
         * series show. `library` holds Hardcover books, whose IDs the lists use.
         */
        fun listings(ids: Set<Long>, infos: Map<Long, SeriesInfo>, library: List<Book>): Map<Long, List<SeriesEntry>> {
            val owned = mutableMapOf<Long, MutableMap<Double, Book>>()
            for (book in library) for (membership in book.seriesMemberships.distinctBy { it.seriesId }) {
                val position = membership.position ?: continue
                if (membership.seriesId in ids) owned.getOrPut(membership.seriesId) { mutableMapOf() }.putIfAbsent(position, book)
            }
            val byId = library.associateBy { it.id }
            return ids.mapNotNull { id ->
                val mine = owned[id].orEmpty()
                val listed = infos[id]?.books.orEmpty().map { SeriesEntry(it.id, it.title, it.position, it.releaseYear, it.coverUrl, byId[it.id] ?: mine[it.position]) }
                val positions = listed.map { it.position }.toSet()
                val books = listed.mapNotNull { it.book?.id }.toSet()
                val extra = mine.filter { (position, book) -> position !in positions && book.id !in books }
                    .map { (position, book) -> SeriesEntry(book.id, book.title, position, book.publicationYear, book.coverUrl, book) }
                (listed + extra).sortedWith(compareBy<SeriesEntry> { it.position }.thenBy { it.id }).takeIf { it.isNotEmpty() }?.let { id to it }
            }.toMap()
        }
    }
}

/**
 * Where the series pop-up starts: `book`'s entry ([SeriesEntry.isFor]), else the first, because a
 * book without a position, such as an omnibus, has no entry in the series it belongs to.
 */
fun List<SeriesEntry>.startIndex(book: Book): Int = indexOfFirst { it.isFor(book) }.coerceAtLeast(0)

/**
 * A book's series as details show them, as on the Apple apps: [membership], the series the label
 * names, among [all] the book's series, with the books each lists ([SeriesEntry.listings]).
 */
data class ShownSeries(val membership: SeriesMembership, val all: List<SeriesMembership>, val listings: Map<Long, List<SeriesEntry>>) {
    /** Whether `seriesId` lists books to open. */
    fun opens(seriesId: Long): Boolean = listings[seriesId].orEmpty().isNotEmpty()

    /**
     * Whether the label opens: the list of the book's series when it has two or more, or its one
     * series' books when that lists two or more. Otherwise the label is text.
     */
    val opens: Boolean get() = all.size > 1 || listings[membership.seriesId].orEmpty().size > 1
}

/** A Hardcover series and its main books, fetched during sync so details can show it offline. */
@Serializable
data class SeriesInfo(val id: Long, val name: String, /** One book per whole-number position, earliest first. */ val books: List<SeriesBook>) {
    @Serializable
    data class SeriesBook(val id: Long, val title: String, val position: Double, val releaseYear: Int? = null, val coverUrl: String? = null)
}

/**
 * A Hardcover reader. `name` is the name every view shows: the profile's name, or [handle] for a
 * profile without one, as tvOS's `displayName`. The Hardcover parser also gives a blank name the
 * handle, where tvOS shows the blank.
 */
@Serializable
data class Reader(val id: Long, val username: String, val name: String = handle(username), val avatarUrl: String? = null) {
    /** The profile photo as a Hardcover artwork entry, so it is prepared and cached like a cover. */
    fun avatarArtwork(): Book? = avatarUrl?.let { Book(id = id, title = name, coverUrl = it) }

    companion object {
        /** How the views name a reader whose profile has no name: `@username`. */
        fun handle(username: String) = "@$username"
    }
}
@Serializable
data class Review(val text: String = "", val spoiler: Boolean = false)

/** A community member's written review of a book, fetched on explicit request for book details. */
data class CommunityReview(val id: Long, val reader: Reader, val rating: Double?, val text: String, val spoiler: Boolean, val likes: Int = 0)
@Serializable
data class RatedBook(val book: Book, val rating: Double? = null, val review: Review? = null, val readAt: String? = null, /** Hardcover likes on the review, when Hardcover reports them. */ val likes: Int? = null) {
    /**
     * Whether the library's owner ever finished the book or marked it read; a rating alone doesn't
     * count. Unlike [Book.isFinished], a reread in progress still counts.
     */
    val hasRead: Boolean get() = readAt != null || book.isRead
}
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
    /** Books on the reader's Ignored shelf, synced with [ownBooks]. */
    val ignoredBooks: Set<Long> = emptySet(),
    val readerBooks: Map<Long, List<RatedBook>> = emptyMap(),
    val syncedAt: Long = 0,
    val followingSyncedAt: Long = 0,
    val activitiesSyncedAt: Long = 0,
    val ownBooksSyncedAt: Long = 0,
    val readerSyncedAt: Map<Long, Long> = emptyMap(),
    /** Readers synced only for Friends' Picks, whose saved library keeps only ratings of at least [LibraryRules.PICK_MINIMUM_RATING]. */
    val pickOnlyReaders: Set<Long> = emptySet(),
)
data class SharedRead(val book: Book, val mine: RatedBook, val theirs: RatedBook)
/** A followed reader's entry for one book in their synced library, for book details; never saved. */
data class FriendRead(val reader: Reader, val read: RatedBook)
/** A book followed readers rated highly that the reader hasn't read; derived from a social snapshot, never saved. */
data class FriendPick(val book: Book, /** Followed readers who rated it highly, highest rating first. */ val fans: List<Reader>, val averageRating: Double)
/** A My Shelf filter chosen from book details. It lasts for the app session and is never saved. */
sealed interface ShelfFilter {
    /** The author or display genre, as details show it. */
    val name: String
    fun matches(book: Book): Boolean
    data class Author(override val name: String) : ShelfFilter { override fun matches(book: Book) = book.author == name }
    /** Matches any of the book's genres in [displayGenre] form, not only the three details show. */
    data class Genre(override val name: String) : ShelfFilter { override fun matches(book: Book) = book.genres.any { displayGenre(it) == name } }
}
data class LibraryState(
    val preferences: Preferences = Preferences(),
    val configurations: List<SourceConfiguration> = emptyList(),
    val snapshots: List<SourceSnapshot> = emptyList(),
    val books: List<Book> = emptyList(),
    val social: SocialSnapshot? = null,
    /** The messages of the social datasets whose latest sync failed, for Settings → Sources. */
    val socialFailures: List<String> = emptyList(),
    /**
     * Whether Following or the feed failed in the latest social sync for a reason other than a
     * rejected login or a missing permission, such as the network, as tvOS's `loadFailed`. Feed,
     * Compare Shelves, and Book Club then say their data couldn't load rather than how to connect.
     */
    val socialLoadFailed: Boolean = false,
    /** Sources whose latest library sync failed; a successful sync clears its entry. */
    val failedSources: Set<Source> = emptySet(),
    /**
     * When each enabled source with a working login next syncs on its own, which Settings →
     * Sources shows as its next check, as tvOS's `sourceStatus` does. A source is missing while a
     * sync is due.
     */
    val nextSyncs: Map<Source, Long> = emptyMap(),
    val isLoading: Boolean = true,
    /** Whether a connection or a refresh task, queued or running, is under way. */
    val isRefreshing: Boolean = false,
    /** Whether a connection or a cover preparation, waiting or running, is under way, so missing covers may still arrive. */
    val isPreparingArtwork: Boolean = false,
    /**
     * Whether the shelf shows the bundled example profile ([LibraryRepository.showExample]): the
     * owner's real reading, read-only and in memory only. It loads no social data, and connecting
     * a source ends it.
     */
    val example: Boolean = false,
    /**
     * Whether the welcome and the empty shelf offer View example profile: the build bundles it, no
     * source is saved, even a turned-off one, and it isn't showing.
     */
    val offersExample: Boolean = false,
    /**
     * The latest sync or source message, such as a failed sync, which Settings → Sources shows.
     * It never opens a dialog, so a sync never interrupts the reader; the next sync clears it.
     */
    val message: String? = null,
    /** Series of the active Hardcover snapshot, or of the example profile, by ID. */
    val series: Map<Long, SeriesInfo> = emptyMap(),
) {
    /** Whether a refresh can reach any source; it skips disabled sources and logins that need verification. */
    val canSync: Boolean get() = configurations.any { it.enabled && !it.requiresVerification }

    /** Whether an enabled source is connected, as tvOS's `isConnected`. */
    val isConnected: Boolean get() = configurations.any { it.enabled }

    /**
     * The drawer's views in drawer order: the reader's choice, or while the example profile shows,
     * [EXAMPLE_VIEWS]. The example's list is never saved, so the reader's choice returns when it ends.
     */
    val drawerViews: List<Destination> get() = if (example) EXAMPLE_VIEWS else preferences.drawerViews

    /**
     * Views whose collections and artwork are prepared: the drawer shown now, which is the example's
     * while it shows, and ambient mode.
     */
    val preparedViews: Set<Destination> get() = drawerViews.toSet() + preferences.ambientDestinations

    private val hardcover: SourceConfiguration? get() = configurations.firstOrNull { it.source == Source.HARDCOVER && it.enabled }

    /**
     * The signed-in reader's saved Hardcover profile while Hardcover is on. It outlives a rejected
     * login, so the drawer and views still show whose account it is; Disconnect removes it.
     */
    val owner: Reader? get() = hardcover?.profile

    /**
     * Whether the enabled Hardcover source needs reconnecting, such as after Hardcover rejected its
     * login, which marks the drawer's profile and Settings item. Never connecting Hardcover, or
     * turning it off, shows no mark.
     */
    val hardcoverNeedsReconnect: Boolean get() = hardcover?.requiresVerification == true

    /** Whether the first-launch welcome modal should be offered. */
    val shouldOfferWelcome: Boolean get() =
        !preferences.welcomeCompleted &&
        configurations.none { it.enabled } &&
        snapshots.all { it.books.isEmpty() }

    /**
     * The series details show for `book`, or `null` when it is in none. A social copy carries no
     * series, so it uses this library's Hardcover copy.
     */
    fun shownSeries(book: Book): ShownSeries? {
        val all = book.seriesMemberships.ifEmpty {
            books.firstOrNull { Source.HARDCOVER in book.sources && Source.HARDCOVER in it.sources && it.id == book.id }?.seriesMemberships.orEmpty()
        }
        val shown = SeriesMembership.shortest(all) ?: return null
        return ShownSeries(shown, all, SeriesEntry.listings(all.map { it.seriesId }.toSet(), series, books.filter { Source.HARDCOVER in it.sources }))
    }
}

class SourceFailure(val kind: Kind, message: String) : Exception(message) {
    /** [TIMEOUT] is a request the server didn't answer in time; [NETWORK] covers every other connection failure. */
    enum class Kind { AUTHENTICATION, PERMISSION, NETWORK, TIMEOUT, RATE_LIMIT, INVALID_DATA, INVALID_INPUT }

    companion object {
        /** What every view and Settings say when Hardcover rejects the saved login. */
        const val REJECTED_HARDCOVER_LOGIN = "The Hardcover login is invalid or expired."

        /**
         * Whether a failed social dataset means Feed and the comparison views couldn't load, as
         * tvOS's `loadFailed`: Following or the feed failed for a reason a new sign-in wouldn't fix.
         * A rejected login or a missing permission asks the reader to reconnect instead.
         */
        fun failsSocialLoad(dataset: String, kind: Kind?): Boolean =
            kind != Kind.AUTHENTICATION && kind != Kind.PERMISSION && dataset in setOf("following", "activities")
    }
}
