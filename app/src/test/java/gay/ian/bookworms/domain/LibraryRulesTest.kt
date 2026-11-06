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
        (Sort.entries - Sort.HOT_TAKES).forEach { sort ->
            val descending = sort in setOf(Sort.DATE_READ, Sort.RATING, Sort.YEAR)
            val forward = LibraryRules.select(listOf(unknown, last, first), Preferences(collection = Collection.ALL, sort = sort))
            val reverse = LibraryRules.select(listOf(unknown, last, first), Preferences(collection = Collection.ALL, sort = sort, reversed = true))
            assertEquals("$sort forward", if (descending) listOf(2L, 1L, 3L) else listOf(1L, 2L, 3L), forward.map { it.id })
            assertEquals("$sort reverse", if (descending) listOf(1L, 2L, 3L) else listOf(2L, 1L, 3L), reverse.map { it.id })
        }
    }
    @Test fun `Hot Takes puts the largest gap from the community first and unrated books last`() {
        val books = listOf(Book(1, "Agrees", personalRating = 4.0, communityRating = 4.1), Book(2, "Hot", personalRating = 1.0, communityRating = 4.5),
            Book(3, "Unrated", communityRating = 3.0), Book(4, "No community", personalRating = 5.0, communityRating = 0.0))
        assertEquals(listOf(2L, 1L, 3L, 4L), LibraryRules.select(books, Preferences(sort = Sort.HOT_TAKES)).map { it.id })
        assertEquals(listOf(1L, 2L, 3L, 4L), LibraryRules.select(books, Preferences(sort = Sort.HOT_TAKES, reversed = true)).map { it.id })
    }
    @Test fun `up to three current reads lead Read and All books in any sort and count toward the limit`() {
        val reading = (1..4).map { Book(it.toLong(), "Reading $it", statusId = STATUS_READING, startedDate = "2026-0$it-01") }
        val read = (5..9).map { Book(it.toLong(), "Read $it", isRead = true, finishedDate = "2026-08-0$it", isOwned = true) }
        val shelf = LibraryRules.select(reading + read, Preferences(collection = Collection.READ, sort = Sort.TITLE, reversed = true, count = 5))
        assertEquals(listOf(4L, 3L, 2L, 9L, 8L), shelf.map { it.id })
        assertEquals(listOf(4L, 3L, 2L), LibraryRules.select(reading + read, Preferences(collection = Collection.ALL)).take(3).map { it.id })
        assertTrue(LibraryRules.select(reading + read, Preferences(collection = Collection.OWNED)).none { it.isReading })
    }
    @Test fun `All books is the default and Owned books is offered only with an owned book`() {
        assertEquals(Collection.ALL, Preferences().collection)
        val unowned = listOf(Book(1, "A"))
        assertFalse(LibraryRules.offersOwned(unowned))
        assertEquals(Collection.ALL, LibraryRules.collection(unowned, Preferences(collection = Collection.OWNED)))
        assertEquals(Collection.OWNED, LibraryRules.collection(listOf(Book(1, "A", isOwned = true)), Preferences(collection = Collection.OWNED)))
    }
    @Test fun `Hardcover books merge only by ID and CWA books join by title and author`() {
        val one = Book(1, "Same Title", "Same Author"); val two = Book(2, "Same Title", "Same Author")
        val owned = Book(50, "same title", "Same Author", isOwned = true, sources = setOf(Source.CWA))
        val alone = Book(51, "Other", "Someone", isOwned = true, sources = setOf(Source.CWA))
        val merged = LibraryRules.merge(listOf(SourceSnapshot(Source.HARDCOVER, "h", listOf(one, two), 0), SourceSnapshot(Source.CWA, "c", listOf(owned, alone), 0)))
        assertEquals(3, merged.size)
        assertEquals(setOf(Source.HARDCOVER, Source.CWA), merged.first { it.id == 1L }.sources)
        assertEquals(setOf(Source.HARDCOVER), merged.first { it.id == 2L }.sources)
        assertTrue(merged.any { it.id == 51L && it.sources == setOf(Source.CWA) })
    }
    @Test fun `a reread appears once in each year and Records name the longest, shortest and highest rated`() {
        val reread = Book(1, "Again", personalRating = 5.0, pageCount = 300, finishedDate = "2026-03-01", finishedDates = listOf("2026-03-01", "2026-01-05", "2025-07-07"))
        val other = Book(2, "Short", personalRating = 3.0, pageCount = 100, finishedDate = "2026-03-20")
        val years = LibraryRules.yearsInReview(listOf(reread, other))
        assertEquals(listOf(2026, 2025), years.map { it.year })
        val current = years.first()
        assertEquals(listOf(1L, 2L), current.books.map { it.id })
        assertEquals("2026-03-01", current.books.first().finishedDate)
        assertEquals("2025-07-07", years.last().books.single().finishedDate)
        assertEquals(3, current.busiestMonth)
        assertNull(years.last().busiestMonth)
        assertEquals(1L, current.longest?.id); assertEquals(2L, current.shortest?.id); assertEquals(1L, current.highestRated?.id)
        assertNull(years.last().shortest)
    }
    @Test fun `Friends' Picks rank by readers, then average, and leave out books you read`() {
        val a = Reader(1, "a", "Ada"); val b = Reader(2, "b", "Bo"); val stranger = Reader(9, "x")
        val loved = Book(100, "Loved"); val liked = Book(101, "Liked"); val mine = Book(102, "Mine"); val meh = Book(103, "Meh")
        val social = SocialSnapshot("me", following = listOf(a, b),
            readerBooks = mapOf(1L to listOf(RatedBook(loved, 4.0), RatedBook(mine, 5.0), RatedBook(meh, 3.5)), 2L to listOf(RatedBook(loved, 5.0)), 9L to listOf(RatedBook(liked, 5.0))),
            activities = listOf(Activity(1, b, liked, "Rated", "2026-01-01", 4.5), Activity(2, a, loved, "Rated", "2026-01-01", 1.0), Activity(3, stranger, meh, "Rated", "2026-01-01", 5.0)))
        val picks = LibraryRules.friendsPicks(social, listOf(mine.copy(isRead = true)))
        assertEquals(listOf(100L, 101L), picks.map { it.book.id })
        assertEquals(4.5, picks.first().average, 0.0001)
        assertEquals(listOf(1L, 2L), picks.first().readers.map { it.id })
        assertEquals(listOf(2L, 1L), LibraryRules.picksReaders(social.copy(activities = listOf(Activity(4, b, loved, "x", "")))))
        assertEquals(listOf("Bo", "Ada"), LibraryRules.friendsWhoRead(social, 100).map { it.first.name })
    }
    @Test fun `series books stand in your copies and add your books at other positions`() {
        val series = SeriesInfo(5, "Saga", listOf(SeriesBook(10, "One", 1.0), SeriesBook(11, "Two", 2.0, releaseYear = 2099)))
        val myTwo = Book(20, "Two (my edition)", isRead = true, seriesMemberships = listOf(SeriesMembership(5, "Saga", 2.0)))
        val novella = Book(21, "Novella", seriesMemberships = listOf(SeriesMembership(5, "Saga", 1.5)))
        assertEquals(listOf(10L, 21L, 20L), LibraryRules.seriesBooks(series, 5, listOf(myTwo, novella)).map { it.second.id })
        assertEquals(listOf(21L, 20L), LibraryRules.seriesBooks(null, 5, listOf(myTwo, novella)).map { it.second.id })
    }
    @Test fun `British and American genre spellings count once and lengths read as listening time for audiobooks`() {
        assertEquals(listOf("Humor"), Book(1, "A", genres = listOf("Humour", "humor")).englishGenres(3))
        assertEquals("12 hr, 5 min", Book(1, "A", format = "Listened", audioSeconds = 12 * 3600 + 300, pageCount = 9).lengthLabel)
        assertEquals("1,024 pages", Book(1, "A", format = "Read", audioSeconds = 100, pageCount = 1024).lengthLabel)
    }
    @Test fun `shelf bounds and filters apply independently`() {
        val books = (1..30).map { Book(it.toLong(), "Book $it", isRead = it % 2 == 0, isOwned = it % 3 == 0) }
        assertEquals(30, LibraryRules.select(books, Preferences(collection = Collection.ALL, count = 100)).size)
        val large = (1..60).map { Book(it.toLong(), "Book $it") }
        assertEquals(BOOK_LIMIT, LibraryRules.select(large, Preferences(collection = Collection.ALL, count = 100)).size)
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
    @Test fun `shared reads with reviews agreed prioritizes books where both readers have written reviews sorted by rating`() {
        val b1 = RatedBook(Book(1, "Both High"), 5.0, Review("Loved it!"))
        val b2 = RatedBook(Book(2, "Both Med"), 4.0, Review("Pretty good."))
        val b3 = RatedBook(Book(3, "One Review High"), 5.0, Review("My review only."))
        val b3Theirs = RatedBook(Book(3, "One Review High"), 5.0)
        val b4 = RatedBook(Book(4, "No Review High"), 5.0)
        val b5 = RatedBook(Book(5, "No Review Low"), 3.0)

        val mine = listOf(b1, b2, b3, b4, b5)
        val theirs = listOf(b1, b2, b3Theirs, b4, b5)

        val result = LibraryRules.shared(mine, theirs, 10, SharedReadsOrder.REVIEWS_AGREED)
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), result.map { it.book.id })
    }
    @Test fun `shared reads with reviews disagreed prioritizes largest rating difference where there is a written review`() {
        val b1 = RatedBook(Book(1, "Big Diff Both Reviews"), 5.0, Review("Masterpiece!"))
        val b1Theirs = RatedBook(Book(1, "Big Diff Both Reviews"), 1.0, Review("Terrible."))

        val b2 = RatedBook(Book(2, "Med Diff One Review"), 5.0, Review("Great."))
        val b2Theirs = RatedBook(Book(2, "Med Diff One Review"), 2.0)

        val b3 = RatedBook(Book(3, "Small Diff Both Reviews"), 4.5, Review("Good."))
        val b3Theirs = RatedBook(Book(3, "Small Diff Both Reviews"), 4.0, Review("Good."))

        val b4 = RatedBook(Book(4, "Big Diff No Review"), 5.0)
        val b4Theirs = RatedBook(Book(4, "Big Diff No Review"), 1.0)

        val b5 = RatedBook(Book(5, "Small Diff No Review"), 4.0)
        val b5Theirs = RatedBook(Book(5, "Small Diff No Review"), 3.0)

        val mine = listOf(b1, b2, b3, b4, b5)
        val theirs = listOf(b1Theirs, b2Theirs, b3Theirs, b4Theirs, b5Theirs)

        val result = LibraryRules.shared(mine, theirs, 10, SharedReadsOrder.REVIEWS_DISAGREED)
        // b1 (diff 4.0, reviews) -> b2 (diff 3.0, review) -> b3 (diff 0.5, reviews) -> b4 (diff 4.0, no review) -> b5 (diff 1.0, no review)
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), result.map { it.book.id })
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

    @Test fun `formatDate supports all four DateFormat options and handles invalid dates`() {
        val iso = "2026-01-31"
        assertEquals("Jan 31, 2026", LibraryRules.formatDate(iso, DateFormat.MONTH_NAME))
        assertEquals("01/31/2026", LibraryRules.formatDate(iso, DateFormat.AMERICAN))
        assertEquals("31/01/2026", LibraryRules.formatDate(iso, DateFormat.INTERNATIONAL))
        assertEquals("2026-01-31", LibraryRules.formatDate(iso, DateFormat.ISO))

        val isoWithTime = "2026-09-15T10:30:00Z"
        assertEquals("Sep 15, 2026", LibraryRules.formatDate(isoWithTime, DateFormat.MONTH_NAME))
        assertEquals("09/15/2026", LibraryRules.formatDate(isoWithTime, DateFormat.AMERICAN))
        assertEquals("15/09/2026", LibraryRules.formatDate(isoWithTime, DateFormat.INTERNATIONAL))
        assertEquals("2026-09-15", LibraryRules.formatDate(isoWithTime, DateFormat.ISO))

        val book = Book(1, "Test", finishedDate = "2026-01-01")
        assertEquals("Jan 01, 2026", book.finishedLabel(DateFormat.MONTH_NAME))
        assertEquals("01/01/2026", book.finishedLabel(DateFormat.AMERICAN))
        assertEquals("01/01/2026", book.finishedLabel(DateFormat.INTERNATIONAL))
        assertEquals("2026-01-01", book.finishedLabel(DateFormat.ISO))

        val noDateBook = Book(2, "No Date", finishedDate = null)
        assertEquals("Date not recorded", noDateBook.finishedLabel(DateFormat.MONTH_NAME))
        assertEquals("Date not recorded", LibraryRules.formatDate("", DateFormat.ISO))
        assertEquals("Date not recorded", LibraryRules.formatDate("invalid-date", DateFormat.ISO))
        assertEquals("Date not recorded", LibraryRules.formatDate("2026-02-31", DateFormat.ISO))
    }

    @Test fun `labels for FontStyle, DateFormat, and Collection match expected UI strings`() {
        assertEquals("Serif", FontStyle.SERIF.label())
        assertEquals("Sans-serif", FontStyle.SANS_SERIF.label())
        assertEquals("Jan 01, 2026", DateFormat.MONTH_NAME.label())
        assertEquals("01/31/2026", DateFormat.AMERICAN.label())
        assertEquals("31/01/2026", DateFormat.INTERNATIONAL.label())
        assertEquals("2026-01-31", DateFormat.ISO.label())
        assertEquals("Read books", Collection.READ.label())
        assertEquals("Owned books", Collection.OWNED.label())
        assertEquals("All books", Collection.ALL.label())
    }
}
