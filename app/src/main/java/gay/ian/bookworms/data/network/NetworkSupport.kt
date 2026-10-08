package gay.ian.bookworms.data.network

import gay.ian.bookworms.domain.SourceFailure
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import java.io.IOException
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlin.coroutines.resumeWithException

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
