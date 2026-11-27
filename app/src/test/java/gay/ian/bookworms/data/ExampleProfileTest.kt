package gay.ian.bookworms.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Reading a fictional example profile in the Apple TV exporter's shapes. */
class ExampleProfileTest {
    private val book = """{"id": 11, "title": "The Moth Cartographer", "author": "Wren Halloway", "description": "An invented book.",
        "coverURL": "https://images.test/moth-small.jpg", "detailCoverURL": "https://images.test/moth.jpg", "pages": 312,
        "finished": "2025-03-04", "finishedDates": ["2025-03-04", "2024-02-01"], "rating": 4.5, "format": "Listened",
        "editionFormat": "Paperback", "genres": ["Fantasy"], "publicationYear": 2021, "isRead": true, "statusID": 3,
        "audioSeconds": 36000, "seriesID": 5, "seriesName": "The Lantern Maps",
        "seriesMemberships": [{"seriesID": 5, "name": "The Lantern Maps", "position": 1, "featured": true, "compilation": false, "size": 3}]}"""
    private fun library(account: String = "example", version: Int = 1, books: String = "[$book]") = """{"version": $version, "sources": [
        {"source": "hardcover", "accountID": "$account", "syncedAt": 815000000.5, "books": $books,
         "series": [{"id": 5, "name": "The Lantern Maps", "books": [{"id": 11, "title": "The Moth Cartographer", "position": 1, "releaseYear": 2021,
            "coverURL": "https://images.test/moth.jpg"}, {"id": 12, "title": "The Salt Atlas", "position": 2}]}]}]}"""
    private fun choice(url: String, bookId: Long = 11, account: String = "example", editionId: Long? = null) =
        """{"version": 1, "accountID": "$account", "bookID": $bookId, "coverURL": "$url", "chosenAt": 815000000.5${editionId?.let { ", \"editionID\": $it" }.orEmpty()}}"""

    @Test fun `reads the archive's books and series onto Android's models`() {
        val profile = ExampleProfile.decode(library(), null)!!
        val read = profile.books.single()
        assertEquals("The Moth Cartographer", read.title)
        assertEquals("https://images.test/moth.jpg", read.coverUrl)
        assertEquals("https://images.test/moth-small.jpg", read.alternateCoverUrl)
        assertEquals(listOf("2025-03-04", "2024-02-01"), read.finishes)
        assertEquals(4.5, read.validRating)
        assertEquals("Audiobook", read.formatLabel)
        assertEquals("10 hr", read.lengthLabel)
        assertTrue(read.isFinished)
        assertEquals(listOf(5L), read.seriesIds)
        assertEquals(listOf(11L, 12L), profile.series.single().books.map { it.id })
    }

    @Test fun `a repeated book ID keeps its first copy`() {
        val copy = book.replace("The Moth Cartographer", "A Later Copy")
        assertEquals("The Moth Cartographer", ExampleProfile.decode(library(books = "[$book, $copy]"), null)!!.books.single().title)
    }

    @Test fun `a valid chosen cover comes first, as on the Apple TV`() {
        val choices = """{"cover-choice-v1-a": ${choice("https://covers.test/chosen.jpg", editionId = 3)}}"""
        val read = ExampleProfile.decode(library(), choices)!!.books.single()
        assertEquals("https://covers.test/chosen.jpg", read.coverUrl)
        assertEquals("https://images.test/moth.jpg", read.alternateCoverUrl)
    }

    @Test fun `invalid chosen covers are left out`() {
        val invalid = listOf(choice("http://covers.test/a.jpg"), choice("https://covers.test:8443/a.jpg"), choice("https://192.168.1.4/a.jpg"),
            choice("https://nas.local/a.jpg"), choice("https://covers.test/a.jpg#x"), choice("https://user@covers.test/a.jpg"),
            choice("https://covers.test/a.jpg", bookId = 99), choice("https://covers.test/a.jpg", account = "7"),
            choice("https://covers.test/a.jpg", editionId = 0))
        val choices = invalid.withIndex().joinToString(prefix = "{", postfix = "}") { (index, value) -> "\"c$index\": $value" }
        assertEquals("https://images.test/moth.jpg", ExampleProfile.decode(library(), choices)!!.books.single().coverUrl)
        // Unreadable choices read as none.
        assertEquals("https://images.test/moth.jpg", ExampleProfile.decode(library(), "not json")!!.books.single().coverUrl)
    }

    @Test fun `a library for another account or version, or one that can't be decoded, is no profile`() {
        assertNull(ExampleProfile.decode(library(account = "7"), null))
        assertNull(ExampleProfile.decode(library(version = 2), null))
        assertNull(ExampleProfile.decode("{}", null))
        assertNull(ExampleProfile.decode(library(books = """[{"id": "eleven"}]"""), null))
    }

    @Test fun `cover addresses follow the Apple TV's policy`() {
        assertTrue(ExampleProfile.allowsCover("https://assets.hardcover.app/edition/1/cover.jpg"))
        listOf("https://localhost/a.jpg", "https://host./a.jpg", "https://printer.internal/a.jpg", "https://[::1]/a.jpg", "https://nodots/a.jpg", "not a url")
            .forEach { assertFalse(it, ExampleProfile.allowsCover(it)) }
    }
}
