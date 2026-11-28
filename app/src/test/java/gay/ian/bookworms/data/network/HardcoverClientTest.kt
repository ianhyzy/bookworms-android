package gay.ian.bookworms.data.network

import gay.ian.bookworms.domain.Book
import gay.ian.bookworms.domain.SeriesInfo
import gay.ian.bookworms.domain.SeriesMembership
import gay.ian.bookworms.domain.SourceFailure
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import gay.ian.bookworms.data.HardcoverSession
import gay.ian.bookworms.domain.CredentialRepository
import gay.ian.bookworms.domain.HardcoverLogin
import gay.ian.bookworms.domain.Source
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class HardcoverClientTest {
    private lateinit var server: MockWebServer
    /** Trusts the mock server's certificate. */
    private lateinit var transport: OkHttpClient
    private lateinit var client: HardcoverClient
    private val token = "fixture-access-token"
    @Before fun setup() {
        val (https, trusting) = httpsMockServer()
        server = https
        transport = trusting
        client = HardcoverClient(transport, endpoint = endpoint(), pacingMillis = 0)
    }
    private fun endpoint() = server.httpsUrl("/graphql")
    @After fun cleanup() { server.shutdown() }
    private fun image(name: String, width: Int?, height: Int?) = buildJsonObject {
        put("url", "https://images.test/$name.jpg"); width?.let { put("width", it) }; height?.let { put("height", it) }
    }
    private fun url(name: String) = "https://images.test/$name.jpg"
    private fun enqueue(data: String) { server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody("{\"data\":$data}")) }
    private fun owner() = enqueue("""{"me":[{"id":9007199254740991,"username":"reader","name":"Test Reader"}]}""")
    private fun row(id: Int, bookId: Long = id.toLong()) = """{"id":$id,"book":{"id":$bookId,"title":"Book $id"}}"""
    private fun noBlocks() = enqueue("""{"user_blocks":[]}""")
    private fun body() = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
    private suspend fun expectFailure(kind: SourceFailure.Kind, action: suspend () -> Unit) {
        try { action(); fail("Expected $kind") } catch (error: SourceFailure) { assertEquals(kind, error.kind) }
    }
    @Test fun `owner profile supplies the signed-in reader's name and photo`() = runBlocking {
        enqueue("""{"me":[{"id":9,"username":"reader","name":"Test Reader","image":{"url":"https://images.test/me.jpg"}}]}""")
        val owner = client.owner(token)!!
        assertEquals(Triple(9L, "Test Reader", "https://images.test/me.jpg"), Triple(owner.id, owner.name, owner.avatarUrl))
        assertTrue(server.takeRequest().body.readUtf8().contains("SocialOwner"))
    }
    @Test fun `community reviews skip empty text and show private reviewers anonymously`() = runBlocking {
        noBlocks()
        enqueue("""{"user_books":[
          {"id":1,"rating":4.5,"review":"<p>Loved it</p>","review_has_spoilers":false,"user":{"id":9,"username":"reader","name":"A Reader"}},
          {"id":2,"rating":2,"review":"Twist ending","review_has_spoilers":true,"user":null},
          {"id":3,"rating":3,"review":"   ","user":{"id":10,"username":"blank"}}
        ]}""")
        val reviews = client.reviews(token, 42, 1)
        assertEquals(listOf(1L, 2L), reviews.map { it.id })
        assertEquals("Loved it", reviews[0].text)
        assertEquals("Hardcover reader", reviews[1].reader.name)
        assertTrue(reviews[1].spoiler)
        server.takeRequest()
        val request = body()
        assertEquals(42, request["variables"]!!.jsonObject["book"]!!.jsonPrimitive.int)
        assertEquals(JsonArray(emptyList()), request["variables"]!!.jsonObject["blocked"])
        assertTrue(request["query"]!!.jsonPrimitive.content.contains("limit: 50"))
    }
    @Test fun `community reviews preserve likes and hide unknown spoilers`() = runBlocking {
        noBlocks()
        enqueue("""{"user_books":[{"id":1,"review":"A surprise","likes_count":12}]}""")
        val review = client.reviews(token, 42, 1).single()
        assertEquals(12, review.likes)
        assertTrue(review.spoiler)
    }
    @Test fun `community reviews leave out blocked readers even without profiles`() = runBlocking {
        enqueue("""{"user_blocks":[{"id":1,"blocked_user_id":3}]}""")
        enqueue("""{"user_books":[
          {"id":10,"review":"Kept","user_id":2,"user":{"id":2,"username":"two"}},
          {"id":11,"review":"Blocked","user_id":3,"user":{"id":3,"username":"three"}},
          {"id":12,"review":"Blocked without a profile","user_id":3,"user":null},
          {"id":13,"review":"No reviewer IDs","user":null}
        ]}""")
        val reviews = client.reviews(token, 42, 9007199254740991)
        assertEquals(listOf(10L, 13L), reviews.map { it.id })
        assertEquals("Hardcover reader", reviews[1].reader.name)
        val blocks = body()
        assertTrue(blocks["query"]!!.jsonPrimitive.content.startsWith("query SocialBlocked"))
        assertEquals(9007199254740991L, blocks["variables"]!!.jsonObject["user"]!!.jsonPrimitive.long)
        val request = body()
        assertTrue(request["query"]!!.jsonPrimitive.content.contains("user_id user {"))
        assertTrue(request["query"]!!.jsonPrimitive.content.contains("user_id: {_nin: \$blocked}"))
        assertEquals(listOf(3L), request["variables"]!!.jsonObject["blocked"]!!.jsonArray.map { it.jsonPrimitive.long })
    }
    @Test fun `following leaves out blocked readers after reading the complete block list`() = runBlocking {
        enqueue("{\"user_blocks\":[" + (1..100).joinToString(",") { "{\"id\":$it,\"blocked_user_id\":${1000 + it}}" } + "]}")
        enqueue("""{"user_blocks":[{"id":101,"blocked_user_id":3},{"id":102,"blocked_user_id":null}]}""")
        enqueue("""{"followed_users":[{"id":502,"followed_user":{"id":2,"username":"b"}},{"id":503,"followed_user":{"id":3,"username":"c"}},{"id":504,"followed_user":{"id":4,"username":"d"}}]}""")
        assertEquals(listOf(2L, 4L), client.following(token, 1).map { it.id })
        val first = body()
        val second = body()
        assertEquals(listOf(0, 100), listOf(first, second).map { it["variables"]!!.jsonObject["offset"]!!.jsonPrimitive.int })
        assertFalse(first["query"]!!.jsonPrimitive.content.contains("mutation"))
        assertTrue(body()["query"]!!.jsonPrimitive.content.startsWith("query SocialFollowing"))
    }
    @Test fun `readers without a name, or with a blank one, go by their username with an @`() = runBlocking {
        enqueue("""{"user_blocks":[]}""")
        enqueue("""{"followed_users":[{"id":501,"followed_user":{"id":2,"username":"brook","name":"Brook Ames"}},
            {"id":502,"followed_user":{"id":3,"username":"quietpages"}},{"id":503,"followed_user":{"id":4,"username":"blank","name":"  "}}]}""")
        assertEquals(mapOf(2L to "Brook Ames", 3L to "@quietpages", 4L to "@blank"), client.following(token, 1).associate { it.id to it.name })
    }
    @Test fun `a block list that cannot load fails following and reviews instead of showing everyone`() = runBlocking {
        enqueue("""{"user_blocks":null}""")
        expectFailure(SourceFailure.Kind.INVALID_DATA) { client.following(token, 1) }
        server.enqueue(MockResponse().setResponseCode(403))
        expectFailure(SourceFailure.Kind.PERMISSION) { client.reviews(token, 42, 1) }
        assertEquals(2, server.requestCount)
    }
    @Test fun `social library requests device language editions and preserves review likes`() = runBlocking {
        val localized = HardcoverClient(transport, endpoint = endpoint(), pacingMillis = 0, language = "fr")
        enqueue("""{"user_books":[{"id":1,"rating":4,"review":"Good","likes_count":7,
          "book":{"id":42,"title":"Example","editions":[{"image":{"url":"https://images.test/french.jpg","width":600,"height":900}}]},
          "edition":{"language":{"code2":"en"},"image":{"url":"https://images.test/english.jpg","width":1000,"height":1500}}}]}""")
        val rated = localized.ratedBooks(token, 1).single()
        assertEquals(7, rated.likes)
        assertEquals("https://images.test/french.jpg", rated.book.coverUrl)
        val request = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        assertEquals("fr", request["variables"]!!.jsonObject["language"]!!.jsonPrimitive.content)
        assertTrue(request["query"]!!.jsonPrimitive.content.contains("limit: 5"))
    }
    @Test fun `server errors and dropped responses retry, then give up`() = runBlocking {
        val retrying = HardcoverClient(transport, endpoint = endpoint(), pacingMillis = 0, retryDelaysMillis = listOf(0, 0))
        server.enqueue(MockResponse().setResponseCode(503))
        // The connection drops after the headers, partway through the body.
        server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody("""{"data":{"me":[{"id":1}]}}""")
            .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY))
        owner()
        assertEquals(9007199254740991L, retrying.verify(token).id)
        repeat(3) { server.enqueue(MockResponse().setResponseCode(500)) }
        expectFailure(SourceFailure.Kind.NETWORK) { retrying.verify(token) }
        assertEquals(6, server.requestCount)
    }
    @Test fun `queries reach Hardcover's GraphQL endpoint by default`() = runBlocking {
        val seen = mutableListOf<HttpUrl>()
        owner()
        assertEquals(9007199254740991L, HardcoverClient(transport.routedTo(server, seen), pacingMillis = 0).verify(token).id)
        assertEquals(listOf("https://api.hardcover.app/v1/graphql"), seen.map { it.toString() })
        assertEquals("POST", server.takeRequest().method)
    }
    @Test fun `only HTTPS endpoints receive tokens`() {
        for (insecure in listOf("http://127.0.0.1/graphql", "http://api.hardcover.app/v1/graphql", "not a URL"))
            assertThrows(IllegalArgumentException::class.java) { HardcoverClient(endpoint = insecure) }
    }
    @Test fun `short rate limits retry after their wait and long ones end the request`() = runBlocking {
        val retrying = HardcoverClient(transport, endpoint = endpoint(), pacingMillis = 0, retryDelaysMillis = listOf(0, 0))
        server.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "1"))
        owner()
        assertEquals(9007199254740991L, retrying.verify(token).id)
        server.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "120"))
        expectFailure(SourceFailure.Kind.RATE_LIMIT) { retrying.verify(token) }
        assertEquals(3, server.requestCount)
    }
    @Test fun `covers consider other editions, demote foreign logged editions, and fall back to square art`() {
        // A popular edition's portrait cover beats square audiobook art on the reader's edition.
        assertEquals(url("popular"), HardcoverClient.coverUrls(image("edition", 1000, 1000), image("book", 100, 100), listOf(image("popular", 600, 900))).first)
        // A logged edition in another language loses to any other usable cover.
        assertEquals(url("book"), HardcoverClient.coverUrls(image("edition", 800, 1200), image("book", 400, 600), editionInLanguage = false).first)
        assertEquals(url("edition"), HardcoverClient.coverUrls(image("edition", 800, 1200), null, editionInLanguage = false).first)
        // With no portrait cover, the largest square image of at least 300 pixels is used.
        assertEquals(url("square"), HardcoverClient.coverUrls(image("small", 300, 300), image("square", 800, 800)).first)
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
        val books = client.library(token, emptyList())
        assertEquals(101, books.size)
        assertTrue(books.any { it.id == 9007199254740991L })
        server.takeRequest()
        val first = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        val second = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        assertEquals(0, first["variables"]!!.jsonObject["offset"]!!.jsonPrimitive.int)
        assertEquals(100, second["variables"]!!.jsonObject["offset"]!!.jsonPrimitive.int)
        assertFalse(first["query"]!!.jsonPrimitive.content.contains("mutation"))
    }
    @Test fun `reading edition overrides generic edition, reread keeps most recent completion, and author names collapse spaces and repeats`() = runBlocking {
        owner()
        enqueue("""{"user_books":[
          {"id":1,"rating":4.5,"last_read_date":"2025-01-01","book":{"id":42,"title":"A Book","pages":100,
           "cached_contributors":[{"author":{"name":"Ada Quill"}},{"author":{"name":" Bo    Fenwick"}},{"author":{"name":"Ada  Quill"}}],"image":{"url":"https://images.test/base.jpg"}},
           "edition":{"pages":200,"reading_format":{"format":"Paperback"}},
           "user_book_reads":[{"finished_at":"2026-08-01","edition":{"pages":300,"reading_format":{"format":"Ebook"},"image":{"url":"https://images.test/read.jpg"}}}]},
          {"id":2,"rating":2,"last_read_date":"2024-01-01","book":{"id":42,"title":"A Book"}}
        ]}""")
        val book = client.library(token, emptyList()).single()
        // Hardcover can store a name with repeated spaces, and list a contributor twice.
        assertEquals("Ada Quill, Bo Fenwick", book.author)
        assertEquals(300, book.pageCount)
        assertEquals("Ebook", book.format)
        assertEquals("2026-08-01", book.finishedDate)
        assertEquals("https://images.test/read.jpg", book.coverUrl)
        assertEquals("https://images.test/base.jpg", book.alternateCoverUrl)
        assertEquals(4.5, book.personalRating)
    }
    @Test fun `library leaves out books on the Ignored shelf`() = runBlocking {
        owner()
        enqueue("""{"user_books":[
          {"id":1,"status_id":1,"book":{"id":42,"title":"Want to Read"}},
          {"id":2,"status_id":6,"last_read_date":"2025-01-01","book":{"id":44,"title":"Ignored"}}
        ]}""")
        assertEquals(listOf(42L), client.library(token, emptyList()).map { it.id })
    }
    @Test fun `library keeps every finished read newest first`() = runBlocking {
        owner()
        enqueue("""{"user_books":[
          {"id":1,"status_id":3,"last_read_date":"2026-08-01","book":{"id":42,"title":"Reread"},
           "user_book_reads":[{"finished_at":"2026-08-01"}],
           "finished_reads":[{"finished_at":"2019-03-04"},{"finished_at":"2026-08-01"},{"finished_at":"2024-12-31T23:00:00Z"}]},
          {"id":2,"status_id":3,"last_read_date":"2025-01-01","book":{"id":43,"title":"Undated reads"},"finished_reads":[]}
        ]}""")
        val books = client.library(token, emptyList()).associateBy { it.id }
        assertEquals(setOf(42L, 43L), books.keys)
        val reread = books.getValue(42)
        assertEquals(listOf("2026-08-01", "2024-12-31T23:00:00Z", "2019-03-04"), reread.finishedDates)
        assertEquals(reread.finishedDates!!.first(), reread.finishedDate)
        assertEquals(3, reread.readCount)
        assertNull("Without finished reads only the finish date is known", books.getValue(43).finishedDates)
        assertEquals(1, books.getValue(43).readCount)
        server.takeRequest()
        assertTrue(body()["query"]!!.jsonPrimitive.content.contains("finished_reads: user_book_reads(where: {finished_at: {_is_null: false}}"))
    }
    @Test fun `rated libraries leave out the Ignored shelf, whose book IDs load on their own`() = runBlocking {
        enqueue("""{"user_books":[{"id":1,"rating":4,"status_id":3,"book":{"id":42,"title":"Rated"}},{"id":2,"rating":5,"status_id":6,"book":{"id":44,"title":"Ignored"}}]}""")
        assertEquals(listOf(42L), client.ratedBooks(token, 7).map { it.book.id })
        enqueue("""{"user_books":[{"id":2,"book_id":44},{"id":3,"book_id":45}]}""")
        assertEquals(setOf(44L, 45L), client.ignoredBooks(token, 7))
        server.takeRequest()
        val query = body()["query"]!!.jsonPrimitive.content
        assertTrue(query.contains("SocialIgnored") && query.contains("status_id: {_eq: 6}"))
    }
    @Test fun `other readers' libraries keep only the latest finish`() = runBlocking {
        enqueue("""{"user_books":[{"id":1,"rating":4,"book":{"id":42,"title":"Theirs"},"user_book_reads":[{"finished_at":"2026-08-01"}]}]}""")
        val book = client.ratedBooks(token, 7).single().book
        assertEquals("2026-08-01", book.finishedDate)
        assertNull(book.finishedDates)
        assertFalse(body()["query"]!!.jsonPrimitive.content.contains("finished_reads"))
    }
    @Test fun `a community rating of 0 means nobody has rated the book`() = runBlocking {
        owner()
        enqueue("""{"user_books":[{"id":1,"status_id":3,"book":{"id":42,"title":"Unrated","rating":0,"ratings_count":0}},
          {"id":2,"status_id":3,"book":{"id":43,"title":"Rated","rating":3.6,"ratings_count":12}}]}""")
        val books = client.library(token, emptyList()).associateBy { it.id }
        assertNull(books.getValue(42).communityRating)
        assertEquals(3.6, books.getValue(43).communityRating!!, 0.0)
    }
    @Test fun `library reads audio length, current reads, and featured series from one fixed document`() = runBlocking {
        owner()
        enqueue("""{"user_books":[
          {"id":1,"status_id":2,"book":{"id":42,"title":"Listening","pages":100,
            "book_series":[{"featured":false,"position":4,"series":{"id":5}},{"featured":true,"position":2.5,"series":{"id":9007199254740991,"name":" A  Fictional Cycle "}}]},
           "edition":{"pages":null,"audio_seconds":44550,"reading_format":{"format":"Listened"}},
           "current_read":[{"started_at":"2026-09-22","progress":84.5,"progress_pages":null,"progress_seconds":72505,"edition":{"pages":null,"audio_seconds":85800}}]},
          {"id":2,"status_id":3,"last_read_date":"2026-01-01","book":{"id":43,"title":"Finished"},
           "current_read":[{"started_at":"2026-09-01","progress":10}]}
        ]}""")
        val books = client.library(token, emptyList()).associateBy { it.id }
        val reading = books.getValue(42)
        assertTrue(reading.isReading)
        assertEquals(0.845, reading.progress!!, 0.0001)
        assertEquals("2026-09-22", reading.startedDate)
        assertEquals(44550, reading.audioSeconds)
        assertEquals("12 hr, 22 min", reading.lengthLabel)
        // A series without a name can't be labeled, so it is left out.
        assertEquals(listOf(SeriesMembership(9007199254740991L, "A Fictional Cycle", 2.5, featured = true)), reading.seriesMemberships)
        val finished = books.getValue(43)
        assertFalse(finished.isReading)
        assertNull(finished.progress); assertNull(finished.startedDate); assertTrue(finished.seriesMemberships.isEmpty())
        server.takeRequest()
        val query = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject["query"]!!.jsonPrimitive.content
        assertTrue(query.contains("current_read: user_book_reads") && query.contains("audio_seconds") && query.contains("book_series { featured position compilation series { id name books_count primary_books_count } }"))
        assertFalse(query.contains("mutation"))
    }
    @Test fun `library keeps every series a book belongs to, and details name the shortest`() = runBlocking {
        owner()
        enqueue("""{"user_books":[
          {"id":1,"status_id":3,"book":{"id":42,"title":"In three series","book_series":[
            {"featured":true,"position":7,"series":{"id":1,"name":"The Long Fictional Saga","books_count":41,"primary_books_count":40}},
            {"featured":false,"position":2,"series":{"id":2,"name":"A Fictional Trio","books_count":5,"primary_books_count":3}},
            {"featured":false,"position":1,"series":{"id":3,"name":"A Fictional Pair","books_count":3,"primary_books_count":0}}]}},
          {"id":2,"status_id":3,"book":{"id":43,"title":"Tied","book_series":[
            {"featured":false,"position":1,"compilation":true,"series":{"id":4,"name":"An Omnibus Trio","primary_books_count":3}},
            {"featured":true,"position":2,"series":{"id":5,"name":"Featured Trio","primary_books_count":3}}]}}
        ]}""")
        val books = client.library(token, emptyList()).associateBy { it.id }
        assertEquals(listOf(1L to 40, 2L to 3, 3L to null), books.getValue(42).seriesMemberships.map { it.seriesId to it.size })
        // As on tvOS, a primary count of 0 leaves the pair's size unknown rather than falling back to its total.
        assertEquals(2L, SeriesMembership.shortest(books.getValue(42).seriesMemberships)?.seriesId)
        assertEquals(5L to 2.0, SeriesMembership.shortest(books.getValue(43).seriesMemberships)?.let { it.seriesId to it.position })
        assertEquals(listOf(true, false), books.getValue(43).seriesMemberships.map { it.compilation })
    }
    @Test fun `another reader's current read is never kept`() = runBlocking {
        enqueue("""{"user_books":[{"id":1,"rating":4,"status_id":2,"book":{"id":42,"title":"A Book"},"current_read":[{"progress":50}]}]}""")
        val book = client.ratedBooks(token, 1).single().book
        assertFalse(book.isReading)
        assertNull(book.progress)
    }
    @Test fun `current read progress prefers percent, then pages, then seconds, and clamps`() {
        fun read(vararg values: Pair<String, Number?>, edition: JsonObject? = null) = buildJsonObject {
            values.forEach { (key, value) -> put(key, value) }; edition?.let { put("edition", it) }
        }
        fun length(pages: Int? = null, audio: Int? = null) = buildJsonObject { put("pages", pages); put("audio_seconds", audio) }
        assertEquals(0.25, HardcoverClient.progress(read("progress_pages" to 50, edition = length(pages = 200)), 100, null)!!, 0.0)
        assertEquals(0.5, HardcoverClient.progress(read("progress_pages" to 50), 100, null)!!, 0.0)
        assertEquals(1.0, HardcoverClient.progress(read("progress_pages" to 500), 100, null)!!, 0.0)
        assertNull(HardcoverClient.progress(read("progress_pages" to null), 100, null))
        assertNull(HardcoverClient.progress(read("progress_pages" to 10), null, null))
        assertNull(HardcoverClient.progress(null, 100, 100))
        assertEquals(0.845, HardcoverClient.progress(read("progress" to 84.5, "progress_pages" to 10), 100, null)!!, 0.0001)
        assertEquals(0.5, HardcoverClient.progress(read("progress_seconds" to 1800, edition = length(audio = 3600)), null, null)!!, 0.0)
        assertEquals(0.25, HardcoverClient.progress(read("progress_seconds" to 900), null, 3600)!!, 0.0)
        assertEquals(1.0, HardcoverClient.progress(read("progress" to 120), 100, null)!!, 0.0)
        assertNull(HardcoverClient.progress(read("progress" to Double.NaN), 100, null))
    }
    @Test fun `series keep one main book per position in order`() {
        val series = HardcoverClient.normalizeSeries(Json.parseToJsonElement("""{"id":7,"name":"A Fictional Cycle","book_series":[
          {"position":1,"book":{"id":11,"title":"First","release_year":2024,"image":{"url":"https://images.test/1.jpg"}}},
          {"position":1,"book":{"id":99,"title":"First (Large Print)"}},
          {"position":1.5,"book":{"id":15,"title":"A Novella"}},
          {"position":2,"book":{"id":12,"title":"Second","image":{"url":"http://images.test/2.jpg"}}},
          {"position":3,"book":null}
        ]}""").jsonObject)!!
        assertEquals("A Fictional Cycle", series.name)
        assertEquals(listOf(11L, 12L), series.books.map { it.id })
        assertEquals(2024, series.books[0].releaseYear)
        assertEquals("https://images.test/1.jpg", series.books[0].coverUrl)
        assertNull(series.books[1].coverUrl)
        assertNull(HardcoverClient.normalizeSeries(Json.parseToJsonElement("""{"id":8,"name":" "}""").jsonObject))
    }
    @Test fun `series load in sorted batches of fifty with a fixed document`() = runBlocking {
        enqueue("""{"series":[{"id":1,"name":"One","book_series":[]}]}""")
        enqueue("""{"series":[{"id":51,"name":"Fifty-one","book_series":[]}]}""")
        assertEquals(listOf(1L, 51L), client.series(token, (51L downTo 1L).toSet(), previous = null).map { it.id })
        val first = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        val second = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        assertEquals((1..50).toList(), first["variables"]!!.jsonObject["ids"]!!.jsonArray.map { it.jsonPrimitive.int })
        assertEquals(listOf(51), second["variables"]!!.jsonObject["ids"]!!.jsonArray.map { it.jsonPrimitive.int })
        assertTrue(first["query"]!!.jsonPrimitive.content.startsWith("query ShelfSeries"))
        assertTrue(client.series(token, emptySet(), previous = null).isEmpty())
        assertEquals(2, server.requestCount)
    }
    @Test fun `a failed later series batch keeps the fetched batches and the previous copies of the rest`() = runBlocking {
        enqueue("""{"series":[{"id":1,"name":"One","book_series":[]}]}""")
        server.enqueue(MockResponse().setResponseCode(403))
        val previous = listOf(SeriesInfo(1, "Old one", emptyList()), SeriesInfo(51, "Old fifty-one", emptyList()), SeriesInfo(99, "Not requested", emptyList()))
        assertEquals(listOf("One", "Old fifty-one"), client.series(token, (1L..51L).toSet(), previous).map { it.name })
        // A failed first batch fails the call, so the caller keeps its previous series.
        server.enqueue(MockResponse().setResponseCode(403))
        assertThrows(SourceFailure::class.java) { runBlocking { client.series(token, setOf(1L), previous) } }
        Unit
    }
    @Test fun `covers prefer sharp portrait images and reject photos and square art`() {
        // The edition wins unless the default image is clearly taller.
        assertEquals(url("edition") to url("book"), HardcoverClient.coverUrls(image("edition", 400, 600), image("book", 440, 660)))
        assertEquals(url("book") to url("edition"), HardcoverClient.coverUrls(image("edition", 400, 600), image("book", 1000, 1500)))
        // Portrait beats a larger landscape image.
        assertEquals(url("edition") to url("book"), HardcoverClient.coverUrls(image("edition", 400, 600), image("book", 3000, 2000)))
        // Small images lose to full-size covers; images without dimensions stay eligible.
        assertEquals(url("book") to null, HardcoverClient.coverUrls(image("edition", 200, 300), image("book", null, null)))
        assertEquals(url("book") to null, HardcoverClient.coverUrls(image("edition", 1000, 1010), image("book", 600, 900)))
        // Thumbnails, photos, and small square art are never covers, as on tvOS.
        assertEquals(null to null, HardcoverClient.coverUrls(image("edition", 98, 130), null))
        assertEquals(null to null, HardcoverClient.coverUrls(image("edition", 200, 200), image("book", 291, 475)))
        assertEquals(null to null, HardcoverClient.coverUrls(image("edition", 250, 250), image("book", 280, 180)))
    }

    /** tvOS's `testDetailCoverPrefersLargePortraitToSquareAndThumbnails`, so both apps choose the same cover. */
    @Test fun `covers match the Apple TV's choice of large portraits over square art and thumbnails`() {
        val small = image("small", 128, 197)
        val square = image("audio", 3000, 3000)
        val portrait = image("print", 978, 1500)
        assertEquals(url("print"), HardcoverClient.coverUrls(small, square, listOf(portrait)).first)
        assertEquals("A thumbnail is not a cover", null to null, HardcoverClient.coverUrls(null, small))
        assertNull(HardcoverClient.coverUrls(null, image("author", 200, 202)).first)

        val edition = image("edition", 850, 1300)
        val sharper = image("default", 1600, 2400)
        assertEquals("A similar-size edition wins", url("edition") to url("print"), HardcoverClient.coverUrls(edition, portrait))
        assertEquals("A clearly larger default wins", url("default"), HardcoverClient.coverUrls(edition, sharper).first)
        assertEquals(url("print") to null, HardcoverClient.coverUrls(null, portrait))

        val otherPrint = image("other-print", 800, 1200)
        assertEquals("Another edition's portrait cover replaces a square audiobook image", url("other-print"), HardcoverClient.coverUrls(square, null, listOf(otherPrint)).first)
        assertEquals("The reader's edition wins against a similar cover from another edition", url("edition"), HardcoverClient.coverUrls(edition, null, listOf(otherPrint)).first)
        assertEquals("A large square image beats no cover", url("audio") to null, HardcoverClient.coverUrls(square, small))
        assertEquals("An edition in another language loses to a cover in the reader's language", url("other-print"),
            HardcoverClient.coverUrls(edition, null, listOf(otherPrint), editionInLanguage = false).first)
        assertEquals("It still beats no cover", url("edition"), HardcoverClient.coverUrls(edition, null, editionInLanguage = false).first)
    }

    /** tvOS's `testSavedCoversStayUnlessALowQualityCoverHasASharpReplacement`. */
    @Test fun `saved covers stay unless a low-quality cover has a sharp replacement`() {
        fun cover(name: String, height: Int? = null) = image(name, height?.let { it * 2 / 3 }, height)
        val low = cover("low", 600)
        val sharp = cover("sharp", 1500)
        val fair = cover("fair", 900)
        val unsized = cover("unsized")
        val thumbnail = cover("thumbnail", 197)
        val saved = url("low") to url("saved")
        fun choice(images: List<JsonObject>, previous: Pair<String?, String?>?) =
            HardcoverClient.coverUrls(null, images.first(), images.drop(1), previous = previous)

        assertEquals("A new book takes the new cover", url("sharp"), choice(listOf(sharp), null).first)
        assertEquals("A book without a saved cover takes the new cover", url("sharp"), choice(listOf(sharp), null to url("saved")).first)
        assertEquals("A saved cover missing from the sync stays", saved, choice(listOf(sharp), saved))
        assertEquals("A low-quality cover upgrades to one at least 1000 pixels tall", url("sharp"), choice(listOf(low, sharp), saved).first)
        assertEquals("A cover under 1000 pixels is no upgrade", url("low"), choice(listOf(low, fair), saved).first)
        assertEquals("A cover without a reported height is never an upgrade", url("thumbnail"), choice(listOf(thumbnail, unsized), url("thumbnail") to null).first)
        assertEquals("A saved cover without a reported height is never replaced", url("unsized"), choice(listOf(unsized, sharp), url("unsized") to null).first)
    }

    @Test fun `a library sync keeps the covers of the account's previous books`() = runBlocking {
        owner()
        enqueue("""{"user_books":[
          {"id":1,"book":{"id":42,"title":"A Book","image":{"url":"https://images.test/sharp.jpg","width":1000,"height":1500}}},
          {"id":2,"book":{"id":43,"title":"New Book","image":{"url":"https://images.test/new.jpg","width":1000,"height":1500}}}
        ]}""")
        val previous = listOf(Book(42, "A Book", coverUrl = url("kept"), alternateCoverUrl = url("kept-alternate")))
        val books = client.library(token, previous).associateBy { it.id }
        assertEquals(url("kept") to url("kept-alternate"), books.getValue(42).let { it.coverUrl to it.alternateCoverUrl })
        assertEquals(url("new"), books.getValue(43).coverUrl)
    }
    @Test fun `malformed second page does not return a partial snapshot`() = runBlocking {
        owner()
        enqueue("{\"user_books\":[${(1..100).joinToString(",") { row(it) }}]}")
        enqueue("""{"user_books":[{"id":101,"book":null}]}""")
        expectFailure(SourceFailure.Kind.INVALID_DATA) { client.library(token, emptyList()) }
    }
    @Test fun `repeated rows across pages reject inconsistent snapshots`() = runBlocking {
        owner()
        enqueue("{\"user_books\":[${(1..100).joinToString(",") { row(it) }}]}")
        enqueue("{\"user_books\":[${row(1)}]}")
        expectFailure(SourceFailure.Kind.INVALID_DATA) { client.library(token, emptyList()) }
    }
    @Test fun `HTTP and GraphQL permission failures remain distinct`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(401))
        expectFailure(SourceFailure.Kind.AUTHENTICATION) { client.verify(token) }
        // A denial's message never repeats the response body.
        server.enqueue(MockResponse().setResponseCode(403).setBody(token))
        val denied = try { client.verify(token); null } catch (failure: SourceFailure) { failure }
        assertEquals(SourceFailure.Kind.PERMISSION, denied?.kind)
        assertFalse(denied?.message.orEmpty().contains(token))
        server.enqueue(MockResponse().setBody("""{"errors":[{"message":"insufficient scope"}],"data":{"me":[]}}"""))
        expectFailure(SourceFailure.Kind.PERMISSION) { client.verify(token) }
    }
    @Test fun `a rejected token is renewed once and later requests use the renewal`() = runBlocking {
        val vault = object : CredentialRepository {
            var saved: String? = HardcoverLogin("fixture-access-1", "fixture-refresh-1", Long.MAX_VALUE).encoded()
            override suspend fun read(source: Source) = saved
            override suspend fun write(source: Source, secret: String) { saved = secret }
            override suspend fun remove(source: Source) { saved = null }
            override suspend fun replace(source: Source, expected: String, secret: String) = (saved == expected).also { if (it) saved = secret }
        }
        val spent = mutableListOf<String>()
        val session = HardcoverSession(vault, { refresh -> spent += refresh; HardcoverLogin("fixture-access-${spent.size + 1}", "fixture-refresh-${spent.size + 1}", Long.MAX_VALUE) }, revoke = {})
        val renewing = HardcoverClient(transport, endpoint = endpoint(), pacingMillis = 0, latest = session::latest, renew = session::renew)
        server.enqueue(MockResponse().setResponseCode(401))
        owner()
        owner()
        // The sync holds the token it started with; after the renewal, later requests send the replacement.
        assertEquals(9007199254740991L, renewing.verify("fixture-access-1").id)
        assertEquals(9007199254740991L, renewing.verify("fixture-access-1").id)
        assertEquals(listOf("fixture-refresh-1"), spent)
        assertEquals(listOf("fixture-access-1", "fixture-access-2", "fixture-access-2"), List(3) { server.takeRequest().getHeader("Authorization")!!.removePrefix("Bearer ") })
        // Each request renews once at most: a renewed token that is rejected too ends it.
        repeat(2) { server.enqueue(MockResponse().setResponseCode(401)) }
        expectFailure(SourceFailure.Kind.AUTHENTICATION) { renewing.verify("fixture-access-1") }
        assertEquals(listOf("fixture-refresh-1", "fixture-refresh-2"), spent)
        assertEquals(listOf("fixture-access-2", "fixture-access-3"), List(2) { server.takeRequest().getHeader("Authorization")!!.removePrefix("Bearer ") })
    }
    @Test fun `Hasura token errors and a token without an account are renewed like a 401`() = runBlocking {
        val rejected = mutableListOf<String>()
        val renewing = HardcoverClient(transport, endpoint = endpoint(), pacingMillis = 0, renew = { rejected += it; "fixture-renewed-$it" })
        server.enqueue(MockResponse().setBody("""{"errors":[{"message":"Could not verify JWT: JWTExpired","extensions":{"code":"invalid-jwt","path":"$"}}]}"""))
        owner()
        assertEquals(9007199254740991L, renewing.verify("fixture-a").id)
        enqueue("""{"me":[]}""")
        owner()
        assertEquals(9007199254740991L, renewing.verify("fixture-b").id)
        assertEquals(listOf("fixture-a", "fixture-b"), rejected)
        assertEquals(listOf("fixture-a", "fixture-renewed-fixture-a", "fixture-b", "fixture-renewed-fixture-b"),
            List(4) { server.takeRequest().getHeader("Authorization")!!.removePrefix("Bearer ") })
        // Without a renewal both end the request as a rejected login.
        server.enqueue(MockResponse().setBody("""{"errors":[{"message":"Missing Authorization header","extensions":{"code":"invalid-headers"}}]}"""))
        enqueue("""{"me":[]}""")
        expectFailure(SourceFailure.Kind.AUTHENTICATION) { client.verify(token) }
        expectFailure(SourceFailure.Kind.AUTHENTICATION) { client.verify(token) }
    }
    @Test fun `retry after blocks subsequent network calls`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "120"))
        expectFailure(SourceFailure.Kind.RATE_LIMIT) { client.verify(token) }
        expectFailure(SourceFailure.Kind.RATE_LIMIT) { client.verify(token) }
        assertEquals(1, server.requestCount)
    }
    @Test fun `feed reads status review and conservatively hides unknown spoilers`() = runBlocking {
        enqueue("""{"activities":[{"id":5,"created_at":"2026-09-01","event":"UserBookActivity","likes_count":3,
          "user":{"id":2,"username":"friend"},"book":{"id":10,"title":"Ten"},
          "data":{"userBook":{"statusId":2,"progress":35,"rating":4.5,"review":"<p>A good book</p>"}}}]}""")
        val activity = client.activities(token, listOf(2L)).single()
        assertEquals("Reading progress: 35%", activity.summary)
        assertEquals(3, activity.likes)
        assertEquals(4.5, activity.rating)
        assertEquals("A good book", activity.review?.text)
        assertTrue(activity.review!!.spoiler)
    }
    @Test fun `feed books carry catalog details and edition covers from a fixed document`() = runBlocking {
        val localized = HardcoverClient(transport, endpoint = endpoint(), pacingMillis = 0, language = "fr")
        enqueue("""{"activities":[{"id":5,"created_at":"2026-09-01","event":"RatingActivity","user":{"id":2,"username":"friend"},"data":{"rating":4},
          "book":{"id":10,"title":"Ten","release_year":2024,"rating":4.2,"ratings_count":12,"ratings_distribution":[{"rating":4,"count":12}],
            "cached_tags":{"Genre":[{"tag":"Fiction","count":9},{"tag":"Fantasy","count":5}]},
            "editions":[{"image":{"url":"https://images.test/edition.jpg","width":600,"height":900}}]}}]}""")
        val book = localized.activities(token, listOf(2L)).single().book!!
        assertEquals(listOf<Any?>(2024, 4.2, 12, listOf("Fantasy")), listOf(book.publicationYear, book.communityRating, book.ratingsCount, book.genres))
        assertEquals(12, book.ratingDistribution[7])
        assertEquals("https://images.test/edition.jpg", book.coverUrl)
        val feed = body()
        assertEquals("fr", feed["variables"]!!.jsonObject["language"]!!.jsonPrimitive.content)
        val query = feed["query"]!!.jsonPrimitive.content
        assertTrue(query.startsWith("query SocialFeed") && query.contains("limit: 100") && query.contains("ratings_distribution") && query.contains("editions("))
        assertFalse(query.contains("mutation"))
    }
    @Test fun `feed keeps the newest event per book and leaves out events without a book`() = runBlocking {
        fun event(id: Int, date: String, book: Int?) = "{\"id\":$id,\"created_at\":\"$date\",\"event\":\"RatingActivity\",\"user\":{\"id\":2,\"username\":\"friend\"}," +
            "\"data\":{\"rating\":5},\"book\":" + (book?.let { "{\"id\":$it,\"title\":\"Book $it\"}" } ?: "null") + "}"
        val events = listOf(event(1, "2026-09-01", 10), event(2, "2026-09-03", 10), event(3, "2026-09-05", null), event(4, "2026-09-03", 11)) +
            (5..30).map { event(it, "2026-01-01", it + 100) }
        enqueue("{\"activities\":[" + events.joinToString(",") + "]}")
        // Ties order by ID; the limit of 20 applies after older events for the same book are dropped.
        assertEquals(listOf(4L, 2L) + (30L downTo 13L), client.activities(token, listOf(2L)).map { it.id })
    }
    @Test fun `no followed readers issue no feed query`() = runBlocking {
        assertTrue(client.activities(token, emptyList()).isEmpty())
        assertEquals(0, server.requestCount)
    }
    @Test fun `readers and feed events whose profile Hardcover withholds are left out`() = runBlocking {
        noBlocks()
        enqueue("""{"followed_users":[{"id":501,"followed_user":null},{"id":502,"followed_user":{"id":2,"username":"friend"}},
          {"id":503,"followed_user":{"id":3,"username":null,"name":"Private Reader"}},{"id":504,"followed_user":{"id":4,"username":" "}}]}""")
        assertEquals(listOf(2L), client.following(token, 1).map { it.id })
        enqueue("""{"activities":[{"id":5,"created_at":"2026-09-02","event":"RatingActivity","user":null,"data":{"rating":4},"book":{"id":10,"title":"Ten"}},
          {"id":6,"created_at":"2026-09-01","event":"RatingActivity","user":{"id":3,"name":"Private Reader"},"data":{"rating":4},"book":{"id":11,"title":"Eleven"}},
          {"id":7,"created_at":"2026-08-01","event":"RatingActivity","user":{"id":2,"username":"friend"},"data":{"rating":4},"book":{"id":12,"title":"Twelve"}}]}""")
        assertEquals(listOf(7L), client.activities(token, listOf(2L, 3L)).map { it.id })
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
        fun event(id: Int, date: String) = "{\"id\":$id,\"created_at\":\"$date\",\"event\":\"RatingActivity\",\"user\":{\"id\":$id,\"username\":\"reader$id\"},\"data\":{\"rating\":5},\"book\":{\"id\":$id,\"title\":\"Book $id\"}}"
        enqueue("{\"activities\":[" + (1..20).joinToString(",") { event(it, "2026-01-01") } + "]}")
        enqueue("{\"activities\":[" + event(201, "2026-09-01") + "]}")
        val activities = client.activities(token, (1L..201L).toList())
        assertEquals(20, activities.size)
        assertEquals(201L, activities.first().id)
        assertEquals(2, server.requestCount)
    }
    @Test fun `reviews are bounded inert text without image or link markup`() {
        assertEquals("A link and image", cleanReview("A [link](https://example.test) and ![image](https://example.test/private.jpg)<script>ignored()</script>"))
        assertEquals(30_000, cleanReview("x".repeat(40_000))!!.length)
        // An escaped entity decodes once, so it stays literal text.
        assertEquals("Write &lt;b&gt; for bold & more", cleanReview("Write &amp;lt;b&amp;gt; for bold &amp; more"))
    }
    @Test fun `a request Hardcover doesn't answer in time fails as a timeout with tvOS's sentence`() = runBlocking {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val impatient = HardcoverClient(transport.newBuilder().readTimeout(java.time.Duration.ofMillis(200)).build(),
            endpoint = endpoint(), pacingMillis = 0, retryDelaysMillis = emptyList())
        try { impatient.verify(token); fail("Expected a timeout") } catch (failure: SourceFailure) {
            assertEquals(SourceFailure.Kind.TIMEOUT, failure.kind)
            assertEquals("Hardcover did not respond in time. Check your network and try again.", failure.message)
        }
        assertEquals(SourceFailure.Kind.NETWORK, HardcoverClient.unreachable(java.io.IOException("reset")).kind)
    }
    @Test fun `a rejected login and a missing permission read as on tvOS`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(401))
        try { client.verify(token); fail("Expected a rejection") } catch (failure: SourceFailure) {
            assertEquals("The Hardcover login is invalid or expired.", failure.message)
        }
        server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody("""{"errors":[{"message":"field 'me' not found in type: 'query_root'"}]}"""))
        try { client.verify(token); fail("Expected a denial") } catch (failure: SourceFailure) {
            assertEquals(SourceFailure.Kind.PERMISSION, failure.kind)
            assertEquals("Hardcover didn't give Bookworms permission to read your library. Disconnect Hardcover, then connect it again to allow it.", failure.message)
        }
    }
    @Test fun `redirect cannot send Hardcover authorization to another server`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(307).setHeader("Location", "https://elsewhere.invalid/graphql"))
        expectFailure(SourceFailure.Kind.NETWORK) { client.verify(token) }
        assertEquals(1, server.requestCount)
    }
}
