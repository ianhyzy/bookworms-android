package gay.ian.bookworms.data.network

import gay.ian.bookworms.domain.Source
import gay.ian.bookworms.domain.SourceFailure
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class CwaClientTest {
    private lateinit var server: MockWebServer
    private lateinit var client: CwaClient
    @Before fun setup() {
        val certificate = HeldCertificate.Builder().addSubjectAlternativeName("localhost").addSubjectAlternativeName("127.0.0.1").build()
        val serverCertificates = HandshakeCertificates.Builder().heldCertificate(certificate).build()
        val clientCertificates = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
        server = MockWebServer().apply { useHttps(serverCertificates.sslSocketFactory(), false); start() }
        client = CwaClient(OkHttpClient.Builder().sslSocketFactory(clientCertificates.sslSocketFactory(), clientCertificates.trustManager).build())
    }
    @After fun cleanup() { server.shutdown() }
    /** The server by loopback IP, which its certificate names; the server's own URL can name the machine instead. */
    private fun url(path: String = "/") = "https://127.0.0.1:${server.port}$path"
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
    @Test fun `stable CWA IDs normalize equivalent URLs and retain Long range`() {
        assertEquals(CwaClient.bookId("https://EXAMPLE.test:443/books/", "one"), CwaClient.bookId("https://example.test/books", "one"))
        assertNotEquals(CwaClient.bookId("https://example.test", "one"), CwaClient.bookId("https://example.test", "two"))
    }
}
