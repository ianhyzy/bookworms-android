package gay.ian.bookworms.domain

import org.junit.Assert.*
import org.junit.Test

class LibraryRulesTest {
    @Test fun `Hardcover reading data and CWA ownership merge with provenance`() {
        val hardcover = Book(2, "A Café", "R. Writer", personalRating = 4.5, finishedDate = "2026-09-01", isRead = true)
        val cwa = Book(1_000_000_000_000_000, " a cafe  ", "R. Writer", pageCount = 400, coverUrl = "https://books.test/cover", sources = setOf(Source.CWA), coverSource = Source.CWA, isOwned = true)
        val result = LibraryRules.merge(listOf(SourceSnapshot(Source.CWA, "cwa", listOf(cwa), 1), SourceSnapshot(Source.HARDCOVER, "hc", listOf(hardcover), 1))).single()
        assertEquals(2L, result.id)
        assertEquals(4.5, result.personalRating)
        assertEquals("2026-09-01", result.finishedDate)
        assertTrue(result.isRead && result.isOwned)
        assertEquals(setOf(Source.HARDCOVER, Source.CWA), result.sources)
        assertEquals(Source.CWA, result.coverSource)
        assertEquals(400, result.pageCount)
    }
    @Test fun `unknown authors cannot merge unrelated providers`() {
        val a = Book(1, "Same title")
        val b = a.copy(id = 1000000000000000, sources = setOf(Source.CWA))
        assertEquals(2, LibraryRules.merge(listOf(SourceSnapshot(Source.HARDCOVER, "a", listOf(a), 0), SourceSnapshot(Source.CWA, "b", listOf(b), 0))).size)
    }
    @Test fun `CWA ownership never supplies reading dates or ratings`() {
        val book = Book(1000000000000000, "Owned", sources = setOf(Source.CWA), isOwned = true)
        val merged = LibraryRules.merge(listOf(SourceSnapshot(Source.CWA, "a", listOf(book), 0))).single()
        assertNull(merged.finishedDate)
        assertNull(merged.personalRating)
        assertFalse(merged.isRead)
        assertTrue(LibraryRules.select(listOf(merged), Preferences(collection = Collection.READ)).isEmpty())
    }
    @Test fun `six sorts reverse known values but always leave unknown values last`() {
        val first = Book(1, "Alpha", "Ann", finishedDate = "2026-09-01", personalRating = 3.0, publicationYear = 2000, pageCount = 100)
        val last = Book(2, "Beta", "Bob", finishedDate = "2026-09-02", personalRating = 5.0, publicationYear = 2020, pageCount = 400)
        val unknown = Book(3, "", "Unknown author")
        Sort.entries.forEach { sort ->
            val descending = sort in setOf(Sort.DATE_READ, Sort.RATING, Sort.YEAR)
            val forward = LibraryRules.select(listOf(unknown, last, first), Preferences(collection = Collection.ALL, sort = sort))
            val reverse = LibraryRules.select(listOf(unknown, last, first), Preferences(collection = Collection.ALL, sort = sort, reversed = true))
            assertEquals("$sort forward", if (descending) listOf(2L, 1L, 3L) else listOf(1L, 2L, 3L), forward.map { it.id })
            assertEquals("$sort reverse", if (descending) listOf(1L, 2L, 3L) else listOf(2L, 1L, 3L), reverse.map { it.id })
        }
    }
    @Test fun `shelf bounds and filters apply independently`() {
        val books = (1..30).map { Book(it.toLong(), "Book $it", isRead = it % 2 == 0, isOwned = it % 3 == 0) }
        assertEquals(30, LibraryRules.select(books, Preferences(collection = Collection.ALL, count = 100)).size)
        val many = (1..60).map { Book(it.toLong(), "Book $it", isRead = true) }
        assertEquals(BOOK_LIMIT, LibraryRules.select(many, Preferences(count = 100)).size)
        assertEquals(BOOK_LIMIT, Preferences(count = 100, comparisonCount = 100).validated().comparisonCount)
        assertEquals(1, LibraryRules.select(books, Preferences(collection = Collection.ALL, count = 0)).size)
        assertEquals(15, LibraryRules.select(books, Preferences(collection = Collection.READ)).size)
        assertEquals(10, LibraryRules.select(books, Preferences(collection = Collection.OWNED)).size)
    }
    @Test fun `shared reads intersect full libraries before display limit`() {
        val mine = (1..50).map { RatedBook(Book(it.toLong(), "Book $it"), 4.0) }
        val theirs = listOf(RatedBook(Book(50, "Book 50"), 5.0))
        assertEquals(50L, LibraryRules.shared(mine, theirs, 1).single().book.id)
    }
    @Test fun `shared reads require ratings on both accounts`() {
        val book = Book(1, "Book")
        assertTrue(LibraryRules.shared(listOf(RatedBook(book, null)), listOf(RatedBook(book, 5.0))).isEmpty())
    }
    @Test fun `comparison supports rating and read date independently`() {
        val a = RatedBook(Book(1, "One"), 5.0, readAt = "2020-01-01")
        val b = RatedBook(Book(2, "Two"), 3.0, readAt = "2026-01-01")
        val unknown = RatedBook(Book(3, "Three"))
        assertEquals(listOf(a, b), LibraryRules.comparison(listOf(unknown, b, a), Preferences()))
        assertEquals(listOf(b, a), LibraryRules.comparison(listOf(unknown, b, a), Preferences(comparisonOrder = ComparisonOrder.RECENT)))
    }
    @Test fun `comparison ties sort by title before identity`() {
        val books = listOf(RatedBook(Book(1, "Zebra"), 4.0), RatedBook(Book(2, "apple"), 4.0))
        assertEquals(listOf(2L, 1L), LibraryRules.comparison(books, Preferences()).map { it.book.id })
    }
    @Test fun `shared read ties sort by title before identity`() {
        val books = listOf(RatedBook(Book(1, "Zebra"), 4.0), RatedBook(Book(2, "apple"), 4.0))
        assertEquals(listOf(2L, 1L), LibraryRules.shared(books, books).map { it.book.id })
    }
    @Test fun `shared reads rank written reviews first, then agreement or disagreement`() {
        fun pair(id: Long, mine: Double, theirs: Double, review: Boolean = false) = Book(id, "Book $id").let { book ->
            RatedBook(book, mine, Review(if (review) "Loved it" else "")) to RatedBook(book, theirs, Review(if (review) "Same" else ""))
        }
        val rows = listOf(pair(1, 5.0, 5.0), pair(2, 5.0, 1.0), pair(3, 3.0, 3.0), pair(4, 2.0, 2.0, review = true))
        val mine = rows.map { it.first }
        val theirs = rows.map { it.second }
        assertEquals(listOf(4L, 1L, 3L, 2L), LibraryRules.shared(mine, theirs, sort = SharedSort.AGREEMENT).map { it.book.id })
        assertEquals(listOf(4L, 2L, 1L, 3L), LibraryRules.shared(mine, theirs, sort = SharedSort.DISAGREEMENT).map { it.book.id })
    }
    @Test fun `ambient views are independent of the drawer and both load data`() {
        val prefs = Preferences(enabledViews = setOf(Destination.SHELF, Destination.FOLLOWING), ambientViews = setOf(Destination.SHARED)).validated()
        assertEquals(setOf(Destination.SHELF, Destination.SHARED), prefs.ambientDestinations)
        assertEquals(setOf(Destination.SHELF, Destination.FOLLOWING, Destination.SHARED), prefs.activeViews)
        assertEquals(BROWSING_VIEWS.toSet(), Preferences().ambientDestinations)
        assertEquals(setOf(Destination.SHELF, Destination.FOLLOWING), Preferences(enabledViews = setOf(Destination.SHELF, Destination.FOLLOWING)).ambientDestinations)
        assertEquals(setOf(Destination.SHELF), Preferences(ambientViews = setOf(Destination.SETTINGS)).validated().ambientDestinations)
    }
    @Test fun `reading line names the Hardcover format and finish date`() {
        assertEquals("Audiobook • Sep 17, 2026", Book(1, "A", format = "Listened", finishedDate = "2026-09-17").readingSummary(DateStyle.MONTH_NAME))
        assertEquals("Physical & audiobook", Book(1, "A", format = "Both").readingSummary(DateStyle.ISO))
        assertEquals("2026-09-17", Book(1, "A", finishedDate = "2026-09-17").readingSummary(DateStyle.ISO))
    }
    @Test fun `date styles format ISO dates and keep unknown text`() {
        assertEquals("Sep 04, 2026", DateStyle.MONTH_NAME.format("2026-09-04T10:00:00Z"))
        assertEquals("09/04/2026", DateStyle.MONTH_FIRST.format("2026-09-04"))
        assertEquals("04/09/2026", DateStyle.DAY_FIRST.format("2026-09-04"))
        assertEquals("2026-09-04", DateStyle.ISO.format("2026-09-04"))
        assertEquals("sometime", DateStyle.ISO.format("sometime"))
    }
    @Test fun `fictional sample supports every social view without network data`() {
        val social = SampleLibrary.social
        val theirs = social.readerBooks.getValue(SampleLibrary.reader.id)
        assertTrue(social.activities.isNotEmpty())
        assertTrue(LibraryRules.comparison(social.ownBooks, Preferences()).isNotEmpty())
        assertTrue(LibraryRules.comparison(theirs, Preferences(comparisonOrder = ComparisonOrder.RECENT)).isNotEmpty())
        assertTrue(LibraryRules.shared(social.ownBooks, theirs).isNotEmpty())
        assertTrue(theirs.any { it.review?.spoiler == true })
        assertTrue(social.activities.all { it.book?.coverUrl == null && it.reader.avatarUrl == null })
    }
    @Test fun `sample books contain no remote URLs`() { assertTrue(SampleLibrary.books.all { it.coverUrl == null }) }
}
