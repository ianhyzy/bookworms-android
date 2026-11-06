package gay.ian.bookworms.data.network

import gay.ian.bookworms.domain.Activity
import gay.ian.bookworms.domain.Book
import gay.ian.bookworms.domain.CommunityReview
import gay.ian.bookworms.domain.DeviceAuth
import gay.ian.bookworms.domain.HardcoverGateway
import gay.ian.bookworms.domain.OAuthPollResult
import gay.ian.bookworms.domain.OAuthTokens
import gay.ian.bookworms.domain.RatedBook
import gay.ian.bookworms.domain.Reader
import gay.ian.bookworms.domain.RequestRecord
import gay.ian.bookworms.domain.Review
import gay.ian.bookworms.domain.STATUS_IGNORED
import gay.ian.bookworms.domain.STATUS_READ
import gay.ian.bookworms.domain.STATUS_READING
import gay.ian.bookworms.domain.SeriesBook
import gay.ian.bookworms.domain.SeriesInfo
import gay.ian.bookworms.domain.SeriesMembership
import gay.ian.bookworms.domain.SourceFailure
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.random.Random

/** Owns read-only documents, a shared pacing budget, and strict complete-snapshot decoding. */
class HardcoverClient(
    client: OkHttpClient = OkHttpClient(),
    private val onRequest: (RequestRecord) -> Unit = {},
    endpoint: String = "https://api.hardcover.app/v1/graphql",
    private val pacingMillis: Long = 1100,
    /** Waits before the second and third attempts after a failure that may pass. */
    private val retryDelaysMillis: List<Long> = listOf(2_000, 4_000),
    /** Random jitter added to each transient wait so concurrent requests don't retry in lockstep. */
    private val retryJitterMillis: Long = 1_000,
    /** ISO 639-1 language whose editions may supply covers. */
    private val coverLanguage: String = Locale.getDefault().language.ifBlank { "en" },
) : HardcoverGateway {
    private val http = client.newBuilder().followRedirects(false).followSslRedirects(false)
        .callTimeout(30, TimeUnit.SECONDS).build()
    private val endpoint = endpoint.toHttpUrlOrNull()?.takeIf {
        it.isHttps || it.host in setOf("localhost", "127.0.0.1", "::1")
    } ?: throw IllegalArgumentException("Hardcover requires HTTPS.")
    private val deviceEndpoint = this.endpoint.newBuilder().encodedPath("/oauth2/device").query(null).build()
    private val tokenEndpoint = this.endpoint.newBuilder().encodedPath("/oauth2/token").query(null).build()
    private val revocationEndpoint = this.endpoint.newBuilder().encodedPath("/oauth2/revoke").query(null).build()
    private val json = Json { ignoreUnknownKeys = true }
    private val mutex = Mutex()
    private var retryAt = 0L
    private var nextRequestAt = 0L

    override suspend fun verify(token: String): Reader {
        val profiles = request(ACCOUNT, buildJsonObject {}, token).requiredArray("me")
        if (profiles.size != 1) throw failure(SourceFailure.Kind.AUTHENTICATION, "Hardcover could not verify this account.")
        return reader(profiles.single().requiredObject())
    }

    override suspend fun library(token: String): List<Book> {
        val owner = verify(token)
        val books = linkedMapOf<Long, Book>()
        pages(LIBRARY, owner.id, token, maximumPages = 100, language = coverLanguage) { row ->
            // Ignored books are ones the reader chose not to see.
            if (row.int("status_id") == STATUS_IGNORED) return@pages
            val book = libraryBook(row, coverLanguage)
            val previous = books[book.id]
            if (previous == null || (book.finishedDate ?: "") > (previous.finishedDate ?: "")) books[book.id] = book
        }
        return books.values.sortedWith(compareByDescending<Book> { it.finishedDate ?: "" }.thenByDescending { it.id })
    }

    override suspend fun series(token: String, ids: Set<Long>, previous: List<SeriesInfo>): List<SeriesInfo> {
        val result = mutableListOf<SeriesInfo>()
        val sorted = ids.filter { it > 0 }.sorted()
        sorted.chunked(50).forEachIndexed { index, batch ->
            coroutineContext.ensureActive()
            try {
                val data = request(SERIES, buildJsonObject { put("ids", JsonArray(batch.map { JsonPrimitive(it) })) }, token)
                data.requiredArray("series").forEach { value -> seriesInfo(value.requiredObject())?.let(result::add) }
            } catch (failure: SourceFailure) {
                coroutineContext.ensureActive()
                if (result.isEmpty()) throw failure
                // Keep the last sync's copies of the series still to fetch rather than dropping them.
                val remaining = sorted.drop(index * 50).toSet()
                return result + previous.filter { it.id in remaining }
            }
        }
        return result
    }

    override suspend fun blocked(token: String, ownerId: Long): Set<Long> {
        requireIdentity(ownerId)
        val blocked = linkedSetOf<Long>()
        repeat(100) { page ->
            coroutineContext.ensureActive()
            val rows = request(BLOCKED, buildJsonObject { put("user", ownerId); put("offset", page * 100) }, token).requiredArray("user_blocks")
            if (rows.size > 100) throw invalid()
            rows.forEach { row -> row.requiredObject().long("blocked_user_id")?.takeIf { it > 0 }?.let(blocked::add) }
            if (rows.size < 100) return blocked
        }
        throw invalid()
    }

    override suspend fun following(token: String, ownerId: Long): List<Reader> {
        requireIdentity(ownerId)
        val readers = linkedMapOf<Long, Reader>()
        pages(FOLLOWING, ownerId, token, field = "followed_users") { row ->
            val profile = reader(row.requiredObject("followed_user"))
            readers[profile.id] = profile
        }
        return readers.values.sortedWith(compareBy<Reader> { it.name.lowercase() }.thenBy { it.id })
    }

    override suspend fun activities(token: String, ownerId: Long): List<Activity> {
        val users = following(token, ownerId).map { it.id }
        val activities = linkedMapOf<Long, Activity>()
        users.chunked(200).forEach { chunk ->
            coroutineContext.ensureActive()
            val data = request(FEED, buildJsonObject { put("users", JsonArray(chunk.map { JsonPrimitive(it) })); put("language", coverLanguage) }, token)
            data.requiredArray("activities").forEach { value ->
                val row = value.requiredObject()
                // Events without a book, such as reading goals and prompt answers, are left out.
                if (row.obj("book") == null) return@forEach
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
                val activity = Activity(row.requiredLong("id"), reader(row.requiredObject("user")), row.obj("book")?.let { feedBook(it, coverLanguage) }, summary,
                    row.string("created_at").orEmpty(), payload.findValue("rating")?.primitiveDouble()?.takeIf { it in 0.0..5.0 },
                    row.int("likes_count")?.coerceAtLeast(0), cleanReview(reviewText)?.let { Review(it, spoiler) })
                activities[activity.id] = activity
            }
        }
        // The newest event per book across all followed readers.
        return activities.values.sortedWith(compareByDescending<Activity> { it.createdAt }.thenByDescending { it.id })
            .distinctBy { it.book?.id }.take(20)
    }

    override suspend fun ratedBooks(token: String, readerId: Long): List<RatedBook> {
        requireIdentity(readerId)
        val books = linkedMapOf<Long, RatedBook>()
        pages(SOCIAL_LIBRARY, readerId, token, language = coverLanguage) { row ->
            if (row.int("status_id") == STATUS_IGNORED) return@pages
            val book = libraryBook(row, coverLanguage)
            val review = cleanReview(row.string("review"))?.let { Review(it, row.boolean("review_has_spoilers") ?: true) }
            val value = RatedBook(book, book.personalRating, review, book.finishedDate)
            val previous = books[book.id]
            if (previous == null || (value.readAt ?: "") >= (previous.readAt ?: "")) books[book.id] = value
        }
        return books.values.sortedBy { it.book.id }
    }

    override suspend fun reviews(token: String, bookId: Long, blocked: Set<Long>): List<CommunityReview> {
        requireIdentity(bookId)
        // Private accounts can return a null or partial reviewer; show those reviews anonymously.
        val anonymous = Reader(0, "reader", "Hardcover reader")
        val variables = buildJsonObject { put("book", bookId); put("blocked", JsonArray(blocked.sorted().map { JsonPrimitive(it) })) }
        return request(BOOK_REVIEWS, variables, token).requiredArray("user_books").mapNotNull { value ->
            val row = value as? JsonObject ?: return@mapNotNull null
            val id = (row["id"] as? JsonPrimitive)?.longOrNull?.takeIf { it > 0 } ?: return@mapNotNull null
            val text = cleanReview(row.string("review")) ?: return@mapNotNull null
            val reviewer = row.obj("user")?.let { runCatching { reader(it) }.getOrNull() } ?: anonymous
            CommunityReview(id, reviewer, row.double("rating")?.takeIf { it in 0.0..5.0 },
                Review(text, row.boolean("review_has_spoilers") ?: true), row.int("likes_count")?.coerceAtLeast(0) ?: 0)
        }
    }

    override suspend fun requestDeviceCode(clientId: String): DeviceAuth = withContext(Dispatchers.IO) {
        val form = FormBody.Builder()
            .add("client_id", clientId)
            .add("scope", DEFAULT_SCOPES)
            .build()
        val request = Request.Builder().url(deviceEndpoint).post(form)
            .header("User-Agent", "Bookworms/1.0 (read-only Android TV client)").build()
        try {
            http.newCall(request).awaitResponse().use { response ->
                if (response.code != 200) {
                    throw failure(SourceFailure.Kind.NETWORK, "Could not obtain authorization code from Hardcover (HTTP ${response.code}).")
                }
                val body = response.boundedBody(100_000)
                val jsonObject = json.parseToJsonElement(body).requiredObject()
                val deviceCode = jsonObject.string("device_code") ?: throw invalid()
                val userCode = jsonObject.string("user_code") ?: throw invalid()
                val verificationUri = jsonObject.string("verification_uri") ?: "https://hardcover.app/link"
                val verificationUriComplete = jsonObject.string("verification_uri_complete")
                    ?: "$verificationUri?c=${userCode.replace("-", "")}"
                val expiresIn = jsonObject.int("expires_in") ?: 900
                val interval = jsonObject.int("interval") ?: 5
                DeviceAuth(deviceCode, userCode, verificationUri, verificationUriComplete, expiresIn, interval)
            }
        } catch (source: SourceFailure) { throw source }
        catch (_: IOException) {
            throw failure(SourceFailure.Kind.NETWORK, "Hardcover could not be reached. Check your connection.")
        }
    }

    override suspend fun pollDeviceToken(clientId: String, deviceCode: String): OAuthPollResult = withContext(Dispatchers.IO) {
        val form = FormBody.Builder()
            .add("grant_type", "urn:ietf:params:oauth:grant-type:device_code")
            .add("client_id", clientId)
            .add("device_code", deviceCode)
            .build()
        val request = Request.Builder().url(tokenEndpoint).post(form)
            .header("User-Agent", "Bookworms/1.0 (read-only Android TV client)").build()
        try {
            http.newCall(request).awaitResponse().use { response ->
                val body = response.boundedBody(100_000)
                if (response.code == 200) {
                    val jsonObject = json.parseToJsonElement(body).requiredObject()
                    val accessToken = jsonObject.string("access_token") ?: throw invalid()
                    val tokenType = jsonObject.string("token_type") ?: "Bearer"
                    val expiresIn = jsonObject.long("expires_in")
                    val refreshToken = jsonObject.string("refresh_token")
                    val scope = jsonObject.string("scope")
                    // The repository stamps the issue time with its own clock; Hardcover's created_at unit is not documented.
                    OAuthPollResult.Success(OAuthTokens(accessToken, tokenType, expiresIn, refreshToken, scope))
                } else {
                    val errorObj = runCatching { json.parseToJsonElement(body).requiredObject() }.getOrNull()
                    val errorCode = errorObj?.string("error")
                    when (errorCode) {
                        "authorization_pending" -> OAuthPollResult.Pending
                        "slow_down" -> {
                            val newInterval = errorObj.int("interval") ?: 10
                            OAuthPollResult.SlowDown(newInterval)
                        }
                        "access_denied" -> OAuthPollResult.AccessDenied
                        "expired_token" -> OAuthPollResult.ExpiredToken
                        else -> OAuthPollResult.Error(errorObj?.string("error_description") ?: "Authorization failed (HTTP ${response.code})")
                    }
                }
            }
        } catch (source: SourceFailure) {
            OAuthPollResult.Error(source.message ?: "Authorization failed")
        } catch (_: IOException) {
            OAuthPollResult.Error("Network error contacting Hardcover.")
        }
    }

    /**
     * Spends [refreshToken] for a new access token and its replacement refresh token. Hardcover
     * accepts each refresh token once and revokes the login when one is sent twice, so this request
     * never retries. Only an HTTP 400 or 401 reply with the OAuth error `invalid_grant` (RFC 6749:
     * expired, revoked or spent) is an authentication failure; any other reply leaves the token's
     * state unknown and reports a network failure so the next sync tries again.
     */
    override suspend fun refreshOAuthToken(clientId: String, refreshToken: String): OAuthTokens = withContext(Dispatchers.IO) {
        val form = FormBody.Builder()
            .add("grant_type", "refresh_token")
            .add("client_id", clientId)
            .add("refresh_token", refreshToken)
            .build()
        val request = Request.Builder().url(tokenEndpoint).post(form)
            .header("User-Agent", "Bookworms/1.0 (read-only Android TV client)").build()
        try {
            http.newCall(request).awaitResponse().use { response ->
                val body = response.boundedBody(100_000)
                if (response.code == 200) {
                    val jsonObject = runCatching { json.parseToJsonElement(body).requiredObject() }.getOrNull() ?: throw invalid()
                    val accessToken = jsonObject.string("access_token") ?: throw invalid()
                    OAuthTokens(accessToken, jsonObject.string("token_type") ?: "Bearer", jsonObject.long("expires_in")?.takeIf { it > 0 },
                        // RFC 6749 keeps the old refresh token when a response omits a replacement.
                        jsonObject.string("refresh_token") ?: refreshToken, jsonObject.string("scope"))
                } else {
                    val error = runCatching { json.parseToJsonElement(body).requiredObject().string("error") }.getOrNull()
                    if ((response.code == 400 || response.code == 401) && error == "invalid_grant")
                        throw failure(SourceFailure.Kind.AUTHENTICATION, "The Hardcover login is invalid or expired.")
                    throw failure(SourceFailure.Kind.NETWORK, "Hardcover could not renew the login (HTTP ${response.code}).")
                }
            }
        } catch (source: SourceFailure) { throw source }
        catch (_: IOException) {
            throw failure(SourceFailure.Kind.NETWORK, "Hardcover could not be reached. Check your connection.")
        }
    }

    /** Ends the OAuth login [refreshToken] belongs to, so Hardcover's Authorized Apps page drops it. One request; never retried. */
    override suspend fun revokeOAuthToken(clientId: String, refreshToken: String) = withContext(Dispatchers.IO) {
        val form = FormBody.Builder()
            .add("token", refreshToken)
            .add("token_type_hint", "refresh_token")
            .add("client_id", clientId)
            .build()
        val request = Request.Builder().url(revocationEndpoint).post(form)
            .header("User-Agent", "Bookworms/1.0 (read-only Android TV client)").build()
        try {
            http.newCall(request).awaitResponse().use { response ->
                if (response.code != 200) throw failure(SourceFailure.Kind.NETWORK, "Hardcover could not revoke the login (HTTP ${response.code}).")
            }
        } catch (_: IOException) {
            throw failure(SourceFailure.Kind.NETWORK, "Hardcover could not be reached. Check your connection.")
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
                val id = if (field == "followed_users") row.requiredObject("followed_user").requiredLong("id") else row.requiredLong("id")
                if (!seen.add(id)) throw failure(SourceFailure.Kind.INVALID_DATA, "The library changed while loading. Refresh again to obtain a complete snapshot.")
                consume(row)
            }
            if (rows.size < 100) return
        }
        throw failure(SourceFailure.Kind.INVALID_DATA, "The library exceeded the supported pagination limit. Saved books are unchanged.")
    }

    /** Thrown by [send] for failures that may pass: 5xx, timeouts, dropped connections, and short rate limits. */
    private class Retryable(val failure: SourceFailure, val waitMillis: Long? = null) : Exception()

    /**
     * Hardcover is busy enough that a single failure is common. Server errors, timeouts and dropped
     * connections retry after about 2 and then 4 seconds; a rate limit retries once when its
     * Retry-After is at most 30 seconds away. Other failures end the request immediately.
     */
    private suspend fun request(query: String, variables: JsonObject, token: String): JsonObject {
        var attempt = 0
        var rateLimitRetried = false
        while (true) {
            try { return send(query, variables, token) }
            catch (retry: Retryable) {
                val wait = if (retry.waitMillis != null) retry.waitMillis.takeUnless { rateLimitRetried }.also { rateLimitRetried = true }
                    else retryDelaysMillis.getOrNull(attempt)?.plus(if (retryJitterMillis > 0) Random.nextLong(retryJitterMillis) else 0)
                if (wait == null || attempt >= retryDelaysMillis.size) throw retry.failure
                attempt++
                delay(wait)
            }
        }
    }

    private suspend fun send(query: String, variables: JsonObject, token: String): JsonObject = withContext(Dispatchers.IO) {
        val validated = normalizeToken(token)
        mutex.withLock {
            var now = System.currentTimeMillis()
            if (now < retryAt) throw failure(SourceFailure.Kind.RATE_LIMIT, "Hardcover is limiting requests. Retry later.")
            delay((nextRequestAt - now).coerceAtLeast(0))
            now = System.currentTimeMillis()
            nextRequestAt = now + pacingMillis.coerceAtLeast(0)
            coroutineContext.ensureActive()
            val body = buildJsonObject { put("query", query); put("variables", variables) }.toString().toRequestBody("application/json".toMediaType())
            val request = Request.Builder().url(endpoint).post(body).header("Authorization", "Bearer $validated")
                .header("User-Agent", "Bookworms/1.0 (read-only Android TV client)").build()
            try {
                http.newCall(request).awaitResponse().use { response ->
                    onRequest(RequestRecord("Hardcover", response.code.toString(), System.currentTimeMillis() - now, now))
                    when (response.code) {
                        401 -> throw failure(SourceFailure.Kind.AUTHENTICATION, "Hardcover rejected this token. Reconnect with a current Personal Access Token.")
                        403 -> throw failure(SourceFailure.Kind.PERMISSION, "Hardcover denied access. Check read:me:content, read:library, and read:catalog:data permissions.")
                        429 -> {
                            val wait = retryDelayMillis(response.header("Retry-After"), System.currentTimeMillis())
                            retryAt = System.currentTimeMillis() + wait
                            val limited = failure(SourceFailure.Kind.RATE_LIMIT, "Hardcover is limiting requests. Retry later.")
                            throw if (wait <= 30_000) Retryable(limited, wait) else limited
                        }
                    }
                    if (response.code != 200) {
                        val failed = failure(SourceFailure.Kind.NETWORK, "Hardcover could not complete the request (HTTP ${response.code}).")
                        throw if (response.code in 500..599) Retryable(failed) else failed
                    }
                    val envelope = try { json.parseToJsonElement(response.boundedBody(8_000_000)).requiredObject() }
                        catch (error: SourceFailure) { throw error }
                        catch (_: Exception) { throw invalid() }
                    val errors = envelope.array("errors")
                    if (!errors.isNullOrEmpty()) {
                        val permission = errors.any { error -> error.requiredObject().string("message").orEmpty().let { it.contains("permission", true) || it.contains("scope", true) || it.contains("not found in type", true) } }
                        throw failure(if (permission) SourceFailure.Kind.PERMISSION else SourceFailure.Kind.INVALID_DATA,
                            if (permission) "Hardcover denied a read operation. Check the token permissions." else "Hardcover did not return a complete result. Saved books are unchanged.")
                    }
                    envelope.requiredObject("data")
                }
            } catch (_: IOException) {
                coroutineContext.ensureActive()
                onRequest(RequestRecord("Hardcover", "NETWORK", System.currentTimeMillis() - now, now))
                throw Retryable(failure(SourceFailure.Kind.NETWORK, "Hardcover could not be reached. Check your connection."))
            }
        }
    }

    companion object {
        const val DEFAULT_CLIENT_ID = "ca996be3-0df1-4cbf-819a-e17644fbcf38"
        const val DEFAULT_SCOPES = "read:me:content read:library read:catalog:data read:social read:users"

        fun normalizeToken(input: String): String {
            val token = input.trim().let { if (it.startsWith("bearer ", true)) it.substring(7).trim() else it }
            if (!token.startsWith("hc_") || token.length <= 7 || token.any { it.isWhitespace() || it.isISOControl() } || token.length > 8192)
                throw failure(SourceFailure.Kind.INVALID_INPUT, "Enter a valid Hardcover token beginning with hc_. Legacy tokens are not supported.")
            return token
        }
        private fun requireIdentity(id: Long) { if (id <= 0) throw invalid() }
        private fun reader(row: JsonObject): Reader = Reader(row.requiredLong("id"), row.string("username") ?: "Reader", row.string("name")?.takeIf { it.isNotBlank() } ?: row.string("username") ?: "Reader", safeImage(row.obj("image")))
        private fun book(row: JsonObject): Book {
            val authors = row.array("cached_contributors").orEmpty().map { it.requiredObject() }
                .filter { it.string("contribution") == null || it.string("contribution") == "Author" }
                .mapNotNull { it.obj("author")?.string("name") }.joinToString(", ").ifBlank { "Unknown author" }
            val genres = row.obj("cached_tags")?.array("Genre").orEmpty().map { it.requiredObject() }
                .filter { (it.double("spoilerRatio") ?: 0.0) < 0.2 && it.string("tag") !in listOf("Fiction", "Nonfiction") }
                .sortedByDescending { it.int("count") ?: 0 }.mapNotNull { it.string("tag") }
            val distribution = IntArray(10)
            row.array("ratings_distribution").orEmpty().forEach { value ->
                val bucket = value.requiredObject(); val rating = bucket.double("rating"); val count = bucket.int("count")
                if (rating != null && rating in 0.5..5.0 && count != null && count >= 0) distribution[(rating * 2).roundToInt() - 1] = count
            }
            return Book(row.requiredLong("id"), row.string("title") ?: "Untitled", authors, cleanReview(row.string("description")), coverUrl(null, coverImage(row.obj("image"))),
                communityRating = row.double("rating")?.takeIf { it in 0.0..5.0 }, ratingsCount = row.int("ratings_count")?.takeIf { it >= 0 },
                ratingDistribution = if (row.array("ratings_distribution") == null) emptyList() else distribution.toList(),
                pageCount = row.int("pages")?.takeIf { it > 0 }, publicationYear = row.int("release_year"), genres = genres)
        }
        /** A feed book, which has no reader edition: covers come from the default image and the five editions. */
        private fun feedBook(row: JsonObject, language: String): Book = book(row).copy(
            coverUrl = coverUrl(null, coverImage(row.obj("image")), row.array("editions").orEmpty().mapNotNull { coverImage((it as? JsonObject)?.obj("image")) }),
        )

        private fun seriesInfo(row: JsonObject): SeriesInfo? {
            val id = row.long("id")?.takeIf { it > 0 } ?: return null
            val name = row.string("name")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val seen = hashSetOf<Double>()
            // The query lists the most-read book first at each position; keep one per whole number.
            val books = row.array("book_series").orEmpty().mapNotNull { entry ->
                val item = entry as? JsonObject ?: return@mapNotNull null
                val position = item.double("position")?.takeIf { it >= 0 && it == Math.floor(it) } ?: return@mapNotNull null
                val book = item.obj("book") ?: return@mapNotNull null
                val bookId = book.long("id")?.takeIf { it > 0 } ?: return@mapNotNull null
                if (!seen.add(position)) return@mapNotNull null
                SeriesBook(bookId, book.string("title") ?: "Untitled", position, book.int("release_year"), safeImage(book.obj("image")))
            }
            return SeriesInfo(id, name, books)
        }

        /** Fraction of an unfinished read completed: Hardcover's percentage, else pages, else listening time. */
        internal fun progress(read: JsonObject?, pages: Int?, audioSeconds: Int?): Double? {
            read ?: return null
            val edition = read.obj("edition")
            val fraction = read.double("progress")?.div(100)
                ?: read.int("progress_pages")?.let { done -> (edition?.int("pages")?.takeIf { it > 0 } ?: pages?.takeIf { it > 0 })?.let { done.toDouble() / it } }
                ?: read.int("progress_seconds")?.let { done -> (edition?.int("audio_seconds")?.takeIf { it > 0 } ?: audioSeconds?.takeIf { it > 0 })?.let { done.toDouble() / it } }
                ?: return null
            return fraction.takeIf { it.isFinite() }?.coerceIn(0.0, 1.0)
        }

        private fun libraryBook(row: JsonObject, language: String): Book {
            val source = row.requiredObject("book")
            val reads = row.array("user_book_reads").orEmpty().mapNotNull { it as? JsonObject }
            val read = reads.firstOrNull()
            val finishes = reads.mapNotNull { it.string("finished_at") }.sortedDescending()
            val edition = read?.obj("edition") ?: row.obj("edition")
            val finished = finishes.firstOrNull() ?: row.string("last_read_date")
            val editionLanguage = edition?.obj("language")?.string("code2")
            val status = row.int("status_id")
            val reading = status == STATUS_READING
            val memberships = source.array("book_series").orEmpty().mapNotNull { entry ->
                val item = entry as? JsonObject ?: return@mapNotNull null
                val series = item.obj("series") ?: return@mapNotNull null
                val id = series.long("id")?.takeIf { it > 0 } ?: return@mapNotNull null
                val name = series.string("name")?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                SeriesMembership(id, name, item.double("position"), item.boolean("featured") ?: false, item.boolean("compilation") ?: false,
                    (series.int("primary_books_count") ?: series.int("books_count"))?.takeIf { it > 0 })
            }
            val featured = memberships.firstOrNull { it.featured } ?: memberships.firstOrNull()
            val libraryEdition = row.obj("edition")
            return book(source).copy(
                coverUrl = coverUrl(coverImage(edition?.obj("image")), coverImage(source.obj("image")),
                    source.array("editions").orEmpty().mapNotNull { coverImage((it as? JsonObject)?.obj("image")) },
                    editionInLanguage = editionLanguage == null || editionLanguage.equals(language, ignoreCase = true)),
                pageCount = edition?.int("pages")?.takeIf { it > 0 } ?: source.int("pages")?.takeIf { it > 0 },
                format = edition?.obj("reading_format")?.string("format"), finishedDate = finished,
                personalRating = row.double("rating")?.takeIf { it in 0.0..5.0 },
                isRead = status == STATUS_READ || finished != null,
                finishedDates = finishes, statusId = status,
                progress = if (reading) progress(row.array("current_read")?.firstOrNull() as? JsonObject,
                    libraryEdition?.int("pages") ?: source.int("pages"), libraryEdition?.int("audio_seconds")) else null,
                startedDate = if (reading) (row.array("current_read")?.firstOrNull() as? JsonObject)?.string("started_at") else null,
                audioSeconds = edition?.int("audio_seconds")?.takeIf { it > 0 },
                seriesId = featured?.seriesId, seriesName = featured?.name, seriesPosition = featured?.position,
                seriesMemberships = memberships,
            )
        }
        private fun safeImage(image: JsonObject?) = image?.string("url")?.toHttpUrlOrNull()?.takeIf { it.isHttps && it.username.isEmpty() && it.password.isEmpty() }?.toString()

        private fun coverImage(image: JsonObject?) = safeImage(image)?.let { CoverImage(it, image?.int("width")?.takeIf { w -> w > 0 }, image?.int("height")?.takeIf { h -> h > 0 }) }

        /** Can serve as a cover: at least 300px on its shorter side and not nearly square. Images without dimensions pass. */
        internal fun isCover(image: CoverImage): Boolean {
            val width = image.width ?: return true
            val height = image.height ?: return true
            return minOf(width, height) >= 300 && abs(width.toDouble() / height - 1) > 0.03
        }

        /**
         * The sharpest portrait cover: portrait shapes beat other shapes, then height wins. Square
         * images are usually author photos or audiobook art. [preferred], the reader's edition,
         * scores as if 20% taller so it wins unless another image is clearly larger.
         */
        internal fun bestCover(images: List<CoverImage>, preferred: CoverImage? = null): CoverImage? {
            fun score(image: CoverImage): Double {
                val width = image.width ?: return 0.0
                val height = image.height ?: return 0.0
                val ratio = width.toDouble() / height
                val boost = if (image.url == preferred?.url) 1.2 else 1.0
                return (if (ratio in 0.5..0.82) 1_000_000.0 else 0.0) + minOf(height * boost, 2400.0) * 100 - abs(ratio - 0.67) * 1000
            }
            // maxByOrNull keeps the first of equal scores, so ties go to the earlier candidate.
            return images.filter(::isCover).maxByOrNull(::score)
        }

        /**
         * Chooses among the reader's edition, the book's default image and its most-read editions in
         * the device language. A reader's edition in another language is used only when nothing
         * else can serve; with no portrait candidate, the largest image of at least 300px is used.
         */
        internal fun coverUrl(edition: CoverImage?, book: CoverImage?, others: List<CoverImage> = emptyList(), editionInLanguage: Boolean = true): String? {
            if (!editionInLanguage && edition != null) coverUrl(null, book, others)?.let { return it }
            val images = (listOfNotNull(edition, book) + others).distinctBy { it.url }
            bestCover(images, edition)?.let { return it.url }
            return images.filter { image -> image.width != null && image.height != null && minOf(image.width, image.height) >= 300 }
                .maxByOrNull { it.height ?: 0 }?.url
        }
        private val ACCOUNT = "query ShelfAccount { me { id } }"
        private val LIBRARY = """
            query ShelfLibrary(${ '$' }user: Int!, ${ '$' }offset: Int!, ${ '$' }language: String!) {
              user_books(where: {user_id: {_eq: ${ '$' }user}}, order_by: {id: asc}, limit: 100, offset: ${ '$' }offset) {
                id last_read_date rating status_id
                book { id title description pages release_year cached_contributors cached_tags rating ratings_count ratings_distribution image { url width height }
                  book_series { featured position compilation series { id name books_count primary_books_count } }
                  editions(where: {image_id: {_is_null: false}, _or: [{language_id: {_is_null: true}}, {language: {code2: {_eq: ${ '$' }language}}}]},
                    order_by: {users_count: desc}, limit: 5) { image { url width height } }
                }
                edition { id pages audio_seconds image { url width height } reading_format { format } language { code2 } }
                user_book_reads(where: {finished_at: {_is_null: false}}, order_by: [{finished_at: desc}, {id: desc}]) {
                  finished_at edition { id pages audio_seconds image { url width height } reading_format { format } language { code2 } }
                }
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
        private val BLOCKED = """
            query SocialBlocked(${ '$' }user: Int!, ${ '$' }offset: Int!) {
              user_blocks(where: {user_id: {_eq: ${ '$' }user}}, order_by: {id: asc}, limit: 100, offset: ${ '$' }offset) {
                blocked_user_id
              }
            }
        """.trimIndent()
        private val FOLLOWING = """
            query SocialFollowing(${ '$' }user: Int!, ${ '$' }offset: Int!) {
              followed_users(where: {user_id: {_eq: ${ '$' }user}}, order_by: {id: asc}, limit: 100, offset: ${ '$' }offset) {
                followed_user { id username name image { url } }
              }
            }
        """.trimIndent()
        private val FEED = """
            query SocialFeed(${ '$' }users: [Int!]!, ${ '$' }language: String!) {
              activities(where: {user_id: {_in: ${ '$' }users}}, order_by: [{created_at: desc}, {id: desc}], limit: 100) {
                id created_at event data likes_count user { id username name image { url } }
                book { id title description pages release_year cached_contributors cached_tags rating ratings_count ratings_distribution image { url width height }
                  editions(where: {image_id: {_is_null: false}, _or: [{language_id: {_is_null: true}}, {language: {code2: {_eq: ${ '$' }language}}}]},
                    order_by: {users_count: desc}, limit: 5) { image { url width height } }
                }
              }
            }
        """.trimIndent()
        private val BOOK_REVIEWS = """
            query BookReviews(${ '$' }book: Int!, ${ '$' }blocked: [Int!]!) {
              user_books(where: {book_id: {_eq: ${ '$' }book}, has_review: {_eq: true}, user_id: {_nin: ${ '$' }blocked}},
                order_by: [{likes_count: desc}, {reviewed_at: desc_nulls_last}], limit: 50) {
                id rating review review_has_spoilers likes_count user { id username name image { url } }
              }
            }
        """.trimIndent()
        private val SOCIAL_LIBRARY = """
            query SocialLibrary(${ '$' }user: Int!, ${ '$' }offset: Int!, ${ '$' }language: String!) {
              user_books(where: {user_id: {_eq: ${ '$' }user}, _or: [{rating: {_is_null: false}}, {last_read_date: {_is_null: false}}, {status_id: {_eq: 3}}]},
                order_by: {id: asc}, limit: 100, offset: ${ '$' }offset) {
                id rating review review_has_spoilers last_read_date status_id
                book { id title description pages release_year cached_contributors cached_tags rating ratings_count ratings_distribution image { url width height }
                  editions(where: {image_id: {_is_null: false}, _or: [{language_id: {_is_null: true}}, {language: {code2: {_eq: ${ '$' }language}}}]},
                    order_by: {users_count: desc}, limit: 5) { image { url width height } }
                }
                edition { id pages image { url width height } reading_format { format } language { code2 } }
                user_book_reads(where: {finished_at: {_is_null: false}}, order_by: [{finished_at: desc}, {id: desc}], limit: 1) {
                  finished_at edition { id pages image { url width height } reading_format { format } language { code2 } }
                }
              }
            }
        """.trimIndent()
    }
}

/** A candidate cover with the pixel size Hardcover reports, when known. */
internal data class CoverImage(val url: String, val width: Int? = null, val height: Int? = null)
private fun failure(kind: SourceFailure.Kind, message: String) = SourceFailure(kind, message)
private fun invalid() = failure(SourceFailure.Kind.INVALID_DATA, "Hardcover returned an incomplete or invalid result. Saved books are unchanged.")
private fun JsonElement.requiredObject(): JsonObject = this as? JsonObject ?: throw invalid()
private fun JsonObject.requiredObject(key: String) = this[key]?.requiredObject() ?: throw invalid()
private fun JsonObject.obj(key: String) = this[key] as? JsonObject
private fun JsonObject.array(key: String) = this[key] as? JsonArray
private fun JsonObject.requiredArray(key: String) = array(key) ?: throw invalid()
private fun JsonObject.string(key: String) = this[key].primitiveString()
private fun JsonObject.int(key: String) = this[key].primitiveInt()
private fun JsonObject.long(key: String) = this[key].primitiveLong()
private fun JsonObject.double(key: String) = this[key].primitiveDouble()
private fun JsonObject.boolean(key: String) = this[key].primitiveBoolean()
private fun JsonObject.requiredLong(key: String) = (this[key] as? JsonPrimitive)?.longOrNull?.takeIf { it > 0 } ?: throw invalid()
private fun JsonElement?.primitiveString() = (this as? JsonPrimitive)?.contentOrNull
private fun JsonElement?.primitiveInt() = (this as? JsonPrimitive)?.intOrNull
private fun JsonElement?.primitiveLong() = (this as? JsonPrimitive)?.longOrNull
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
internal fun cleanReview(raw: String?): String? = raw?.take(30_000)?.replace(Regex("(?is)<(script|style)[^>]*>.*?</\\1>"), "")
    ?.replace(Regex("(?i)<br\\s*/?>|</p>|</div>"), "\n")?.replace(Regex("<[^>]+>"), "")
    ?.replace(Regex("!?\\[([^\\]]*)\\]\\([^)]*\\)"), "$1")
    ?.replace("&#39;", "'")?.replace("&nbsp;", " ")?.replace("&amp;", "&")?.replace("&lt;", "<")?.replace("&gt;", ">")?.replace("&quot;", "\"")
    ?.trim()?.takeIf { it.isNotBlank() }
