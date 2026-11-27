package gay.ian.bookworms.data

import android.content.res.AssetManager
import gay.ian.bookworms.domain.Book
import gay.ian.bookworms.domain.SeriesInfo
import gay.ian.bookworms.domain.SeriesMembership
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.URI

/**
 * The owner's recent Hardcover reading, which View example profile shows read-only, as on the
 * Apple TV: books and their series, with the covers the owner chose, under the account ID
 * [ACCOUNT_ID], which no Hardcover account matches.
 *
 * The Apple TV's `scripts/export-example-profile.py` writes it into the Git-ignored
 * `ExampleProfile/` folder at the repository root, and the build packages that folder's JSON
 * files as assets under [FOLDER]. [decode] reads the exporter's shapes: `library-v1.json`, the
 * iCloud archive, and `cover-choices-v1.json`, the Apple apps' chosen-cover records. It is real
 * reading history shipped with the owner's consent; tests decode fictional profiles only.
 */
class ExampleProfile(val books: List<Book>, val series: List<SeriesInfo>) {
    companion object {
        const val ACCOUNT_ID = "example"
        /** The assets folder, named like the repository folder it comes from. */
        const val FOLDER = "ExampleProfile"
        private const val LIBRARY = "library-v1.json"
        private const val COVER_CHOICES = "cover-choices-v1.json"
        private val json = Json { ignoreUnknownKeys = true }

        /**
         * Reads the bundled profile off the main thread, or `null` in builds without its library,
         * which then don't offer View example profile.
         */
        fun bundled(assets: AssetManager): (suspend () -> ExampleProfile?)? {
            if (LIBRARY !in assets.list(FOLDER).orEmpty()) return null
            return {
                withContext(Dispatchers.IO) {
                    fun read(name: String) = runCatching { assets.open("$FOLDER/$name").use { it.readBytes().decodeToString() } }.getOrNull()
                    read(LIBRARY)?.let { decode(it, read(COVER_CHOICES)) }
                }
            }
        }

        /**
         * The profile in `library`, with each valid chosen cover in `coverChoices` set as its book's
         * cover, as tvOS's `ExampleProfile.load(from:)` reads it. Returns `null` when the library
         * can't be decoded or holds no version 1 Hardcover source for [ACCOUNT_ID]. Choices that
         * fail validation are left out, and missing or unreadable choices read as none.
         */
        fun decode(library: String, coverChoices: String?): ExampleProfile? {
            val archive = runCatching { json.decodeFromString<Archive>(library) }.getOrNull()?.takeIf { it.version == 1 } ?: return null
            val source = archive.sources.firstOrNull { it.source == "hardcover" && it.accountId == ACCOUNT_ID } ?: return null
            val books = source.books.distinctBy { it.id }
            val ids = books.map { it.id }.toSet()
            val chosen = coverChoices?.let { runCatching { json.decodeFromString<Map<String, CoverChoice>>(it) }.getOrNull() }.orEmpty()
                .values.filter { it.bookId in ids && it.isValid() }.associate { it.bookId to it.coverUrl }
            return ExampleProfile(books.map { it.book(chosen[it.id]) }, source.series.orEmpty().map { it.info() })
        }

        /**
         * Whether `url` is an HTTPS address on a public host name, as tvOS's `CoverChoiceV1.allows`
         * accepts a synced cover: no credentials, port, or fragment, and no local or numeric host.
         */
        internal fun allowsCover(url: String): Boolean {
            val uri = runCatching { URI(url) }.getOrNull() ?: return false
            val host = uri.host?.lowercase() ?: return false
            return uri.scheme.equals("https", ignoreCase = true) && uri.rawUserInfo == null && uri.port == -1 && uri.rawFragment == null &&
                "." in host && !host.endsWith(".") && listOf(".local", ".localhost", ".internal").none(host::endsWith) &&
                host != "localhost" && ":" !in host && !host.split('.').all { it.toIntOrNull() != null }
        }
    }

    // The archive's own shapes, as the Apple apps encode them. Fields Android doesn't show, such as
    // the edition's binding and Hardcover's shelf ID, are left out.
    @Serializable private class Archive(val version: Int, val sources: List<ArchiveSource>)

    @Serializable private class ArchiveSource(
        val source: String,
        @SerialName("accountID") val accountId: String,
        val books: List<ArchiveBook>,
        val series: List<ArchiveSeries>? = null,
    )

    @Serializable private class ArchiveBook(
        val id: Long, val title: String, val author: String,
        val description: String? = null,
        @SerialName("coverURL") val coverUrl: String? = null,
        @SerialName("detailCoverURL") val detailCoverUrl: String? = null,
        val pages: Int? = null, val finished: String? = null, val finishedDates: List<String>? = null,
        val rating: Double? = null, val format: String? = null, val publicationYear: Int? = null,
        val genres: List<String>? = null, val isRead: Boolean? = null, val isOwned: Boolean? = null,
        val isReading: Boolean? = null, val progress: Double? = null, val started: String? = null,
        val audioSeconds: Int? = null, val seriesMemberships: List<ArchiveMembership>? = null,
    ) {
        /**
         * The Android book, with tvOS's cover order: the chosen cover, the detail cover, then the
         * default cover. Android keeps two of them, the preferred cover and its fallback.
         */
        fun book(chosenCover: String?): Book {
            val covers = listOfNotNull(chosenCover, detailCoverUrl, coverUrl).distinct()
            return Book(
                id = id, title = title, author = author, description = description,
                coverUrl = covers.getOrNull(0), alternateCoverUrl = covers.getOrNull(1),
                finishedDate = finished, finishedDates = finishedDates, personalRating = rating,
                pageCount = pages, format = format, publicationYear = publicationYear, genres = genres.orEmpty(),
                isRead = isRead == true, isOwned = isOwned == true, audioSeconds = audioSeconds,
                isReading = isReading == true, progress = progress, startedDate = started,
                seriesMemberships = seriesMemberships.orEmpty().map { it.membership() },
            )
        }
    }

    @Serializable private class ArchiveMembership(
        @SerialName("seriesID") val seriesId: Long, val name: String, val position: Double? = null,
        val featured: Boolean = false, val compilation: Boolean = false, val size: Int? = null,
    ) {
        fun membership() = SeriesMembership(seriesId, name, position, featured, compilation, size)
    }

    @Serializable private class ArchiveSeries(val id: Long, val name: String, val books: List<ArchiveSeriesBook>) {
        fun info() = SeriesInfo(id, name, books.map { SeriesInfo.SeriesBook(it.id, it.title, it.position, it.releaseYear, it.coverUrl) })
    }

    @Serializable private class ArchiveSeriesBook(
        val id: Long, val title: String, val position: Double, val releaseYear: Int? = null,
        @SerialName("coverURL") val coverUrl: String? = null,
    )

    /** tvOS's `CoverChoiceV1`. Its date is Foundation's default encoding, seconds since 2001. */
    @Serializable private class CoverChoice(
        val version: Int,
        @SerialName("accountID") val accountId: String,
        @SerialName("bookID") val bookId: Long,
        @SerialName("coverURL") val coverUrl: String,
        @SerialName("editionID") val editionId: Long? = null,
        val chosenAt: Double,
    ) {
        /** tvOS's `CoverChoiceV1.isValid(accountID:book:)`; the caller checks the book. */
        fun isValid() = version == 1 && accountId == ACCOUNT_ID && bookId > 0 && allowsCover(coverUrl) &&
            (editionId == null || editionId > 0) && chosenAt.isFinite()
    }
}
