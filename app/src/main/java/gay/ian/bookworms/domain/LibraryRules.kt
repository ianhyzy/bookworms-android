package gay.ian.bookworms.domain

import java.text.CollationKey
import java.text.Collator
import java.text.Normalizer
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.Year
import java.util.Locale
import kotlin.math.abs

/**
 * Prepares collections outside composition and preserves unknown values at the end of either order.
 * Counts and limits are used as given: preferences arrive validated ([Preferences.validated]), and
 * other limits are the rules' own constants.
 */
object LibraryRules {
    /**
     * Books from every snapshot, one per Hardcover ID. Hardcover books never merge with each other,
     * even with the same title and author, because Hardcover can list one real book under two IDs
     * and cleaning that up isn't the app's job. A CWA book has no Hardcover ID, so it joins the first
     * Hardcover book with its normalized title and author ([matchingKey]), else stands alone.
     * Hardcover supplies reading metadata; CWA adds ownership without replacing it.
     */
    fun merge(snapshots: List<SourceSnapshot>): List<Book> {
        val merged = linkedMapOf<String, Book>()
        val hardcoverKeys = hashMapOf<String, String>()
        snapshots.sortedBy { if (it.source == Source.HARDCOVER) 0 else 1 }.forEach { snapshot ->
            snapshot.books.forEach { original ->
                val book = original.copy(sources = setOf(snapshot.source))
                val own = "${snapshot.source}:${book.id}"
                val title = matchingKey(book)
                val key = if (snapshot.source == Source.HARDCOVER) own.also { if (title != null) hardcoverKeys.putIfAbsent(title, it) }
                    else title?.let(hardcoverKeys::get) ?: own
                val existing = merged[key]
                merged[key] = if (existing == null) book else existing.copy(
                    isOwned = existing.isOwned || book.isOwned,
                    isRead = existing.isRead || book.isRead,
                    sources = existing.sources + book.sources,
                    description = existing.description ?: book.description,
                    pageCount = existing.pageCount ?: book.pageCount,
                    publicationYear = existing.publicationYear ?: book.publicationYear,
                    coverUrl = existing.coverUrl ?: book.coverUrl,
                    alternateCoverUrl = if (existing.coverUrl != null) existing.alternateCoverUrl else book.alternateCoverUrl,
                    coverSource = if (existing.coverUrl != null) existing.coverSource else book.coverSource,
                )
            }
        }
        return merged.values.sortedWith(compareByDescending<Book> { it.finishedDate ?: "" }.thenByDescending { it.id })
    }

    /** The most current reads that lead the Read Books and All books collections. */
    const val READING_LIMIT = 3

    /**
     * The shelf in display order. Except for Owned, it leads with up to [READING_LIMIT] current reads,
     * most recently started first; they ignore the sort and count toward the shelf's limit.
     */
    fun select(books: List<Book>, preferences: Preferences): List<Book> {
        val reading = if (preferences.collection == Collection.OWNED) emptyList() else books.filter { it.isReading }
            .sortedWith(compareByDescending<Book> { it.startedDate.orEmpty() }.thenByDescending { it.id }).take(READING_LIMIT)
        val text = textOrder()
        val sorted = books.filter {
            it !in reading && when (preferences.collection) {
                Collection.READ -> it.isFinished
                Collection.OWNED -> it.isOwned
                Collection.ALL -> true
            }
        }.sortedWith { a, b ->
            val order = when (preferences.sort) {
                Sort.DATE_READ -> compare(a.finishedDate, b.finishedDate, true, preferences.reversed)
                Sort.RATING -> compare(a.personalRating, b.personalRating, true, preferences.reversed)
                Sort.YEAR -> compare(a.publicationYear, b.publicationYear, true, preferences.reversed)
                Sort.LENGTH -> compare(a.pageCount, b.pageCount, false, preferences.reversed)
                Sort.TITLE -> compare(a.title.takeIf { it.isNotBlank() }, b.title.takeIf { it.isNotBlank() }, false, preferences.reversed, text)
                Sort.AUTHOR -> compare(a.knownAuthor, b.knownAuthor, false, preferences.reversed, text)
                Sort.HOT_TAKES -> compare(a.ratingGap, b.ratingGap, true, preferences.reversed)
            }
            if (order != 0) order else a.id.compareTo(b.id)
        }
        return (reading + sorted).take(preferences.count)
    }

    /** One reader's comparison row: rated or dated books, by [Preferences.comparisonOrder], up to [Preferences.comparisonCount]. */
    fun comparison(books: List<RatedBook>, preferences: Preferences): List<RatedBook> = books
        .filter { if (preferences.comparisonOrder == ComparisonOrder.RATING) it.rating != null else it.readAt != null }
        .sortedWith(Comparator<RatedBook> { a, b ->
            if (preferences.comparisonOrder == ComparisonOrder.RATING) compare(a.rating, b.rating, true, false)
                else compare(a.readAt, b.readAt, true, false)
        }.thenBy(textOrder()) { it.book.title }.thenBy { it.book.id })
        .take(preferences.comparisonCount)

    /**
     * Intersect full libraries before limiting; short shelves can miss shared titles.
     * Books with written reviews from both readers rank first, then from one reader, then the rest.
     */
    fun shared(mine: List<RatedBook>, theirs: List<RatedBook>, limit: Int = BOOK_LIMIT, sort: SharedSort = SharedSort.AGREEMENT): List<SharedRead> {
        val other = theirs.filter { it.rating != null }.associateBy { it.book.id }
        fun written(rated: RatedBook) = if (rated.review?.text.isNullOrBlank()) 0 else 1
        fun total(read: SharedRead) = (read.mine.rating ?: 0.0) + (read.theirs.rating ?: 0.0)
        fun gap(read: SharedRead) = abs((read.mine.rating ?: 0.0) - (read.theirs.rating ?: 0.0))
        val reviewed = compareByDescending<SharedRead> { written(it.mine) + written(it.theirs) }
        val ratings = if (sort == SharedSort.AGREEMENT) reviewed.thenByDescending(::total).thenBy(::gap)
            else reviewed.thenByDescending(::gap).thenByDescending(::total)
        return mine.filter { it.rating != null }.distinctBy { it.book.id }.mapNotNull { own ->
            other[own.book.id]?.let { SharedRead(own.book, own, it) }
        }.sortedWith(ratings.thenBy(textOrder()) { it.book.title }.thenBy { it.book.id })
            .take(limit)
    }

    /** The lowest rating, out of 5, that makes a followed reader a fan of a Friends' Pick. */
    const val PICK_MINIMUM_RATING = 4.0
    /** The most followed readers' libraries a sync downloads for Friends' Picks. */
    const val PICK_READER_LIMIT = 10

    /**
     * Books followed readers rated at least [PICK_MINIMUM_RATING] in their synced libraries or the
     * feed, which replaces the same reader's library rating. Books the reader finished, marked read,
     * or put on the Ignored shelf are left out; their other shelves, such as Want to Read, stay.
     * Ranked by fans, then average rating, title, and ID. Empty until the reader's own library has
     * synced, because read books could not otherwise be left out.
     */
    fun friendPicks(social: SocialSnapshot, limit: Int = BOOK_LIMIT): List<FriendPick> {
        if (social.ownBooksSyncedAt == 0L) return emptyList()
        val read = social.ownBooks.filter { it.hasRead }.map { it.book.id }.toSet() + social.ignoredBooks
        val following = social.following.associateBy { it.id }
        val ratings = linkedMapOf<Long, MutableMap<Long, Double>>()
        val books = hashMapOf<Long, Book>()
        fun rate(book: Book, reader: Long, rating: Double) {
            if (reader !in following || book.id in read) return
            if (rating in PICK_MINIMUM_RATING..5.0) {
                ratings.getOrPut(book.id) { hashMapOf() }[reader] = rating
                books.putIfAbsent(book.id, book)
            } else ratings[book.id]?.let { byReader ->
                byReader.remove(reader)
                if (byReader.isEmpty()) {
                    ratings.remove(book.id)
                    books.remove(book.id)
                }
            }
        }
        social.readerBooks.toSortedMap().forEach { (reader, library) ->
            library.forEach { rated -> rated.rating?.takeIf { it >= PICK_MINIMUM_RATING }?.let { rate(rated.book, reader, it) } }
        }
        // The feed lists newest first, so each reader's latest rating of a book replaces the library's.
        social.activities.mapNotNull { activity -> activity.book?.let { book -> activity.rating?.let { Triple(book, activity.reader.id, it) } } }
            .distinctBy { (book, reader) -> book.id to reader }
            .forEach { (book, reader, rating) -> rate(book, reader, rating) }
        return ratings.map { (id, byReader) ->
            val fans = byReader.entries.sortedWith(compareByDescending<Map.Entry<Long, Double>> { it.value }.thenBy { it.key })
            FriendPick(books.getValue(id), fans.map { following.getValue(it.key) }, byReader.values.average())
        }.sortedWith(compareByDescending<FriendPick> { it.fans.size }.thenByDescending { it.averageRating }
            .thenBy(textOrder()) { it.book.title }.thenBy { it.book.id }).take(limit)
    }

    /**
     * Followed readers whose synced libraries show they finished or marked read `book`, highest rated
     * first, then by name; a rating alone, such as on a book they didn't finish, doesn't count. The TV
     * keeps the selected comparison reader's library and, for Friends' Picks, up to
     * [PICK_READER_LIMIT] more, and a library kept only for Friends' Picks holds just that reader's
     * books rated [PICK_MINIMUM_RATING] or higher, without reviews. Readers outside those
     * libraries, and blocked readers, never appear.
     */
    fun friendsWhoRead(social: SocialSnapshot?, book: Book): List<FriendRead> {
        if (social == null || Source.HARDCOVER !in book.sources) return emptyList()
        val following = social.following.associateBy { it.id }
        return social.readerBooks.mapNotNull { (id, library) ->
            val reader = following[id] ?: return@mapNotNull null
            library.firstOrNull { it.book.id == book.id && it.hasRead }?.let { FriendRead(reader, it) }
        }.sortedWith(compareByDescending<FriendRead> { it.read.rating ?: -1.0 }
            .thenBy(textOrder()) { it.reader.name }.thenBy { it.reader.id })
    }

    /** Up to `limit` followed readers to sync for Friends' Picks: most feed activity first, then following order. */
    fun pickReaders(social: SocialSnapshot, limit: Int = PICK_READER_LIMIT): List<Long> {
        val activity = social.activities.groupingBy { it.reader.id }.eachCount()
        return social.following.map { it.id }.distinct().sortedByDescending { activity[it] ?: 0 }.take(limit)
    }

    /**
     * The followed readers whose libraries a social sync downloads and keeps, in download order, with
     * the views each serves: the selected reader for Compare Shelves and Book Club, then [pickReaders]
     * for Friends' Picks. Other readers' libraries are dropped, which bounds the cache.
     */
    fun syncedReaders(social: SocialSnapshot, readerId: Long?, views: Set<Destination>): Map<Long, Set<Destination>> {
        val readers = linkedMapOf<Long, Set<Destination>>()
        val comparison = views.intersect(setOf(Destination.COMPARISON, Destination.SHARED))
        if (readerId != null && comparison.isNotEmpty()) readers[readerId] = comparison
        if (Destination.FRIENDS_PICKS in views) pickReaders(social).forEach { readers[it] = readers[it].orEmpty() + Destination.FRIENDS_PICKS }
        return readers
    }

    /** The normalized title and author, or `null` when the title is blank or the author unknown. */
    private fun matchingKey(book: Book): String? {
        if (book.knownAuthor == null || book.title.isBlank()) return null
        fun normalized(value: String) = Normalizer.normalize(value, Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "").lowercase(Locale.ROOT).trim().replace(Regex("\\s+"), " ")
        return normalized(book.title) + "|" + normalized(book.author)
    }
    /** Orders `a` and `b` by `order`, descending unless `reversed` flips it; a missing value sorts last either way. */
    private fun <T> compare(a: T?, b: T?, descending: Boolean, reversed: Boolean, order: Comparator<in T>): Int {
        if (a == b) return 0
        if (a == null) return 1
        if (b == null) return -1
        return if (descending != reversed) order.compare(b, a) else order.compare(a, b)
    }
    private fun <T : Comparable<T>> compare(a: T?, b: T?, descending: Boolean, reversed: Boolean) = compare(a, b, descending, reversed, naturalOrder())
}

/**
 * A new comparator for text as readers expect it: by the default locale's alphabet, ignoring
 * case, with each run of digits by its value, so "Volume 2" sorts before "Volume 10". Shelf title
 * and author sorts, title tie-breaks, and reader names all use it. Each call makes its own
 * collator and key cache, because neither is safe to share between threads; the cache builds each
 * text's collation key once per sort instead of at every comparison.
 */
fun textOrder(): Comparator<String> {
    val collator = Collator.getInstance().apply { strength = Collator.SECONDARY }
    val keys = hashMapOf<String, CollationKey>()
    // ponytail: a number longer than 20 digits compares digit by digit; no title or name needs more.
    fun key(text: String) = keys.getOrPut(text) { collator.getCollationKey(DIGITS.replace(text) { it.value.trimStart('0').padStart(20, '0') }) }
    return Comparator { a, b -> key(a).compareTo(key(b)) }
}

private val DIGITS = Regex("\\d+")

/**
 * What each view shows, prepared from one library state: the browsing views, ambient mode, and the
 * screensaver read these, and artwork preparation downloads their covers. A view's collection is
 * empty unless the view is in [Preferences.activeViews].
 */
data class DisplayCollections(
    val shelf: List<Book> = emptyList(),
    /** The reader's own Compare Shelves row. */
    val mine: List<RatedBook> = emptyList(),
    /** The selected followed reader's Compare Shelves row. */
    val theirs: List<RatedBook> = emptyList(),
    /** Book Club's shared reads. */
    val shared: List<SharedRead> = emptyList(),
    /** Year in Review statistics for every year with a finished book, most recent first. */
    val years: List<YearInReview> = emptyList(),
    /** Friends' Picks in ranked order. */
    val picks: List<FriendPick> = emptyList(),
    /** Up to [ON_THIS_DAY_LIMIT] books finished on this date in earlier years; empty unless ambient mode shows My Shelf. */
    val onThisDay: List<Book> = emptyList(),
    /** The year of the date [onThisDay] was chosen for, for "years ago" labels. */
    val onThisDayYear: Int = 0,
    /** The filter [shelf] was selected with. */
    val shelfFilter: ShelfFilter? = null,
    /** The preferences these collections were prepared with; views compare them to show pending choices. */
    val preferences: Preferences? = null,
) {
    /**
     * The views of `preferences`' ambient set that have something to show, in drawer order. Feed
     * reads `social` directly. Empty disables Start and ends a presentation.
     */
    fun ambientViews(preferences: Preferences, social: SocialSnapshot?): List<Destination> =
        preferences.ambientDestinations.sortedBy { it.ordinal }.filter { view ->
            when (view) {
                Destination.SHELF -> shelf.isNotEmpty()
                Destination.YEAR_IN_REVIEW -> years.isNotEmpty()
                Destination.FOLLOWING -> !social?.activities.isNullOrEmpty()
                Destination.COMPARISON -> mine.isNotEmpty() || theirs.isNotEmpty()
                Destination.SHARED -> shared.isNotEmpty()
                Destination.FRIENDS_PICKS -> picks.isNotEmpty()
                Destination.AMBIENT, Destination.SETTINGS -> false
            }
        }
}

/**
 * The TV's calendar date at `epochMillis` in its time zone: the day on-this-day books are chosen
 * for, in the views and in artwork preparation alike.
 */
fun currentDate(epochMillis: Long = System.currentTimeMillis()): LocalDate = Instant.ofEpochMilli(epochMillis).atZone(ZoneId.systemDefault()).toLocalDate()

/**
 * Sorts, compares, and intersects the snapshot for display; call off the main thread. Only views in
 * [Preferences.activeViews] get their collections. `today` chooses the on-this-day books.
 * `shelfFilter` applies before the shelf's sort and limit.
 */
fun LibraryState.displayCollections(today: LocalDate, shelfFilter: ShelfFilter? = null): DisplayCollections {
    val views = preferences.activeViews
    val own = social?.ownBooks.orEmpty()
    val theirs = social?.readerBooks?.get(preferences.readerId).orEmpty()
    val compares = Destination.COMPARISON in views
    return DisplayCollections(
        shelf = LibraryRules.select(shelfFilter?.let { filter -> books.filter(filter::matches) } ?: books, preferences),
        mine = if (compares) LibraryRules.comparison(own, preferences) else emptyList(),
        theirs = if (compares) LibraryRules.comparison(theirs, preferences) else emptyList(),
        shared = if (Destination.SHARED in views) LibraryRules.shared(own, theirs, preferences.comparisonCount, preferences.sharedSort) else emptyList(),
        // Year in Review uses every enabled source's books, ignoring the shelf's collection and count.
        years = if (Destination.YEAR_IN_REVIEW in views) YearInReview.all(books) else emptyList(),
        picks = if (Destination.FRIENDS_PICKS in views) social?.let { LibraryRules.friendPicks(it) }.orEmpty() else emptyList(),
        // From every enabled source's books, like Year in Review, not the shelf's selection.
        onThisDay = if (Destination.SHELF in preferences.ambientDestinations) finishedOnThisDay(books, today).take(ON_THIS_DAY_LIMIT) else emptyList(),
        onThisDayYear = today.year,
        shelfFilter = shelfFilter,
        preferences = preferences,
    )
}

/** Fictional titles with no account data or network artwork. */
object SampleLibrary {
    val books: List<Book> = listOf(
        "The Orchard at Night" to "Alex Rowan", "A Field Guide to Elsewhere" to "Morgan Vale",
        "The Last Lightkeeper" to "Sam River", "Letters from the Moon" to "Robin Hale",
        "The Quiet Cartographer" to "Casey Moss", "The Library of Rain" to "Ellis Finch",
        "Small Wonders" to "Jamie Brook", "Winter in the Orchard" to "Alex Rowan",
    ).mapIndexed { index, (title, author) -> Book(
        id = index + 1L, title = title, author = author,
        description = "A fictional book from the Bookworms sample library. " +
            "An unexpected discovery brings a community together and reveals the stories hidden in familiar places. ".repeat(if (index == 0) 16 else 3),
        finishedDate = "2026-09-${(16 - index).toString().padStart(2, '0')}",
        personalRating = 5.0 - (index % 4) * 0.5, communityRating = 4.2, ratingsCount = 100,
        ratingDistribution = listOf(0, 0, 0, 0, 0, 5, 10, 25, 35, 25),
        pageCount = 240 + index * 32, format = if (index % 2 == 0) "Ebook" else "Paperback",
        publicationYear = 2026 - index, genres = listOf(if (index % 2 == 0) "Fantasy" else "Adventure"),
        isRead = true, isOwned = index % 2 == 0,
    ) }.map { book -> when (book.id) {
        // Books 1 and 8 start "The Island Cycle"; book 8 is a current audiobook listen with progress.
        1L -> book.copy(seriesMemberships = listOf(SeriesMembership(1, "The Island Cycle", 1.0, featured = true, size = 3)), publicationYear = 2023)
        // A reread: it also appears in 2025's Year in Review, and details count both reads.
        3L -> book.copy(finishedDates = listOfNotNull(book.finishedDate, "2025-02-11"))
        8L -> book.copy(seriesMemberships = listOf(SeriesMembership(1, "The Island Cycle", 2.0, featured = true, size = 3)), publicationYear = 2025, format = "Audiobook", audioSeconds = 44_550,
            isRead = false, finishedDate = null, personalRating = null, isReading = true, startedDate = "2026-09-20", progress = 0.42)
        else -> book
    } } + listOf(
        // Finished only in 2025, before book 3's reread, so 2025's shelf doesn't start with a book 2026 also shows.
        Book(10, "The Glass Meadow", "Noor Ashby", finishedDate = "2025-01-08", personalRating = 4.0, communityRating = 4.0, ratingsCount = 80,
            pageCount = 304, format = "Paperback", publicationYear = 2019, genres = listOf("Fantasy"), isRead = true),
        Book(11, "Tidewater Hours", "Priya Lund", finishedDate = "2025-01-27", personalRating = 3.5, communityRating = 3.8, ratingsCount = 60,
            pageCount = 272, format = "Ebook", publicationYear = 2021, genres = listOf("Adventure"), isRead = true),
    )

    /** Sample books 1 and 8, then a book the sample reader doesn't own that comes out next year. */
    val series = SeriesInfo(1, "The Island Cycle", listOf(
        SeriesInfo.SeriesBook(1, "The Orchard at Night", 1.0, 2023),
        SeriesInfo.SeriesBook(8, "Winter in the Orchard", 2.0, 2025),
        SeriesInfo.SeriesBook(9, "The Last Harvest", 3.0, Year.now().value + 1),
    ))

    val reader = Reader(8_000_001, "sample-reader", "Jamie Page")

    /** Fictional community reviews shown for any sample book: one long, one short, one with spoilers. */
    val reviews = listOf(
        CommunityReview(1, Reader(8_000_101, "quietreader", "Sam Ellery"), 4.5, "The pacing rewards patience, and the final chapters gather every thread. ".repeat(12).trim(), spoiler = false),
        CommunityReview(2, Reader(8_000_102, "margins"), 3.0, "Lovely atmosphere, though the middle drags.", spoiler = false),
        CommunityReview(3, Reader(8_000_103, "endings", "Jo Park"), 5.0, "The archive belonged to the narrator all along.", spoiler = true),
    )
    val social: SocialSnapshot = run {
        val mine = books.filter { it.isRead }.mapIndexed { index, book -> RatedBook(book, book.personalRating,
            Review("A fictional sample review. The characters and sense of place made this a memorable read.", spoiler = index == 2), book.finishedDate) }
        val theirs = books.take(6).reversed().mapIndexed { index, book -> RatedBook(book,
            rating = 5.0 - (index % 3) * 0.5,
            review = Review("A fictional sample review. I enjoyed the quiet discoveries and the friendships at the heart of this story.", spoiler = index == 1),
            readAt = book.finishedDate) }
        // Two books only the sample reader read give Friends' Picks content; they stay out of the feed.
        val picks = listOf(
            Book(101, "The Cartographer's Daughter", "Rae Linden", finishedDate = "2026-07-14", communityRating = 4.1, pageCount = 352, isRead = true),
            Book(102, "Salt and Lanterns", "Imogen Hale", finishedDate = "2026-06-02", communityRating = 3.9, pageCount = 288, isRead = true),
        ).map { RatedBook(it, rating = 4.0, readAt = it.finishedDate) }
        SocialSnapshot(
            ownerId = "sample", following = listOf(reader), ownBooks = mine,
            readerBooks = mapOf(reader.id to theirs + picks),
            activities = theirs.mapIndexed { index, rated -> Activity(
                id = index + 1L, reader = reader, book = rated.book, summary = "Finished reading",
                createdAt = rated.readAt.orEmpty(), rating = rated.rating, likes = index + 2, review = rated.review,
            ) },
            syncedAt = 1, followingSyncedAt = 1, activitiesSyncedAt = 1, ownBooksSyncedAt = 1,
            readerSyncedAt = mapOf(reader.id to 1),
        )
    }
}
