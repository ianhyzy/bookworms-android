package gay.ian.bookworms.domain

import org.junit.Assert.*
import org.junit.Test

class YearInReviewTest {
    private fun book(id: Long, finished: String?, rating: Double? = null, pages: Int? = null, format: String? = null, author: String = "Author $id", genres: List<String> = emptyList()) =
        Book(id, "Book $id", author, finishedDate = finished, personalRating = rating, pageCount = pages, format = format, genres = genres)

    @Test fun `groups finished books by year, most recent first`() {
        val years = YearInReview.all(listOf(book(1, "2025-03-01"), book(2, "2026-01-15"), book(3, null), book(4, "2026-01-02"), book(5, "bad")))
        assertEquals(listOf(2026, 2025), years.map { it.year })
        assertEquals(listOf(4L, 2L), years.first().books.map { it.id })
    }

    @Test fun `totals skip missing values and report the busiest month`() {
        val review = YearInReview.all(listOf(
            book(1, "2026-02-01", rating = 4.0, pages = 100, format = "Listened", author = "A"),
            book(2, "2026-02-20", rating = 5.0, format = "Read", author = "A"),
            book(3, "2026-05-01", pages = 300, format = "Listened", author = "B"),
        )).single()
        assertEquals(400, review.pages)
        assertEquals(2, review.booksWithPages)
        assertEquals(4.5, review.averageRating!!, 0.001)
        assertEquals(2, review.ratedBooks)
        assertEquals(2, review.busiestMonth)
        assertEquals(2, review.monthlyCounts[1])
        assertEquals(YearInReview.Tally("Audiobook", 2), review.formats.first())
        assertEquals(YearInReview.Tally("A", 2), review.topAuthor)
    }

    @Test fun `no author is highlighted when every author has one book`() {
        assertNull(YearInReview.all(listOf(book(1, "2026-01-01"), book(2, "2026-01-02"))).single().topAuthor)
    }

    @Test fun `large years keep the highest rated books on the shelf in reading order`() {
        val books = (1..(BOOK_LIMIT + 5)).map { book(it.toLong(), "2026-01-%02d".format(it % 28 + 1), rating = if (it <= 5) 1.0 else 5.0) }
        val review = YearInReview.all(books).single()
        val shelf = review.shelf
        assertEquals(BOOK_LIMIT, shelf.size)
        assertTrue(shelf.none { it.personalRating == 1.0 })
        assertEquals(shelf.sortedWith(compareBy<Book> { it.finishedDate }.thenBy { it.id }), shelf)
    }

    @Test fun `every book of a series stands alone on the shelf`() {
        val carl = (1..8).map { book(it.toLong(), "2026-01-%02d".format(it)).copy(seriesMemberships = listOf(SeriesMembership(7, "Dungeon Crawler Carl", it.toDouble()))) }
        val review = YearInReview.all(carl + book(9, "2026-02-01")).single()
        assertEquals((1L..9L).toList(), review.shelf.map { it.id })
    }

    @Test fun `records pick the longest, shortest, and highest rated with the latest finish winning ties`() {
        val review = YearInReview.all(listOf(
            book(1, "2025-01-01", rating = 5.0, pages = 640), book(2, "2025-02-01", rating = 3.0, pages = 180),
            book(3, "2025-03-01", rating = 5.0, pages = 640), book(4, "2025-04-01", pages = 0),
        )).single()
        assertEquals(listOf(3L, 2L, 3L), listOf(review.longest?.id, review.shortest?.id, review.favorite?.id))
        val single = YearInReview.all(listOf(book(1, "2025-01-01", pages = 300))).single()
        assertEquals(1L, single.longest?.id)
        assertNull("One paged book isn't also the shortest", single.shortest)
        assertNull(single.favorite)
        val equal = YearInReview.all(listOf(book(1, "2025-01-01", pages = 300), book(2, "2025-02-01", pages = 300))).single()
        assertEquals(2L, equal.longest?.id)
        assertNull("Books of one length have no shortest", equal.shortest)
    }

    @Test fun `the busiest month needs at least two books`() {
        assertNull(YearInReview.all(listOf(book(1, "2026-01-01"), book(2, "2026-03-01"))).single().busiestMonth)
        assertEquals(3, YearInReview.all(listOf(book(1, "2026-01-01"), book(2, "2026-03-01"), book(3, "2026-03-09"))).single().busiestMonth)
    }

    @Test fun `a reread counts in every year it was finished, labeled with that year's finish`() {
        val reread = book(1, "2026-03-01", pages = 300).copy(finishedDates = listOf("2026-03-01", "2026-01-10", "2023-07-04"))
        val years = YearInReview.all(listOf(reread, book(2, "2026-02-01")))
        assertEquals(listOf(2026, 2023), years.map { it.year })
        val current = years.first()
        assertEquals("A book appears once in a year", listOf(2L, 1L), current.books.map { it.id })
        assertEquals("Its copy carries that year's latest finish", "2026-03-01", current.books.last().finishedDate)
        assertEquals(3, current.reads)
        assertEquals("Months count the book once, at its latest finish", listOf(0, 1, 1), current.monthlyCounts.take(3))
        assertNull("A month needs two books to be the busiest", current.busiestMonth)
        assertEquals("Page totals count the book once", 300, current.pages)
        val earlier = years.last()
        assertEquals("2023-07-04", earlier.books.single().finishedDate)
        assertEquals(1, earlier.reads)
        assertEquals(3, earlier.books.single().readCount)
    }

    @Test fun `on this day finds an earlier finish of a reread book`() {
        val reread = book(1, "2026-05-01").copy(finishedDates = listOf("2026-05-01", "2022-10-04"))
        val match = finishedOnThisDay(listOf(reread), java.time.LocalDate.of(2026, 10, 4)).single()
        assertEquals("2022-10-04", match.finishedDate)
    }

    @Test fun `on this day finds earlier years, most recent first`() {
        val books = listOf(book(1, "2021-10-04"), book(2, "2025-10-04T22:00:00Z"), book(3, "2026-10-04"), book(4, "2025-10-05"), book(5, null))
        assertEquals(listOf(2L, 1L), finishedOnThisDay(books, java.time.LocalDate.of(2026, 10, 4)).map { it.id })
    }

    @Test fun `genres skip foreign tags and capitalize lowercase ones`() {
        val review = YearInReview.all(listOf(
            book(1, "2026-01-01", genres = listOf("Féminisme", "litrpg", "Fantasy")),
            book(2, "2026-01-02", genres = listOf("Fantasy", "LGBTQ")),
        )).single()
        assertEquals(listOf("Fantasy", "LGBTQ", "Litrpg"), review.genres.map { it.name })
        assertEquals("Litrpg", book(3, null, genres = listOf("Ciencia ficción", "litrpg")).primaryGenre)
    }

    @Test fun `Humour reads Humor and a book counts each genre once, ignoring case`() {
        assertEquals("Dark Humor", displayGenre("dark humour"))
        val book = book(1, "2026-01-01", genres = listOf("Humour", "Humor", "fantasy", "Fantasy", "Science fiction"))
        assertEquals(listOf("Humor", "Fantasy", "Science fiction"), book.displayGenres())
        val review = YearInReview.all(listOf(book, book(2, "2026-01-02", genres = listOf("Humor")))).single()
        assertEquals(YearInReview.Tally("Humor", 2), review.genres.first())
        assertTrue(ShelfFilter.Genre("Humor").matches(book(3, null, genres = listOf("Humour"))))
    }

    @Test fun `a rating of zero counts as no rating everywhere`() {
        val review = YearInReview.all(listOf(book(1, "2026-03-01", rating = 0.0), book(2, "2026-03-02", rating = 4.0))).single()
        assertEquals(4.0, review.averageRating!!, 0.0)
        assertEquals(1, review.ratedBooks)
        assertEquals(2L, review.favorite?.id)
        assertNull(book(1, null, rating = 0.0).copy(communityRating = 4.0).ratingGap)
    }

    @Test fun `an impossible date counts in no view`() {
        val impossible = book(1, "2025-02-31")
        assertTrue(YearInReview.all(listOf(impossible)).isEmpty())
        assertTrue(finishedOnThisDay(listOf(impossible), java.time.LocalDate.of(2026, 2, 28)).isEmpty())
        assertEquals("2025-02-31", DateStyle.MONTH_NAME.format("2025-02-31"))
    }
}
