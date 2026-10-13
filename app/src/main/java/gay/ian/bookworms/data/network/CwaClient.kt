package gay.ian.bookworms.data.network

import gay.ian.bookworms.domain.Book
import gay.ian.bookworms.domain.CwaGateway
import gay.ian.bookworms.domain.RequestRecord
import gay.ian.bookworms.domain.Source
import gay.ian.bookworms.domain.SourceFailure
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler
import java.io.IOException
import java.io.StringReader
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.ConcurrentHashMap
import javax.xml.parsers.SAXParserFactory
import kotlin.coroutines.coroutineContext

/** Fetches complete OPDS snapshots with Basic credentials confined to the configured HTTPS origin. */
class CwaClient(
    client: OkHttpClient = OkHttpClient(),
    private val onRequest: (RequestRecord) -> Unit = {},
) : CwaGateway {
    private val http = client.newBuilder().followRedirects(false).followSslRedirects(false)
        .callTimeout(30, TimeUnit.SECONDS).build()
    private val retryAt = ConcurrentHashMap<String, Long>()

    override suspend fun library(server: String, username: String, password: String): List<Book> = withContext(Dispatchers.IO) {
        val canonical = canonicalServer(server)
        val base = canonical.toHttpUrl()
        if (username.isBlank() || ':' in username || username.any { it.isISOControl() } || password.isEmpty())
            throw problem(SourceFailure.Kind.INVALID_INPUT, "Enter a CWA username and password. The username cannot contain a colon.")
        val authorization = Credentials.basic(username, password, Charsets.UTF_8)
        var next: HttpUrl? = (canonical + "/opds/new").toHttpUrl()
        val visited = hashSetOf<String>()
        val books = linkedMapOf<Long, Book>()
        while (next != null) {
            coroutineContext.ensureActive()
            val page = next
            if (!visited.add(page.toString()) || visited.size > 500) throw incomplete()
            val response = request(page, base, authorization)
            val parsed = OpdsFeed.parse(response.body, response.url, base)
            parsed.books.forEach { book -> books.putIfAbsent(book.id, book) }
            if (books.size > 50_000) throw incomplete()
            next = parsed.next
            if (next != null) delay(200)
        }
        books.values.sortedBy { it.id }
    }

    private data class Page(val body: String, val url: HttpUrl)
    private suspend fun request(page: HttpUrl, base: HttpUrl, authorization: String): Page {
        var url = page
        val redirected = hashSetOf<String>()
        repeat(6) {
            if (!safeWithinBase(base, url) || !redirected.add(url.toString())) throw unsafe()
            coroutineContext.ensureActive()
            if (System.currentTimeMillis() < (retryAt[base.toString()] ?: 0L))
                throw problem(SourceFailure.Kind.RATE_LIMIT, "CWA is limiting requests. Retry later.")
            val request = Request.Builder().url(url).header("Authorization", authorization)
                .header("Accept", "application/atom+xml, application/xml")
                .header("User-Agent", "Bookworms/1.0 (read-only OPDS client)").build()
            val started = System.currentTimeMillis()
            try {
                http.newCall(request).awaitResponse().use { response ->
                    onRequest(RequestRecord("CWA", response.code.toString(), System.currentTimeMillis() - started, started))
                    when (response.code) {
                        401 -> throw problem(SourceFailure.Kind.AUTHENTICATION, "CWA rejected the login. Use a local CWA account with OPDS access.")
                        403 -> throw problem(SourceFailure.Kind.PERMISSION, "CWA denied catalog access. Check OPDS permissions.")
                        404 -> throw problem(SourceFailure.Kind.INVALID_INPUT, "The OPDS catalog was not found. Check the CWA address and OPDS settings.")
                        429 -> {
                            retryAt[base.toString()] = System.currentTimeMillis() + retryDelayMillis(response.header("Retry-After"), System.currentTimeMillis())
                            throw problem(SourceFailure.Kind.RATE_LIMIT, "CWA is limiting requests. Retry later.")
                        }
                        301, 302, 303, 307, 308 -> {
                            url = response.header("Location")?.let(url::resolve) ?: throw unsafe()
                            if (!safeWithinBase(base, url)) throw unsafe()
                        }
                        200 -> return Page(response.boundedBody(20_000_000), url)
                        else -> throw problem(SourceFailure.Kind.NETWORK, "CWA could not complete the request (HTTP ${response.code}).")
                    }
                }
            } catch (_: IOException) {
                coroutineContext.ensureActive()
                onRequest(RequestRecord("CWA", "NETWORK", System.currentTimeMillis() - started, started))
                throw problem(SourceFailure.Kind.NETWORK, "CWA could not be reached. Check your connection.")
            }
        }
        throw unsafe()
    }

    companion object {
        fun canonicalServer(server: String): String {
            val url = server.trim().toHttpUrlOrNull() ?: throw invalidServer()
            if (!url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty() || url.query != null || url.fragment != null)
                throw invalidServer()
            return url.toString().trimEnd('/')
        }
        fun sameOrigin(a: HttpUrl, b: HttpUrl): Boolean = a.isHttps && b.isHttps && a.host == b.host && a.port == b.port && b.username.isEmpty() && b.password.isEmpty()
        fun safeWithinBase(base: HttpUrl, target: HttpUrl): Boolean {
            val path = base.encodedPath.trimEnd('/')
            return sameOrigin(base, target) && (path.isEmpty() || target.encodedPath == path || target.encodedPath.startsWith("$path/"))
        }
        fun bookId(server: String, identifier: String): Long {
            val digest = MessageDigest.getInstance("SHA-256").digest("cwa:${canonicalServer(server)}:$identifier".toByteArray(Charsets.UTF_8))
            return digest.take(6).fold(0L) { value, byte -> (value shl 8) or (byte.toLong() and 255L) } + 1_000_000_000_000_000L
        }
        private fun invalidServer() = problem(SourceFailure.Kind.INVALID_INPUT, "Enter an HTTPS server address without credentials, a query, or a fragment.")
    }
}

internal data class OpdsFeed(val books: List<Book>, val next: HttpUrl?) {
    companion object {
        fun parse(xml: String, page: HttpUrl, base: HttpUrl): OpdsFeed {
            // Feed data never needs a DTD. Reject it before parsing, even on XML implementations
            // that do not expose all optional external-entity feature switches.
            if (Regex("<!\\s*(DOCTYPE|ENTITY)", RegexOption.IGNORE_CASE).containsMatchIn(xml)) throw invalidFeed()
            val handler = FeedHandler(page, base)
            try {
                val factory = SAXParserFactory.newInstance().apply { isNamespaceAware = true; isValidating = false }
                val reader = factory.newSAXParser().xmlReader
                listOf("http://xml.org/sax/features/external-general-entities", "http://xml.org/sax/features/external-parameter-entities", "http://apache.org/xml/features/nonvalidating/load-external-dtd").forEach {
                    try { reader.setFeature(it, false) } catch (_: SAXException) { /* DTD rejection and resolver remain authoritative. */ }
                }
                reader.contentHandler = handler
                reader.errorHandler = handler
                reader.setEntityResolver { _, _ -> throw SAXException("External entities are forbidden") }
                reader.parse(InputSource(StringReader(xml)))
                if (!handler.isFeed) throw invalidFeed()
                return OpdsFeed(handler.books, handler.next)
            } catch (error: SourceFailure) { throw error }
            catch (_: Exception) { throw invalidFeed() }
        }
    }
}

private class FeedHandler(private val page: HttpUrl, private val base: HttpUrl) : DefaultHandler() {
    val books = mutableListOf<Book>()
    var next: HttpUrl? = null
    var isFeed = false
    private val stack = mutableListOf<String>()
    private val text = mutableListOf<StringBuilder>()
    private var entry: Entry? = null
    private data class Entry(var id: String = "", var title: String = "", val authors: MutableList<String> = mutableListOf(), var summary: String = "", var year: Int? = null, var cover: String? = null, val tags: MutableList<String> = mutableListOf(), var acquisition: Boolean = false)

    override fun startElement(uri: String, localName: String, qName: String, attributes: Attributes) {
        stack.add(localName)
        text.add(StringBuilder())
        if (stack.size > 64) throw invalidFeed()
        if (stack.size == 1) isFeed = localName == "feed" && uri == "http://www.w3.org/2005/Atom"
        if (localName == "entry" && stack.size == 2) {
            if (entry != null) throw invalidFeed()
            entry = Entry()
        }
        if (localName == "category" && entry != null && stack.size == 3 && attributes.getValue("scheme")?.startsWith("custom_column:") != true) {
            (attributes.getValue("label") ?: attributes.getValue("term"))?.let { entry?.tags?.add(it) }
        }
        if (localName == "link" && uri == "http://www.w3.org/2005/Atom") {
            val rel = attributes.getValue("rel").orEmpty()
            if (entry != null && stack.size == 3 && rel.startsWith("http://opds-spec.org/acquisition")) entry?.acquisition = true
            val href = attributes.getValue("href") ?: return
            val link = page.resolve(href) ?: throw invalidFeed()
            if (entry != null && stack.size == 3 && rel in setOf("http://opds-spec.org/image", "http://opds-spec.org/image/thumbnail")) {
                if (!CwaClient.safeWithinBase(base, link)) throw unsafe()
                if (rel == "http://opds-spec.org/image" || entry?.cover == null) entry?.cover = link.toString()
            } else if (entry == null && stack.size == 2 && rel == "next") {
                if (!CwaClient.safeWithinBase(base, link) || next != null) throw unsafe()
                next = link
            }
        }
    }

    override fun characters(ch: CharArray, start: Int, length: Int) { text.lastOrNull()?.append(ch, start, length) }
    override fun endElement(uri: String, localName: String, qName: String) {
        val content = text.removeAt(text.lastIndex).toString()
        val value = content.trim()
        val parent = stack.getOrNull(stack.lastIndex - 1)
        if (entry != null) {
            when {
                localName == "id" && parent == "entry" -> entry?.id = value
                localName == "title" && parent == "entry" -> entry?.title = value
                localName == "name" && parent == "author" -> entry?.authors?.add(value)
                (localName == "summary" || localName == "content") && parent == "entry" -> entry?.summary = value
                localName == "published" && parent == "entry" -> entry?.year = value.take(4).toIntOrNull()?.takeIf { it in 1000..3000 }
            }
        }
        if (localName == "entry" && stack.size == 2) {
            val item = entry ?: throw invalidFeed()
            if (item.id.isBlank() || item.title.isBlank() || !item.acquisition) throw invalidFeed()
            books.add(Book(
                id = CwaClient.bookId(base.toString(), item.id), title = item.title,
                author = item.authors.map { it.collapseWhitespace() }.filter { it.isNotEmpty() }.distinct().joinToString(", ").ifBlank { "Unknown author" },
                description = cleanReview(item.summary), coverUrl = item.cover, publicationYear = item.year,
                format = "Ebook", genres = item.tags.distinct(), sources = setOf(Source.CWA), coverSource = Source.CWA, isOwned = true,
            ))
            if (books.size > 50_000) throw incomplete()
            entry = null
        }
        stack.removeAt(stack.lastIndex)
        text.lastOrNull()?.append(content)
    }
}

private fun problem(kind: SourceFailure.Kind, message: String) = SourceFailure(kind, message)
private fun unsafe() = problem(SourceFailure.Kind.INVALID_DATA, "The catalog linked outside its HTTPS server or base path. The request was stopped to protect your login.")
private fun incomplete() = problem(SourceFailure.Kind.INVALID_DATA, "The catalog could not be loaded completely. Saved books are unchanged.")
private fun invalidFeed() = problem(SourceFailure.Kind.INVALID_DATA, "The server did not return a valid OPDS book catalog. Check the address and OPDS access.")
