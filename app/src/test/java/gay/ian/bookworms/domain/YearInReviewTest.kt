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
        val shelf = review.shelf.map { it.book }
        assertEquals(BOOK_LIMIT, shelf.size)
        assertTrue(shelf.none { it.personalRating == 1.0 })
        assertEquals(shelf.sortedBy { it.finishedDate }, shelf.sortedWith(compareBy<Book> { it.finishedDate }.thenBy { it.id }))
    }

    @Test fun `the shelf stacks two or more books of a named series at the first one's place`() {
        fun carl(id: Long, finished: String, position: Double?) = book(id, finished).copy(seriesId = 7, seriesName = "Dungeon Crawler Carl", seriesPosition = position)
        val review = YearInReview.all(listOf(
            carl(1, "2026-01-05", 2.0), book(2, "2026-02-01"), carl(3, "2026-03-01", 1.0), carl(4, "2026-04-01", null),
            // A series without a name, as in a snapshot saved before names, stays single.
            book(5, "2026-05-01").copy(seriesId = 8), book(6, "2026-06-01").copy(seriesId = 8),
        )).single()
        assertEquals(listOf(listOf(3L, 1L, 4L), listOf(2L), listOf(5L), listOf(6L)), review.shelf.map { place -> place.books.map { it.id } })
        assertEquals("Dungeon Crawler Carl", review.shelf.first().seriesName)
        assertNull(review.shelf[1].seriesName)
        assertEquals("Statistics still count every book", 6, review.books.size)
    }

    @Test fun `a lone book of a series stays single`() {
        val review = YearInReview.all(listOf(book(1, "2026-01-01").copy(seriesId = 7, seriesName = "Solo"))).single()
        assertNull(review.shelf.single().seriesName)
    }

    @Test fun `large years rank a stack by its best book`() {
        val stacked = (1..3).map { book(it.toLong(), "2026-01-01", rating = if (it == 1) 5.0 else 1.0).copy(seriesId = 9, seriesName = "Cycle", seriesPosition = it.toDouble()) }
        val others = (4..(BOOK_LIMIT + 6)).map { book(it.toLong(), "2026-02-01", rating = if (it <= 7) 1.0 else 4.0) }
        val shelf = YearInReview.all(stacked + others).single().shelf
        assertEquals(BOOK_LIMIT, shelf.size)
        assertEquals("Cycle", shelf.first().seriesName)
        assertTrue(shelf.drop(1).none { it.book.personalRating == 1.0 })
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
}
