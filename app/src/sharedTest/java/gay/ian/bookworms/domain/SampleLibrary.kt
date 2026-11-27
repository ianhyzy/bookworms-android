package gay.ian.bookworms.domain

import java.time.Year

/**
 * A fictional library with no account data or network artwork, which the JVM and instrumented
 * tests share. The app itself never shows it; without a source it offers the example profile.
 */
object SampleLibrary {
    val books: List<Book> = listOf(
        "The Orchard at Night" to "Alex Rowan", "A Field Guide to Elsewhere" to "Morgan Vale",
        "The Last Lightkeeper" to "Sam River", "Letters from the Moon" to "Robin Hale",
        "The Quiet Cartographer" to "Casey Moss", "The Library of Rain" to "Ellis Finch",
        "Small Wonders" to "Jamie Brook", "Winter in the Orchard" to "Alex Rowan",
    ).mapIndexed { index, (title, author) -> Book(
        id = index + 1L, title = title, author = author,
        description = "A fictional book from the Bookworms sample library. " +
            "An unexpected discovery brings a community together and reveals the stories hidden in familiar places. ".repeat(if (index == 0) 16 else 3),
        finishedDate = "2026-09-${(16 - index).toString().padStart(2, '0')}",
        personalRating = 5.0 - (index % 4) * 0.5, communityRating = 4.2, ratingsCount = 100,
        ratingDistribution = listOf(0, 0, 0, 0, 0, 5, 10, 25, 35, 25),
        pageCount = 240 + index * 32, format = if (index % 2 == 0) "Ebook" else "Paperback",
        publicationYear = 2026 - index, genres = listOf(if (index % 2 == 0) "Fantasy" else "Adventure"),
        isRead = true, isOwned = index % 2 == 0,
    ) }.map { book -> when (book.id) {
        // Books 1 and 8 start "The Island Cycle"; book 8 is a current audiobook listen with progress.
        1L -> book.copy(seriesMemberships = listOf(SeriesMembership(1, "The Island Cycle", 1.0, featured = true, size = 3)), publicationYear = 2023)
        // A reread: it also appears in 2025's Year in Review, and details count both reads.
        3L -> book.copy(finishedDates = listOfNotNull(book.finishedDate, "2025-02-11"))
        8L -> book.copy(seriesMemberships = listOf(SeriesMembership(1, "The Island Cycle", 2.0, featured = true, size = 3)), publicationYear = 2025, format = "Audiobook", audioSeconds = 44_550,
            isRead = false, finishedDate = null, personalRating = null, isReading = true, startedDate = "2026-09-20", progress = 0.42)
        else -> book
    } } + listOf(
        // Finished only in 2025, before book 3's reread, so 2025's shelf doesn't start with a book 2026 also shows.
        Book(10, "The Glass Meadow", "Noor Ashby", finishedDate = "2025-01-08", personalRating = 4.0, communityRating = 4.0, ratingsCount = 80,
            pageCount = 304, format = "Paperback", publicationYear = 2019, genres = listOf("Fantasy"), isRead = true),
        Book(11, "Tidewater Hours", "Priya Lund", finishedDate = "2025-01-27", personalRating = 3.5, communityRating = 3.8, ratingsCount = 60,
            pageCount = 272, format = "Ebook", publicationYear = 2021, genres = listOf("Adventure"), isRead = true),
    )

    /** Sample books 1 and 8, then a book the sample reader doesn't own that comes out next year. */
    val series = SeriesInfo(1, "The Island Cycle", listOf(
        SeriesInfo.SeriesBook(1, "The Orchard at Night", 1.0, 2023),
        SeriesInfo.SeriesBook(8, "Winter in the Orchard", 2.0, 2025),
        SeriesInfo.SeriesBook(9, "The Last Harvest", 3.0, Year.now().value + 1),
    ))

    val reader = Reader(8_000_001, "sample-reader", "Jamie Page")

    /** Fictional community reviews shown for any sample book: one long, one short, one with spoilers. */
    val reviews = listOf(
        CommunityReview(1, Reader(8_000_101, "quietreader", "Sam Ellery"), 4.5, "The pacing rewards patience, and the final chapters gather every thread. ".repeat(12).trim(), spoiler = false),
        CommunityReview(2, Reader(8_000_102, "margins"), 3.0, "Lovely atmosphere, though the middle drags.", spoiler = false),
        CommunityReview(3, Reader(8_000_103, "endings", "Jo Park"), 5.0, "The archive belonged to the narrator all along.", spoiler = true),
    )
    val social: SocialSnapshot = run {
        val mine = books.filter { it.isRead }.mapIndexed { index, book -> RatedBook(book, book.personalRating,
            Review("A fictional sample review. The characters and sense of place made this a memorable read.", spoiler = index == 2), book.finishedDate) }
        val theirs = books.take(6).reversed().mapIndexed { index, book -> RatedBook(book,
            rating = 5.0 - (index % 3) * 0.5,
            review = Review("A fictional sample review. I enjoyed the quiet discoveries and the friendships at the heart of this story.", spoiler = index == 1),
            readAt = book.finishedDate) }
        // Two books only the sample reader read give Friends' Picks content; they stay out of the feed.
        val picks = listOf(
            Book(101, "The Cartographer's Daughter", "Rae Linden", finishedDate = "2026-07-14", communityRating = 4.1, pageCount = 352, isRead = true),
            Book(102, "Salt and Lanterns", "Imogen Hale", finishedDate = "2026-06-02", communityRating = 3.9, pageCount = 288, isRead = true),
        ).map { RatedBook(it, rating = 4.0, readAt = it.finishedDate) }
        SocialSnapshot(
            ownerId = "sample", following = listOf(reader), ownBooks = mine,
            readerBooks = mapOf(reader.id to theirs + picks),
            activities = theirs.mapIndexed { index, rated -> Activity(
                id = index + 1L, reader = reader, book = rated.book, summary = "Finished reading",
                createdAt = rated.readAt.orEmpty(), rating = rated.rating, likes = index + 2, review = rated.review,
            ) },
            syncedAt = 1, followingSyncedAt = 1, activitiesSyncedAt = 1, ownBooksSyncedAt = 1,
            readerSyncedAt = mapOf(reader.id to 1),
        )
    }
}
