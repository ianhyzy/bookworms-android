package gay.ian.bookworms.data.network

import gay.ian.bookworms.domain.RequestRecord
import gay.ian.bookworms.domain.SourceFailure
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class HardcoverClientTest {
    private lateinit var server: MockWebServer
    private lateinit var client: HardcoverClient
    private val records = mutableListOf<RequestRecord>()
    private val token = "hc_pat_fixture_only"
    @Before fun setup() { server = MockWebServer(); server.start(); client = HardcoverClient(onRequest = { records.add(it) }, endpoint = server.url("/graphql").toString(), pacingMillis = 0) }
    @After fun cleanup() { server.shutdown() }
    private fun enqueue(data: String) { server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody("{\"data\":$data}")) }
    private fun owner() = enqueue("""{"me":[{"id":9007199254740991,"username":"reader","name":"Test Reader"}]}""")
    private fun row(id: Int, bookId: Long = id.toLong()) = """{"id":$id,"book":{"id":$bookId,"title":"Book $id"}}"""
    private suspend fun expectFailure(kind: SourceFailure.Kind, action: suspend () -> Unit) {
        try { action(); fail("Expected $kind") } catch (error: SourceFailure) { assertEquals(kind, error.kind) }
    }
    @Test fun `PAT validation strips optional bearer and prevents header injection`() = runBlocking {
        owner()
        assertEquals(9007199254740991L, client.verify(" Bearer $token ").id)
        assertEquals("Bearer $token", server.takeRequest().getHeader("Authorization"))
        expectFailure(SourceFailure.Kind.INVALID_INPUT) { client.verify("  ") }
        expectFailure(SourceFailure.Kind.INVALID_INPUT) { client.verify("hc_pat_x\r\nOther: injected") }
        assertEquals(1, server.requestCount)
    }
    @Test fun `owner profile supplies the signed-in reader's name and photo`() = runBlocking {
        enqueue("""{"me":[{"id":9,"username":"reader","name":"Test Reader","image":{"url":"https://images.test/me.jpg"}}]}""")
        val owner = client.owner(token)!!
        assertEquals(Triple(9L, "Test Reader", "https://images.test/me.jpg"), Triple(owner.id, owner.name, owner.avatarUrl))
        assertTrue(server.takeRequest().body.readUtf8().contains("SocialOwner"))
    }
    @Test fun `account verification only needs core account scope`() = runBlocking {
        enqueue("{\"me\":[{\"id\":123}]}")
        val owner = client.verify(token)
        assertEquals(123L, owner.id)
        val request = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        assertEquals("query ShelfAccount { me { id } }", request["query"]!!.jsonPrimitive.content)
    }
    @Test fun `library paginates completely with Long identifiers and fixed read documents`() = runBlocking {
        owner()
        enqueue("{\"user_books\":[${(1..100).joinToString(",") { row(it) }}]}")
        enqueue("{\"user_books\":[${row(101, 9007199254740991L)}]}")
        val books = client.library(token)
        assertEquals(101, books.size)
        assertTrue(books.any { it.id == 9007199254740991L })
        server.takeRequest()
        val first = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        val second = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        assertEquals(0, first["variables"]!!.jsonObject["offset"]!!.jsonPrimitive.int)
        assertEquals(100, second["variables"]!!.jsonObject["offset"]!!.jsonPrimitive.int)
        assertFalse(first["query"]!!.jsonPrimitive.content.contains("mutation"))
    }
    @Test fun `reading edition overrides generic edition and reread keeps most recent completion`() = runBlocking {
        owner()
        enqueue("""{"user_books":[
          {"id":1,"rating":4.5,"last_read_date":"2025-01-01","book":{"id":42,"title":"A Book","pages":100,"image":{"url":"https://images.test/base.jpg"}},
           "edition":{"pages":200,"reading_format":{"format":"Paperback"}},
           "user_book_reads":[{"finished_at":"2026-08-01","edition":{"pages":300,"reading_format":{"format":"Ebook"},"image":{"url":"https://images.test/read.jpg"}}}]},
          {"id":2,"rating":2,"last_read_date":"2024-01-01","book":{"id":42,"title":"A Book"}}
        ]}""")
        val book = client.library(token).single()
        assertEquals(300, book.pageCount)
        assertEquals("Ebook", book.format)
        assertEquals("2026-08-01", book.finishedDate)
        assertEquals("https://images.test/read.jpg", book.coverUrl)
        assertEquals("https://images.test/base.jpg", book.alternateCoverUrl)
        assertEquals(4.5, book.personalRating)
    }
    @Test fun `covers prefer sharp portrait images and reject photos and square art`() {
        fun image(name: String, width: Int?, height: Int?) = buildJsonObject {
            put("url", "https://images.test/$name.jpg"); width?.let { put("width", it) }; height?.let { put("height", it) }
        }
        val url = { name: String -> "https://images.test/$name.jpg" }
        // The edition wins unless the default image is clearly taller.
        assertEquals(url("edition") to url("book"), HardcoverClient.coverUrls(image("edition", 400, 600), image("book", 440, 660)))
        assertEquals(url("book") to url("edition"), HardcoverClient.coverUrls(image("edition", 400, 600), image("book", 1000, 1500)))
        // Portrait beats a larger landscape image.
        assertEquals(url("edition") to url("book"), HardcoverClient.coverUrls(image("edition", 400, 600), image("book", 3000, 2000)))
        // Small or nearly square images are never chosen; images without dimensions stay eligible.
        assertEquals(url("book") to null, HardcoverClient.coverUrls(image("edition", 200, 300), image("book", null, null)))
        assertEquals(url("book") to null, HardcoverClient.coverUrls(image("edition", 1000, 1010), image("book", 600, 900)))
        assertEquals(null to null, HardcoverClient.coverUrls(image("edition", 100, 150), null))
    }
    @Test fun `malformed second page does not return a partial snapshot`() = runBlocking {
        owner()
        enqueue("{\"user_books\":[${(1..100).joinToString(",") { row(it) }}]}")
        enqueue("""{"user_books":[{"id":101,"book":null}]}""")
        expectFailure(SourceFailure.Kind.INVALID_DATA) { client.library(token) }
    }
    @Test fun `repeated rows across pages reject inconsistent snapshots`() = runBlocking {
        owner()
        enqueue("{\"user_books\":[${(1..100).joinToString(",") { row(it) }}]}")
        enqueue("{\"user_books\":[${row(1)}]}")
        expectFailure(SourceFailure.Kind.INVALID_DATA) { client.library(token) }
    }
    @Test fun `HTTP and GraphQL permission failures remain distinct`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(401))
        expectFailure(SourceFailure.Kind.AUTHENTICATION) { client.verify(token) }
        server.enqueue(MockResponse().setResponseCode(403).setBody(token))
        expectFailure(SourceFailure.Kind.PERMISSION) { client.verify(token) }
        server.enqueue(MockResponse().setBody("""{"errors":[{"message":"insufficient scope"}],"data":{"me":[]}}"""))
        expectFailure(SourceFailure.Kind.PERMISSION) { client.verify(token) }
        assertFalse(records.toString().contains(token))
    }
    @Test fun `retry after blocks subsequent network calls`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "120"))
        expectFailure(SourceFailure.Kind.RATE_LIMIT) { client.verify(token) }
        expectFailure(SourceFailure.Kind.RATE_LIMIT) { client.verify(token) }
        assertEquals(1, server.requestCount)
    }
    @Test fun `feed reads status review and conservatively hides unknown spoilers`() = runBlocking {
        enqueue("""{"followed_users":[{"followed_user":{"id":2,"username":"friend"}}]}""")
        enqueue("""{"activities":[{"id":5,"created_at":"2026-09-01","event":"UserBookActivity","likes_count":3,
          "user":{"id":2,"username":"friend"},"book":{"id":10,"title":"Ten"},
          "data":{"userBook":{"statusId":2,"progress":35,"rating":4.5,"review":"<p>A good book</p>"}}}]}""")
        val activity = client.activities(token, 1).single()
        assertEquals("Reading progress: 35%", activity.summary)
        assertEquals(3, activity.likes)
        assertEquals(4.5, activity.rating)
        assertEquals("A good book", activity.review?.text)
        assertTrue(activity.review!!.spoiler)
    }
    @Test fun `empty follow list does not issue feed query`() = runBlocking {
        enqueue("""{"followed_users":[]}""")
        assertTrue(client.activities(token, 1).isEmpty())
        assertEquals(1, server.requestCount)
    }
    @Test fun `social library retains full rated collection and review spoiler flag`() = runBlocking {
        enqueue("""{"user_books":[{"id":1,"rating":5,"review":"<p>Hello &amp; goodbye.</p>","review_has_spoilers":false,"last_read_date":"2026-01-01","book":{"id":4,"title":"Four"}}]}""")
        val book = client.ratedBooks(token, 1).single()
        assertEquals("Hello & goodbye.", book.review?.text)
        assertFalse(book.review!!.spoiler)
        assertEquals(5.0, book.rating)
    }
    @Test fun `social library uses completed reading edition for dates and details`() = runBlocking {
        enqueue("""{"user_books":[
          {"id":1,"rating":4.5,"status_id":3,"last_read_date":null,"book":{"id":42,"title":"A Book","pages":100,"rating":4.2,"ratings_count":12},
           "edition":{"pages":200,"reading_format":{"format":"Paperback"}},
           "user_book_reads":[{"finished_at":"2026-08-01","edition":{"pages":300,"reading_format":{"format":"Ebook"}}}]},
          {"id":2,"rating":2,"last_read_date":"2024-01-01","book":{"id":42,"title":"A Book"}}
        ]}""")
        val value = client.ratedBooks(token, 1).single()
        assertEquals("2026-08-01", value.readAt)
        assertEquals(300, value.book.pageCount)
        assertEquals("Ebook", value.book.format)
        assertEquals(4.5, value.rating)
        assertEquals(4.2, value.book.communityRating)
        assertEquals(12, value.book.ratingsCount)
        assertTrue(value.book.isRead)
    }
    @Test fun `social libraries paginate before shared reads are limited`() = runBlocking {
        fun ratedRow(id: Int) = """{"id":$id,"rating":4,"book":{"id":$id,"title":"Book $id"}}"""
        enqueue("{\"user_books\":[${(1..100).joinToString(",") { ratedRow(it) }}]}")
        enqueue("{\"user_books\":[${ratedRow(101)}]}")
        val mine = client.ratedBooks(token, 1)
        enqueue("{\"user_books\":[${ratedRow(101)}]}")
        val theirs = client.ratedBooks(token, 2)
        assertEquals(101, mine.size)
        assertEquals(101L, gay.ian.bookworms.domain.LibraryRules.shared(mine, theirs).single().book.id)
        server.takeRequest()
        val second = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        assertEquals(100, second["variables"]!!.jsonObject["offset"]!!.jsonPrimitive.int)
    }
    @Test fun `invalid final social page cannot become a complete library`() = runBlocking {
        enqueue("{\"user_books\":[${(1..100).joinToString(",") { row(it) }}]}")
        enqueue("""{"user_books":[{"id":101,"book":null}]}""")
        expectFailure(SourceFailure.Kind.INVALID_DATA) { client.ratedBooks(token, 1) }
    }
    @Test fun `large following list retains newest activities from every feed chunk`() = runBlocking {
        fun followers(ids: IntRange) = "{\"followed_users\":[" + ids.joinToString(",") { "{\"followed_user\":{\"id\":$it,\"username\":\"reader$it\"}}" } + "]}"
        enqueue(followers(1..100))
        enqueue(followers(101..200))
        enqueue(followers(201..201))
        fun event(id: Int, date: String) = "{\"id\":$id,\"created_at\":\"$date\",\"event\":\"RatingActivity\",\"user\":{\"id\":$id,\"username\":\"reader$id\"},\"data\":{\"rating\":5}}"
        enqueue("{\"activities\":[" + (1..20).joinToString(",") { event(it, "2026-01-01") } + "]}")
        enqueue("{\"activities\":[" + event(201, "2026-09-01") + "]}")
        val activities = client.activities(token, 999)
        assertEquals(20, activities.size)
        assertEquals(201L, activities.first().id)
        assertEquals(5, server.requestCount)
    }
    @Test fun `reviews are bounded inert text without image or link markup`() {
        assertEquals("A link and image", cleanReview("A [link](https://example.test) and ![image](https://example.test/private.jpg)<script>ignored()</script>"))
        assertEquals(30_000, cleanReview("x".repeat(40_000))!!.length)
    }
    @Test fun `redirect cannot send Hardcover authorization to another server`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(307).setHeader("Location", "https://elsewhere.invalid/graphql"))
        expectFailure(SourceFailure.Kind.NETWORK) { client.verify(token) }
        assertEquals(1, server.requestCount)
    }
}
