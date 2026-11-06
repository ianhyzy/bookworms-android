package gay.ian.bookworms.ui

import gay.ian.bookworms.domain.Book
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test

class OnThisDayTest {
    private val today = LocalDate.of(2026, 11, 6)

    @Test fun choosesEarlierYearsOnTodaysDateMostRecentFirstUpToFive() {
        val books = (1L..7L).map { Book(it, "Book $it", finishedDate = "${2026 - it.toInt()}-11-06") } +
            Book(20L, "This year", finishedDate = "2026-11-06") +
            Book(21L, "Other day", finishedDate = "2024-11-05") +
            Book(22L, "No date")
        val memories = onThisDay(books, today)
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), memories.map { it.first.id })
        assertEquals(listOf(1, 2, 3, 4, 5), memories.map { it.second })
    }

    @Test fun eachRereadOnTodaysDateIsItsOwnMemory() {
        val book = Book(1L, "Reread", finishedDates = listOf("2025-11-06T20:00:00Z", "2023-11-06", "2024-03-01"))
        val memories = onThisDay(listOf(book), today)
        assertEquals(listOf(1, 3), memories.map { it.second })
        assertEquals("2025-11-06T20:00:00Z", memories.first().first.finishedDate)
    }
}
