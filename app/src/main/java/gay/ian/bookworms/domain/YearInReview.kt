package gay.ian.bookworms.domain

import java.time.LocalDate
import java.util.Locale

/**
 * Reading statistics for one calendar year, computed from the finish dates in the library
 * snapshot. The library keeps each book's most recent read, so a reread counts once, in the year
 * of its latest finish. Books without a finish date are left out.
 */
data class YearInReview(
    val year: Int,
    /** Every book finished this year, earliest first. */
    val books: List<Book>,
    /**
     * The cover row, earliest first: every book, with two or more books of one series stacked as one
     * place ([LibraryRules.groupSeries]). When there are more than [BOOK_LIMIT] places, it keeps the
     * places with the highest-rated books.
     */
    val shelf: List<ShelfItem>,
    /** The page total across books with a recorded page count. */
    val pages: Int,
    val booksWithPages: Int,
    val averageRating: Double?,
    val ratedBooks: Int,
    /** Books finished in each month, January first. */
    val monthlyCounts: List<Int>,
    /** The month (1–12) with the most finished books; the earliest wins a tie. */
    val busiestMonth: Int?,
    /** Recorded reading formats, most common first. A book read in two formats counts toward both. */
    val formats: List<Tally>,
    /** Up to five genres, most common first. */
    val genres: List<Tally>,
    /** The author with the most finished books, when at least two share an author. */
    val topAuthor: Tally?,
    /** The book with the most pages; the latest finish wins a tie. */
    val longest: Book?,
    /** The book with the fewest pages, when the year has at least two books with page counts. */
    val shortest: Book?,
    /** The highest-rated book; the latest finish wins a tie. */
    val favorite: Book?,
) {
    /** A name and how many books it applies to, such as a genre or format. */
    data class Tally(val name: String, val count: Int)

    companion object {
        /** Genres counted per book; Hardcover lists a book's most-tagged genres first. */
        private const val GENRES_PER_BOOK = 3

        /** One review for each year with a finished book, most recent year first. */
        fun all(books: List<Book>): List<YearInReview> = books
            .mapNotNull { book -> book.finishedYearMonth()?.let { (year, month) -> Triple(year, month, book) } }
            .groupBy { it.first }
            .toSortedMap(compareByDescending { it })
            .map { (year, entries) -> of(year, entries.map { it.second to it.third }) }

        private fun of(year: Int, entries: List<Pair<Int, Book>>): YearInReview {
            val books = entries.map { it.second }.sortedWith(compareBy<Book> { it.finishedDate.orEmpty() }.thenBy { it.id })
            val favorites = books.sortedWith(compareByDescending<Book> { it.personalRating ?: -1.0 }
                .thenByDescending { it.finishedDate.orEmpty() }.thenByDescending { it.id })
            val places = LibraryRules.groupSeries(books)
            val shelf = if (places.size <= BOOK_LIMIT) places else {
                // A stack ranks as its best book, found by its place in `favorites`.
                val rank = favorites.withIndex().associate { it.value.id to it.index }
                val kept = places.indices.sortedBy { index -> places[index].books.minOf { rank.getValue(it.id) } }.take(BOOK_LIMIT).toSet()
                places.filterIndexed { index, _ -> index in kept }
            }
            // `books` is earliest first, so the last of equal page counts is the latest finish.
            val withPages = books.filter { (it.pageCount ?: 0) > 0 }
            val paged = withPages.mapNotNull { it.pageCount }
            val maximumPages = paged.maxOrNull()
            val minimumPages = paged.minOrNull()
            val ratings = books.mapNotNull { it.personalRating }.filter { it in 0.0..5.0 }
            val months = IntArray(12).also { counts -> entries.forEach { counts[it.first - 1]++ } }.toList()
            val most = months.max()
            return YearInReview(
                year = year, books = books, shelf = shelf,
                pages = paged.sum(), booksWithPages = paged.size,
                averageRating = ratings.takeIf { it.isNotEmpty() }?.average(), ratedBooks = ratings.size,
                monthlyCounts = months, busiestMonth = if (most > 0) months.indexOf(most) + 1 else null,
                formats = tally(books.flatMap { it.formatParts }),
                genres = tally(books.flatMap { it.englishGenres().take(GENRES_PER_BOOK) }).take(5),
                topAuthor = tally(books.map { it.author }.filter { it.isNotBlank() && it != "Unknown author" }).firstOrNull { it.count >= 2 },
                longest = withPages.lastOrNull { it.pageCount == maximumPages },
                shortest = if (withPages.size < 2) null else withPages.lastOrNull { it.pageCount == minimumPages },
                favorite = favorites.firstOrNull { it.personalRating?.let { rating -> rating > 0 && rating <= 5 } == true },
            )
        }

        /** Counts each distinct name, most common first, then alphabetically. */
        private fun tally(names: List<String>) = names.groupingBy { it }.eachCount()
            .map { Tally(it.key, it.value) }.sortedWith(compareByDescending<Tally> { it.count }.thenBy { it.name })
    }
}

/** The year and month (1–12) of the recorded finish date, or `null` when it is missing or malformed. */
fun Book.finishedYearMonth(): Pair<Int, Int>? {
    val parts = finishedDate?.take(10)?.split("-") ?: return null
    val year = parts.getOrNull(0)?.toIntOrNull() ?: return null
    val month = parts.getOrNull(1)?.toIntOrNull() ?: return null
    return if (year > 0 && month in 1..12) year to month else null
}

/** How many [finishedOnThisDay] books lead each ambient visit to My Shelf, one a minute. */
const val ON_THIS_DAY_LIMIT = 5

/** Books finished on `today`'s month and day in earlier years, most recent first. */
fun finishedOnThisDay(books: List<Book>, today: LocalDate): List<Book> {
    val suffix = String.format(Locale.ROOT, "-%02d-%02d", today.monthValue, today.dayOfMonth)
    return books.filter { book ->
        book.finishedDate?.take(10)?.takeIf { it.endsWith(suffix) }?.take(4)?.toIntOrNull()?.let { it < today.year } == true
    }.sortedWith(compareByDescending<Book> { it.finishedDate.orEmpty() }.thenByDescending { it.id })
}

/** The book's genres that read as English, most tagged first, with lowercase tags capitalized. */
fun Book.englishGenres(): List<String> = genres.filter(::isEnglishTag).map(::displayGenre)

/** The book's most-tagged English genre. */
val Book.primaryGenre: String? get() = englishGenres().firstOrNull()

/**
 * Whether a community genre tag reads as English. Readers tag in their own languages, so Hardcover
 * can return tags such as "Féminisme" beside "Feminism". Tags with letters outside basic Latin are
 * treated as foreign.
 * This heuristic does not detect foreign tags written entirely with basic Latin letters.
 */
fun isEnglishTag(tag: String): Boolean = tag.isNotBlank() && tag.none { it.isLetter() && it.code > 0x7F }

/** Capitalizes tags readers entered in lowercase, such as "litrpg", and keeps other capitalization, such as "LGBTQ". */
fun displayGenre(tag: String): String =
    if (tag == tag.lowercase(Locale.ROOT)) tag.split(" ").joinToString(" ") { it.replaceFirstChar { c -> c.titlecase(Locale.ROOT) } } else tag
