package gay.ian.bookworms.domain

import java.text.Normalizer
import java.time.Year
import java.util.Locale
import kotlin.math.abs

/** Prepares collections outside composition and preserves unknown values at the end of either order. */
object LibraryRules {
    fun merge(snapshots: List<SourceSnapshot>): List<Book> {
        val merged = linkedMapOf<String, Book>()
        snapshots.sortedBy { if (it.source == Source.HARDCOVER) 0 else 1 }.forEach { snapshot ->
            snapshot.books.forEach { original ->
                val book = original.copy(sources = setOf(snapshot.source))
                val key = matchingKey(book)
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

    /** The most current reads that lead the Default and All books collections. */
    const val READING_LIMIT = 3

    /**
     * The shelf in display order. Except for Owned, it leads with up to [READING_LIMIT] current reads,
     * most recently started first; they ignore the sort and count toward the shelf's limit.
     */
    fun select(books: List<Book>, preferences: Preferences): List<Book> {
        val reading = if (preferences.collection == Collection.OWNED) emptyList() else books.filter { it.isReading }
            .sortedWith(compareByDescending<Book> { it.startedDate.orEmpty() }.thenByDescending { it.id }).take(READING_LIMIT)
        val sorted = books.filter {
            it !in reading && when (preferences.collection) {
                Collection.READ -> !it.isReading && (it.isRead || it.finishedDate != null)
                Collection.OWNED -> it.isOwned
                Collection.ALL -> true
            }
        }.sortedWith { a, b ->
            val order = when (preferences.sort) {
                Sort.DATE_READ -> compare(a.finishedDate, b.finishedDate, true, preferences.reversed)
                Sort.RATING -> compare(a.personalRating, b.personalRating, true, preferences.reversed)
                Sort.YEAR -> compare(a.publicationYear, b.publicationYear, true, preferences.reversed)
                Sort.LENGTH -> compare(a.pageCount, b.pageCount, false, preferences.reversed)
                Sort.TITLE -> compare(a.title.takeIf { it.isNotBlank() }?.lowercase(Locale.ROOT), b.title.takeIf { it.isNotBlank() }?.lowercase(Locale.ROOT), false, preferences.reversed)
                Sort.AUTHOR -> compare(knownAuthor(a), knownAuthor(b), false, preferences.reversed)
                Sort.HOT_TAKES -> compare(a.ratingGap, b.ratingGap, true, preferences.reversed)
            }
            if (order != 0) order else a.id.compareTo(b.id)
        }
        return (reading + sorted).take(preferences.count.coerceIn(1, BOOK_LIMIT))
    }

    fun comparison(books: List<RatedBook>, preferences: Preferences): List<RatedBook> = books
        .filter { if (preferences.comparisonOrder == ComparisonOrder.RATING) it.rating != null else it.readAt != null }
        .sortedWith { a, b ->
            val order = if (preferences.comparisonOrder == ComparisonOrder.RATING) compare(a.rating, b.rating, true, false)
                else compare(a.readAt, b.readAt, true, false)
            if (order != 0) order else {
                val title = a.book.title.lowercase(Locale.ROOT).compareTo(b.book.title.lowercase(Locale.ROOT))
                if (title != 0) title else a.book.id.compareTo(b.book.id)
            }
        }.take(preferences.comparisonCount.coerceIn(1, BOOK_LIMIT))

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
        }.sortedWith(ratings.thenBy { it.book.title.lowercase(Locale.ROOT) }.thenBy { it.book.id })
            .take(limit.coerceIn(1, BOOK_LIMIT))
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
        val read = social.ownBooks.filter { it.readAt != null || it.book.isRead }.map { it.book.id }.toSet() + social.ignoredBooks
        val following = social.following.associateBy { it.id }
        val ratings = linkedMapOf<Long, MutableMap<Long, Double>>()
        val books = hashMapOf<Long, Book>()
        fun add(book: Book, reader: Long, rating: Double?) {
            if (rating == null || rating !in PICK_MINIMUM_RATING..5.0 || reader !in following || book.id in read) return
            ratings.getOrPut(book.id) { hashMapOf() }[reader] = rating
            books.putIfAbsent(book.id, book)
        }
        social.readerBooks.toSortedMap().forEach { (reader, library) -> library.forEach { add(it.book, reader, it.rating) } }
        val feedRatings = hashMapOf<Pair<Long, Long>, Double>()
        val feedBooks = hashMapOf<Long, Book>()
        social.activities.forEach { activity ->
            val book = activity.book
            val rating = activity.rating
            if (book != null && rating != null) {
                val key = book.id to activity.reader.id
                if (key !in feedRatings) {
                    feedRatings[key] = rating
                    feedBooks.putIfAbsent(book.id, book)
                }
            }
        }
        feedRatings.forEach { (pair, rating) ->
            val (bookId, readerId) = pair
            if (readerId in following && bookId !in read) {
                if (rating in PICK_MINIMUM_RATING..5.0) {
                    ratings.getOrPut(bookId) { hashMapOf() }[readerId] = rating
                    books.putIfAbsent(bookId, feedBooks.getValue(bookId))
                } else {
                    ratings[bookId]?.let { byReader ->
                        byReader.remove(readerId)
                        if (byReader.isEmpty()) {
                            ratings.remove(bookId)
                            books.remove(bookId)
                        }
                    }
                }
            }
        }
        return ratings.map { (id, byReader) ->
            val fans = byReader.entries.sortedWith(compareByDescending<Map.Entry<Long, Double>> { it.value }.thenBy { it.key })
            FriendPick(books.getValue(id), fans.map { following.getValue(it.key) }, byReader.values.average())
        }.sortedWith(compareByDescending<FriendPick> { it.fans.size }.thenByDescending { it.averageRating }
            .thenBy { it.book.title.lowercase(Locale.ROOT) }.thenBy { it.book.id }).take(limit.coerceAtLeast(0))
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
            library.firstOrNull { it.book.id == book.id && (it.readAt != null || it.book.isRead) }?.let { FriendRead(reader, it) }
        }.sortedWith(compareByDescending<FriendRead> { it.read.rating ?: -1.0 }
            .thenBy { it.reader.name.lowercase(Locale.ROOT) }.thenBy { it.reader.id })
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

    private fun knownAuthor(book: Book) = book.author.takeIf { it.isNotBlank() && it != "Unknown author" }?.lowercase(Locale.ROOT)
    private fun matchingKey(book: Book): String {
        if (knownAuthor(book) == null || book.title.isBlank()) return "${book.sources.firstOrNull()}:${book.id}"
        fun normalized(value: String) = Normalizer.normalize(value, Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "").lowercase(Locale.ROOT).trim().replace(Regex("\\s+"), " ")
        return normalized(book.title) + "|" + normalized(book.author)
    }
    private fun <T : Comparable<T>> compare(a: T?, b: T?, descending: Boolean, reversed: Boolean): Int {
        if (a == b) return 0
        if (a == null) return 1
        if (b == null) return -1
        return if (descending != reversed) b.compareTo(a) else a.compareTo(b)
    }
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
        1L -> book.copy(seriesId = 1, seriesPosition = 1.0, seriesSize = 3, publicationYear = 2023)
        // A reread: it also appears in 2025's Year in Review, and details count both reads.
        3L -> book.copy(finishedDates = listOfNotNull(book.finishedDate, "2025-02-11"))
        8L -> book.copy(seriesId = 1, seriesPosition = 2.0, seriesSize = 3, publicationYear = 2025, format = "Audiobook", audioSeconds = 44_550,
            isRead = false, finishedDate = null, personalRating = null, isReading = true, startedDate = "2026-09-20", progress = 0.42)
        else -> book
    } }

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
