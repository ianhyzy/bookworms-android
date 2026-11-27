package gay.ian.bookworms.data.network

import gay.ian.bookworms.domain.SourceFailure
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Response
import java.io.IOException
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException

internal const val HARDCOVER_USER_AGENT = "Bookworms/1.0 (read-only Android TV client)"

/**
 * A copy of this client that never follows redirects, so a source client checks every hop before
 * credentials go with it, and that ends a call after 30 seconds.
 */
internal fun OkHttpClient.noRedirects(): OkHttpClient = newBuilder().followRedirects(false).followSslRedirects(false)
    .callTimeout(30, TimeUnit.SECONDS).build()

/** Whether a request to this URL may carry credentials or come from a catalog: HTTPS without embedded credentials. */
internal fun HttpUrl.isSafeHttps() = isHttps && username.isEmpty() && password.isEmpty()

/** `value` as the HTTPS base of a Hardcover client, which sends tokens over HTTPS only. */
internal fun hardcoverUrl(value: String): HttpUrl =
    value.toHttpUrlOrNull()?.takeIf { it.isHttps } ?: throw IllegalArgumentException("Hardcover requires HTTPS.")

internal suspend fun Call.awaitResponse(): Response = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (continuation.isActive) continuation.resumeWithException(e)
        }
        override fun onResponse(call: Call, response: Response) {
            continuation.resume(response) { _, resource, _ -> resource.close() }
        }
    })
}

/** Reads the body as text. A connection that drops mid-body throws [IOException]; a missing or oversized body is invalid data. */
internal fun Response.boundedBody(maxBytes: Long): String {
    val body = body ?: throw SourceFailure(SourceFailure.Kind.INVALID_DATA, "The service returned an empty response.")
    if (body.contentLength() > maxBytes) throw SourceFailure(SourceFailure.Kind.INVALID_DATA, "The service response exceeded the supported size.")
    val source = body.source()
    source.request(maxBytes + 1)
    if (source.buffer.size > maxBytes) throw SourceFailure(SourceFailure.Kind.INVALID_DATA, "The service response exceeded the supported size.")
    return source.readUtf8()
}

internal fun retryDelayMillis(header: String?, now: Long): Long {
    val seconds = header?.trim()?.toLongOrNull()
    val milliseconds = if (seconds != null) seconds.coerceIn(1, 3600) * 1000 else try {
        ZonedDateTime.parse(header, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() - now
    } catch (_: Exception) { 60_000L }
    return milliseconds.coerceIn(1000, 3_600_000)
}

private val WHITESPACE = Regex("\\s+")

/** A catalog name with its runs of spaces, tabs, and line breaks collapsed to single spaces. */
internal fun String.collapseWhitespace() = trim().replace(WHITESPACE, " ")

// Compiled once: CWA cleans every OPDS entry's description, up to 50,000 per sync.
private val SCRIPTS = Regex("(?is)<(script|style)[^>]*>.*?</\\1>")
private val BREAKS = Regex("(?i)<br\\s*/?>|</p>|</div>")
private val TAGS = Regex("<[^>]+>")
private val MARKDOWN_LINKS = Regex("!?\\[([^\\]]*)\\]\\([^)]*\\)")

/**
 * A review or description from Hardcover or CWA as bounded, inert text: scripts, tags, and link
 * or image markup are removed, and common entities are decoded. `&amp;` decodes last, so an
 * escaped entity such as `&amp;lt;` stays literal text.
 */
internal fun cleanReview(raw: String?): String? = raw?.take(30_000)?.replace(SCRIPTS, "")
    ?.replace(BREAKS, "\n")?.replace(TAGS, "")?.replace(MARKDOWN_LINKS, "$1")
    ?.replace("&#39;", "'")?.replace("&nbsp;", " ")?.replace("&lt;", "<")?.replace("&gt;", ">")?.replace("&quot;", "\"")?.replace("&amp;", "&")
    ?.trim()?.takeIf { it.isNotBlank() }
