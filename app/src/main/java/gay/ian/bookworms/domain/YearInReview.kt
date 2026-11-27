package gay.ian.bookworms.domain

import java.time.LocalDate
import java.util.Locale

/**
 * Reading statistics for one calendar year, computed from the finish dates in the library
 * snapshot. A book belongs to every year in which it was finished; within a year its copy carries
 * that year's latest finish as [Book.finishedDate], which orders and labels it. Books without a
 * finish date are left out.
 */
data class YearInReview(
    val year: Int,
    /** Every book finished this year, once each, earliest first. */
    val books: List<Book>,
    /** Finishes this year, counting each reread; at least [books]' size. */
    val reads: Int,
    /** The cover row: every book, or the [BOOK_LIMIT] highest rated when the year has more, earliest first. */
    val shelf: List<Book>,
    /** The page total across books with a recorded page count. */
    val pages: Int,
    val booksWithPages: Int,
    val averageRating: Double?,
    val ratedBooks: Int,
    /** Books finished in each month, January first; a book reread this year counts in the month of its latest finish. */
    val monthlyCounts: List<Int>,
    /** The month (1–12) with the most finished books, when it has at least two; the earliest wins a tie. */
    val busiestMonth: Int?,
    /** Recorded reading formats, most common first. A book read in two formats counts toward both. */
    val formats: List<Tally>,
    /** Up to five genres, most common first. */
    val genres: List<Tally>,
    /** The author with the most finished books, when at least two share an author. */
    val topAuthor: Tally?,
    /** The book with the most pages; the latest finish wins a tie. */
    val longest: Book?,
    /** The book with the fewest pages, unless every book with a page count has the same count; the latest finish wins a tie. */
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
            .flatMap { book -> book.finishes.mapNotNull { date -> isoDate(date)?.let { it.year to book.copy(finishedDate = date) } } }
            .groupBy({ it.first }, { it.second })
            .toSortedMap(compareByDescending { it })
            .map { (year, finishes) -> of(year, finishes) }

        /** `finishes` holds a book copy for each finish this year; a book finished twice appears twice. */
        private fun of(year: Int, finishes: List<Book>): YearInReview {
            // Each book once, with its latest finish this year; `finishes` lists newest first.
            val books = finishes.distinctBy { it.id to it.sources }.sortedWith(compareBy<Book> { it.finishedDate.orEmpty() }.thenBy { it.id })
            val favorites = books.sortedWith(compareByDescending<Book> { it.validRating ?: -1.0 }
                .thenByDescending { it.finishedDate.orEmpty() }.thenByDescending { it.id })
            val shelf = if (books.size <= BOOK_LIMIT) books else {
                val kept = favorites.take(BOOK_LIMIT).map { it.id }.toSet()
                books.filter { it.id in kept }
            }
            // `books` is earliest first, so the last of equal page counts is the latest finish.
            val withPages = books.filter { (it.pageCount ?: 0) > 0 }
            val paged = withPages.mapNotNull { it.pageCount }
            val maximumPages = paged.maxOrNull()
            val minimumPages = paged.minOrNull()
            val ratings = books.mapNotNull { it.validRating }
            // Each book once, as on tvOS, so the chart and busiest month count books, not rereads.
            val months = IntArray(12).also { counts -> books.forEach { book -> book.finishedDay?.let { counts[it.monthValue - 1]++ } } }.toList()
            val most = months.max()
            return YearInReview(
                year = year, books = books, reads = finishes.size, shelf = shelf,
                pages = paged.sum(), booksWithPages = paged.size,
                averageRating = ratings.takeIf { it.isNotEmpty() }?.average(), ratedBooks = ratings.size,
                monthlyCounts = months, busiestMonth = if (most >= 2) months.indexOf(most) + 1 else null,
                formats = tally(books.flatMap { it.formatParts }),
                genres = tally(books.flatMap { it.displayGenres().take(GENRES_PER_BOOK) }).take(5),
                topAuthor = tally(books.mapNotNull { it.knownAuthor }).firstOrNull { it.count >= 2 },
                longest = withPages.lastOrNull { it.pageCount == maximumPages },
                shortest = if (minimumPages == maximumPages) null else withPages.lastOrNull { it.pageCount == minimumPages },
                favorite = favorites.firstOrNull { it.validRating != null },
            )
        }

        /** Counts each distinct name, most common first, then alphabetically. */
        private fun tally(names: List<String>) = names.groupingBy { it }.eachCount()
            .map { Tally(it.key, it.value) }.sortedWith(compareByDescending<Tally> { it.count }.thenBy { it.name })
    }
}

/** The day of the recorded finish, or `null` when it is missing or malformed. */
val Book.finishedDay: LocalDate? get() = finishedDate?.let(::isoDate)

/** How many [finishedOnThisDay] books lead each ambient visit to My Shelf, one a minute. */
const val ON_THIS_DAY_LIMIT = 5

/**
 * Books finished on `today`'s month and day in earlier years, most recent first. A reread book
 * appears once, as a copy whose [Book.finishedDate] is its latest finish on this day.
 */
fun finishedOnThisDay(books: List<Book>, today: LocalDate): List<Book> {
    return books.mapNotNull { book ->
        book.finishes.firstOrNull { date -> isoDate(date)?.let { it.month == today.month && it.dayOfMonth == today.dayOfMonth && it.year < today.year } == true }
            ?.let { if (it == book.finishedDate) book else book.copy(finishedDate = it) }
    }.sortedWith(compareByDescending<Book> { it.finishedDate.orEmpty() }.thenByDescending { it.id })
}

/**
 * The book's English genres, most tagged first, each once by its [displayGenre] name ignoring case,
 * as the Apple apps list them. Details, Year in Review, and the shelf caption read them.
 */
fun Book.displayGenres(): List<String> {
    val shown = hashSetOf<String>()
    return genres.filter(::isEnglishTag).map(::displayGenre).filter { shown.add(it.lowercase(Locale.ROOT)) }
}

/** The book's most-tagged English genre. */
val Book.primaryGenre: String? get() = displayGenres().firstOrNull()

/**
 * Whether a community genre tag reads as English. Readers tag in their own languages, so Hardcover
 * can return tags such as "Féminisme" beside "Feminism". Tags with letters outside basic Latin are
 * treated as foreign.
 * This heuristic does not detect foreign tags written entirely with basic Latin letters.
 */
fun isEnglishTag(tag: String): Boolean = tag.isNotBlank() && tag.none { it.isLetter() && it.code > 0x7F }

/**
 * Capitalizes tags readers entered in lowercase, such as "litrpg", and keeps other capitalization,
 * such as "LGBTQ". Readers tag in British and American spelling, so "Humour" reads "Humor", and the
 * two count as one genre wherever genres are tallied, listed, or filtered, as on the Apple apps.
 */
fun displayGenre(tag: String): String =
    (if (tag == tag.lowercase(Locale.ROOT)) tag.split(" ").joinToString(" ") { it.replaceFirstChar { c -> c.titlecase(Locale.ROOT) } } else tag)
        .replace("Humour", "Humor").replace("humour", "humor")
