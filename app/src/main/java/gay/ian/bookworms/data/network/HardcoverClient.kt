package gay.ian.bookworms.data.network

import gay.ian.bookworms.domain.Activity
import gay.ian.bookworms.domain.Book
import gay.ian.bookworms.domain.CommunityReview
import gay.ian.bookworms.domain.HardcoverGateway
import gay.ian.bookworms.domain.RatedBook
import gay.ian.bookworms.domain.Reader
import gay.ian.bookworms.domain.Review
import gay.ian.bookworms.domain.SeriesInfo
import gay.ian.bookworms.domain.SeriesMembership
import gay.ian.bookworms.domain.SourceFailure
import gay.ian.bookworms.domain.UNKNOWN_AUTHOR
import gay.ian.bookworms.domain.textOrder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.random.Random
import java.util.Locale
import kotlin.math.roundToInt

/** Owns read-only documents, a shared pacing budget, and strict complete-snapshot decoding. */
class HardcoverClient(
    client: OkHttpClient = OkHttpClient(),
    endpoint: String = "https://api.hardcover.app/v1/graphql",
    private val pacingMillis: Long = 1100,
    /** Waits before the second and third attempts after a failure that may pass. */
    private val retryDelaysMillis: List<Long> = listOf(2_000, 4_000),
    /** The TV's language as an ISO 639-1 code; other editions' covers are considered only in it. */
    private val language: String = Locale.getDefault().toLanguageTag().substringBefore('-').lowercase().ifBlank { "en" },
    /**
     * The token to send in place of `token`: the replacement when a renewal already replaced it, so
     * later requests of a sync skip a token Hardcover rejected. `HardcoverSession.latest` owns that record.
     */
    private val latest: (token: String) -> String = { it },
    /**
     * Called when Hardcover rejects a token: HTTP 401, a GraphQL `invalid-jwt` or `invalid-headers`
     * error, which Hasura sends with HTTP 200, or no account for the token. Returns a renewed token
     * to retry the request with once, or `null` to fail with [SourceFailure.Kind.AUTHENTICATION].
     */
    private val renew: suspend (rejected: String) -> String? = { null },
) : HardcoverGateway {
    private val http = client.noRedirects()
    private val endpoint = hardcoverUrl(endpoint)
    private val json = Json { ignoreUnknownKeys = true }
    private val mutex = Mutex()
    private var retryAt = 0L
    private var nextRequestAt = 0L

    override suspend fun verify(token: String): Reader {
        // Hasura can treat a token it no longer accepts as an anonymous request with no account.
        val profiles = request(ACCOUNT, buildJsonObject {}, token) { if (it.requiredArray("me").isEmpty()) throw unverified() }.requiredArray("me")
        if (profiles.size != 1) throw unverified()
        return reader(profiles.single().requiredObject())
    }

    override suspend fun library(token: String, previous: List<Book>): List<Book> {
        val owner = verify(token)
        val saved = previous.associateBy { it.id }
        val books = linkedMapOf<Long, Book>()
        pages(LIBRARY, owner.id, token, maximumPages = 100, language = language) { row ->
            // Status 6 is Hardcover's Ignored shelf: books the reader chose never to see.
            if (row.int("status_id") == 6) return@pages
            val book = libraryBook(row, language, own = true, saved)
            val earlier = books[book.id]
            if (earlier == null || (book.finishedDate ?: "") > (earlier.finishedDate ?: "")) books[book.id] = book
        }
        return books.values.sortedWith(compareByDescending<Book> { it.finishedDate ?: "" }.thenByDescending { it.id })
    }

    override suspend fun owner(token: String): Reader? =
        request(OWNER, buildJsonObject {}, token).requiredArray("me").singleOrNull()?.requiredObject()?.let(::reader)

    override suspend fun following(token: String, ownerId: Long): List<Reader> {
        requireIdentity(ownerId)
        val blocked = blockedReaders(token, ownerId)
        val readers = linkedMapOf<Long, Reader>()
        pages(FOLLOWING, ownerId, token, field = "followed_users") { row ->
            val profile = row.obj("followed_user")?.let(::profile) ?: return@pages
            if (profile.id !in blocked) readers[profile.id] = profile
        }
        return readers.values.sortedWith(compareBy<Reader, String>(textOrder()) { it.name }.thenBy { it.id })
    }

    /**
     * Readers `ownerId` blocked on Hardcover. Every view of other readers' content leaves them out,
     * so callers let a failure propagate rather than show unfiltered content. The list is never saved.
     */
    private suspend fun blockedReaders(token: String, ownerId: Long): Set<Long> {
        requireIdentity(ownerId)
        val ids = hashSetOf<Long>()
        pages(BLOCKED, ownerId, token, field = "user_blocks") { row -> row.long("blocked_user_id")?.let(ids::add) }
        return ids
    }

    /** Reads the latest 100 events per group of up to 200 readers, so keeping one event per book rarely leaves fewer than 20. */
    override suspend fun activities(token: String, readers: List<Long>): List<Activity> {
        val activities = linkedMapOf<Long, Activity>()
        readers.chunked(200).forEach { chunk ->
            coroutineContext.ensureActive()
            val data = request(FEED, buildJsonObject { put("users", JsonArray(chunk.map { JsonPrimitive(it) })); put("language", language) }, token)
            data.requiredArray("activities").forEach { value ->
                val row = value.requiredObject()
                val reader = row.obj("user")?.let(::profile) ?: return@forEach
                val payload = row["data"]
                val status = payload.findValue("statusId")?.primitiveInt() ?: payload.findValue("status_id")?.primitiveInt()
                val progress = payload.findValue("progress")?.primitiveDouble()?.takeIf { it in 0.0..100.0 }
                val event = row.string("event").orEmpty()
                val summary = when {
                    event.contains("review", ignoreCase = true) -> "Reviewed a book"
                    event.contains("list", ignoreCase = true) -> "Updated a reading list"
                    event == "UserBookActivity" && status == 2 && progress != null -> "Reading progress: ${progress.toInt()}%"
                    status != null -> mapOf(1 to "Wants to read", 2 to "Is reading", 3 to "Finished reading", 4 to "Paused reading", 5 to "Did not finish")[status] ?: "Updated a book"
                    event.contains("rating", ignoreCase = true) -> "Rated a book"
                    else -> "Shared a reading update"
                }
                val reviewText = payload.findValue("review")?.primitiveString() ?: payload.findValue("reviewSlate").plainText()
                val spoiler = (payload.findValue("reviewHasSpoilers") ?: payload.findValue("review_has_spoilers"))?.primitiveBoolean() ?: true
                // A feed book has no reader edition; its cover comes from the default image or editions in the TV's language.
                val feedBook = row.obj("book")?.let { source ->
                    val covers = coverUrls(null, source.obj("image"), others = source.array("editions").orEmpty().mapNotNull { (it as? JsonObject)?.obj("image") })
                    book(source).copy(coverUrl = covers.first, alternateCoverUrl = covers.second)
                }
                val activity = Activity(row.requiredLong("id"), reader, feedBook, summary,
                    row.string("created_at").orEmpty(), payload.findValue("rating")?.primitiveDouble()?.takeIf { it in 0.0..5.0 },
                    row.int("likes_count")?.coerceAtLeast(0), cleanReview(reviewText)?.let { Review(it, spoiler) })
                activities[activity.id] = activity
            }
        }
        // Events without a book, such as reading goals, have nothing to show on a card.
        return activities.values.filter { it.book != null }.sortedWith(compareByDescending<Activity> { it.createdAt }.thenByDescending { it.id })
            .distinctBy { it.book?.id }.take(20)
    }

    override suspend fun ratedBooks(token: String, readerId: Long): List<RatedBook> {
        requireIdentity(readerId)
        val books = linkedMapOf<Long, RatedBook>()
        pages(SOCIAL_LIBRARY, readerId, token, language = language) { row ->
            // A book on the Ignored shelf isn't a read to compare or recommend.
            if (row.int("status_id") == 6) return@pages
            val book = libraryBook(row, language)
            val review = cleanReview(row.string("review"))?.let { Review(it, row.boolean("review_has_spoilers") ?: true) }
            val value = RatedBook(book, book.personalRating, review, book.finishedDate, row.int("likes_count")?.coerceAtLeast(0))
            val previous = books[book.id]
            if (previous == null || (value.readAt ?: "") >= (previous.readAt ?: "")) books[book.id] = value
        }
        return books.values.sortedBy { it.book.id }
    }

    override suspend fun ignoredBooks(token: String, ownerId: Long): Set<Long> {
        requireIdentity(ownerId)
        val ids = hashSetOf<Long>()
        pages(IGNORED, ownerId, token) { row -> row.long("book_id")?.let(ids::add) }
        return ids
    }

    /** Requests are paced by the shared budget like library pages. */
    override suspend fun series(token: String, ids: Set<Long>, previous: List<SeriesInfo>?): List<SeriesInfo> {
        val fetched = mutableListOf<SeriesInfo>()
        val batches = ids.sorted().chunked(50)
        batches.forEachIndexed { index, chunk ->
            coroutineContext.ensureActive()
            try {
                fetched += request(SERIES, buildJsonObject { put("ids", JsonArray(chunk.map { JsonPrimitive(it) })) }, token)
                    .requiredArray("series").mapNotNull { normalizeSeries(it.requiredObject()) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                if (index == 0) throw failure
                val remaining = batches.drop(index).flatten().toSet()
                return fetched + previous.orEmpty().filter { it.id in remaining }
            }
        }
        return fetched
    }

    override suspend fun reviews(token: String, bookId: Long, ownerId: Long): List<CommunityReview> {
        requireIdentity(bookId)
        val blocked = blockedReaders(token, ownerId)
        // A review whose profile Hardcover withholds, or returns only in part, shows anonymously.
        val anonymous = Reader(0, "reader", "Hardcover reader")
        // Excluding blocked readers in the query keeps them from taking any of the 50 places.
        val variables = buildJsonObject { put("book", bookId); put("blocked", JsonArray(blocked.sorted().map { JsonPrimitive(it) })) }
        return request(BOOK_REVIEWS, variables, token).requiredArray("user_books").mapNotNull { value ->
            val row = value as? JsonObject ?: return@mapNotNull null
            val id = (row["id"] as? JsonPrimitive)?.longOrNull ?: return@mapNotNull null
            val text = cleanReview(row.string("review")) ?: return@mapNotNull null
            // `user_id` identifies the reviewer even when Hardcover withholds the profile. This check
            // also covers a blocked reviewer the query filter missed, such as one with a null `user_id`.
            val reviewer = row.long("user_id") ?: row.obj("user")?.long("id")
            if (reviewer != null && reviewer in blocked) return@mapNotNull null
            val reader = runCatching { row.obj("user")?.let(::profile) }.getOrNull() ?: anonymous
            CommunityReview(id, reader, row.double("rating")?.takeIf { it in 0.0..5.0 }, text, row.boolean("review_has_spoilers") ?: true, row.int("likes_count")?.coerceAtLeast(0) ?: 0)
        }
    }

    private suspend fun pages(query: String, user: Long, token: String, field: String = "user_books", maximumPages: Int = 1000, language: String? = null, consume: (JsonObject) -> Unit) {
        val seen = hashSetOf<Long>()
        repeat(maximumPages) { page ->
            coroutineContext.ensureActive()
            val rows = request(query, buildJsonObject { put("user", user); put("offset", page * 100); language?.let { put("language", it) } }, token).requiredArray(field)
            if (rows.size > 100) throw invalid()
            rows.forEach { value ->
                val row = value.requiredObject()
                if (!seen.add(row.requiredLong("id"))) throw SourceFailure(SourceFailure.Kind.INVALID_DATA, "The library changed while loading. Refresh again to obtain a complete snapshot.")
                consume(row)
            }
            if (rows.size < 100) return
        }
        throw SourceFailure(SourceFailure.Kind.INVALID_DATA, "The library exceeded the supported pagination limit. Saved books are unchanged.")
    }

    /** A failure that may pass: `waitMillis` is the rate limit's wait, or `null` to use [retryDelaysMillis]. */
    private class Transient(val failure: SourceFailure, val waitMillis: Long? = null) : Exception()

    /**
     * Sends a query, retrying failures that may pass. Server errors, timeouts, and dropped
     * connections retry after about 2 and then 4 seconds, with up to a second of jitter so
     * concurrent requests don't retry in lockstep. A rate limit retries once its Retry-After passes
     * if that is at most 30 seconds away; a longer limit ends the request. A rejected token, from
     * Hardcover or from `check`, is renewed once through [renew].
     */
    private suspend fun request(query: String, variables: JsonObject, token: String, check: (JsonObject) -> Unit = {}): JsonObject {
        var attempt = 0
        var current = latest(token)
        var renewed = false
        while (true) {
            try { return requestOnce(query, variables, current).also(check) }
            catch (retry: Transient) {
                if (attempt >= retryDelaysMillis.size) throw retry.failure
                val wait = retry.waitMillis ?: (retryDelaysMillis[attempt] + if (retryDelaysMillis[attempt] > 0) Random.nextLong(1_000) else 0)
                attempt++
                delay(wait)
            } catch (rejected: SourceFailure) {
                if (rejected.kind != SourceFailure.Kind.AUTHENTICATION || renewed) throw rejected
                renewed = true
                current = renew(current)?.takeIf { it != current } ?: throw rejected
            }
        }
    }

    private suspend fun requestOnce(query: String, variables: JsonObject, token: String): JsonObject = withContext(Dispatchers.IO) {
        mutex.withLock {
            var now = System.currentTimeMillis()
            if (now < retryAt) throw SourceFailure(SourceFailure.Kind.RATE_LIMIT, "Hardcover is limiting requests. Retry later.")
            delay((nextRequestAt - now).coerceAtLeast(0))
            now = System.currentTimeMillis()
            nextRequestAt = now + pacingMillis.coerceAtLeast(0)
            coroutineContext.ensureActive()
            val body = buildJsonObject { put("query", query); put("variables", variables) }.toString().toRequestBody("application/json".toMediaType())
            val request = Request.Builder().url(endpoint).post(body).header("Authorization", "Bearer $token")
                .header("User-Agent", HARDCOVER_USER_AGENT).build()
            try {
                http.newCall(request).awaitResponse().use { response ->
                    when (response.code) {
                        401 -> throw SourceFailure(SourceFailure.Kind.AUTHENTICATION, SourceFailure.REJECTED_HARDCOVER_LOGIN)
                        403 -> throw SourceFailure(SourceFailure.Kind.PERMISSION, "Hardcover denied access to this request. Your saved shelf is unchanged.")
                        429 -> {
                            val wait = retryDelayMillis(response.header("Retry-After"), System.currentTimeMillis())
                            retryAt = System.currentTimeMillis() + wait
                            val limited = SourceFailure(SourceFailure.Kind.RATE_LIMIT, "Hardcover is limiting requests. Retry later.")
                            if (wait <= 30_000) throw Transient(limited, wait) else throw limited
                        }
                    }
                    if (response.code in 500..599) throw Transient(SourceFailure(SourceFailure.Kind.NETWORK, "Hardcover could not complete the request (HTTP ${response.code})."))
                    if (response.code != 200) throw SourceFailure(SourceFailure.Kind.NETWORK, "Hardcover could not complete the request (HTTP ${response.code}).")
                    // A connection that drops while the body is read throws IOException, which retries below.
                    val text = response.boundedBody(8_000_000)
                    val envelope = (try { json.parseToJsonElement(text) } catch (_: SerializationException) { throw invalid() }).requiredObject()
                    val errors = envelope.array("errors")
                    if (!errors.isNullOrEmpty()) {
                        if (errors.any { (it as? JsonObject)?.obj("extensions")?.string("code") in REJECTED_TOKEN_CODES })
                            throw SourceFailure(SourceFailure.Kind.AUTHENTICATION, SourceFailure.REJECTED_HARDCOVER_LOGIN)
                        val permission = errors.any { error -> error.requiredObject().string("message").orEmpty().let { it.contains("permission", true) || it.contains("scope", true) || it.contains("not found in type", true) } }
                        throw SourceFailure(if (permission) SourceFailure.Kind.PERMISSION else SourceFailure.Kind.INVALID_DATA,
                            if (permission) PERMISSION_MESSAGE else "Hardcover did not return a complete result. Saved books are unchanged.")
                    }
                    envelope.requiredObject("data")
                }
            } catch (failure: IOException) {
                coroutineContext.ensureActive()
                throw Transient(unreachable(failure))
            }
        }
    }

    companion object {
        /**
         * A missing permission. The login still works, so Settings → Sources shows **Disconnect
         * Hardcover**, and connecting again asks for every permission.
         */
        internal const val PERMISSION_MESSAGE = "Hardcover didn't give Bookworms permission to read your library. Disconnect Hardcover, then connect it again to allow it."

        internal const val TIMEOUT_MESSAGE = "Hardcover did not respond in time. Check your network and try again."

        /** A failed connection: a timeout, which OkHttp reports as an interrupted read, or any other. */
        internal fun unreachable(failure: IOException) = if (failure is java.io.InterruptedIOException)
            SourceFailure(SourceFailure.Kind.TIMEOUT, TIMEOUT_MESSAGE)
            else SourceFailure(SourceFailure.Kind.NETWORK, "Hardcover could not be reached. Check your connection.")
        /** `token`, or `null` when it can't go in an Authorization header. OAuth tokens have no fixed prefix, so only header-unsafe text is rejected. */
        fun headerSafeToken(token: String): String? =
            token.takeUnless { it.isEmpty() || it.any { c -> c.isWhitespace() || c.isISOControl() } || it.length > 8192 }
        /** Hasura's GraphQL error codes for a token it doesn't accept. */
        private val REJECTED_TOKEN_CODES = setOf("invalid-jwt", "invalid-headers")
        private fun unverified() = SourceFailure(SourceFailure.Kind.AUTHENTICATION, "Hardcover could not verify this account.")
        private fun requireIdentity(id: Long) { if (id <= 0) throw invalid() }
        /**
         * A profile a social query returned, or `null` when Hardcover withholds it, as it can for
         * private accounts: a profile without a username. Following and the feed leave those readers out.
         */
        private fun profile(row: JsonObject): Reader? = row.string("username")?.takeIf { it.isNotBlank() }?.let { reader(row) }
        private fun reader(row: JsonObject): Reader {
            val username = row.string("username")
            // A blank name counts as none. Only the signed-in reader's own row can lack a username, and plain "Reader" names it then.
            val name = row.string("name")?.takeIf { it.isNotBlank() } ?: username?.let(Reader::handle) ?: "Reader"
            return Reader(row.requiredLong("id"), username ?: "Reader", name, safeImage(row.obj("image")))
        }
        private fun book(row: JsonObject): Book {
            val authors = row.array("cached_contributors").orEmpty().map { it.requiredObject() }
                .filter { it.string("contribution") == null || it.string("contribution") == "Author" }
                .mapNotNull { it.obj("author")?.string("name")?.collapseWhitespace()?.takeIf(String::isNotEmpty) }.distinct().joinToString(", ").ifBlank { UNKNOWN_AUTHOR }
            val genres = row.obj("cached_tags")?.array("Genre").orEmpty().map { it.requiredObject() }
                .filter { (it.double("spoilerRatio") ?: 0.0) < 0.2 && it.string("tag") !in listOf("Fiction", "Nonfiction") }
                .sortedByDescending { it.int("count") ?: 0 }.mapNotNull { it.string("tag") }
            val distribution = IntArray(10)
            row.array("ratings_distribution").orEmpty().forEach { value ->
                val bucket = value.requiredObject(); val rating = bucket.double("rating"); val count = bucket.int("count")
                if (rating != null && rating in 0.5..5.0 && count != null && count >= 0) distribution[(rating * 2).roundToInt() - 1] = count
            }
            return Book(row.requiredLong("id"), row.string("title") ?: "Untitled", authors, cleanReview(row.string("description")), row.obj("image")?.takeIf(::isCover)?.let(::safeImage),
                // Hardcover reports 0 for a book nobody has rated.
                communityRating = row.double("rating")?.takeIf { it > 0 && it <= 5 }, ratingsCount = row.int("ratings_count")?.takeIf { it >= 0 },
                ratingDistribution = if (row.array("ratings_distribution") == null) emptyList() else distribution.toList(),
                pageCount = row.int("pages")?.takeIf { it > 0 }, publicationYear = row.int("release_year"), genres = genres)
        }
        /**
         * `own` marks the signed-in reader's library; only its rows carry Currently Reading status
         * and progress. `previous` holds the account's books from its last sync, by ID, whose covers
         * stay unless [coverUrls] finds an upgrade.
         */
        private fun libraryBook(row: JsonObject, language: String, own: Boolean = false, previous: Map<Long, Book> = emptyMap()): Book {
            val source = row.requiredObject("book")
            val read = row.array("user_book_reads")?.firstOrNull()?.requiredObject()
            val edition = read?.obj("edition") ?: row.obj("edition")
            // Only the signed-in reader's library asks for every finished read.
            val finishes = row.array("finished_reads")?.mapNotNull { (it as? JsonObject)?.string("finished_at") }?.sortedDescending()?.takeIf { it.isNotEmpty() }
            val finished = finishes?.first() ?: read?.string("finished_at") ?: row.string("last_read_date")
            val covers = coverUrls(
                edition?.obj("image"), source.obj("image"),
                others = source.array("editions").orEmpty().mapNotNull { (it as? JsonObject)?.obj("image") },
                editionInLanguage = edition?.obj("language")?.string("code2")?.equals(language, ignoreCase = true) ?: true,
                previous = previous[source.requiredLong("id")]?.let { it.coverUrl to it.alternateCoverUrl },
            )
            // Status 2 is Hardcover's Currently Reading shelf.
            val reading = own && row.int("status_id") == 2
            val current = if (reading) row.array("current_read")?.firstOrNull() as? JsonObject else null
            return book(source).copy(
                coverUrl = covers.first, alternateCoverUrl = covers.second,
                pageCount = edition?.int("pages")?.takeIf { it > 0 } ?: source.int("pages")?.takeIf { it > 0 },
                format = edition?.obj("reading_format")?.string("format"), finishedDate = finished, finishedDates = finishes,
                personalRating = row.double("rating")?.takeIf { it in 0.0..5.0 },
                isRead = row.int("status_id") == 3 || finished != null,
                audioSeconds = edition?.int("audio_seconds")?.takeIf { it > 0 },
                isReading = reading, startedDate = current?.string("started_at"),
                progress = progress(current, row.obj("edition")?.int("pages") ?: source.int("pages"), row.obj("edition")?.int("audio_seconds")),
                seriesMemberships = memberships(source.array("book_series").orEmpty().mapNotNull { it as? JsonObject }),
            )
        }

        /**
         * A series' main books: Hardcover's primary book count, else its total when it has none, as
         * on tvOS; `null` when that count isn't positive.
         */
        private fun seriesSize(series: JsonObject) =
            (series.int("primary_books_count") ?: series.int("books_count"))?.takeIf { it > 0 }

        /** Every named series of a book, once each in Hardcover's order. */
        private fun memberships(rows: List<JsonObject>): List<SeriesMembership> = rows.mapNotNull { row ->
            val series = row.obj("series") ?: return@mapNotNull null
            val id = series.long("id") ?: return@mapNotNull null
            val name = series.string("name")?.collapseWhitespace()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            SeriesMembership(id, name, row.double("position")?.takeIf { it.isFinite() && it >= 0 }, row.boolean("featured") == true,
                row.boolean("compilation") == true, seriesSize(series))
        }.distinctBy { it.seriesId }

        /**
         * The fraction of a current read completed, from 0 to 1, or `null` when it records no
         * progress. Hardcover's percentage wins; otherwise pages, then listening seconds, are divided
         * by the read's edition length, falling back to the library edition's `pages` or `audioSeconds`.
         */
        internal fun progress(read: JsonObject?, pages: Int?, audioSeconds: Int?): Double? {
            if (read == null) return null
            val edition = read.obj("edition")
            fun part(done: Double?, total: Int?) = done?.let { value -> total?.takeIf { it > 0 }?.let { value / it } }
            val fraction = read.double("progress")?.div(100)
                ?: part(read.double("progress_pages"), edition?.int("pages") ?: pages)
                ?: part(read.double("progress_seconds"), edition?.int("audio_seconds") ?: audioSeconds)
            return fraction?.takeIf { it.isFinite() }?.coerceIn(0.0, 1.0)
        }

        /**
         * Keeps one book per whole-number position: the first, which the query orders most read.
         * Companion works, empty rows, and non-HTTPS covers are left out; a series without a name is skipped.
         */
        internal fun normalizeSeries(row: JsonObject): SeriesInfo? {
            val id = row.requiredLong("id")
            val name = row.string("name")?.takeIf { it.isNotBlank() } ?: return null
            val seen = hashSetOf<Double>()
            val books = row.array("book_series").orEmpty().mapNotNull { value ->
                val entry = value as? JsonObject ?: return@mapNotNull null
                val position = entry.double("position")?.takeIf { it >= 0 && it % 1.0 == 0.0 } ?: return@mapNotNull null
                val book = entry.obj("book") ?: return@mapNotNull null
                if (!seen.add(position)) return@mapNotNull null
                SeriesInfo.SeriesBook(book.requiredLong("id"), book.string("title") ?: "Untitled", position, book.int("release_year"), safeImage(book.obj("image")))
            }
            return SeriesInfo(id, name, books)
        }
        /** The reported height, in pixels, below which a saved cover counts as low quality and may be replaced by a sharper one. */
        internal const val LOW_QUALITY_COVER_HEIGHT = 1000

        /**
         * The preferred cover and a fallback, as tvOS's `HardcoverClient.coverURLs` chooses them, so
         * both apps show the same cover.
         *
         * `previous` holds the covers the book had in the account's last sync. They stay, so cached
         * images keep matching even when the reader's edition changes, unless an upgrade applies:
         * this sync's candidates include the previous preferred cover with a reported height below
         * [LOW_QUALITY_COVER_HEIGHT], and the new choice reports a height of at least that. A cover
         * without a reported height is never replaced and never replaces another. Without
         * `previous`, or without a previous preferred cover, the new choice is used.
         */
        internal fun coverUrls(
            edition: JsonObject?, book: JsonObject?, others: List<JsonObject> = emptyList(),
            editionInLanguage: Boolean = true, previous: Pair<String?, String?>? = null,
        ): Pair<String?, String?> {
            val choice = bestCoverUrls(edition, book, others, editionInLanguage)
            val kept = previous?.first ?: return choice
            val candidates = listOfNotNull(edition, book) + others
            fun height(url: String?) = url?.let { wanted -> candidates.filter { safeImage(it) == wanted }.mapNotNull { it.int("height") }.maxOrNull() }
            val old = height(kept)
            val new = height(choice.first)
            return if (old != null && old < LOW_QUALITY_COVER_HEIGHT && new != null && new >= LOW_QUALITY_COVER_HEIGHT) choice else previous
        }

        /**
         * The best covers among this sync's candidates: the reader's edition, the book's default
         * image, and `others`, the book's most-read editions in the TV's language. Portrait shapes
         * beat other shapes, then height wins; the reader's edition scores as if 20% taller, so it
         * wins unless another image is clearly sharper, and ties keep it. A reader's edition in
         * another language is used only when no other image can serve. With no portrait-shaped
         * cover, the largest square image of at least 300 pixels is used rather than no cover.
         */
        private fun bestCoverUrls(edition: JsonObject?, book: JsonObject?, others: List<JsonObject>, editionInLanguage: Boolean): Pair<String?, String?> {
            if (!editionInLanguage && edition != null) {
                bestCoverUrls(null, book, others, editionInLanguage = true).takeIf { it.first != null }?.let { return it }
            }
            val candidates = (listOfNotNull(edition, book) + others).filter { safeImage(it) != null }.distinctBy { safeImage(it) }
            fun score(image: JsonObject): Double {
                val width = image.int("width") ?: return 0.0
                val height = image.int("height") ?: return 0.0
                if (width <= 0 || height <= 0) return 0.0
                val ratio = width.toDouble() / height
                val boost = if (image === edition) 1.2 else 1.0
                return (if (ratio in 0.5..0.82) 1_000_000.0 else 0.0) + minOf(height * boost, 2400.0) * 100 - abs(ratio - 0.67) * 1000
            }
            val covers = candidates.filter(::isCover)
            val best = covers.maxByOrNull(::score) ?: return candidates.filter { image ->
                val width = image.int("width"); val height = image.int("height")
                width != null && height != null && minOf(width, height) >= 300
            }.maxByOrNull { it.int("height") ?: 0 }.let { safeImage(it) to null }
            return safeImage(best) to safeImage(covers.firstOrNull { safeImage(it) != safeImage(best) })
        }

        /**
         * Whether an image can serve as a cover: a safe HTTPS URL, at least 300 pixels on its shorter side,
         * and not nearly square. Smaller or square images are usually author photos or audiobook art.
         * Images without dimensions pass.
         */
        internal fun isCover(image: JsonObject): Boolean {
            if (safeImage(image) == null) return false
            val width = image.int("width") ?: return true
            val height = image.int("height") ?: return true
            return minOf(width, height) >= 300 && abs(width.toDouble() / maxOf(1, height) - 1) > 0.03
        }

        private fun safeImage(image: JsonObject?) = image?.string("url")?.toHttpUrlOrNull()?.takeIf { it.isSafeHttps() }?.toString()
        private val ACCOUNT = "query ShelfAccount { me { id } }"
        private val OWNER = "query SocialOwner { me { id username name image { url } } }"
        private val LIBRARY = """
            query ShelfLibrary(${ '$' }user: Int!, ${ '$' }offset: Int!, ${ '$' }language: String!) {
              user_books(where: {user_id: {_eq: ${ '$' }user}}, order_by: {id: asc}, limit: 100, offset: ${ '$' }offset) {
                id last_read_date rating status_id
                book { id title description pages release_year cached_contributors cached_tags rating ratings_count ratings_distribution image { url width height }
                  book_series { featured position compilation series { id name books_count primary_books_count } }
                  editions(where: {image_id: {_is_null: false}, _or: [{language_id: {_is_null: true}}, {language: {code2: {_eq: ${ '$' }language}}}]},
                    order_by: {users_count: desc}, limit: 5) { image { url width height } } }
                edition { id pages audio_seconds image { url width height } reading_format { format } language { code2 } }
                user_book_reads(where: {finished_at: {_is_null: false}}, order_by: [{finished_at: desc}, {id: desc}], limit: 1) {
                  finished_at edition { id pages audio_seconds image { url width height } reading_format { format } language { code2 } }
                }
                finished_reads: user_book_reads(where: {finished_at: {_is_null: false}}, order_by: [{finished_at: desc}, {id: desc}]) { finished_at }
                current_read: user_book_reads(where: {finished_at: {_is_null: true}}, order_by: [{id: desc}], limit: 1) {
                  started_at progress progress_pages progress_seconds edition { pages audio_seconds }
                }
              }
            }
        """.trimIndent()
        private val SERIES = """
            query ShelfSeries(${ '$' }ids: [Int!]!) {
              series(where: {id: {_in: ${ '$' }ids}}) {
                id name
                book_series(where: {position: {_is_null: false}}, order_by: [{position: asc}, {book: {users_count: desc}}]) {
                  position book { id title release_year image { url width height } }
                }
              }
            }
        """.trimIndent()
        private val BOOK_REVIEWS = """
            query BookReviews(${ '$' }book: Int!, ${ '$' }blocked: [Int!]!) {
              user_books(where: {book_id: {_eq: ${ '$' }book}, has_review: {_eq: true}, user_id: {_nin: ${ '$' }blocked}},
                order_by: [{likes_count: desc}, {reviewed_at: desc_nulls_last}], limit: 50) {
                id rating review review_has_spoilers likes_count user_id user { id username name image { url } }
              }
            }
        """.trimIndent()
        /** Selects the block's own `id`, the order column, so pagination can detect a list that changes while loading. */
        private val BLOCKED = """
            query SocialBlocked(${ '$' }user: Int!, ${ '$' }offset: Int!) {
              user_blocks(where: {user_id: {_eq: ${ '$' }user}}, order_by: {id: asc}, limit: 100, offset: ${ '$' }offset) {
                id blocked_user_id
              }
            }
        """.trimIndent()
        /** Selects the follow's own `id`, the order column, so pagination can detect a list that changes while loading. */
        private val FOLLOWING = """
            query SocialFollowing(${ '$' }user: Int!, ${ '$' }offset: Int!) {
              followed_users(where: {user_id: {_eq: ${ '$' }user}}, order_by: {id: asc}, limit: 100, offset: ${ '$' }offset) {
                id followed_user { id username name image { url } }
              }
            }
        """.trimIndent()
        private val FEED = """
            query SocialFeed(${ '$' }users: [Int!]!, ${ '$' }language: String!) {
              activities(where: {user_id: {_in: ${ '$' }users}}, order_by: [{created_at: desc}, {id: desc}], limit: 100) {
                id created_at event data likes_count user { id username name image { url } }
                book { id title description pages release_year cached_contributors cached_tags rating ratings_count ratings_distribution image { url width height }
                  editions(where: {image_id: {_is_null: false}, _or: [{language_id: {_is_null: true}}, {language: {code2: {_eq: ${ '$' }language}}}]},
                    order_by: {users_count: desc}, limit: 5) { image { url width height } } }
              }
            }
        """.trimIndent()
        /** Selects the row's own `id`, the order column, so pagination can detect a shelf that changes while loading. */
        private val IGNORED = """
            query SocialIgnored(${ '$' }user: Int!, ${ '$' }offset: Int!) {
              user_books(where: {user_id: {_eq: ${ '$' }user}, status_id: {_eq: 6}}, order_by: {id: asc}, limit: 100, offset: ${ '$' }offset) {
                id book_id
              }
            }
        """.trimIndent()
        private val SOCIAL_LIBRARY = """
            query SocialLibrary(${ '$' }user: Int!, ${ '$' }offset: Int!, ${ '$' }language: String!) {
              user_books(where: {user_id: {_eq: ${ '$' }user}, _or: [{rating: {_is_null: false}}, {last_read_date: {_is_null: false}}, {status_id: {_eq: 3}}]},
                order_by: {id: asc}, limit: 100, offset: ${ '$' }offset) {
                id rating review review_has_spoilers last_read_date status_id likes_count
                book { id title description pages release_year cached_contributors cached_tags rating ratings_count ratings_distribution image { url width height }
                  editions(where: {image_id: {_is_null: false}, _or: [{language_id: {_is_null: true}}, {language: {code2: {_eq: ${ '$' }language}}}]},
                    order_by: {users_count: desc}, limit: 5) { image { url width height } } }
                edition { id pages image { url width height } reading_format { format } language { code2 } }
                user_book_reads(where: {finished_at: {_is_null: false}}, order_by: [{finished_at: desc}, {id: desc}], limit: 1) {
                  finished_at edition { id pages image { url width height } reading_format { format } language { code2 } }
                }
              }
            }
        """.trimIndent()
    }
}

private fun invalid() = SourceFailure(SourceFailure.Kind.INVALID_DATA, "Hardcover returned an incomplete or invalid result. Saved books are unchanged.")
private fun JsonElement.requiredObject(): JsonObject = this as? JsonObject ?: throw invalid()
private fun JsonObject.requiredObject(key: String) = this[key]?.requiredObject() ?: throw invalid()
private fun JsonObject.obj(key: String) = this[key] as? JsonObject
private fun JsonObject.array(key: String) = this[key] as? JsonArray
private fun JsonObject.requiredArray(key: String) = array(key) ?: throw invalid()
private fun JsonObject.string(key: String) = this[key].primitiveString()
private fun JsonObject.int(key: String) = this[key].primitiveInt()
private fun JsonObject.double(key: String) = this[key].primitiveDouble()
private fun JsonObject.boolean(key: String) = this[key].primitiveBoolean()
private fun JsonObject.long(key: String) = (this[key] as? JsonPrimitive)?.longOrNull?.takeIf { it > 0 }
private fun JsonObject.requiredLong(key: String) = long(key) ?: throw invalid()
private fun JsonElement?.primitiveString() = (this as? JsonPrimitive)?.contentOrNull
private fun JsonElement?.primitiveInt() = (this as? JsonPrimitive)?.intOrNull
private fun JsonElement?.primitiveDouble() = (this as? JsonPrimitive)?.doubleOrNull
private fun JsonElement?.primitiveBoolean() = (this as? JsonPrimitive)?.booleanOrNull
private fun JsonElement?.findValue(key: String, depth: Int = 0): JsonElement? {
    if (depth > 8 || this !is JsonObject) return null
    return this[key]?.takeIf { it != JsonNull } ?: this["userBook"].findValue(key, depth + 1) ?: this["user_book"].findValue(key, depth + 1) ?: this["attributes"].findValue(key, depth + 1)
}
private fun JsonElement?.plainText(depth: Int = 0): String? {
    if (depth > 20) return null
    return when (this) {
        is JsonObject -> string("text") ?: array("children")?.mapNotNull { it.plainText(depth + 1) }?.joinToString("")
        is JsonArray -> mapNotNull { it.plainText(depth + 1) }.joinToString("\n").takeIf { it.isNotBlank() }
        else -> null
    }
}
