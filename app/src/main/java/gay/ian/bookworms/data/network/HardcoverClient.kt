package gay.ian.bookworms.data.network

import gay.ian.bookworms.domain.Activity
import gay.ian.bookworms.domain.Book
import gay.ian.bookworms.domain.HardcoverGateway
import gay.ian.bookworms.domain.RatedBook
import gay.ian.bookworms.domain.Reader
import gay.ian.bookworms.domain.RequestRecord
import gay.ian.bookworms.domain.Review
import gay.ian.bookworms.domain.SourceFailure
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.roundToInt

/** Owns read-only documents, a shared pacing budget, and strict complete-snapshot decoding. */
class HardcoverClient(
    client: OkHttpClient = OkHttpClient(),
    private val onRequest: (RequestRecord) -> Unit = {},
    endpoint: String = "https://api.hardcover.app/v1/graphql",
    private val pacingMillis: Long = 1100,
) : HardcoverGateway {
    private val http = client.newBuilder().followRedirects(false).followSslRedirects(false)
        .callTimeout(30, TimeUnit.SECONDS).build()
    private val endpoint = endpoint.toHttpUrlOrNull()?.takeIf {
        it.isHttps || it.host in setOf("localhost", "127.0.0.1", "::1")
    } ?: throw IllegalArgumentException("Hardcover requires HTTPS.")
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
        pages(LIBRARY, owner.id, token, maximumPages = 100) { row ->
            val book = libraryBook(row)
            val previous = books[book.id]
            if (previous == null || (book.finishedDate ?: "") > (previous.finishedDate ?: "")) books[book.id] = book
        }
        return books.values.sortedWith(compareByDescending<Book> { it.finishedDate ?: "" }.thenByDescending { it.id })
    }

    override suspend fun owner(token: String): Reader? =
        request(OWNER, buildJsonObject {}, token).requiredArray("me").singleOrNull()?.requiredObject()?.let(::reader)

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
            val data = request(FEED, buildJsonObject { put("users", JsonArray(chunk.map { JsonPrimitive(it) })) }, token)
            data.requiredArray("activities").forEach { value ->
                val row = value.requiredObject()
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
                val activity = Activity(row.requiredLong("id"), reader(row.requiredObject("user")), row.obj("book")?.let(::book), summary,
                    row.string("created_at").orEmpty(), payload.findValue("rating")?.primitiveDouble()?.takeIf { it in 0.0..5.0 },
                    row.int("likes_count")?.coerceAtLeast(0), cleanReview(reviewText)?.let { Review(it, spoiler) })
                activities[activity.id] = activity
            }
        }
        return activities.values.sortedWith(compareByDescending<Activity> { it.createdAt }.thenByDescending { it.id }).take(20)
    }

    override suspend fun ratedBooks(token: String, readerId: Long): List<RatedBook> {
        requireIdentity(readerId)
        val books = linkedMapOf<Long, RatedBook>()
        pages(SOCIAL_LIBRARY, readerId, token) { row ->
            val book = libraryBook(row)
            val review = cleanReview(row.string("review"))?.let { Review(it, row.boolean("review_has_spoilers") ?: true) }
            val value = RatedBook(book, book.personalRating, review, book.finishedDate)
            val previous = books[book.id]
            if (previous == null || (value.readAt ?: "") >= (previous.readAt ?: "")) books[book.id] = value
        }
        return books.values.sortedBy { it.book.id }
    }

    private suspend fun pages(query: String, user: Long, token: String, field: String = "user_books", maximumPages: Int = 1000, consume: (JsonObject) -> Unit) {
        val seen = hashSetOf<Long>()
        repeat(maximumPages) { page ->
            coroutineContext.ensureActive()
            val rows = request(query, buildJsonObject { put("user", user); put("offset", page * 100) }, token).requiredArray(field)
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

    private suspend fun request(query: String, variables: JsonObject, token: String): JsonObject = withContext(Dispatchers.IO) {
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
                        401 -> throw failure(SourceFailure.Kind.AUTHENTICATION, "Hardcover rejected this login. Reconnect Hardcover in Settings → Sources.")
                        403 -> throw failure(SourceFailure.Kind.PERMISSION, "Hardcover denied access. Check read:me:content, read:library, and read:catalog:data permissions.")
                        429 -> { retryAt = System.currentTimeMillis() + retryDelayMillis(response.header("Retry-After"), System.currentTimeMillis()); throw failure(SourceFailure.Kind.RATE_LIMIT, "Hardcover is limiting requests. Retry later.") }
                    }
                    if (response.code != 200) throw failure(SourceFailure.Kind.NETWORK, "Hardcover could not complete the request (HTTP ${response.code}).")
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
                throw failure(SourceFailure.Kind.NETWORK, "Hardcover could not be reached. Check your connection.")
            }
        }
    }

    companion object {
        fun normalizeToken(input: String): String {
            val token = input.trim().let { if (it.startsWith("bearer ", true)) it.substring(7).trim() else it }
            // Device-link OAuth tokens have no fixed prefix, so only header-unsafe input is rejected.
            if (token.isEmpty() || token.any { it.isWhitespace() || it.isISOControl() } || token.length > 8192)
                throw failure(SourceFailure.Kind.INVALID_INPUT, "Enter a valid Hardcover access token.")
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
            return Book(row.requiredLong("id"), row.string("title") ?: "Untitled", authors, cleanReview(row.string("description")), row.obj("image")?.takeIf(::isCover)?.let(::safeImage),
                communityRating = row.double("rating")?.takeIf { it in 0.0..5.0 }, ratingsCount = row.int("ratings_count")?.takeIf { it >= 0 },
                ratingDistribution = if (row.array("ratings_distribution") == null) emptyList() else distribution.toList(),
                pageCount = row.int("pages")?.takeIf { it > 0 }, publicationYear = row.int("release_year"), genres = genres)
        }
        private fun libraryBook(row: JsonObject): Book {
            val source = row.requiredObject("book")
            val read = row.array("user_book_reads")?.firstOrNull()?.requiredObject()
            val edition = read?.obj("edition") ?: row.obj("edition")
            val finished = read?.string("finished_at") ?: row.string("last_read_date")
            val covers = coverUrls(edition?.obj("image"), source.obj("image"))
            return book(source).copy(
                coverUrl = covers.first, alternateCoverUrl = covers.second,
                pageCount = edition?.int("pages")?.takeIf { it > 0 } ?: source.int("pages")?.takeIf { it > 0 },
                format = edition?.obj("reading_format")?.string("format"), finishedDate = finished,
                personalRating = row.double("rating")?.takeIf { it in 0.0..5.0 },
                isRead = row.int("status_id") == 3 || finished != null,
            )
        }
        /**
         * The preferred cover and a fallback, from the reader's edition and the book's default image.
         * Portrait shapes beat other shapes, then height wins; the edition scores as if 20% taller, so it
         * wins unless the default image is clearly sharper. Ties keep the edition.
         */
        internal fun coverUrls(edition: JsonObject?, book: JsonObject?): Pair<String?, String?> {
            val images = listOfNotNull(edition, book).filter(::isCover)
            fun score(image: JsonObject): Double {
                val width = image.int("width") ?: return 0.0
                val height = image.int("height") ?: return 0.0
                if (width <= 0 || height <= 0) return 0.0
                val ratio = width.toDouble() / height
                val boost = if (image === edition) 1.2 else 1.0
                return (if (ratio in 0.5..0.82) 1_000_000.0 else 0.0) + minOf(height * boost, 2400.0) * 100 - abs(ratio - 0.67) * 1000
            }
            val best = images.maxByOrNull(::score)
            val alternate = images.firstOrNull { safeImage(it) != safeImage(best) }
            return safeImage(best) to safeImage(alternate)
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

        private fun safeImage(image: JsonObject?) = image?.string("url")?.toHttpUrlOrNull()?.takeIf { it.isHttps && it.username.isEmpty() && it.password.isEmpty() }?.toString()
        private val ACCOUNT = "query ShelfAccount { me { id } }"
        private val OWNER = "query SocialOwner { me { id username name image { url } } }"
        private val LIBRARY = """
            query ShelfLibrary(${ '$' }user: Int!, ${ '$' }offset: Int!) {
              user_books(where: {user_id: {_eq: ${ '$' }user}}, order_by: {id: asc}, limit: 100, offset: ${ '$' }offset) {
                id last_read_date rating status_id
                book { id title description pages release_year cached_contributors cached_tags rating ratings_count ratings_distribution image { url width height } }
                edition { id pages image { url width height } reading_format { format } }
                user_book_reads(where: {finished_at: {_is_null: false}}, order_by: [{finished_at: desc}, {id: desc}], limit: 1) {
                  finished_at edition { id pages image { url width height } reading_format { format } }
                }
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
            query SocialFeed(${ '$' }users: [Int!]!) {
              activities(where: {user_id: {_in: ${ '$' }users}}, order_by: [{created_at: desc}, {id: desc}], limit: 20) {
                id created_at event data likes_count user { id username name image { url } }
                book { id title description pages cached_contributors image { url width height } }
              }
            }
        """.trimIndent()
        private val SOCIAL_LIBRARY = """
            query SocialLibrary(${ '$' }user: Int!, ${ '$' }offset: Int!) {
              user_books(where: {user_id: {_eq: ${ '$' }user}, _or: [{rating: {_is_null: false}}, {last_read_date: {_is_null: false}}, {status_id: {_eq: 3}}]},
                order_by: {id: asc}, limit: 100, offset: ${ '$' }offset) {
                id rating review review_has_spoilers last_read_date status_id
                book { id title description pages release_year cached_contributors cached_tags rating ratings_count ratings_distribution image { url width height } }
                edition { id pages image { url width height } reading_format { format } }
                user_book_reads(where: {finished_at: {_is_null: false}}, order_by: [{finished_at: desc}, {id: desc}], limit: 1) {
                  finished_at edition { id pages image { url width height } reading_format { format } }
                }
              }
            }
        """.trimIndent()
    }
}

private fun failure(kind: SourceFailure.Kind, message: String) = SourceFailure(kind, message)
private fun invalid() = failure(SourceFailure.Kind.INVALID_DATA, "Hardcover returned an incomplete or invalid result. Saved books are unchanged.")
private fun JsonElement.requiredObject(): JsonObject = this as? JsonObject ?: throw invalid()
private fun JsonObject.requiredObject(key: String) = this[key]?.requiredObject() ?: throw invalid()
private fun JsonObject.obj(key: String) = this[key] as? JsonObject
private fun JsonObject.array(key: String) = this[key] as? JsonArray
private fun JsonObject.requiredArray(key: String) = array(key) ?: throw invalid()
private fun JsonObject.string(key: String) = this[key].primitiveString()
private fun JsonObject.int(key: String) = this[key].primitiveInt()
private fun JsonObject.double(key: String) = this[key].primitiveDouble()
private fun JsonObject.boolean(key: String) = this[key].primitiveBoolean()
private fun JsonObject.requiredLong(key: String) = (this[key] as? JsonPrimitive)?.longOrNull?.takeIf { it > 0 } ?: throw invalid()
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
internal fun cleanReview(raw: String?): String? = raw?.take(30_000)?.replace(Regex("(?is)<(script|style)[^>]*>.*?</\\1>"), "")
    ?.replace(Regex("(?i)<br\\s*/?>|</p>|</div>"), "\n")?.replace(Regex("<[^>]+>"), "")
    ?.replace(Regex("!?\\[([^\\]]*)\\]\\([^)]*\\)"), "$1")
    ?.replace("&#39;", "'")?.replace("&nbsp;", " ")?.replace("&amp;", "&")?.replace("&lt;", "<")?.replace("&gt;", ">")?.replace("&quot;", "\"")
    ?.trim()?.takeIf { it.isNotBlank() }
