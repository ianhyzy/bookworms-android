package gay.ian.bookworms.ui

import gay.ian.bookworms.domain.Book
import gay.ian.bookworms.domain.Source
import org.junit.Assert.*
import org.junit.Test

class QrCodeTest {
    @Test fun `profile codes accept only Hardcover usernames`() {
        assertEquals("https://hardcover.app/@sam.reads_2", hardcoverProfileUrl("sam.reads_2"))
        for (unsafe in listOf(null, "", "sam reads", "sam/../admin", "sam?x=1", "a".repeat(41))) assertNull(unsafe, hardcoverProfileUrl(unsafe))
    }

    @Test fun `only real Hardcover books get a book code`() {
        val book = Book(427_578, "Fixture")
        assertEquals("https://hardcover.app/id/books/427578", hardcoverBookUrl(book))
        assertTrue(hasHardcoverPage(book, sample = false))
        assertFalse("Sample IDs are fictional", hasHardcoverPage(book, sample = true))
        assertFalse("CWA IDs aren't Hardcover's", hasHardcoverPage(book.copy(sources = setOf(Source.CWA)), sample = false))
    }
}
