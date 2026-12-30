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
    @Test fun `CWA ownership keeps Hardcover's current read and series`() {
        val hardcover = Book(2, "A Café", "R. Writer", isReading = true, progress = 0.4, startedDate = "2026-09-01", seriesMemberships = listOf(SeriesMembership(3, "A Fictional Cycle", 1.0)))
        val cwa = Book(1_000_000_000_000_000, "A Café", "R. Writer", sources = setOf(Source.CWA), coverSource = Source.CWA, isOwned = true)
        val result = LibraryRules.merge(listOf(SourceSnapshot(Source.CWA, "cwa", listOf(cwa), 1), SourceSnapshot(Source.HARDCOVER, "hc", listOf(hardcover), 1))).single()
        assertEquals(listOf(true, 0.4, "2026-09-01", 3L, 1.0), listOf(result.isReading, result.progress, result.startedDate, result.seriesMemberships.single().seriesId, result.seriesMemberships.single().position))
        assertTrue(result.isOwned)
    }
    @Test fun `length shows listening time only for audiobooks with a recorded length`() {
        val book = Book(1, "A", pageCount = 304, format = "Listened", isRead = true)
        assertEquals("304 pages", book.lengthLabel)
        // 12 hours, 22.5 minutes rounds half to even, as on the Apple apps.
        assertEquals("12 hr, 22 min", book.copy(audioSeconds = 44_550).lengthLabel)
        assertEquals("304 pages", book.copy(audioSeconds = 44_550, format = "Ebook").lengthLabel)
        assertEquals("304 pages", book.copy(audioSeconds = 44_550, format = "Both").lengthLabel)
        assertNull(book.copy(pageCount = null).lengthLabel)
    }
    @Test fun `listening time reads hours and minutes, and pages are grouped`() {
        assertEquals(listOf("2 hr", "45 min", "1 hr, 1 min", "0 min"), listOf(7_200, 2_700, 3_660, 20).map(::listeningTime))
        val previous = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.US)
            assertEquals("1,024 pages", Book(1, "A", pageCount = 1_024).lengthLabel)
        } finally { java.util.Locale.setDefault(previous) }
    }
    @Test fun `social copies find the series of this library's Hardcover copy`() {
        val state = LibraryState(books = SampleLibrary.books, series = mapOf(SampleLibrary.series.id to SampleLibrary.series))
        val shown = state.shownSeries(Book(1, "The Orchard at Night"))!!
        assertEquals(1L, shown.membership.seriesId)
        assertEquals(SampleLibrary.series.books.map { it.id }, shown.listings.getValue(1).map { it.id })
        assertNull(state.shownSeries(Book(1, "The Orchard at Night", sources = setOf(Source.CWA))))
        assertNull(state.shownSeries(Book(2, "A Field Guide to Elsewhere")))
    }
    @Test fun `the label names tvOS's series - compilations last, then the fewest books, then featured, then the lower ID`() {
        val saga = SeriesMembership(1, "The Long Fictional Saga", 7.0, featured = true, size = 40)
        val trio = SeriesMembership(4, "A Fictional Trio", 2.0, size = 3)
        val pair = SeriesMembership(3, "A Fictional Pair", 1.0, size = 3)
        val unknown = SeriesMembership(2, "An Unsized Cycle", 1.0, featured = true)
        assertEquals("The lower ID breaks a tie, not the name", pair, SeriesMembership.shortest(listOf(saga, trio, pair, unknown)))
        assertEquals(trio.copy(featured = true), SeriesMembership.shortest(listOf(pair, trio.copy(featured = true))))
        assertEquals(saga, SeriesMembership.shortest(listOf(unknown, saga)))
        assertEquals("A one-book size counts as unknown", saga, SeriesMembership.shortest(listOf(unknown.copy(size = 1), saga)))
        assertEquals("A compilation comes last", saga, SeriesMembership.shortest(listOf(pair.copy(compilation = true), saga)))
        assertNull(SeriesMembership.shortest(emptyList()))
    }
    @Test fun `the series label opens a list for two series, or one series' books when it lists two`() {
        val island = SeriesMembership(1, "The Island Cycle", 1.0, size = 3)
        val other = SeriesMembership(2, "Tales of Elsewhere", 4.0, size = 5)
        val listings = SeriesEntry.listings(setOf(1, 2), mapOf(1L to SampleLibrary.series), emptyList())
        assertTrue(ShownSeries(island, listOf(island), listings).opens)
        assertTrue(ShownSeries(island, listOf(island, other), emptyMap()).opens)
        val single = SeriesEntry.listings(setOf(1), mapOf(1L to SampleLibrary.series.copy(books = SampleLibrary.series.books.take(1))), emptyList())
        assertFalse(ShownSeries(island, listOf(island), single).opens)
        assertFalse(ShownSeries(island, listOf(island), emptyMap()).opens)
        // In the list, a series opens only when it has books to list.
        assertTrue(ShownSeries(island, listOf(island, other), listings).opens(1))
        assertFalse(ShownSeries(island, listOf(island, other), listings).opens(2))
    }
    @Test fun `a series lists Hardcover's books with the reader's copies, and the reader's own books without a list`() {
        fun owned(id: Long, series: Long, position: Double) = Book(id, "Fictional book $id", seriesMemberships = listOf(SeriesMembership(series, "Series $series", position)))
        val list = SeriesInfo(1, "Series 1", listOf(SeriesInfo.SeriesBook(10, "Listed first", 1.0), SeriesInfo.SeriesBook(11, "Listed second", 2.0)))
        // Book 20 is another edition at position 2; book 21 is a novella at 1.5.
        val library = listOf(owned(10, 1, 1.0), owned(20, 1, 2.0), owned(21, 1, 1.5), owned(30, 2, 3.0), owned(31, 2, 1.0))
        val listings = SeriesEntry.listings(setOf(1, 2, 3), mapOf(1L to list), library)
        assertEquals(listOf(10L to 10L, 21L to 21L, 11L to 20L), listings.getValue(1).map { it.id to it.book?.id })
        assertEquals("Without Hardcover's list, the reader's own books show in order", listOf(31L, 30L), listings.getValue(2).map { it.id })
        assertFalse(3L in listings)
        // The pop-up starts on the stand-in copy's entry, which keeps Hardcover's ID, and on the first book for a book the series gives no place.
        assertEquals(2, listings.getValue(1).startIndex(library[1]))
        assertEquals(0, listings.getValue(1).startIndex(Book(40, "An omnibus without a position")))
    }
    @Test fun `shelf filters match the exact author or any genre in display form`() {
        val book = Book(1, "A", "Alex Rowan", genres = listOf("Fantasy", "Mystery", "Romance", "litrpg"))
        assertTrue(ShelfFilter.Author("Alex Rowan").matches(book))
        assertFalse(ShelfFilter.Author("alex rowan").matches(book))
        assertTrue(ShelfFilter.Genre("Fantasy").matches(book))
        // The fourth genre counts, though details show only three.
        assertTrue(ShelfFilter.Genre("Litrpg").matches(book))
        assertFalse(ShelfFilter.Genre("litrpg").matches(book))
        assertFalse(ShelfFilter.Genre("Horror").matches(book))
    }
    @Test fun `sync needs an enabled source whose login works`() {
        val hardcover = SourceConfiguration(Source.HARDCOVER, "1")
        assertFalse(LibraryState().canSync)
        assertFalse(LibraryState(configurations = listOf(hardcover.copy(enabled = false))).canSync)
        assertFalse(LibraryState(configurations = listOf(hardcover.copy(requiresVerification = true))).canSync)
        assertTrue(LibraryState(configurations = listOf(hardcover.copy(requiresVerification = true), SourceConfiguration(Source.CWA, "2"))).canSync)
        assertTrue(LibraryState(configurations = listOf(hardcover)).canSync)
    }
    @Test fun `sample series lists owned books and an unreleased one`() {
        val owned = SampleLibrary.books.filter { SampleLibrary.series.id in it.seriesIds }
        assertEquals(listOf(1L, 8L), owned.map { it.id })
        assertEquals(owned.map { it.seriesMemberships.single().position }, SampleLibrary.series.books.take(2).map { it.position })
        val unowned = SampleLibrary.series.books.last()
        assertTrue(SampleLibrary.books.none { it.id == unowned.id })
        assertTrue(unowned.releaseYear!! > java.time.Year.now().value)
        assertTrue(SampleLibrary.series.books.all { it.coverUrl == null })
        assertTrue(SampleLibrary.books.single { it.isReading }.progress!! in 0.0..1.0)
    }
    @Test fun `unknown authors cannot merge unrelated providers`() {
        val a = Book(1, "Same title")
        val b = a.copy(id = 1000000000000000, sources = setOf(Source.CWA))
        assertEquals(2, LibraryRules.merge(listOf(SourceSnapshot(Source.HARDCOVER, "a", listOf(a), 0), SourceSnapshot(Source.CWA, "b", listOf(b), 0))).size)
    }
    @Test fun `Hardcover books merge only by ID and a CWA book joins the first Hardcover match`() {
        val first = Book(2, "Twin Title", "R. Writer", finishedDate = "2026-09-01")
        val second = Book(3, "Twin Title", "R. Writer", finishedDate = "2026-08-01")
        val repeat = first.copy(finishedDate = "2026-07-01")
        val owned = Book(1_000_000_000_000_000, "twin title", "R. Writer", sources = setOf(Source.CWA), isOwned = true)
        val alone = Book(1_000_000_000_000_001, "Only Owned", "R. Writer", sources = setOf(Source.CWA), isOwned = true)
        val sameAlone = alone.copy(id = 1_000_000_000_000_002)
        val result = LibraryRules.merge(listOf(SourceSnapshot(Source.CWA, "cwa", listOf(owned, alone, sameAlone), 1),
            SourceSnapshot(Source.HARDCOVER, "hc", listOf(first, second, repeat), 1)))
        assertEquals(listOf(2L, 3L, 1_000_000_000_000_001L, 1_000_000_000_000_002L), result.map { it.id }.sorted())
        assertEquals(setOf(Source.HARDCOVER, Source.CWA), result.single { it.id == 2L }.sources)
        assertEquals("2026-09-01", result.single { it.id == 2L }.finishedDate)
        assertFalse(result.single { it.id == 3L }.isOwned)
    }
    @Test fun `CWA ownership never supplies reading dates or ratings`() {
        val book = Book(1000000000000000, "Owned", sources = setOf(Source.CWA), isOwned = true)
        val merged = LibraryRules.merge(listOf(SourceSnapshot(Source.CWA, "a", listOf(book), 0))).single()
        assertNull(merged.finishedDate)
        assertNull(merged.personalRating)
        assertFalse(merged.isRead)
        assertTrue(LibraryRules.select(listOf(merged), Preferences(collection = Collection.READ)).isEmpty())
    }
    @Test fun `titles authors and reader names sort numbers by value and ignore case`() {
        val books = listOf(Book(1, "Volume 10", "Writer 10"), Book(2, "volume 2", "writer 2"), Book(3, "Volume 1", "Writer 1"), Book(4, "Volume 02", "Writer 2"))
        assertEquals(listOf(3L, 2L, 4L, 1L), LibraryRules.select(books, Preferences(sort = Sort.TITLE)).map { it.id })
        assertEquals(listOf(1L, 2L, 4L, 3L), LibraryRules.select(books, Preferences(sort = Sort.TITLE, reversed = true)).map { it.id })
        assertEquals(listOf(3L, 2L, 4L, 1L), LibraryRules.select(books, Preferences(sort = Sort.AUTHOR)).map { it.id })
        // Equal ratings fall back to the title, then the ID.
        val rated = books.map { RatedBook(it, rating = 4.0) }
        assertEquals(listOf(3L, 2L, 4L, 1L), LibraryRules.comparison(rated, Preferences()).map { it.book.id })
        val readers = listOf(Reader(1, "r10", "Reader 10"), Reader(2, "r9", "reader 9"))
        val social = SocialSnapshot("0", following = readers, readerBooks = readers.associate { it.id to listOf(RatedBook(books[0], readAt = "2026-01-01")) })
        assertEquals(listOf(2L, 1L), LibraryRules.friendsWhoRead(social, books[0]).map { it.reader.id })
    }
    @Test fun `every sort reverses known values but always leaves unknown values last`() {
        val first = Book(1, "Alpha", "Ann", finishedDate = "2026-09-01", personalRating = 3.0, communityRating = 1.0, publicationYear = 2000, pageCount = 100)
        val last = Book(2, "Beta", "Bob", finishedDate = "2026-09-02", personalRating = 5.0, communityRating = 4.5, publicationYear = 2020, pageCount = 400)
        val unknown = Book(3, "", "Unknown author")
        Sort.entries.forEach { sort ->
            val descending = sort in setOf(Sort.DATE_READ, Sort.RATING, Sort.YEAR)
            val forward = LibraryRules.select(listOf(unknown, last, first), Preferences(collection = Collection.ALL, sort = sort))
            val reverse = LibraryRules.select(listOf(unknown, last, first), Preferences(collection = Collection.ALL, sort = sort, reversed = true))
            assertEquals("$sort forward", if (descending) listOf(2L, 1L, 3L) else listOf(1L, 2L, 3L), forward.map { it.id })
            assertEquals("$sort reverse", if (descending) listOf(1L, 2L, 3L) else listOf(2L, 1L, 3L), reverse.map { it.id })
        }
    }
    @Test fun `hot takes rank the largest gap from the community first and missing ratings last`() {
        val books = listOf(
            Book(1, "Agree", "A", personalRating = 4.0, communityRating = 4.1), Book(2, "Loved", "A", personalRating = 5.0, communityRating = 2.9),
            Book(3, "Unrated", "A", communityRating = 3.0), Book(4, "Panned", "A", personalRating = 1.0, communityRating = 4.2),
        )
        assertEquals(listOf(4L, 2L, 1L, 3L), LibraryRules.select(books, Preferences(sort = Sort.HOT_TAKES)).map { it.id })
        assertEquals(listOf(1L, 2L, 4L, 3L), LibraryRules.select(books, Preferences(sort = Sort.HOT_TAKES, reversed = true)).map { it.id })
        assertNull(Book(5, "No community", personalRating = 4.0).ratingGap)
    }
    @Test fun `Default and All books lead with the three most recently started current reads`() {
        val reading = (1L..4L).map { Book(it, "Reading $it", "Author", finishedDate = "2025-01-01", isRead = true, isReading = true, startedDate = "2026-09-0$it") }
        val read = listOf(Book(10, "Older", "Author", finishedDate = "2026-01-01"), Book(11, "Newer", "Author", finishedDate = "2026-08-01"), Book(12, "Unread", "Author", isOwned = true))
        val default = Preferences(collection = Collection.READ, sort = Sort.TITLE)
        assertEquals(listOf(4L, 3L, 2L, 11L, 10L), LibraryRules.select(read + reading, default).map { it.id })
        assertEquals(listOf(4L, 3L), LibraryRules.select(read + reading, default.copy(count = 2)).map { it.id })
        // All books pins current reads once, then sorts the rest, including a fourth current read; reverse never moves the pins.
        assertEquals(listOf(4L, 3L, 2L, 11L, 10L, 1L, 12L), LibraryRules.select(read + reading, Preferences(sort = Sort.TITLE)).map { it.id })
        assertEquals(listOf(4L, 3L, 2L, 12L, 1L, 10L, 11L), LibraryRules.select(read + reading, Preferences(sort = Sort.TITLE, reversed = true)).map { it.id })
        assertEquals(listOf(1L, 12L), LibraryRules.select(listOf(reading[0].copy(isOwned = true)) + read, Preferences(collection = Collection.OWNED, sort = Sort.TITLE)).map { it.id })
        assertEquals(Collection.ALL, Preferences().collection)
    }
    @Test fun `shelf bounds and filters apply independently`() {
        val books = (1..30).map { Book(it.toLong(), "Book $it", isRead = it % 2 == 0, isOwned = it % 3 == 0) }
        // Saved preferences are validated, so counts stay within 1 to BOOK_LIMIT.
        assertEquals(30, LibraryRules.select(books, Preferences(collection = Collection.ALL, count = 100).validated()).size)
        val many = (1..60).map { Book(it.toLong(), "Book $it", isRead = true) }
        assertEquals(BOOK_LIMIT, LibraryRules.select(many, Preferences(count = 100).validated()).size)
        assertEquals(BOOK_LIMIT, Preferences(count = 100, comparisonCount = 100).validated().comparisonCount)
        assertEquals(1, LibraryRules.select(books, Preferences(collection = Collection.ALL, count = 0).validated()).size)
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
    @Test fun `friends' picks rank unread books by fans, then rating`() {
        fun reader(id: Long) = Reader(id, "r$id", "Reader $id")
        fun item(id: Long, rating: Double?, readAt: String? = "2026-01-01") = RatedBook(Book(id, "Book $id", "A"), rating, readAt = readAt)
        val social = SocialSnapshot(
            ownerId = "1", following = listOf(reader(2), reader(3), reader(4)), ownBooksSyncedAt = 1,
            activities = listOf(Activity(1, reader(4), Book(12, "Book 12", "A"), "Rated a book", "", rating = 4.5)),
            ownBooks = listOf(item(10, 5.0), item(13, null, readAt = null), RatedBook(Book(16, "Book 16", "A", isRead = true), 5.0)),
            readerBooks = mapOf(
                2L to listOf(item(10, 5.0), item(11, 4.0), item(12, 5.0), item(13, 4.0), item(14, 3.5), item(16, 5.0)),
                3L to listOf(item(11, 5.0), item(12, 4.0)),
                9L to listOf(item(15, 5.0)),
            ),
        )
        val picks = LibraryRules.friendPicks(social)
        // Read books, including one marked read without a date, low ratings, and unfollowed readers are left out; Want to Read stays.
        assertEquals(listOf(12L, 11L, 13L), picks.map { it.book.id })
        assertEquals(listOf(2L, 4L, 3L), picks[0].fans.map { it.id })
        assertEquals(4.5, picks[1].averageRating, 0.0)
        assertEquals(listOf(12L), LibraryRules.friendPicks(social, limit = 1).map { it.book.id })
        assertEquals(listOf(4L, 2L), LibraryRules.pickReaders(social, limit = 2))
        // Until the reader's own library syncs, read books could not be left out.
        assertTrue(LibraryRules.friendPicks(social.copy(ownBooksSyncedAt = 0)).isEmpty())

        // A newer feed rating below the minimum removes that reader from a pick's fans, and removes a
        // pick whose only fan they were.
        val downgraded = LibraryRules.friendPicks(social.copy(activities = listOf(
            Activity(3, reader(2), Book(12, "Book 12", "A"), "Rated a book", "", rating = 2.0),
            Activity(2, reader(2), Book(13, "Book 13", "A"), "Rated a book", "", rating = 2.0),
        ) + social.activities))
        // Book 12 keeps two fans, so the higher-rated book 11 now leads it.
        assertEquals(listOf(11L, 12L), downgraded.map { it.book.id })
        assertEquals(listOf(4L, 3L), downgraded[1].fans.map { it.id })
        // The feed lists newest first: an older low rating doesn't replace a newer high one.
        val restored = LibraryRules.friendPicks(social.copy(activities = social.activities +
            Activity(4, reader(4), Book(12, "Book 12", "A"), "Rated a book", "", rating = 1.0)))
        assertEquals(listOf(2L, 4L, 3L), restored[0].fans.map { it.id })
    }
    @Test fun `syncs keep the selected reader's library and up to ten pick readers'`() {
        val following = (1L..12L).map { Reader(it, "r$it", "Reader ${it.toString().padStart(2, '0')}") }
        val activity = { id: Long, reader: Long -> Activity(id, following[reader.toInt() - 1], Book(id, "Book $id"), "Rated a book", "") }
        val social = SocialSnapshot("1", following = following, activities = listOf(activity(1, 12), activity(2, 12), activity(3, 5)))
        val both = LibraryRules.syncedReaders(social, 3, setOf(Destination.COMPARISON, Destination.FRIENDS_PICKS))
        assertEquals(listOf(3L, 12L, 5L, 1L, 2L, 4L, 6L, 7L, 8L, 9L), both.keys.toList())
        assertEquals(setOf(Destination.COMPARISON, Destination.FRIENDS_PICKS), both[3])
        assertEquals(setOf(Destination.FRIENDS_PICKS), both[12])
        // A selected reader outside the pick readers is kept only for comparison views.
        assertEquals(11, LibraryRules.syncedReaders(social, 11, setOf(Destination.SHARED, Destination.FRIENDS_PICKS)).size)
        assertFalse(11L in LibraryRules.syncedReaders(social, 11, setOf(Destination.FRIENDS_PICKS)))
        assertEquals(mapOf(11L to setOf(Destination.COMPARISON)), LibraryRules.syncedReaders(social, 11, setOf(Destination.COMPARISON, Destination.FOLLOWING)))
        assertTrue(LibraryRules.syncedReaders(social, null, setOf(Destination.COMPARISON)).isEmpty())
    }
    @Test fun `ambient views are independent of the drawer and both load data`() {
        val prefs = Preferences(enabledViews = setOf(Destination.SHELF, Destination.FOLLOWING), ambientViews = setOf(Destination.SHARED)).validated()
        assertEquals(setOf(Destination.SHARED), prefs.ambientDestinations)
        assertEquals(setOf(Destination.SHELF, Destination.FOLLOWING, Destination.SHARED), prefs.activeViews)
        assertEquals(BROWSING_VIEWS.toSet(), Preferences().ambientDestinations)
        assertEquals(setOf(Destination.SHELF, Destination.FOLLOWING), Preferences(enabledViews = setOf(Destination.SHELF, Destination.FOLLOWING)).ambientDestinations)
        assertEquals(emptySet<Destination>(), Preferences(ambientViews = setOf(Destination.SETTINGS)).validated().ambientDestinations)
    }
    @Test fun `any view can be hidden but the drawer keeps one`() {
        val noShelf = Preferences(enabledViews = setOf(Destination.FOLLOWING, Destination.SHARED)).validated()
        assertEquals(listOf(Destination.FOLLOWING, Destination.SHARED), noShelf.drawerViews)
        assertEquals(listOf(Destination.SHELF), Preferences(enabledViews = emptySet()).validated().drawerViews)
        assertEquals(listOf(Destination.SHELF), Preferences(enabledViews = setOf(Destination.SETTINGS)).validated().drawerViews)
    }
    @Test fun `books read in two formats count toward both`() {
        assertEquals(listOf("Physical", "Audiobook"), Book(1, "A", format = "Both", isRead = true).formatParts)
        val review = YearInReview.all(listOf(Book(1, "A", format = "Both", finishedDate = "2026-01-01"), Book(2, "B", format = "Listened", finishedDate = "2026-01-02"))).single()
        assertEquals(listOf(YearInReview.Tally("Audiobook", 2), YearInReview.Tally("Physical", 1)), review.formats)
    }
    @Test fun `saved preferences gain Year in Review and Friends' Picks once and keep them off afterward`() {
        val saved = Preferences(enabledViews = setOf(Destination.SHELF, Destination.FOLLOWING)).migrated()
        assertEquals(listOf(Destination.SHELF, Destination.YEAR_IN_REVIEW, Destination.FOLLOWING, Destination.FRIENDS_PICKS), saved.drawerViews)
        val turnedOff = saved.copy(enabledViews = saved.enabledViews - Destination.YEAR_IN_REVIEW - Destination.FRIENDS_PICKS).migrated()
        assertEquals(listOf(Destination.SHELF, Destination.FOLLOWING), turnedOff.drawerViews)
        assertTrue(Destination.YEAR_IN_REVIEW in saved.ambientDestinations)
        assertTrue(Destination.FRIENDS_PICKS in saved.ambientDestinations)
        val offeredYearInReview = Preferences(enabledViews = setOf(Destination.SHELF), yearInReviewOffered = true).migrated()
        assertEquals(listOf(Destination.SHELF, Destination.FRIENDS_PICKS), offeredYearInReview.drawerViews)
        assertEquals(BROWSING_VIEWS, Destination.entries.filter { it in BROWSING_VIEWS })
    }
    @Test fun `reading line names the Hardcover format and finish date`() {
        assertEquals("Audiobook • Sep 17, 2026", Book(1, "A", format = "Listened", finishedDate = "2026-09-17").readingSummary(DateStyle.MONTH_NAME))
        assertEquals("Physical & audiobook", Book(1, "A", format = "Both", isReading = true).readingSummary(DateStyle.ISO))
        // A book the reader hasn't read carries its library entry's edition, not a format read.
        val unread = Book(1, "A", pageCount = 304, format = "Listened", audioSeconds = 44_550)
        assertEquals(null, unread.formatLabel)
        assertEquals(emptyList<String>(), unread.formatParts)
        assertEquals("304 pages", unread.lengthLabel)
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
        // Two books only the sample reader read are the picks; they never reach the feed or the shelf.
        val picks = LibraryRules.friendPicks(social).map { it.book.id }
        assertEquals(listOf(102L, 101L), picks)
        assertTrue(picks.none { id -> social.activities.any { it.book?.id == id } || SampleLibrary.books.any { it.id == id } })
    }
    @Test fun `sample books contain no remote URLs`() { assertTrue(SampleLibrary.books.all { it.coverUrl == null }) }
    @Test fun `welcome is offered on clean installs and suppressed once completed or when sources exist`() {
        val clean = LibraryState()
        assertTrue(clean.shouldOfferWelcome)

        val completed = LibraryState(preferences = Preferences(welcomeCompleted = true))
        assertFalse(completed.shouldOfferWelcome)

        val withEnabledSource = LibraryState(configurations = listOf(SourceConfiguration(Source.HARDCOVER, "1", enabled = true)))
        assertFalse(withEnabledSource.shouldOfferWelcome)

        val withDisabledSource = LibraryState(configurations = listOf(SourceConfiguration(Source.HARDCOVER, "1", enabled = false)))
        assertTrue(withDisabledSource.shouldOfferWelcome)

        val withBooks = LibraryState(snapshots = listOf(SourceSnapshot(Source.HARDCOVER, "1", listOf(Book(1, "Test")), 1)))
        assertFalse(withBooks.shouldOfferWelcome)
    }
    @Test fun `friends' picks leave out books on the reader's Ignored shelf`() {
        val reader = Reader(1, "ada", "Ada")
        val social = SocialSnapshot("9", following = listOf(reader), ownBooksSyncedAt = 1, ignoredBooks = setOf(42),
            readerBooks = mapOf(1L to listOf(RatedBook(Book(42, "Ignored"), 5.0), RatedBook(Book(43, "Pick"), 5.0))))
        assertEquals(listOf(43L), LibraryRules.friendPicks(social).map { it.book.id })
    }

    @Test fun `friends who read a book come from synced libraries, highest rated first`() {
        val book = Book(42, "Shared")
        val (ada, bo, cy) = listOf(Reader(1, "ada", "Ada"), Reader(2, "bo", "Bo"), Reader(3, "cy", "Cy"))
        val dee = Reader(5, "dee", "Dee")
        val social = SocialSnapshot("9", following = listOf(ada, bo, cy, dee), readerBooks = mapOf(
            1L to listOf(RatedBook(book, 3.0, readAt = "2026-01-01")),
            2L to listOf(RatedBook(book.copy(isRead = true), 5.0)),
            3L to listOf(RatedBook(Book(43, "Other"), 5.0)),
            // A rating without a read, such as on a book Dee didn't finish, isn't a read.
            5L to listOf(RatedBook(book, 4.5)),
            // A reader no longer followed, such as one blocked since the last sync, never appears.
            4L to listOf(RatedBook(book, 4.0)),
        ))
        assertEquals(listOf("Bo", "Ada"), LibraryRules.friendsWhoRead(social, book).map { it.reader.name })
        assertTrue("CWA IDs aren't Hardcover's", LibraryRules.friendsWhoRead(social, book.copy(sources = setOf(Source.CWA))).isEmpty())
        assertTrue(LibraryRules.friendsWhoRead(null, book).isEmpty())
    }
}
