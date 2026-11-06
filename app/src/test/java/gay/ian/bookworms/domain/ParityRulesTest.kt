package gay.ian.bookworms.domain

import gay.ian.bookworms.ui.stepCount
import org.junit.Assert.*
import org.junit.Test

class ParityRulesTest {
    private fun read(id: Long, finished: String?, rating: Double? = null, pages: Int? = null, author: String = "Author $id", format: String? = null, genres: List<String> = emptyList()) =
        Book(id, "Book $id", author, finishedDate = finished, personalRating = rating, pageCount = pages, format = format, genres = genres, isRead = true)

    @Test fun `year in review groups by latest finish and summarizes the year`() {
        val books = listOf(
            read(1, "2026-03-04", 4.0, 300, "Ana", "Both", listOf("fantasy", "Féminisme", "Romance", "Horror")),
            read(2, "2026-03-20", 5.0, null, "Ana", "Listened", listOf("Fantasy")),
            read(3, "2026-07-01", null, 200, "Bo", "Ebook"),
            read(4, "2025-12-31", 3.0),
            read(5, null), read(6, "not-a-date"),
        )
        val years = LibraryRules.yearsInReview(books)
        assertEquals(listOf(2026, 2025), years.map { it.year })
        val year = years.first()
        assertEquals(listOf(1L, 2L, 3L), year.books.map { it.id })
        assertEquals(500, year.pages)
        assertEquals(2, year.booksWithPages)
        assertEquals(4.5, year.averageRating!!, 0.0)
        assertEquals(2, year.ratedBooks)
        assertEquals(2, year.monthlyCounts[2])
        assertEquals(3, year.busiestMonth)
        assertEquals("Ana" to 2, year.topAuthor)
        assertEquals(listOf("Audiobook" to 2, "Ebook" to 1, "Physical" to 1), year.formats)
        assertEquals("Fantasy" to 2, year.genres.first())
        assertFalse("Non-English tags are left out", year.genres.any { it.first == "Féminisme" })
    }

    @Test fun `year shelf keeps the highest rated books in reading order above the limit`() {
        val books = (1..BOOK_LIMIT + 5).map { read(it.toLong(), "2026-01-%02d".format(it % 28 + 1), rating = if (it <= 5) null else 4.0) }
        val shelf = LibraryRules.yearsInReview(books).single().shelf
        assertEquals(BOOK_LIMIT, shelf.size)
        assertTrue("Unrated books are dropped first", shelf.none { it.personalRating == null })
        assertEquals(shelf.sortedWith(compareBy<Book> { it.finishedDate }.thenBy { it.id }), shelf)
    }

    @Test fun `saved preferences gain new views once and keep at least one view`() {
        val old = Preferences(enabledViews = setOf(Destination.SHELF, Destination.FOLLOWING))
        val migrated = old.migrated().validated()
        assertTrue(Destination.YEAR_IN_REVIEW in migrated.enabledViews)
        val hidden = migrated.copy(enabledViews = migrated.enabledViews - Destination.YEAR_IN_REVIEW).migrated().validated()
        assertFalse("Turning a view off persists", Destination.YEAR_IN_REVIEW in hidden.enabledViews)
        assertEquals(listOf(Destination.SHELF), Preferences(enabledViews = emptySet()).validated().orderedViews)
        assertEquals(listOf(Destination.FOLLOWING), Preferences(enabledViews = setOf(Destination.FOLLOWING)).validated().orderedViews)
        assertEquals("Validation is idempotent for backups", migrated, migrated.validated())
    }

    @Test fun `ambient views are independent of navigation and include Year in Review`() {
        val prefs = Preferences(enabledViews = setOf(Destination.FOLLOWING), ambientViews = setOf(Destination.SHELF, Destination.YEAR_IN_REVIEW)).validated()
        assertEquals(listOf(Destination.SHELF, Destination.YEAR_IN_REVIEW), prefs.ambientOrderedViews)
        assertEquals(setOf(Destination.SHELF, Destination.YEAR_IN_REVIEW, Destination.FOLLOWING), prefs.activeViews)
        assertTrue(Destination.YEAR_IN_REVIEW in Preferences().ambientOrderedViews)
        assertFalse(Destination.SETTINGS in Preferences().ambientOrderedViews)
    }
    @Test fun `Friends' Picks joins saved navigation once`() {
        val saved = Preferences(enabledViews = setOf(Destination.SHELF), offeredViews = Destination.entries.toSet() - Destination.SETTINGS - Destination.FRIENDS_PICKS).migrated()
        assertEquals(setOf(Destination.SHELF, Destination.FRIENDS_PICKS), saved.enabledViews)
        assertEquals(setOf(Destination.SHELF), saved.copy(enabledViews = setOf(Destination.SHELF)).migrated().enabledViews)
    }
    @Test fun `token renewal is due a day before expiry or halfway through a short lifetime`() {
        val week = OAuthTokens("hc_a", expiresIn = 7 * 86_400L, refreshToken = "hc_r", createdAt = 0)
        assertEquals(6 * 86_400_000L, gay.ian.bookworms.data.DefaultLibraryRepository.renewalDue(week))
        assertEquals(3_600_000L, gay.ian.bookworms.data.DefaultLibraryRepository.renewalDue(week.copy(expiresIn = 7_200)))
        assertNull(gay.ian.bookworms.data.DefaultLibraryRepository.renewalDue(week.copy(refreshToken = null)))
        assertNull(gay.ian.bookworms.data.DefaultLibraryRepository.renewalDue(week.copy(expiresIn = null)))
    }

    @Test fun `spoiler policy reveals only read books when enabled`() {
        val spoiler = Review("Twist", spoiler = true)
        assertTrue(spoiler.forReader(Preferences(), isRead = true).spoiler)
        assertTrue(spoiler.forReader(Preferences(showSpoilersForRead = true), isRead = false).spoiler)
        assertFalse(spoiler.forReader(Preferences(showSpoilersForRead = true), isRead = true).spoiler)
    }

    @Test fun `formats and genres display like tvOS`() {
        assertEquals(listOf("Physical", "Audiobook"), read(1, null, format = "Both").formatParts)
        assertEquals("Physical", read(1, null, format = "Read").formatLabel)
        assertEquals(listOf("Litrpg", "LGBTQ", "Horror"), read(1, null, genres = listOf("litrpg", "Fantasía", "LGBTQ", "Horror", "Drama")).englishGenres(3))
    }

    @Test fun `book counts step by five between 5 and the limit`() {
        assertEquals(BOOK_LIMIT, stepCount(BOOK_LIMIT, 1))
        assertEquals(35, stepCount(40, -1))
        assertEquals(10, stepCount(7, 1))
        assertEquals(5, stepCount(7, -1))
        assertEquals(5, stepCount(5, -1))
        assertEquals(5, stepCount(3, 1))
    }

    @Test fun `ambient profile code is off until an account enables it`() {
        assertNull(Preferences().profileQrAccount)
    }
}
