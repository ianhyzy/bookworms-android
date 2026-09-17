package gay.ian.bookworms.domain

import kotlinx.serialization.Serializable

@Serializable enum class Source { HARDCOVER, CWA }
@Serializable enum class Collection { READ, OWNED, ALL }
@Serializable enum class Sort { DATE_READ, RATING, YEAR, TITLE, AUTHOR, LENGTH }
@Serializable enum class Appearance { SYSTEM, LIGHT, DARK }
@Serializable enum class Destination { SHELF, FOLLOWING, COMPARISON, SHARED, SETTINGS }
@Serializable enum class ComparisonOrder { RATING, RECENT }

@Serializable
data class Book(
    val id: Long,
    val title: String,
    val author: String = "Unknown author",
    val description: String? = null,
    val coverUrl: String? = null,
    val finishedDate: String? = null,
    val personalRating: Double? = null,
    val communityRating: Double? = null,
    val ratingsCount: Int? = null,
    val ratingDistribution: List<Int> = emptyList(),
    val pageCount: Int? = null,
    val format: String? = null,
    val publicationYear: Int? = null,
    val genres: List<String> = emptyList(),
    val isRead: Boolean = false,
    val isOwned: Boolean = false,
    val sources: Set<Source> = setOf(Source.HARDCOVER),
    val coverSource: Source = Source.HARDCOVER,
)

@Serializable
data class Preferences(
    val collection: Collection = Collection.READ,
    val sort: Sort = Sort.DATE_READ,
    val reversed: Boolean = false,
    val count: Int = 20,
    val appearance: Appearance = Appearance.SYSTEM,
    val enabledViews: Set<Destination> = setOf(Destination.SHELF, Destination.FOLLOWING, Destination.COMPARISON, Destination.SHARED),
    val readerId: Long? = null,
    val comparisonOrder: ComparisonOrder = ComparisonOrder.RATING,
    val comparisonCount: Int = 20,
    val viewMinutes: Int = 10,
    val sessionMinutes: Int = 0,
) {
    fun validated() = copy(
        count = count.coerceIn(1, 20), comparisonCount = comparisonCount.coerceIn(1, 20),
        enabledViews = enabledViews.filter { it != Destination.SETTINGS }.toSet() + Destination.SHELF,
        viewMinutes = viewMinutes.takeIf { it in listOf(5, 10, 15) } ?: 10,
        sessionMinutes = sessionMinutes.takeIf { it in listOf(0, 30, 60, 120) } ?: 0,
    )
}

@Serializable
data class SourceConfiguration(
    val source: Source,
    val accountId: String,
    val enabled: Boolean = true,
    val server: String = "",
    val username: String = "",
    val requiresVerification: Boolean = false,
)

@Serializable
data class SourceSnapshot(val source: Source, val accountId: String, val books: List<Book>, val syncedAt: Long)

@Serializable
data class Reader(val id: Long, val username: String, val name: String = username, val avatarUrl: String? = null)
@Serializable
data class Review(val text: String = "", val spoiler: Boolean = false)
@Serializable
data class RatedBook(val book: Book, val rating: Double? = null, val review: Review? = null, val readAt: String? = null)
@Serializable
data class Activity(
    val id: Long,
    val reader: Reader,
    val book: Book?,
    val summary: String,
    val createdAt: String,
    val rating: Double? = null,
    val likes: Int? = null,
    val review: Review? = null,
)
@Serializable
data class SocialSnapshot(
    val ownerId: String,
    val following: List<Reader> = emptyList(),
    val activities: List<Activity> = emptyList(),
    val ownBooks: List<RatedBook> = emptyList(),
    val readerBooks: Map<Long, List<RatedBook>> = emptyMap(),
    val syncedAt: Long = 0,
    val followingSyncedAt: Long = 0,
    val activitiesSyncedAt: Long = 0,
    val ownBooksSyncedAt: Long = 0,
    val readerSyncedAt: Map<Long, Long> = emptyMap(),
)
data class SharedRead(val book: Book, val mine: RatedBook, val theirs: RatedBook)
@Serializable
data class RequestRecord(val service: String, val status: String, val durationMs: Long, val at: Long)

data class LibraryState(
    val preferences: Preferences = Preferences(),
    val configurations: List<SourceConfiguration> = emptyList(),
    val snapshots: List<SourceSnapshot> = emptyList(),
    val books: List<Book> = emptyList(),
    val social: SocialSnapshot? = null,
    val socialErrors: Map<Destination, String> = emptyMap(),
    val isLoading: Boolean = true,
    val isRefreshing: Boolean = false,
    val isPreparingArtwork: Boolean = false,
    val sample: Boolean = false,
    val message: String? = null,
    val requests: List<RequestRecord> = emptyList(),
)

/** A versioned, credential-free interchange document; never a database file copy. */
@Serializable
data class BackupArchive(
    val schemaVersion: Int = 1,
    val exportedAt: Long,
    val preferences: Preferences,
    val configurations: List<SourceConfiguration>,
    val snapshots: List<SourceSnapshot>,
)

class SourceFailure(val kind: Kind, message: String) : Exception(message) {
    enum class Kind { AUTHENTICATION, PERMISSION, NETWORK, RATE_LIMIT, INVALID_DATA, INVALID_INPUT }
}
