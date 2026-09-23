package gay.ian.bookworms.domain

import java.text.Normalizer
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

    fun select(books: List<Book>, preferences: Preferences): List<Book> = books.filter {
        when (preferences.collection) {
            Collection.READ -> it.isRead || it.finishedDate != null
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
        }
        if (order != 0) order else a.id.compareTo(b.id)
    }.take(preferences.count.coerceIn(1, BOOK_LIMIT))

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
