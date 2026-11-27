package gay.ian.bookworms.data

import android.annotation.SuppressLint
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
import gay.ian.bookworms.data.network.isSafeHttps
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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.max

/** Excludes other apps' clearable caches, so optional covers never count on the system evicting them. */
@SuppressLint("UsableSpace")
private fun usableCacheSpace(context: Context) = context.applicationContext.cacheDir.usableSpace

/** Network access ends here. Browsing, details and the display session receive local paths only. */
class DefaultArtworkRepository(
    context: Context,
    private val credentials: CredentialRepository,
    client: OkHttpClient = OkHttpClient(),
    /** Free bytes on the cache volume; at or below [BROWSE_FREE_SPACE], browsing covers are removed. */
    private val freeSpace: () -> Long = { usableCacheSpace(context) },
) : ArtworkRepository {
    private val appContext = context.applicationContext
    private val directory = File(context.cacheDir, "prepared_covers").apply { mkdirs() }
    /** Covers beyond the library, such as unowned series books. Library trimming never counts them. */
    private val browseDirectory = File(context.cacheDir, "browse_covers").apply { mkdirs() }
    /** When each browsing cover last failed, so it waits [BROWSE_RETRY] before another attempt. */
    private val browseFailures = ConcurrentHashMap<String, Long>()
    private val gate = Mutex()
    private val epochs = Source.entries.associateWith { AtomicLong() }
    /**
     * The library tier's covers with their proportions, so composition finds a cover without parsing,
     * hashing, or disk access. Only code holding [gate] writes it, and entries leave before their files
     * do. Keys exist only for URLs [target] accepted, so a hit names the file [target] would compute.
     * [MAX_ENTRIES] bounds it.
     */
    private val prepared = ConcurrentHashMap<CoverKey, CachedCover>()
    /**
     * The browsing tier's covers by URL, so composition finds a series cover without hashing or disk
     * access. Like [prepared], only code holding [gate] writes it, and entries leave before their files do.
     */
    private val browsed = ConcurrentHashMap<String, CachedCover>()
    // Automatic redirects are disabled because CWA authorization must never follow another origin.
    private val http = client.newBuilder().followRedirects(false).followSslRedirects(false)
        .connectTimeout(12, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).callTimeout(20, TimeUnit.SECONDS).build()
    private val lowMemory = (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).isLowRamDevice
    private val memoryBudget = if (lowMemory) 12L * 1024 * 1024 else 32L * 1024 * 1024
    val imageLoader = ImageLoader.Builder(context)
        .memoryCache { MemoryCache.Builder().maxSizeBytes(memoryBudget).build() }
        .diskCache(null) // Prepared images already have a bounded disk store and are safe local inputs.
        .build()

    override fun cachedPath(book: Book, configurations: List<SourceConfiguration>) = cachedCover(book, configurations)?.path

    override fun cachedCover(book: Book, configurations: List<SourceConfiguration>): CachedCover? {
        key(book, configurations)?.let { key -> prepared[key]?.let { return it } }
        if (book.coverSource == Source.HARDCOVER) book.coverUrl?.let(browsed::get)?.let { return it }
        // Not indexed yet: before this process's first preparation, or in the screensaver, which never prepares.
        return diskPath(book, configurations)?.let { CachedCover(it, ratio = null) }
    }

    /** The lookup without the index: it parses, hashes, and reads file metadata on the calling thread. */
    private fun diskPath(book: Book, configurations: List<SourceConfiguration>): String? {
        val target = target(book, configurations) ?: return null
        if (target.isFile && target.length() > 0) return target.absolutePath
        // Composition calls this on the main thread, so the browsing path is hashed only when needed.
        if (book.coverSource != Source.HARDCOVER) return null
        return browseTarget(book.coverUrl!!).takeIf { it.isFile && it.length() > 0 }?.absolutePath
    }

    /**
     * Keeps the first [BROWSE_DISK] of `urls` that the library tier lacks, downloading them
     * anonymously and smaller than library covers, and removes other browsing covers, so an
     * unchanged list downloads nothing again. Low free space removes the tier instead. A Hardcover
     * account change discards pending work. File writes take [gate] one at a time, so library
     * preparation never waits behind the whole list.
     */
    override suspend fun prefetchBrowsing(urls: List<String>, configurations: List<SourceConfiguration>) = withContext(Dispatchers.IO) {
        val epoch = epochs.getValue(Source.HARDCOVER).get()
        fun current() = epoch == epochs.getValue(Source.HARDCOVER).get()
        val kept = hashSetOf<File>()
        var bytes = 0L
        browseDirectory.mkdirs()
        if (freeSpace() > BROWSE_FREE_SPACE) for (value in urls.distinct()) {
            if (bytes >= BROWSE_DISK || !current()) break
            ensureActive()
            val url = value.toHttpUrlOrNull()?.takeIf { it.isSafeHttps() } ?: continue
            // A public Hardcover cover the library tier already holds needs no second copy.
            if (target(Book(0, "", coverUrl = value), configurations)?.isFile == true) continue
            val destination = browseTarget(value)
            val failed = browseFailures[value]?.let { System.currentTimeMillis() - it in 0 until BROWSE_RETRY } == true
            if (!destination.isFile && !failed) try {
                val downloaded = download(url, authorization = null, credentialBase = null)
                ensureActive()
                gate.withLock { if (current()) writePrepared(downloaded, destination, if (lowMemory) 600 else 900) }
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { browseFailures[value] = System.currentTimeMillis() }
            if (destination.isFile) {
                kept += destination
                bytes += destination.length()
                gate.withLock { if (current()) browsed[value] = CachedCover(destination.absolutePath, ratio = null) }
            }
        }
        gate.withLock {
            ensureActive()
            if (current()) {
                val paths = kept.mapTo(HashSet()) { it.absolutePath }
                browsed.values.removeAll { it.path !in paths }
                browseDirectory.listFiles()?.filter { it !in kept }?.forEach { it.delete() }
            }
        }
    }

    override suspend fun prepare(books: List<Book>, configurations: List<SourceConfiguration>) = withContext(Dispatchers.IO) {
        val batchEpochs = epochs.mapValues { it.value.get() }
        gate.withLock {
            val selected = books.take(MAX_ENTRIES).mapNotNull { book -> target(book, configurations)?.let { book to it } }
            fun current(book: Book) = batchEpochs.getValue(book.coverSource) == epochs.getValue(book.coverSource).get()
            // Covers already stored are indexed before any download, so browsing reads them from memory at once.
            val missing = HashSet<File>()
            for ((book, destination) in selected) {
                if (!destination.exists()) missing += destination
                else if (current(book)) record(book, destination, configurations)
            }
            // Network failures get one more attempt after the rest of the batch; policy rejections do not.
            val failed = selected.filter { (book, destination) -> current(book) && !destination.exists() && store(book, destination, configurations, ::current) == Stored.RETRY }
            failed.forEach { (book, destination) -> if (current(book)) store(book, destination, configurations, ::current) }
            for ((index, entry) in selected.withIndex()) {
                val (book, destination) = entry
                if (!current(book) || !destination.exists()) continue
                destination.setLastModified(System.currentTimeMillis())
                if (destination in missing) record(book, destination, configurations, again = true)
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
        // [target] accepted `book`, so its cover URL passed the policy, and a CWA book's configuration is enabled and verified.
        val config = configurations.firstOrNull { it.source == book.coverSource && it.enabled }
        // Only Hardcover books have an alternate, and it's public, so it needs only the URL check.
        for (candidate in listOfNotNull(book.coverUrl, book.alternateCoverUrl.takeIf { book.coverSource == Source.HARDCOVER })) {
            coroutineContext.ensureActive()
            try {
                val url = candidate.toHttpUrlOrNull()?.takeIf { it.isSafeHttps() } ?: continue
                val authorization = if (book.coverSource == Source.CWA) {
                    Credentials.basic(checkNotNull(config).username, credentials.read(Source.CWA) ?: return Stored.NO, Charsets.UTF_8)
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
                prepared.keys.removeAll { it.source == source }
                directory.listFiles()?.filter { it.name.startsWith(source.name.lowercase() + "_") }?.forEach { it.delete() }
                if (source == Source.HARDCOVER) {
                    browseFailures.clear()
                    browsed.clear()
                    browseDirectory.listFiles()?.forEach { it.delete() }
                }
                imageLoader.memoryCache?.clear()
            }
        }
    }

    /**
     * The library-tier file for `book`'s cover, or `null` when policy forbids it: [key]'s account
     * checks, plus an HTTPS URL without credentials that, for CWA, stays within the configured server.
     */
    private fun target(book: Book, configurations: List<SourceConfiguration>): File? {
        val key = key(book, configurations) ?: return null
        val url = key.url.toHttpUrlOrNull()?.takeIf { it.isSafeHttps() } ?: return null
        if (key.source == Source.CWA && key.server.toHttpUrlOrNull()?.let { CwaClient.safeWithinBase(it, url) } != true) return null
        return File(directory, key.source.name.lowercase() + "_" + sha256(key.account + "\n" + url) + ".jpg")
    }

    /** A library-tier cover's identity: its source, the account and server that partition it, and its URL as the book gives it. */
    private data class CoverKey(val source: Source, val account: String, val server: String, val url: String)

    /**
     * The account checks of the cover policy, without parsing or hashing: a CWA cover needs its
     * account enabled and verified. `null` means the book shows substitute art.
     */
    private fun key(book: Book, configurations: List<SourceConfiguration>): CoverKey? {
        val url = book.coverUrl ?: return null
        val config = configurations.firstOrNull { it.source == book.coverSource && it.enabled }
        if (book.coverSource == Source.CWA && (config == null || config.requiresVerification)) return null
        return CoverKey(book.coverSource, config?.accountId ?: "public", config?.server.orEmpty(), url)
    }

    /**
     * Indexes `destination` with the proportions read from its header, once per file unless `again`,
     * which a newly stored file needs. A file that does not decode stays out. Hold [gate].
     */
    private fun record(book: Book, destination: File, configurations: List<SourceConfiguration>, again: Boolean = false) {
        val key = key(book, configurations) ?: return
        if (!again && prepared[key]?.path == destination.absolutePath) return
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(destination.absolutePath, bounds)
        if (bounds.outWidth > 0 && bounds.outHeight > 0) prepared[key] = CachedCover(destination.absolutePath, bounds.outWidth.toFloat() / bounds.outHeight)
        else prepared.remove(key)
    }

    private fun browseTarget(url: String) = File(browseDirectory, "hardcover_browse_" + sha256(url) + ".jpg")
    // Runs on the main thread when a cover isn't indexed yet.
    private fun sha256(value: String) = MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).toHexString()

    private suspend fun download(original: HttpUrl, authorization: String?, credentialBase: HttpUrl?): ByteArray {
        var url = original
        repeat(4) {
            val request = Request.Builder().url(url).apply { authorization?.let { header("Authorization", it) } }.build()
            val result = fetch(request)
            result.bytes?.let { return it }
            val next = result.redirect?.let { url.resolve(it) } ?: error("Missing redirect")
            require(next.isSafeHttps())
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
                            // Rate limits and server errors may pass, so they fail like the network and are retried.
                            if (it.code == 429 || it.code in 500..599) throw IOException("HTTP ${it.code}")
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

    private fun writePrepared(bytes: ByteArray, destination: File, maximum: Int = if (lowMemory) 960 else 1440) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        require(bounds.outWidth > 0 && bounds.outHeight > 0 && bounds.outWidth.toLong() * bounds.outHeight <= 40_000_000)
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

    /** Deletes the oldest covers outside `retained` until the tier fits its bounds; their index entries leave first. */
    private fun trim(retained: Set<String>) {
        val all = directory.listFiles()?.filter { it.isFile }?.sortedBy { it.lastModified() }.orEmpty()
        var bytes = all.sumOf { it.length() }
        var count = all.size
        val doomed = mutableListOf<File>()
        for (file in all.sortedBy { if (it.absolutePath in retained) 1 else 0 }) {
            if (count <= MAX_ENTRIES && bytes <= MAX_DISK) break
            doomed += file
            bytes -= file.length()
            count--
        }
        val paths = doomed.mapTo(HashSet()) { it.absolutePath }
        prepared.values.removeAll { it.path in paths }
        doomed.forEach { it.delete() }
        // The system can clear the cache folder as well, so entries whose files are gone leave too.
        val remaining = directory.listFiles()?.mapTo(HashSet()) { it.absolutePath }.orEmpty()
        prepared.values.removeAll { it.path !in remaining }
    }

    companion object {
        // Every prepared list at once: My Shelf, its filter, both comparison rows, Year in Review,
        // Book Club, and Friends' Picks at 40 books each, 20 feed books, 5 on-this-day books, and
        // 40 reader photos. MAX_DISK still bounds the bytes.
        const val MAX_ENTRIES = 360
        // Guards memory while the original is held before downsampling; covers are far smaller.
        const val MAX_DOWNLOAD = 30 * 1024 * 1024L
        const val MAX_DISK = 160 * 1024 * 1024L
        // Browsing covers are reconstructible, so they get a smaller budget and yield to low free space.
        const val BROWSE_DISK = 80 * 1024 * 1024L
        const val BROWSE_FREE_SPACE = 1_000_000_000L
        const val BROWSE_RETRY = 5 * 60 * 1000L
    }
}
