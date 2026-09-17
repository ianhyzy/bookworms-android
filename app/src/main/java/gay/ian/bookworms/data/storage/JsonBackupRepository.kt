package gay.ian.bookworms.data.storage

import gay.ian.bookworms.domain.*
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.security.MessageDigest

/** Strict, bounded interchange decoding happens before any active data can be changed. */
class JsonBackupRepository : BackupRepository {
    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = false }
    override fun encode(archive: BackupArchive): ByteArray {
        validate(archive)
        return json.encodeToString(archive).toByteArray(Charsets.UTF_8).also {
            require(it.size <= MAX_BYTES) { "Backup exceeds the 32 MB limit." }
        }
    }
    override fun decode(bytes: ByteArray): BackupArchive {
        require(bytes.isNotEmpty() && bytes.size <= MAX_BYTES) { "Choose a Bookworms backup under 32 MB." }
        val archive = try { json.decodeFromString<BackupArchive>(bytes.toString(Charsets.UTF_8)) }
        catch (_: SerializationException) { throw IllegalArgumentException("This file is not a supported Bookworms backup.") }
        validate(archive)
        return archive
    }
    fun validate(archive: BackupArchive) {
        require(archive.schemaVersion == 1) { "This backup version is not supported." }
        require(archive.exportedAt >= 0) { "Backup date is invalid." }
        require(archive.preferences == archive.preferences.validated()) { "Backup settings are invalid." }
        require(archive.configurations.size <= Source.entries.size && archive.snapshots.size <= Source.entries.size)
        require(archive.configurations.map { it.source }.distinct().size == archive.configurations.size)
        require(archive.snapshots.map { it.source }.distinct().size == archive.snapshots.size)
        archive.configurations.forEach { config ->
            require(config.accountId.isNotBlank() && config.accountId.length <= 256)
            require(config.username.length <= 256 && config.server.length <= 2_048)
            if (config.source == Source.HARDCOVER) {
                require(config.accountId.toLongOrNull()?.let { it > 0 && it.toString() == config.accountId } == true)
                require(config.server.isEmpty())
            } else {
                require(config.accountId.matches(Regex("[a-f0-9]{64}")))
                require(config.username.isNotBlank() && ':' !in config.username && config.username.none { it.isISOControl() })
                val url = config.server.toHttpUrlOrNull()
                require(url != null && url.isHttps && url.username.isEmpty() && url.password.isEmpty() && url.query == null && url.fragment == null)
                val canonical = url.toString().trimEnd('/')
                val expected = MessageDigest.getInstance("SHA-256").digest((canonical + "\n" + config.username).toByteArray(Charsets.UTF_8))
                    .joinToString("") { "%02x".format(it) }
                require(config.accountId == expected) { "CWA backup account identity does not match its server and username." }
            }
        }
        archive.snapshots.forEach { snapshot ->
            require(snapshot.syncedAt >= 0 && snapshot.books.size <= MAX_BOOKS)
            require(archive.configurations.any { it.source == snapshot.source && it.accountId == snapshot.accountId })
            require(snapshot.books.map { it.id }.distinct().size == snapshot.books.size)
            snapshot.books.forEach { book ->
                require(book.id > 0 && book.coverSource in book.sources)
                require(book.title.isNotBlank() && book.title.length <= 4_096 && book.author.length <= 4_096)
                require((book.description?.length ?: 0) <= 200_000)
                require(book.sources.isNotEmpty() && snapshot.source in book.sources)
                require(book.personalRating == null || book.personalRating.isFinite() && book.personalRating in 0.0..5.0)
                require(book.communityRating == null || book.communityRating.isFinite() && book.communityRating in 0.0..5.0)
                require(book.pageCount == null || book.pageCount >= 0)
                require(book.ratingsCount == null || book.ratingsCount >= 0)
                require(book.ratingDistribution.size <= 11 && book.ratingDistribution.all { it >= 0 })
                require(book.genres.size <= 100 && book.genres.all { it.length <= 256 })
                book.coverUrl?.let { value ->
                    require(value.length <= 4_096)
                    val url = value.toHttpUrlOrNull()
                    require(url != null && url.isHttps && url.username.isEmpty() && url.password.isEmpty())
                }
            }
        }
    }
    companion object { const val MAX_BYTES = 32 * 1024 * 1024; const val MAX_BOOKS = 100_000 }
}
