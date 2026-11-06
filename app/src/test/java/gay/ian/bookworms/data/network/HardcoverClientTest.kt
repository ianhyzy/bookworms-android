package gay.ian.bookworms.data.network

import gay.ian.bookworms.domain.OAuthPollResult
import gay.ian.bookworms.domain.RequestRecord
import gay.ian.bookworms.domain.SourceFailure
import gay.ian.bookworms.domain.place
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
    @Before fun setup() { server = MockWebServer(); server.start(); client = HardcoverClient(onRequest = { records.add(it) }, endpoint = "http://127.0.0.1:${server.port}/graphql", pacingMillis = 0, retryDelaysMillis = listOf(0, 0), retryJitterMillis = 0, coverLanguage = "en") }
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
        expectFailure(SourceFailure.Kind.INVALID_INPUT) { client.verify("legacy.token") }
        expectFailure(SourceFailure.Kind.INVALID_INPUT) { client.verify("hc_pat_x\r\nOther: injected") }
        assertEquals(1, server.requestCount)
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
        // Without dimensions every image ties, and the reader's edition is preferred.
        assertEquals("https://images.test/read.jpg", book.coverUrl)
        assertEquals(4.5, book.personalRating)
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
        fun event(id: Int, date: String) = "{\"id\":$id,\"created_at\":\"$date\",\"event\":\"RatingActivity\",\"user\":{\"id\":$id,\"username\":\"reader$id\"},\"data\":{\"rating\":5},\"book\":{\"id\":$id,\"title\":\"Book $id\"}}"
        enqueue("{\"activities\":[" + (1..20).joinToString(",") { event(it, "2026-01-01") } + "]}")
        enqueue("{\"activities\":[" + event(201, "2026-09-01") + "]}")
        val activities = client.activities(token, 999)
        assertEquals(20, activities.size)
        assertEquals(201L, activities.first().id)
        assertEquals(5, server.requestCount)
    }
    @Test fun `feed leaves out events without a book and keeps the newest event per book`() = runBlocking {
        enqueue("""{"followed_users":[{"followed_user":{"id":5,"username":"five"}}]}""")
        enqueue("""{"activities":[
          {"id":3,"created_at":"2026-09-03","event":"GoalActivity","user":{"id":5,"username":"five"},"data":{}},
          {"id":2,"created_at":"2026-09-02","event":"RatingActivity","user":{"id":5,"username":"five"},"data":{"rating":4},"book":{"id":7,"title":"Seven"}},
          {"id":1,"created_at":"2026-09-01","event":"RatingActivity","user":{"id":5,"username":"five"},"data":{"rating":2},"book":{"id":7,"title":"Seven"}}]}""")
        assertEquals(listOf(2L), client.activities(token, 999).map { it.id })
    }
    @Test fun `library leaves out Ignored books and keeps rereads, current reads and series`() = runBlocking {
        owner()
        enqueue("""{"user_books":[
          {"id":1,"status_id":6,"book":{"id":10,"title":"Ignored"}},
          {"id":2,"status_id":3,"book":{"id":20,"title":"Reread","book_series":[
              {"featured":false,"position":2,"series":{"id":300,"name":" Long Series ","books_count":30}},
              {"featured":true,"position":1,"series":{"id":301,"name":"Short","primary_books_count":3,"books_count":5}},
              {"featured":true,"position":1,"series":{"id":302,"name":"  "}}]},
            "user_book_reads":[{"finished_at":"2024-05-01"},{"finished_at":"2026-02-01"}]},
          {"id":3,"status_id":2,"book":{"id":30,"title":"Reading","pages":400},"edition":{"id":1,"pages":200,"audio_seconds":36000},
            "current_read":[{"started_at":"2026-09-01","progress_pages":50}]}]}""")
        val books = client.library(token).associateBy { it.id }
        assertNull(books[10])
        val reread = books.getValue(20)
        assertEquals(listOf("2026-02-01", "2024-05-01"), reread.finishedDates)
        assertEquals("2026-02-01", reread.finishedDate)
        assertEquals(2, reread.readCount)
        assertEquals(listOf(300L, 301L), reread.seriesMemberships.map { it.seriesId })
        assertEquals("Long Series", reread.seriesMemberships.first().name)
        assertEquals(301L, reread.seriesId)
        assertEquals(301L, reread.shownSeries?.seriesId)
        assertEquals("1 of 3", reread.shownSeries?.place())
        val reading = books.getValue(30)
        assertTrue(reading.isReading)
        assertEquals(0.25, reading.progress!!, 0.0001)
        assertEquals("2026-09-01", reading.startedDate)
        assertEquals(36000, reading.audioSeconds)
    }
    @Test fun `progress prefers percentage, then pages, then listening time, capped at one`() {
        fun read(json: String) = Json.parseToJsonElement(json).jsonObject
        assertEquals(0.4, HardcoverClient.progress(read("""{"progress":40,"progress_pages":1}"""), 100, null)!!, 0.0001)
        assertEquals(0.5, HardcoverClient.progress(read("""{"progress_pages":50,"edition":{"pages":100}}"""), 999, null)!!, 0.0001)
        assertEquals(1.0, HardcoverClient.progress(read("""{"progress_seconds":900}"""), null, 600)!!, 0.0001)
        assertNull(HardcoverClient.progress(read("""{"started_at":"2026-01-01"}"""), 100, 100))
        assertNull(HardcoverClient.progress(null, 100, 100))
    }
    @Test fun `series keep one most-read book per whole position and fall back to previous on a later failure`() = runBlocking {
        enqueue("""{"series":[{"id":1,"name":"One","book_series":[
          {"position":1,"book":{"id":11,"title":"First","release_year":2001,"image":{"url":"https://images.test/1.jpg"}}},
          {"position":1,"book":{"id":12,"title":"First, other edition"}},
          {"position":1.5,"book":{"id":13,"title":"Novella"}},
          {"position":2,"book":{"id":14,"title":"Second","image":{"url":"http://insecure.test/2.jpg"}}}]}]}""")
        server.enqueue(MockResponse().setResponseCode(400))
        val previous = listOf(gay.ian.bookworms.domain.SeriesInfo(60, "Kept"), gay.ian.bookworms.domain.SeriesInfo(999, "Dropped"))
        val series = client.series(token, (1L..60L).toSet(), previous)
        assertEquals(listOf(11L, 14L), series.first().books.map { it.id })
        assertNull(series.first().books.last().coverUrl)
        assertEquals(listOf(1L, 60L), series.map { it.id })
        val first = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        assertEquals(50, first["variables"]!!.jsonObject["ids"]!!.jsonArray.size)
    }
    @Test fun `block list pages completely and reviews exclude blocked readers`() = runBlocking {
        enqueue("{\"user_blocks\":[" + (1..100).joinToString(",") { "{\"blocked_user_id\":$it}" } + "]}")
        enqueue("""{"user_blocks":[{"blocked_user_id":101}]}""")
        assertEquals((1L..101L).toSet(), client.blocked(token, 5))
        server.takeRequest(); server.takeRequest()
        enqueue("""{"user_books":[]}""")
        client.reviews(token, 42, setOf(7L, 3L))
        val request = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        assertEquals(listOf(3, 7), request["variables"]!!.jsonObject["blocked"]!!.jsonArray.map { it.jsonPrimitive.int })
        assertTrue(request["query"]!!.jsonPrimitive.content.contains("_nin"))
    }
    @Test fun `only invalid_grant with 400 or 401 rejects a refresh token`() = runBlocking {
        fun reply(code: Int, error: String?) = server.enqueue(MockResponse().setResponseCode(code).setBody(error?.let { "{\"error\":\"$it\"}" } ?: "oops"))
        reply(400, "invalid_grant"); expectFailure(SourceFailure.Kind.AUTHENTICATION) { client.refreshOAuthToken("c", "hc_rt_a") }
        reply(401, "invalid_grant"); expectFailure(SourceFailure.Kind.AUTHENTICATION) { client.refreshOAuthToken("c", "hc_rt_a") }
        reply(400, "invalid_client"); expectFailure(SourceFailure.Kind.NETWORK) { client.refreshOAuthToken("c", "hc_rt_a") }
        reply(401, null); expectFailure(SourceFailure.Kind.NETWORK) { client.refreshOAuthToken("c", "hc_rt_a") }
        reply(503, "invalid_grant"); expectFailure(SourceFailure.Kind.NETWORK) { client.refreshOAuthToken("c", "hc_rt_a") }
        // Never retried: one request per attempt.
        assertEquals(5, server.requestCount)
    }
    @Test fun `revocation posts the refresh token once to the revoke endpoint`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(503))
        expectFailure(SourceFailure.Kind.NETWORK) { client.revokeOAuthToken("client", "hc_rt_spent") }
        val request = server.takeRequest()
        assertEquals("/oauth2/revoke", request.path)
        val body = request.body.readUtf8()
        assertTrue(body.contains("token=hc_rt_spent") && body.contains("token_type_hint=refresh_token") && body.contains("client_id=client"))
        assertEquals(1, server.requestCount)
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

    @Test fun `requestDeviceCode posts to oauth2 device endpoint with clientId and scopes`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody("""
            {
                "device_code": "dev-1234",
                "user_code": "USER-5678",
                "verification_uri": "https://hardcover.app/link",
                "verification_uri_complete": "https://hardcover.app/link?c=USER5678",
                "expires_in": 900,
                "interval": 5
            }
        """.trimIndent()))

        val auth = client.requestDeviceCode("test-client-id")
        assertEquals("dev-1234", auth.deviceCode)
        assertEquals("USER-5678", auth.userCode)
        assertEquals("https://hardcover.app/link", auth.verificationUri)
        assertEquals("https://hardcover.app/link?c=USER5678", auth.verificationUriComplete)
        assertEquals(900, auth.expiresIn)
        assertEquals(5, auth.interval)

        val request = server.takeRequest()
        assertEquals("/oauth2/device", request.path)
        assertEquals("POST", request.method)
        val body = request.body.readUtf8()
        assertTrue(body.contains("client_id=test-client-id"))
        assertTrue(body.contains("scope="))
    }

    @Test fun `pollDeviceToken handles pending slowdown and success`() = runBlocking {
        // Pending
        server.enqueue(MockResponse().setResponseCode(400).setHeader("Content-Type", "application/json")
            .setBody("""{"error":"authorization_pending"}"""))
        val pendingResult = client.pollDeviceToken("test-client-id", "dev-1234")
        assertTrue(pendingResult is OAuthPollResult.Pending)

        // Slow down
        server.enqueue(MockResponse().setResponseCode(400).setHeader("Content-Type", "application/json")
            .setBody("""{"error":"slow_down","interval":15}"""))
        val slowResult = client.pollDeviceToken("test-client-id", "dev-1234")
        assertTrue(slowResult is OAuthPollResult.SlowDown)
        assertEquals(15, (slowResult as OAuthPollResult.SlowDown).intervalSeconds)

        // Success
        server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json")
            .setBody("""
                {
                    "access_token": "hc_at_fixture_token",
                    "token_type": "Bearer",
                    "expires_in": 86400,
                    "refresh_token": "hc_rt_fixture_token",
                    "scope": "read:me:content read:library",
                    "created_at": 1720000000
                }
            """.trimIndent()))
        val successResult = client.pollDeviceToken("test-client-id", "dev-1234")
        assertTrue(successResult is OAuthPollResult.Success)
        val tokens = (successResult as OAuthPollResult.Success).tokens
        assertEquals("hc_at_fixture_token", tokens.accessToken)
        assertEquals("Bearer", tokens.tokenType)
        assertEquals(86400L, tokens.expiresIn)
        assertEquals("hc_rt_fixture_token", tokens.refreshToken)
    }

    @Test fun `refreshOAuthToken exchanges refresh_token for new access_token`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json")
            .setBody("""
                {
                    "access_token": "hc_at_new_token",
                    "token_type": "Bearer",
                    "expires_in": 86400,
                    "refresh_token": "hc_rt_new_token"
                }
            """.trimIndent()))

        val tokens = client.refreshOAuthToken("test-client-id", "hc_rt_old_token")
        assertEquals("hc_at_new_token", tokens.accessToken)
        assertEquals("hc_rt_new_token", tokens.refreshToken)

        val request = server.takeRequest()
        assertEquals("/oauth2/token", request.path)
        assertEquals("POST", request.method)
        val body = request.body.readUtf8()
        assertTrue(body.contains("grant_type=refresh_token"))
        assertTrue(body.contains("refresh_token=hc_rt_old_token"))
    }

    @Test fun `transient server errors retry twice then succeed`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(503))
        server.enqueue(MockResponse().setResponseCode(502))
        owner()
        assertEquals(9007199254740991L, client.verify(token).id)
        assertEquals(3, server.requestCount)
    }
    @Test fun `persistent server errors fail after three attempts`() = runBlocking {
        repeat(3) { server.enqueue(MockResponse().setResponseCode(500)) }
        expectFailure(SourceFailure.Kind.NETWORK) { client.verify(token) }
        assertEquals(3, server.requestCount)
    }
    @Test fun `short rate limit retries once`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "0"))
        owner()
        assertEquals(9007199254740991L, client.verify(token).id)
        assertEquals(2, server.requestCount)
    }
    @Test fun `authentication and permission failures never retry`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(401))
        expectFailure(SourceFailure.Kind.AUTHENTICATION) { client.verify(token) }
        server.enqueue(MockResponse().setResponseCode(403))
        expectFailure(SourceFailure.Kind.PERMISSION) { client.verify(token) }
        assertEquals(2, server.requestCount)
    }
    @Test fun `community reviews keep anonymous reviewers and hide unknown spoilers`() = runBlocking {
        enqueue("""{"user_books":[
          {"id":1,"rating":4.5,"review":"<p>Loved it</p>","review_has_spoilers":false,"likes_count":7,"user":{"id":3,"username":"reader3","name":"Jo"}},
          {"id":2,"review":"Twist ending","likes_count":-2,"user":null},
          {"id":3,"review":"   ","user":{"id":4,"username":"empty"}}]}""")
        val reviews = client.reviews(token, 42)
        assertEquals(2, reviews.size)
        assertEquals("Jo", reviews[0].reader.name)
        assertEquals(7, reviews[0].likes)
        assertFalse(reviews[0].review.spoiler)
        assertEquals("Hardcover reader", reviews[1].reader.name)
        assertEquals(0, reviews[1].likes)
        assertTrue("Unknown spoiler flags stay hidden", reviews[1].review.spoiler)
        assertTrue(server.takeRequest().body.readUtf8().contains("BookReviews"))
    }
    @Test fun `cover choice prefers portrait art and skips photos and foreign editions`() {
        val square = CoverImage("https://i.test/square.jpg", 600, 600)
        val small = CoverImage("https://i.test/small.jpg", 200, 300)
        val portrait = CoverImage("https://i.test/portrait.jpg", 800, 1200)
        val larger = CoverImage("https://i.test/larger.jpg", 1000, 1350)
        assertEquals(portrait.url, HardcoverClient.coverUrl(square, small, listOf(portrait)))
        // The reader's edition counts as 20% taller, so a slightly larger image does not replace it.
        assertEquals(portrait.url, HardcoverClient.coverUrl(portrait, null, listOf(larger)))
        assertEquals(larger.url, HardcoverClient.coverUrl(small, null, listOf(larger)))
        // A reader's edition in another language loses its preference to an eligible cover.
        assertEquals(larger.url, HardcoverClient.coverUrl(portrait, larger, editionInLanguage = false))
        // With no portrait candidate, the largest square image of at least 300px is used.
        assertEquals(square.url, HardcoverClient.coverUrl(square, small))
    }
}
