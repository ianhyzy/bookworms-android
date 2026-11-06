package gay.ian.bookworms.domain

import java.text.Normalizer
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

/** Prepares collections outside composition and preserves unknown values at the end of either order. */
object LibraryRules {
    /**
     * Hardcover books merge only when their IDs match. A CWA book joins the Hardcover book with the
     * same normalized title and author; without one, or without a title or known author, it stays separate.
     */
    fun merge(snapshots: List<SourceSnapshot>): List<Book> {
        val merged = linkedMapOf<String, Book>()
        val hardcoverByTitle = hashMapOf<String, String>()
        snapshots.sortedBy { if (it.source == Source.HARDCOVER) 0 else 1 }.forEach { snapshot ->
            snapshot.books.forEach { original ->
                val book = original.copy(sources = setOf(snapshot.source))
                val title = matchingKey(book)
                val key = if (snapshot.source == Source.HARDCOVER) "HARDCOVER:${book.id}".also { id -> title?.let { hardcoverByTitle.putIfAbsent(it, id) } }
                    else title?.let(hardcoverByTitle::get) ?: "${snapshot.source}:${book.id}"
                val existing = merged[key]
                merged[key] = if (existing == null) book else existing.copy(
                    isOwned = existing.isOwned || book.isOwned,
                    isRead = existing.isRead || book.isRead,
                    sources = existing.sources + book.sources,
                    description = existing.description ?: book.description,
                    pageCount = existing.pageCount ?: book.pageCount,
                    publicationYear = existing.publicationYear ?: book.publicationYear,
                    coverUrl = existing.coverUrl ?: book.coverUrl,
                    coverSource = if (existing.coverUrl != null) existing.coverSource else book.coverSource,
                )
            }
        }
        return merged.values.sortedWith(compareByDescending<Book> { it.finishedDate ?: "" }.thenByDescending { it.id })
    }

    /** Owned Books is offered only when a book is owned; only CWA marks books owned. */
    fun offersOwned(books: List<Book>) = books.any { it.isOwned }
    /** A saved Owned Books choice shows All Books while Owned Books isn't offered, and returns with it. */
    fun collection(books: List<Book>, preferences: Preferences) =
        if (preferences.collection == Collection.OWNED && !offersOwned(books)) Collection.ALL else preferences.collection

    /** Up to three Currently Reading books lead Read Books and All Books, most recently started first. */
    fun currentReads(books: List<Book>): List<Book> = books.filter { it.isReading }
        .sortedWith(compareByDescending<Book> { it.startedDate.orEmpty() }.thenByDescending { it.id }).take(3)

    fun select(books: List<Book>, preferences: Preferences): List<Book> {
        val collection = collection(books, preferences)
        val current = if (collection == Collection.OWNED) emptyList() else currentReads(books)
        val rest = books.filter { book ->
            book !in current && when (collection) {
                Collection.READ -> book.isRead || book.finishedDate != null
                Collection.OWNED -> book.isOwned
                Collection.ALL -> true
            }
        }.sortedWith(order(preferences))
        return (current + rest).take(preferences.count.coerceIn(1, BOOK_LIMIT))
    }

    /** The gap between your rating and the community average, for Hot Takes. */
    fun hotTake(book: Book): Double? {
        val mine = book.personalRating ?: return null
        val community = book.communityRating?.takeIf { it > 0 } ?: return null
        return abs(mine - community)
    }

    private fun order(preferences: Preferences) = Comparator<Book> { a, b ->
        val order = when (preferences.sort) {
            Sort.DATE_READ -> compare(a.finishedDate, b.finishedDate, true, preferences.reversed)
            Sort.RATING -> compare(a.personalRating, b.personalRating, true, preferences.reversed)
            Sort.YEAR -> compare(a.publicationYear, b.publicationYear, true, preferences.reversed)
            Sort.LENGTH -> compare(a.pageCount, b.pageCount, false, preferences.reversed)
            Sort.TITLE -> compare(a.title.takeIf { it.isNotBlank() }?.lowercase(Locale.ROOT), b.title.takeIf { it.isNotBlank() }?.lowercase(Locale.ROOT), false, preferences.reversed)
            Sort.AUTHOR -> compare(knownAuthor(a), knownAuthor(b), false, preferences.reversed)
            Sort.HOT_TAKES -> compare(hotTake(a), hotTake(b), true, preferences.reversed)
        }
        if (order != 0) order else a.id.compareTo(b.id)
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

    /** Intersect full libraries before limiting; short shelves can miss shared titles. */
    fun shared(
        mine: List<RatedBook>,
        theirs: List<RatedBook>,
        limit: Int = BOOK_LIMIT,
        order: SharedReadsOrder = SharedReadsOrder.REVIEWS_AGREED,
    ): List<SharedRead> {
        val other = theirs.filter { it.rating != null }.associateBy { it.book.id }
        val candidates = mine.filter { it.rating != null }.distinctBy { it.book.id }.mapNotNull { own ->
            other[own.book.id]?.let { SharedRead(own.book, own, it) }
        }

        val comparator = when (order) {
            SharedReadsOrder.REVIEWS_AGREED -> {
                compareByDescending<SharedRead> { !it.mine.review?.text.isNullOrBlank() && !it.theirs.review?.text.isNullOrBlank() }
                    .thenByDescending { !it.mine.review?.text.isNullOrBlank() || !it.theirs.review?.text.isNullOrBlank() }
                    .thenByDescending { (it.mine.rating ?: 0.0) + (it.theirs.rating ?: 0.0) }
                    .thenBy { abs((it.mine.rating ?: 0.0) - (it.theirs.rating ?: 0.0)) }
                    .thenBy { it.book.title.lowercase(Locale.ROOT) }
                    .thenBy { it.book.id }
            }
            SharedReadsOrder.REVIEWS_DISAGREED -> {
                compareByDescending<SharedRead> { !it.mine.review?.text.isNullOrBlank() || !it.theirs.review?.text.isNullOrBlank() }
                    .thenByDescending { abs((it.mine.rating ?: 0.0) - (it.theirs.rating ?: 0.0)) }
                    .thenByDescending { !it.mine.review?.text.isNullOrBlank() && !it.theirs.review?.text.isNullOrBlank() }
                    .thenByDescending { (it.mine.rating ?: 0.0) + (it.theirs.rating ?: 0.0) }
                    .thenBy { it.book.title.lowercase(Locale.ROOT) }
                    .thenBy { it.book.id }
            }
        }

        return candidates.sortedWith(comparator).take(limit.coerceIn(1, BOOK_LIMIT))
    }

    /**
     * Readers whose libraries Friends' Picks downloads: up to ten followed readers, most feed
     * activity first, then following order.
     */
    fun picksReaders(social: SocialSnapshot): List<Long> {
        val activity = social.activities.groupingBy { it.reader.id }.eachCount()
        return social.following.withIndex().sortedWith(compareByDescending<IndexedValue<Reader>> { activity[it.value.id] ?: 0 }.thenBy { it.index })
            .take(10).map { it.value.id }
    }

    /**
     * Books followed readers rated 4–5 in their synced libraries or feed, one rating per reader and
     * book, leaving out books you finished or marked read on Hardcover. Ranked by readers, then
     * average rating, then title and ID.
     */
    fun friendsPicks(social: SocialSnapshot, library: List<Book>, limit: Int = BOOK_LIMIT): List<FriendPick> {
        val readers = social.following.associateBy { it.id }
        val read = library.filter { Source.HARDCOVER in it.sources && (it.isRead || it.finishedDate != null) }.map { it.id }.toSet()
        val ratings = linkedMapOf<Pair<Long, Long>, Triple<Reader, Book, Double>>()
        social.readerBooks.forEach { (id, books) ->
            val reader = readers[id] ?: return@forEach
            books.forEach { rated -> rated.rating?.takeIf { it >= 4.0 && it <= 5.0 }?.let { ratings.putIfAbsent(id to rated.book.id, Triple(reader, rated.book, it)) } }
        }
        social.activities.forEach { activity ->
            val book = activity.book ?: return@forEach
            if (activity.reader.id !in readers) return@forEach
            activity.rating?.takeIf { it >= 4.0 && it <= 5.0 }?.let { ratings.putIfAbsent(activity.reader.id to book.id, Triple(activity.reader, book, it)) }
        }
        return ratings.values.filter { it.second.id !in read }.groupBy { it.second.id }.map { (_, entries) ->
            FriendPick(entries.first().second, entries.map { it.first }, entries.map { it.third }.average())
        }.sortedWith(compareByDescending<FriendPick> { it.readers.size }.thenByDescending { it.average }
            .thenBy { it.book.title.lowercase(Locale.ROOT) }.thenBy { it.book.id }).take(limit)
    }

    /** Followed readers with a synced library holding [bookId], rated readers first. */
    fun friendsWhoRead(social: SocialSnapshot?, bookId: Long): List<Pair<Reader, Double?>> {
        social ?: return emptyList()
        val readers = social.following.associateBy { it.id }
        return social.readerBooks.mapNotNull { (id, books) ->
            val reader = readers[id] ?: return@mapNotNull null
            books.firstOrNull { it.book.id == bookId }?.let { reader to it.rating?.takeIf { rating -> rating in 0.5..5.0 } }
        }.sortedWith(compareBy<Pair<Reader, Double?>> { it.second == null }.thenByDescending { it.second ?: 0.0 }.thenBy { it.first.name.lowercase(Locale.ROOT) })
    }

    /** One review per year with a finished book, most recent year first. */
    /**
     * A book joins each year it was finished in once, dated by its latest finish that year, so a
     * reread appears in every year it was read.
     */
    fun yearsInReview(books: List<Book>): List<YearInReview> = books
        .flatMap { book ->
            book.allFinishedDates.mapNotNull { date -> book.copy(finishedDate = date).let { copy -> copy.finishedYearMonth()?.let { (year, month) -> Triple(year, month, copy) } } }
                .groupBy { it.first }.values.map { reads -> reads.maxBy { it.third.finishedDate.orEmpty() } }
        }
        .groupBy { it.first }.toSortedMap(reverseOrder())
        .map { (year, entries) -> YearInReview.of(year, entries.map { it.second to it.third }) }

    /**
     * Readers tag in their own languages, so Hardcover returns tags such as "Féminisme" beside
     * "Feminism". Android has no on-device language identifier without another dependency.
     * ponytail: treats ASCII-only tags as English; misses foreign words spelled without accents.
     */
    fun isEnglishTag(tag: String): Boolean = tag.isNotBlank() && tag.all { it.code < 128 }
    /** Capitalizes tags entered in lowercase, such as "litrpg", and keeps other capitalization. */
    /** Readers tag in British and American spelling; "Humour" reads "Humor" so both count as one genre. */
    fun displayGenre(tag: String): String = (if (tag == tag.lowercase(Locale.ROOT)) tag.split(' ').joinToString(" ") { word -> word.replaceFirstChar { it.titlecase(Locale.ROOT) } } else tag)
        .replace("Humour", "Humor").replace("humour", "humor")

    /**
     * A series' books for details: the synced main books, one per whole-number position, with your
     * copy (or your book at that position) standing in, plus your books at other positions. Without a
     * synced list, your own books in the series.
     */
    fun seriesBooks(series: SeriesInfo?, seriesId: Long, library: List<Book>): List<Pair<Double?, Book>> {
        val own = library.mapNotNull { book -> book.seriesMemberships.firstOrNull { it.seriesId == seriesId }?.let { it.position to book } }
        val byId = own.associateBy { it.second.id }
        val byPosition = own.filter { it.first != null }.groupBy { it.first }
        val listed = series?.books.orEmpty().map { item ->
            val mine = byId[item.id]?.second ?: byPosition[item.position]?.firstOrNull()?.second
            item.position to (mine ?: Book(item.id, item.title, coverUrl = item.coverUrl, publicationYear = item.releaseYear))
        }
        val shown = listed.map { it.second.id }.toSet()
        val extra = own.filter { it.second.id !in shown && (series == null || it.first == null || series.books.none { item -> item.position == it.first }) }
        return (listed + extra).sortedWith(compareBy<Pair<Double?, Book>> { it.first ?: Double.MAX_VALUE }.thenBy { it.second.title })
    }

    private fun knownAuthor(book: Book) = book.author.takeIf { it.isNotBlank() && it != "Unknown author" }?.lowercase(Locale.ROOT)
    private fun matchingKey(book: Book): String? {
        if (knownAuthor(book) == null || book.title.isBlank()) return null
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

    fun formatDate(dateString: String?, format: DateFormat): String {
        if (dateString.isNullOrBlank()) return "Date not recorded"
        val iso = dateString.trim().take(10)
        return try {
            val date = LocalDate.parse(iso)
            when (format) {
                DateFormat.MONTH_NAME -> date.format(DateTimeFormatter.ofPattern("MMM dd, yyyy", Locale.US))
                DateFormat.AMERICAN -> date.format(DateTimeFormatter.ofPattern("MM/dd/yyyy", Locale.US))
                DateFormat.INTERNATIONAL -> date.format(DateTimeFormatter.ofPattern("dd/MM/yyyy", Locale.US))
                DateFormat.ISO -> date.format(DateTimeFormatter.ISO_LOCAL_DATE)
            }
        } catch (_: Exception) {
            "Date not recorded"
        }
    }
}

/**
 * Reading statistics for one calendar year. A book read twice in one year counts once; a book
 * reread in another year counts in both.
 */
data class YearInReview(
    val year: Int,
    /** Every book finished this year, earliest first. */
    val books: List<Book>,
    /** Every book when the year has at most [BOOK_LIMIT]; otherwise the highest rated, in reading order. */
    val shelf: List<Book>,
    val pages: Int,
    val booksWithPages: Int,
    val averageRating: Double?,
    val ratedBooks: Int,
    /** Books finished in each month, January first. */
    val monthlyCounts: List<Int>,
    /** The earliest month (1–12) with the most finished books, when it has at least two. */
    val busiestMonth: Int?,
    val formats: List<Pair<String, Int>>,
    /** Up to five genres, counting the first three English genres of each book. */
    val genres: List<Pair<String, Int>>,
    /** The author with the most finished books, when at least two share an author. */
    val topAuthor: Pair<String, Int>?,
    val longest: Book? = null,
    /** The shortest book, only when the year's page counts differ. */
    val shortest: Book? = null,
    val highestRated: Book? = null,
) {
    companion object {
        fun of(year: Int, entries: List<Pair<Int, Book>>): YearInReview {
            val books = entries.map { it.second }.sortedWith(compareBy<Book> { it.finishedDate.orEmpty() }.thenBy { it.id })
            val shelf = if (books.size <= BOOK_LIMIT) books else {
                val kept = books.sortedWith(compareByDescending<Book> { it.personalRating ?: -1.0 }
                    .thenByDescending { it.finishedDate.orEmpty() }.thenByDescending { it.id })
                    .take(BOOK_LIMIT).map { it.id }.toSet()
                books.filter { it.id in kept }
            }
            val paged = books.mapNotNull { it.pageCount?.takeIf { pages -> pages > 0 } }
            val ratings = books.mapNotNull { it.personalRating?.takeIf { rating -> rating in 0.0..5.0 } }
            val months = IntArray(12).also { counts -> entries.forEach { counts[it.first - 1]++ } }.toList()
            val most = months.max()
            // The latest finish wins a tie.
            val latestFirst = books.sortedWith(compareByDescending<Book> { it.finishedDate.orEmpty() }.thenByDescending { it.id })
            val withPages = latestFirst.filter { (it.pageCount ?: 0) > 0 }
            val longest = withPages.maxByOrNull { it.pageCount!! }
            val shortest = withPages.minByOrNull { it.pageCount!! }?.takeIf { it.pageCount != longest?.pageCount }
            return YearInReview(
                year, books, shelf, paged.sum(), paged.size,
                ratings.takeIf { it.isNotEmpty() }?.average(), ratings.size, months,
                if (most >= 2) months.indexOf(most) + 1 else null,
                tally(books.flatMap { it.formatParts }),
                tally(books.flatMap { it.englishGenres(3) }).take(5),
                tally(books.map { it.author }.filter { it.isNotBlank() && it != "Unknown author" }).firstOrNull { it.second >= 2 },
                longest, shortest, latestFirst.filter { it.personalRating != null }.maxByOrNull { it.personalRating!! },
            )
        }
        /** Counts each distinct name, most common first, then alphabetically. */
        private fun tally(names: List<String>) = names.groupingBy { it }.eachCount().toList()
            .sortedWith(compareByDescending<Pair<String, Int>> { it.second }.thenBy { it.first })
    }
}

/** The year and month (1–12) of the recorded finish date, or `null` when missing or malformed. */
fun Book.finishedYearMonth(): Pair<Int, Int>? {
    val parts = finishedDate?.take(10)?.split('-') ?: return null
    val year = parts.getOrNull(0)?.toIntOrNull()?.takeIf { it > 0 } ?: return null
    val month = parts.getOrNull(1)?.toIntOrNull()?.takeIf { it in 1..12 } ?: return null
    return year to month
}

/** Fictional titles with no account data or network artwork. */
object SampleLibrary {
    val books: List<Book> = listOf(
        "The Orchard at Night" to "Alex Rowan", "A Field Guide to Elsewhere" to "Morgan Vale",
        "The Last Lightkeeper" to "Sam River", "Letters from the Moon" to "Robin Hale",
        "The Quiet Cartographer" to "Casey Moss", "The Library of Rain" to "Ellis Finch",
        "Small Wonders" to "Jamie Brook", "Across the Amber Sea" to "Taylor Reed",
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
    ) }

    val reader = Reader(8_000_001, "sample-reader", "Jamie Page")
    /** Fictional community reviews for any sample book, including a long one and a spoiler. */
    val reviews: List<CommunityReview> = listOf(
        CommunityReview(1, Reader(1, "quietreader", "Sam Ellery"), 4.5, Review("The pacing rewards patience, and the final chapters gather every thread. ".repeat(12).trim()), 14),
        CommunityReview(2, Reader(2, "margins"), 3.0, Review("Lovely atmosphere, though the middle drags."), 0),
        CommunityReview(3, Reader(3, "endings", "Jo Park"), 5.0, Review("The archive belonged to the narrator all along.", spoiler = true), 1),
    )
    val social: SocialSnapshot = run {
        val mine = books.mapIndexed { index, book -> RatedBook(book, book.personalRating,
            Review("A fictional sample review. The characters and sense of place made this a memorable read.", spoiler = index == 2), book.finishedDate) }
        val theirs = books.take(6).reversed().mapIndexed { index, book -> RatedBook(book,
            rating = 5.0 - (index % 3) * 0.5,
            review = Review("A fictional sample review. I enjoyed the quiet discoveries and the friendships at the heart of this story.", spoiler = index == 1),
            readAt = book.finishedDate) }
        SocialSnapshot(
            ownerId = "sample", following = listOf(reader), ownBooks = mine,
            readerBooks = mapOf(reader.id to theirs),
            activities = theirs.mapIndexed { index, rated -> Activity(
                id = index + 1L, reader = reader, book = rated.book, summary = "Finished reading",
                createdAt = rated.readAt.orEmpty(), rating = rated.rating, likes = index + 2, review = rated.review,
            ) },
            syncedAt = 1, followingSyncedAt = 1, activitiesSyncedAt = 1, ownBooksSyncedAt = 1,
            readerSyncedAt = mapOf(reader.id to 1),
        )
    }
}
