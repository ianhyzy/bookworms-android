package gay.ian.bookworms.tools

import gay.ian.bookworms.data.network.HardcoverClient
import gay.ian.bookworms.domain.Activity
import gay.ian.bookworms.domain.Book
import gay.ian.bookworms.domain.Destination
import gay.ian.bookworms.domain.LibraryRules
import gay.ian.bookworms.domain.ON_THIS_DAY_LIMIT
import gay.ian.bookworms.domain.Preferences
import gay.ian.bookworms.domain.RatedBook
import gay.ian.bookworms.domain.Reader
import gay.ian.bookworms.domain.SeriesInfo
import gay.ian.bookworms.domain.SocialSnapshot
import gay.ian.bookworms.domain.SourceFailure
import gay.ian.bookworms.domain.finishedOnThisDay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.time.LocalDate
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/** Explicit developer tool, never a test or an application entry point. */
object PrivateHardcoverFixtureTool {
    private val json = Json { encodeDefaults = true }
    // The snapshot limits that scripts/private_fixture.py defines and the host and emulator enforce.
    private const val MAX_IMAGE_BYTES = 8 * 1024 * 1024
    private const val MAX_ARTWORK_BYTES = 160L * 1024 * 1024
    private const val MAX_COVERS = 200
    private val directoryPermissions = PosixFilePermissions.fromString("rwx------")
    private val filePermissions = PosixFilePermissions.fromString("rw-------")

    @JvmStatic
    fun main(args: Array<String>) {
        try {
            if (args.isNotEmpty()) abort("ARGUMENTS_UNSUPPORTED")
            val output = prepareOutput()
            val token = readToken()
            runBlocking { prepareFixture(output, token) }
        } catch (failure: Exception) {
            // Exception messages can originate from processes or response data. Only fixed codes leave this boundary.
            val status = when (failure) {
                is ToolFailure -> failure.code
                is SourceFailure -> "HARDCOVER_${failure.kind.name}"
                is CancellationException -> "CANCELED"
                else -> "PREPARATION_FAILED"
            }
            System.err.println("Private Hardcover fixture: $status. No completed fixture was published.")
            exitProcess(1)
        }
    }

    private fun prepareOutput(): Path {
        val root = Path.of("").toRealPath()
        if (!Files.isRegularFile(root.resolve("app/build.gradle.kts"))) abort("WRONG_WORKING_DIRECTORY")
        val local = root.resolve(".local")
        Files.createDirectories(local)
        if (local.toRealPath() != local) abort("OUTPUT_SYMLINK_REJECTED")
        val value = System.getenv("BOOKWORMS_PRIVATE_FIXTURE_OUTPUT") ?: abort("OUTPUT_REQUIRED")
        val output = Path.of(value).toAbsolutePath().normalize()
        if (!output.startsWith(local) || output == local) abort("OUTPUT_MUST_BE_PRIVATE_LOCAL_DIRECTORY")
        var existing = output
        while (!Files.exists(existing)) existing = existing.parent ?: abort("INVALID_OUTPUT")
        if (!existing.toRealPath().startsWith(local) || existing.toRealPath() != existing) abort("OUTPUT_SYMLINK_REJECTED")
        Files.createDirectories(output)
        if (output.toRealPath() != output) abort("OUTPUT_SYMLINK_REJECTED")
        Files.list(output).use { if (it.findAny().isPresent) abort("OUTPUT_MUST_BE_EMPTY") }
        Files.setPosixFilePermissions(output, directoryPermissions)
        val relative = root.relativize(output.resolve("fixture.json")).toString()
        val ignored = ProcessBuilder("git", "check-ignore", "--quiet", "--", relative)
            .directory(root.toFile()).redirectError(ProcessBuilder.Redirect.to(File("/dev/null")))
            .redirectOutput(ProcessBuilder.Redirect.to(File("/dev/null"))).start()
        if (!ignored.waitFor(15, TimeUnit.SECONDS)) { ignored.destroyForcibly(); abort("IGNORE_CHECK_TIMEOUT") }
        if (ignored.exitValue() != 0) abort("OUTPUT_NOT_GIT_IGNORED")
        return output
    }

    private fun readToken(): String {
        val reference = System.getenv("BOOKWORMS_HARDCOVER_SECRET_REF") ?: abort("SECRET_REFERENCE_REQUIRED")
        if (!reference.startsWith("op://") || reference.length > 2048 || reference.any { it.isISOControl() })
            abort("INVALID_SECRET_REFERENCE")
        val process = ProcessBuilder("op", "read", "--no-newline", reference)
            .redirectError(ProcessBuilder.Redirect.to(File("/dev/null"))).start()
        try {
            if (!process.waitFor(180, TimeUnit.SECONDS)) abort("ONEPASSWORD_TIMEOUT")
            if (process.exitValue() != 0) abort("ONEPASSWORD_READ_FAILED")
            val bytes = process.inputStream.use { readBounded(it, 8193) }
            try {
                if (bytes.size > 8192) abort("INVALID_SECRET_LENGTH")
                // Hardcover's API page shows a personal access token after "Bearer ".
                val token = bytes.toString(Charsets.UTF_8).trim().let { if (it.startsWith("bearer ", true)) it.substring(7).trim() else it }
                return HardcoverClient.headerSafeToken(token) ?: abort("INVALID_SECRET")
            } finally { bytes.fill(0) }
        } finally {
            if (process.isAlive) process.destroyForcibly()
            process.inputStream.close()
            process.errorStream.close()
            process.outputStream.close()
        }
    }

    private suspend fun prepareFixture(output: Path, token: String) {
        val warnings = mutableListOf<String>()
        val client = HardcoverClient()
        val owner = client.verify(token)
        val books = client.library(token, emptyList())
        val preparedAt = System.currentTimeMillis()
        println("Private Hardcover fixture: verified account and loaded ${books.size} library books.")
        // The drawer's photo and name, which the app saves with the account; only the verified account's profile is kept.
        val profile = loadOrEmpty<Reader>("profile", warnings) { listOfNotNull(client.owner(token)?.takeIf { it.id == owner.id }) }.values.singleOrNull()
        val series = loadOrEmpty<SeriesInfo>("series", warnings) { client.series(token, books.flatMap { it.seriesIds }.toSet(), previous = null) }
        // Following and the feed leave out blocked readers; a block list that cannot load fails them, never unfiltered.
        val following = loadOrEmpty<Reader>("following", warnings) { client.following(token, owner.id) }
        // As in the app, the feed reads the readers Following loaded, so it fails with Following.
        val activities = if (following.succeeded) loadOrEmpty<Activity>("activities", warnings) { client.activities(token, following.values.map { it.id }) }
            else LoadResult(emptyList(), false)
        val rated = loadOrEmpty<RatedBook>("ownBooks", warnings) { client.ratedBooks(token, owner.id) }
        val ignored = loadOrEmpty<Long>("ignoredBooks", warnings) { client.ignoredBooks(token, owner.id).toList() }
        // As in the app, the own library counts as synced only with its Ignored shelf, so Friends' Picks stays empty without it.
        val ownBooks = if (ignored.succeeded) rated else LoadResult(emptyList(), false)
        val selectedValue = System.getenv("BOOKWORMS_HARDCOVER_READER_ID")
        val selectedId = if (selectedValue != null) {
            selectedValue.toLongOrNull()?.takeIf { id -> id > 0 && following.values.any { it.id == id } }
                ?: abort("COMPARISON_READER_NOT_VERIFIED")
        } else following.values.firstOrNull()?.id
        val preferences = Preferences(readerId = selectedId)
        // The app's own rule: the comparison reader, then up to 10 readers for Friends' Picks.
        val feed = SocialSnapshot(owner.id.toString(), following = following.values, activities = activities.values)
        val readers = LibraryRules.syncedReaders(feed, selectedId, preferences.activeViews)
        // A reader synced only for Friends' Picks reports its failure under that view alone, as in the app.
        val readerBooks = readers.mapNotNull { (id, views) ->
            val label = if (views.any { it == Destination.COMPARISON || it == Destination.SHARED }) "readerBooks" else "pickReaderBooks"
            loadOrEmpty(label, warnings) { client.ratedBooks(token, id) }.takeIf { it.succeeded }?.let { id to it.values }
        }.toMap()
        val social = SocialSnapshot(
            ownerId = owner.id.toString(), following = following.values, activities = activities.values,
            ownBooks = ownBooks.values, ignoredBooks = ignored.values.toSet(), readerBooks = readerBooks,
            syncedAt = preparedAt,
            followingSyncedAt = if (following.succeeded) preparedAt else 0,
            activitiesSyncedAt = if (activities.succeeded) preparedAt else 0,
            ownBooksSyncedAt = if (ownBooks.succeeded) preparedAt else 0,
            readerSyncedAt = readerBooks.mapValues { preparedAt },
        )
        // Keep complete snapshots above; apply the product's limits only to prepared artwork.
        val shelf = LibraryRules.select(books, preferences)
        val selectedBooks = readerBooks[selectedId].orEmpty()
        val picks = LibraryRules.friendPicks(social)
        val owned = books.associateBy { it.id }
        val visibleBooks = buildList {
            addAll(shelf)
            addAll(activities.values.take(20).mapNotNull { it.book })
            addAll(LibraryRules.comparison(ownBooks.values, preferences).map { it.book })
            addAll(LibraryRules.comparison(selectedBooks, preferences).map { it.book })
            addAll(LibraryRules.shared(ownBooks.values, selectedBooks).map { it.book })
            addAll(picks.map { it.book })
            addAll(listOfNotNull(profile?.avatarArtwork()))
            addAll(picks.flatMap { it.fans.take(3) }.distinctBy { it.id }.mapNotNull { it.avatarArtwork() })
            addAll(finishedOnThisDay(books, LocalDate.now()).take(ON_THIS_DAY_LIMIT))
            // Series covers last, starting with the shelf's series, so the cover bound drops them first.
            val bySeries = series.values.associateBy { it.id }
            (shelf.flatMap { it.seriesIds } + bySeries.keys.sorted()).distinct().mapNotNull(bySeries::get).flatMap { it.books }
                .forEach { entry -> add(owned[entry.id] ?: Book(entry.id, entry.title, coverUrl = entry.coverUrl)) }
        }
        val artwork = prepareArtwork(output, visibleBooks, token, warnings)
        val document = buildJsonObject {
            put("schemaVersion", 1)
            put("preparedAt", preparedAt)
            put("owner", json.encodeToJsonElement(owner))
            profile?.let { put("profile", json.encodeToJsonElement(it)) }
            put("preferences", json.encodeToJsonElement(preferences))
            put("books", json.encodeToJsonElement(books))
            put("series", json.encodeToJsonElement(series.values))
            put("social", json.encodeToJsonElement(social))
            put("artwork", json.encodeToJsonElement(artwork))
            put("warnings", json.encodeToJsonElement(warnings))
        }
        val encoded = json.encodeToString(document).toByteArray(Charsets.UTF_8)
        if (containsSecret(encoded, token)) abort("SECRET_IN_FIXTURE_REJECTED")
        // Every file is checked before the final atomic completion marker is installed.
        Files.walk(output).use { paths ->
            paths.filter { Files.isRegularFile(it) }.forEach {
                if (containsSecret(Files.readAllBytes(it), token)) abort("SECRET_IN_ARTWORK_REJECTED")
            }
        }
        rejectSecretInGit(token)
        val temporary = output.resolve("fixture.pending")
        privateWrite(temporary, encoded)
        Files.move(temporary, output.resolve("fixture.json"), StandardCopyOption.ATOMIC_MOVE)
        println("Private Hardcover fixture: complete; books=${books.size}, series=${series.values.size}, following=${following.values.size}, " +
            "activities=${activities.values.size}, ownRated=${ownBooks.values.size}, readerLibraries=${readerBooks.size}, " +
            "picks=${picks.size}, covers=${artwork.size}, warnings=${warnings.size}.")
    }

    private data class LoadResult<T>(val values: List<T>, val succeeded: Boolean)

    private suspend fun <T> loadOrEmpty(label: String, warnings: MutableList<String>, load: suspend () -> List<T>): LoadResult<T> = try {
        LoadResult(load(), true)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        val kind = (failure as? SourceFailure)?.kind?.name ?: "UNAVAILABLE"
        warnings += "$label:$kind"
        println("Private Hardcover fixture: $label unavailable ($kind).")
        LoadResult(emptyList(), false)
    }

    private fun prepareArtwork(output: Path, books: List<Book>, token: String, warnings: MutableList<String>): Map<String, String> {
        val directory = output.resolve("covers")
        Files.createDirectory(directory)
        Files.setPosixFilePermissions(directory, directoryPermissions)
        // This client has no authentication or cookies and never follows redirects.
        val http = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .callTimeout(30, TimeUnit.SECONDS).build()
        val result = linkedMapOf<String, String>()
        var totalBytes = 0L
        var failures = 0
        var budgetExceeded = false
        for (value in books.mapNotNull { it.coverUrl }.distinct().take(MAX_COVERS)) {
            if (containsSecret(value.toByteArray(Charsets.UTF_8), token)) abort("SECRET_IN_ARTWORK_URL_REJECTED")
            val url = value.toHttpUrlOrNull()?.takeIf { it.isHttps && it.username.isEmpty() && it.password.isEmpty() }
            if (url == null) { failures++; continue }
            val remaining = (MAX_ARTWORK_BYTES - totalBytes).coerceAtMost(MAX_IMAGE_BYTES.toLong()).toInt()
            if (remaining <= 0) { budgetExceeded = true; break }
            try {
                val request = Request.Builder().url(url).header("User-Agent", "Bookworms private local preview").get().build()
                http.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) throw ArtworkUnavailable()
                    val body = response.body ?: throw ArtworkUnavailable()
                    if (body.contentLength() > remaining) throw ArtworkUnavailable()
                    val type = body.contentType()?.let { "${it.type}/${it.subtype}" }.orEmpty()
                    if (!type.startsWith("image/")) throw ArtworkUnavailable()
                    val bytes = body.byteStream().use { stream ->
                        val buffer = ByteArray(16 * 1024)
                        val memory = ByteArrayOutputStream()
                        while (true) {
                            val count = stream.read(buffer)
                            if (count < 0) break
                            if (memory.size() + count > remaining) throw ArtworkUnavailable()
                            memory.write(buffer, 0, count)
                        }
                        memory.toByteArray()
                    }
                    if (bytes.isEmpty()) throw ArtworkUnavailable()
                    if (containsSecret(bytes, token)) abort("SECRET_IN_ARTWORK_REJECTED")
                    val name = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
                        .joinToString("") { "%02x".format(it) } + ".image"
                    privateWrite(directory.resolve(name), bytes)
                    totalBytes += bytes.size
                    result[value] = name
                }
            } catch (failure: ToolFailure) { throw failure }
            catch (_: Exception) { failures++ }
        }
        http.connectionPool.evictAll()
        http.dispatcher.executorService.shutdown()
        if (failures > 0) warnings += "artwork:UNAVAILABLE:$failures"
        if (budgetExceeded) warnings += "artwork:BYTE_BUDGET_REACHED"
        return result
    }

    private fun rejectSecretInGit(token: String) {
        // Feed the exact token through stdin so neither process arguments nor diagnostics contain it.
        for (cached in listOf(false, true)) {
            val command = mutableListOf("git", "grep", "--quiet", "--fixed-strings", "--text")
            if (cached) command += "--cached"
            command += listOf("-f", "-", "--")
            val process = ProcessBuilder(command).redirectOutput(ProcessBuilder.Redirect.to(File("/dev/null")))
                .redirectError(ProcessBuilder.Redirect.to(File("/dev/null"))).start()
            try {
                process.outputStream.bufferedWriter(Charsets.UTF_8).use { it.write(token); it.newLine() }
                if (!process.waitFor(30, TimeUnit.SECONDS)) abort("GIT_SECRET_SCAN_TIMEOUT")
                when (process.exitValue()) {
                    0 -> abort("SECRET_IN_GIT_REJECTED")
                    1 -> Unit
                    else -> abort("GIT_SECRET_SCAN_FAILED")
                }
            } finally { if (process.isAlive) process.destroyForcibly() }
        }
    }

    private fun readBounded(stream: InputStream, limit: Int): ByteArray {
        val memory = ByteArrayOutputStream()
        val buffer = ByteArray(1024)
        while (memory.size() < limit) {
            val count = stream.read(buffer, 0, minOf(buffer.size, limit - memory.size()))
            if (count < 0) break
            memory.write(buffer, 0, count)
        }
        buffer.fill(0)
        return memory.toByteArray()
    }

    private fun privateWrite(path: Path, bytes: ByteArray) {
        Files.createFile(path, PosixFilePermissions.asFileAttribute(filePermissions))
        Files.write(path, bytes)
    }

    private fun containsSecret(bytes: ByteArray, token: String): Boolean {
        val secret = token.toByteArray(Charsets.UTF_8)
        val marker = "hc_pat_".toByteArray(Charsets.UTF_8)
        return try {
            // Reject the PAT marker too, including when JSON escaping would change the complete token.
            listOf(secret, marker).any { candidate ->
                (0..bytes.size - candidate.size).any { start ->
                    candidate.indices.all { offset -> bytes[start + offset] == candidate[offset] }
                }
            }
        } finally { secret.fill(0) }
    }

    private class ArtworkUnavailable : Exception()
    private class ToolFailure(val code: String) : Exception()
    private fun abort(code: String): Nothing = throw ToolFailure(code)
}
