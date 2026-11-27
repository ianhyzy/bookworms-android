package gay.ian.bookworms.data.network

import gay.ian.bookworms.domain.Source
import gay.ian.bookworms.domain.SourceFailure
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class CwaClientTest {
    private lateinit var server: MockWebServer
    private lateinit var client: CwaClient
    @Before fun setup() {
        val (https, transport) = httpsMockServer()
        server = https
        client = CwaClient(transport)
    }
    @After fun cleanup() { server.shutdown() }
    private fun url(path: String = "/") = server.httpsUrl(path)
    private fun feed(entries: String, extra: String = "") = """<?xml version="1.0" encoding="UTF-8"?><feed xmlns="http://www.w3.org/2005/Atom">$extra$entries</feed>"""
    private fun entry(id: Int, extra: String = "") = """<entry><id>urn:book:$id</id><title>Book $id</title><author><name>Reader Writer</name></author><link rel="http://opds-spec.org/acquisition" href="/download/$id"/>$extra</entry>"""
    private fun enqueue(xml: String) { server.enqueue(MockResponse().setHeader("Content-Type", "application/atom+xml").setBody(xml)) }
    private suspend fun expectFailure(kind: SourceFailure.Kind, action: suspend () -> Unit) {
        try { action(); fail("Expected $kind") } catch (error: SourceFailure) { assertEquals(kind, error.kind) }
    }
    @Test fun `OPDS paginates with Basic authentication and ownership only`() = runBlocking {
        enqueue(feed(entry(1, """<link rel="http://opds-spec.org/image" href="/cover/1"/><published>2020-01-01</published><category term="Fantasy"/>"""), """<link rel="next" href="/opds/new?page=2"/>"""))
        enqueue(feed(entry(2)))
        val books = client.library(url("/"), "fixture", "fixture-password")
        assertEquals(2, books.size)
        books.forEach { book ->
            assertTrue(book.isOwned)
            assertFalse(book.isRead)
            assertNull(book.personalRating)
            assertNull(book.finishedDate)
            assertEquals(Source.CWA, book.coverSource)
            assertTrue(book.id >= 1_000_000_000_000_000L)
        }
        val request = server.takeRequest()
        assertEquals("/opds/new", request.path)
        assertEquals("Basic Zml4dHVyZTpmaXh0dXJlLXBhc3N3b3Jk", request.getHeader("Authorization"))
        assertEquals("/opds/new?page=2", server.takeRequest().path)
    }
    @Test fun `an entry without files is skipped and a repeated ID keeps its first entry`() = runBlocking {
        val noFiles = """<entry><id>urn:book:3</id><title>Book 3</title><author><name>Reader Writer</name></author></entry>"""
        val repeated = """<entry><id>urn:book:1</id><title>Book 1 again</title><link rel="http://opds-spec.org/acquisition" href="/download/1b"/></entry>"""
        enqueue(feed(entry(1) + noFiles + repeated, """<link rel="next" href="/opds/new?page=2"/>"""))
        enqueue(feed(entry(2) + repeated))
        val books = client.library(url("/"), "fixture", "secret")
        assertEquals(listOf("Book 1", "Book 2"), books.sortedBy { it.title }.map { it.title })
        // An entry without an ID or title still fails the catalog.
        enqueue(feed("""<entry><title>No ID</title><link rel="http://opds-spec.org/acquisition" href="/download/4"/></entry>"""))
        expectFailure(SourceFailure.Kind.INVALID_DATA) { client.library(url("/"), "fixture", "secret") }
    }
    @Test fun `same-origin redirect keeps authentication`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/opds/books"))
        enqueue(feed(entry(1)))
        assertEquals(1, client.library(url("/"), "fixture", "secret").size)
        val first = server.takeRequest()
        val second = server.takeRequest()
        assertEquals(first.getHeader("Authorization"), second.getHeader("Authorization"))
        assertEquals("/opds/books", second.path)
    }
    @Test fun `cross-origin redirect cannot leak credentials`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "https://outside.invalid/opds"))
        expectFailure(SourceFailure.Kind.INVALID_DATA) { client.library(url("/"), "fixture", "secret") }
        assertEquals(1, server.requestCount)
    }
    @Test fun `cross-origin next and covers are rejected before another request`() = runBlocking {
        enqueue(feed(entry(1), """<link rel="next" href="https://outside.invalid/opds"/>"""))
        expectFailure(SourceFailure.Kind.INVALID_DATA) { client.library(url("/"), "fixture", "secret") }
        enqueue(feed(entry(1, """<link rel="http://opds-spec.org/image" href="https://outside.invalid/cover"/>""")))
        expectFailure(SourceFailure.Kind.INVALID_DATA) { client.library(url("/"), "fixture", "secret") }
        assertEquals(2, server.requestCount)
    }
    @Test fun `pagination loop fails complete refresh`() = runBlocking {
        enqueue(feed(entry(1), """<link rel="next" href="/opds/new"/>"""))
        expectFailure(SourceFailure.Kind.INVALID_DATA) { client.library(url("/"), "fixture", "secret") }
        assertEquals(1, server.requestCount)
    }
    @Test fun `malformed entry fails instead of silently dropping books`() = runBlocking {
        enqueue(feed(entry(1) + "<entry><id>missing-title</id></entry>"))
        expectFailure(SourceFailure.Kind.INVALID_DATA) { client.library(url("/"), "fixture", "secret") }
    }
    @Test fun `XML DTD and external entities are rejected`() = runBlocking {
        enqueue("""<?xml version="1.0"?><!DOCTYPE feed [<!ENTITY leak SYSTEM "file:///private/secret">]><feed xmlns="http://www.w3.org/2005/Atom"><title>&leak;</title></feed>""")
        expectFailure(SourceFailure.Kind.INVALID_DATA) { client.library(url("/"), "fixture", "secret") }
    }
    @Test fun `HTML login page cannot replace saved library`() = runBlocking {
        enqueue("<html><body>Sign in</body></html>")
        expectFailure(SourceFailure.Kind.INVALID_DATA) { client.library(url("/"), "fixture", "secret") }
    }
    @Test fun `HTTP and unsafe addresses never receive login`() = runBlocking {
        for (url in listOf("http://localhost/opds", "https://name:secret@example.test", "https://example.test?key=secret", "https://example.test/#fragment"))
            expectFailure(SourceFailure.Kind.INVALID_INPUT) { client.library(url, "fixture", "secret") }
        assertEquals(0, server.requestCount)
    }
    @Test fun `base path protects sibling applications on same server`() = runBlocking {
        enqueue(feed(entry(1), """<link rel="next" href="/different/opds"/>"""))
        expectFailure(SourceFailure.Kind.INVALID_DATA) { client.library(url("/books/"), "fixture", "secret") }
        assertEquals("/books/opds/new", server.takeRequest().path)
        assertEquals(1, server.requestCount)
    }
    @Test fun `XHTML description retains nested readable text`() {
        val base = "https://example.test".toHttpUrl()
        val result = OpdsFeed.parse(feed(entry(1, """<summary type="xhtml"><div xmlns="http://www.w3.org/1999/xhtml">A <b>bold</b> story.</div></summary>""")), base, base)
        assertEquals("A bold story.", result.books.single().description)
    }
    @Test fun `CWA Retry-After prevents immediate repeated requests`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "120"))
        repeat(2) {
            expectFailure(SourceFailure.Kind.RATE_LIMIT) { client.library(url("/"), "fixture", "secret") }
        }
        assertEquals(1, server.requestCount)
    }
    @Test fun `stable CWA IDs normalize equivalent URLs and stay above Hardcover's ID range`() {
        assertEquals(CwaClient.bookId("https://EXAMPLE.test:443/books/", "one"), CwaClient.bookId("https://example.test/books", "one"))
        assertNotEquals(CwaClient.bookId("https://example.test", "one"), CwaClient.bookId("https://example.test", "two"))
        // 48 bits of digest above 10^18 stays below Long.MAX_VALUE, so no ID overflows to a negative number.
        assertTrue(CwaClient.bookId("https://example.test", "one") >= 1_000_000_000_000_000L)
    }
    @Test fun `a redirect loop that never ends stops without leaving the server`() = runBlocking {
        repeat(6) { server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/opds/hop$it")) }
        expectFailure(SourceFailure.Kind.INVALID_DATA) { client.library(url("/"), "fixture", "secret") }
        assertEquals(6, server.requestCount)
    }
    @Test fun `a last redirect off the server reports the protected login`() = runBlocking {
        repeat(5) { server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/opds/hop$it")) }
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "https://outside.invalid/opds"))
        try { client.library(url("/"), "fixture", "secret"); fail("Expected an unsafe redirect") }
        catch (error: SourceFailure) { assertTrue(error.message!!.contains("protect your login")) }
        assertEquals(6, server.requestCount)
    }
}
