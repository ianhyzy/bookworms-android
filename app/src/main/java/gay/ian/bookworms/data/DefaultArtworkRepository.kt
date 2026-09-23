package gay.ian.bookworms.data

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import coil3.ImageLoader
import coil3.memory.MemoryCache
import coil3.request.ImageRequest
import coil3.request.allowHardware
import gay.ian.bookworms.domain.*
import gay.ian.bookworms.data.network.CwaClient
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.max

/** Network access ends here. Browsing, details and the display session receive local paths only. */
class DefaultArtworkRepository(
    context: Context,
    private val credentials: CredentialRepository,
    client: OkHttpClient = OkHttpClient(),
) : ArtworkRepository {
    private val appContext = context.applicationContext
    private val directory = File(context.cacheDir, "prepared_covers").apply { mkdirs() }
    private val gate = Mutex()
    private val epochs = Source.entries.associateWith { AtomicLong() }
    // Automatic redirects are disabled because CWA authorization must never follow another origin.
    private val http = client.newBuilder().followRedirects(false).followSslRedirects(false)
        .connectTimeout(12, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).callTimeout(20, TimeUnit.SECONDS).build()
    private val lowMemory = (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).isLowRamDevice
    private val memoryBudget = if (lowMemory) 12L * 1024 * 1024 else 32L * 1024 * 1024
    val imageLoader = ImageLoader.Builder(context)
        .memoryCache { MemoryCache.Builder().maxSizeBytes(memoryBudget).build() }
        .diskCache(null) // Prepared images already have a bounded disk store and are safe local inputs.
        .build()

    override fun cachedPath(book: Book, configurations: List<SourceConfiguration>): String? {
        val target = target(book, configurations) ?: return null
        return target.takeIf { it.isFile && it.length() > 0 }?.absolutePath
    }

    override suspend fun prepare(books: List<Book>, configurations: List<SourceConfiguration>) = withContext(Dispatchers.IO) {
        val batchEpochs = epochs.mapValues { it.value.get() }
        gate.withLock {
            val selected = books.take(MAX_ENTRIES).mapNotNull { book -> target(book, configurations)?.let { book to it } }
            fun current(book: Book) = batchEpochs.getValue(book.coverSource) == epochs.getValue(book.coverSource).get()
            // Network failures get one more attempt after the rest of the batch; policy rejections do not.
            val failed = selected.filter { (book, destination) -> current(book) && !destination.exists() && store(book, destination, configurations, ::current) == Stored.RETRY }
            failed.forEach { (book, destination) -> if (current(book)) store(book, destination, configurations, ::current) }
            for ((index, entry) in selected.withIndex()) {
                val (book, destination) = entry
                if (!current(book) || !destination.exists()) continue
                destination.setLastModified(System.currentTimeMillis())
                // Pre-decode the first visible covers; memory stays bounded even with a large source library.
                if (index < 8) {
                    imageLoader.execute(ImageRequest.Builder(appContext).data(destination).size(480, 720).allowHardware(false).build())
                }
            }
            trim(selected.map { it.second.absolutePath }.toSet())
        }
    }

    private enum class Stored { YES, RETRY, NO }

    /**
     * Downloads the book's cover, or its alternate when the preferred image fails, into
     * `destination`. Returns [Stored.RETRY] when a candidate failed only on the network; the book
     * shows its native placeholder until a cover is stored. The alternate is stored under the
     * preferred URL's key, so lookups stay stable.
     */
    private suspend fun store(book: Book, destination: File, configurations: List<SourceConfiguration>, current: (Book) -> Boolean): Stored {
        var result = Stored.NO
        val config = configurations.firstOrNull { it.source == book.coverSource && it.enabled }
        for (candidate in listOfNotNull(book.coverUrl, book.alternateCoverUrl.takeIf { book.coverSource == Source.HARDCOVER })) {
            coroutineContext.ensureActive()
            try {
                val url = candidate.toHttpUrlOrNull() ?: continue
                if (!url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty()) continue
                val authorization = if (book.coverSource == Source.CWA) {
                    if (config == null || config.requiresVerification) return Stored.NO
                    val origin = config.server.toHttpUrlOrNull() ?: return Stored.NO
                    if (!CwaClient.safeWithinBase(origin, url)) return Stored.NO
                    val secret = credentials.read(Source.CWA) ?: return Stored.NO
                    Credentials.basic(config.username, secret, Charsets.UTF_8)
                } else null
                val bytes = download(url, authorization, config?.server?.toHttpUrlOrNull())
                coroutineContext.ensureActive()
                if (!current(book)) return Stored.NO
                writePrepared(bytes, destination)
                return Stored.YES
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: IOException) { result = Stored.RETRY }
            catch (_: Exception) { continue }
        }
        return result
    }

    override suspend fun invalidate(source: Source) {
        epochs.getValue(source).incrementAndGet()
        withContext(Dispatchers.IO) {
            gate.withLock {
                directory.listFiles()?.filter { it.name.startsWith(source.name.lowercase() + "_") }?.forEach { it.delete() }
                imageLoader.memoryCache?.clear()
            }
        }
    }

    private fun target(book: Book, configurations: List<SourceConfiguration>): File? {
        val url = book.coverUrl?.toHttpUrlOrNull() ?: return null
        if (!url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty()) return null
        val config = configurations.firstOrNull { it.source == book.coverSource && it.enabled }
        if (book.coverSource == Source.CWA) {
            if (config == null || config.requiresVerification) return null
            val origin = config.server.toHttpUrlOrNull() ?: return null
            if (!CwaClient.safeWithinBase(origin, url)) return null
        }
        val account = config?.accountId ?: "public"
        val key = MessageDigest.getInstance("SHA-256").digest((account + "\n" + url).toByteArray())
            .joinToString("") { "%02x".format(it) }
        return File(directory, book.coverSource.name.lowercase() + "_" + key + ".jpg")
    }

    private suspend fun download(original: HttpUrl, authorization: String?, credentialBase: HttpUrl?): ByteArray {
        var url = original
        repeat(4) {
            val request = Request.Builder().url(url).apply { authorization?.let { header("Authorization", it) } }.build()
            val result = fetch(request)
            result.bytes?.let { return it }
            val next = result.redirect?.let { url.resolve(it) } ?: error("Missing redirect")
            require(next.isHttps && next.username.isEmpty() && next.password.isEmpty())
            require(authorization == null || credentialBase != null && CwaClient.safeWithinBase(credentialBase, next))
            url = next
        }
        error("Too many redirects")
    }

    private data class Download(val bytes: ByteArray? = null, val redirect: String? = null)
    private suspend fun fetch(request: Request): Download = suspendCancellableCoroutine { continuation ->
        val call = http.newCall(request)
        // Keep cancellation attached through body consumption, not just response headers.
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(e)
            }
            override fun onResponse(call: Call, response: Response) {
                try {
                    val result = response.use {
                        if (it.code in listOf(301, 302, 303, 307, 308)) {
                            Download(redirect = it.header("Location"))
                        } else {
                            require(it.isSuccessful)
                            val body = it.body ?: error("Missing cover")
                            require(body.contentLength() <= MAX_DOWNLOAD)
                            val bytes = body.byteStream().use { input ->
                                val output = java.io.ByteArrayOutputStream()
                                val buffer = ByteArray(16_384)
                                while (true) {
                                    val count = input.read(buffer)
                                    if (count < 0) break
                                    require(output.size() + count <= MAX_DOWNLOAD)
                                    output.write(buffer, 0, count)
                                }
                                output.toByteArray()
                            }
                            Download(bytes = bytes)
                        }
                    }
                    if (continuation.isActive) continuation.resume(result)
                } catch (failure: Exception) {
                    if (continuation.isActive) continuation.resumeWithException(failure)
                }
            }
        })
    }

    private fun writePrepared(bytes: ByteArray, destination: File) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        require(bounds.outWidth > 0 && bounds.outHeight > 0 && bounds.outWidth.toLong() * bounds.outHeight <= 40_000_000)
        val maximum = if (lowMemory) 960 else 1440
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / sample > maximum * 2) sample *= 2
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply {
            inSampleSize = sample; inPreferredConfig = Bitmap.Config.RGB_565
        }) ?: error("Invalid cover")
        val ratio = minOf(1.0, maximum.toDouble() / max(decoded.width, decoded.height))
        val bitmap = if (ratio < 1) Bitmap.createScaledBitmap(decoded, max(1, (decoded.width * ratio).toInt()), max(1, (decoded.height * ratio).toInt()), true) else decoded
        val temporary = File(destination.parentFile, destination.name + ".partial")
        try {
            temporary.outputStream().use { require(bitmap.compress(Bitmap.CompressFormat.JPEG, 88, it)) }
            require(temporary.renameTo(destination))
        } finally {
            temporary.delete()
            if (bitmap !== decoded) bitmap.recycle()
            decoded.recycle()
        }
    }

    private fun trim(retained: Set<String>) {
        val all = directory.listFiles()?.filter { it.isFile }?.sortedBy { it.lastModified() }.orEmpty().toMutableList()
        var bytes = all.sumOf { it.length() }
        var count = all.size
        for (file in all.sortedBy { if (it.absolutePath in retained) 1 else 0 }) {
            if (count <= MAX_ENTRIES && bytes <= MAX_DISK) break
            val size = file.length()
            if (file.delete()) { bytes -= size; count-- }
        }
    }

    companion object {
        // Four 40-book views, the Following feed, and 40 reader photos.
        const val MAX_ENTRIES = 240
        const val MAX_DOWNLOAD = 12 * 1024 * 1024L
        const val MAX_DISK = 160 * 1024 * 1024L
        fun sameOrigin(a: HttpUrl, b: HttpUrl) = a.scheme == b.scheme && a.host == b.host && a.port == b.port
    }
}
