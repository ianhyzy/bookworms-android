package gay.ian.bookworms.ui

import gay.ian.bookworms.domain.*
import org.junit.Assert.assertEquals
import org.junit.Test

/** The empty, loading, couldn't-load, and connect sentences Feed, the comparison views, and My Shelf share with tvOS. */
class EmptyStateTextTest {
    private val hardcover = SourceConfiguration(Source.HARDCOVER, "7")
    private val connected = LibraryState(configurations = listOf(hardcover), isLoading = false)
    private val reader = Reader(8, "reader")

    @Test fun `Feed says it is loading, empty, unable to load, or how to connect`() {
        assertEquals("Connect Hardcover with social read permissions in Settings. Activity from people you follow appears here.", connected.emptyFeedMessage())
        assertEquals("Loading activity from people you follow…", connected.copy(isRefreshing = true).emptyFeedMessage())
        val loaded = connected.copy(social = SocialSnapshot("7", activitiesSyncedAt = 1))
        assertEquals("People you follow have no recent activity.", loaded.emptyFeedMessage())
        assertEquals("Activity from people you follow couldn't load. Try again later.", loaded.copy(socialLoadFailed = true).emptyFeedMessage())
        assertEquals("Activity from people you follow couldn't load. Try again later.", connected.copy(social = SocialSnapshot("7")).emptyFeedMessage())
        assertEquals("Activity from people you follow couldn't load. Try again later.", connected.copy(socialLoadFailed = true).emptyFeedMessage())
    }

    @Test fun `the comparison views point to the reader button only when the reader follows someone`() {
        assertEquals("Choose a reader above.", connected.copy(social = SocialSnapshot("7", following = listOf(reader))).noReaderMessage())
        assertEquals("Loading the people you follow…", connected.copy(isRefreshing = true).noReaderMessage())
        assertEquals("Follow readers on Hardcover to compare your books with theirs.", connected.copy(social = SocialSnapshot("7", followingSyncedAt = 1)).noReaderMessage())
        assertEquals("The people you follow couldn't load. Try again later.", connected.copy(socialLoadFailed = true).noReaderMessage())
        assertEquals("Connect Hardcover with social read permissions in Settings to compare your books with people you follow.", connected.noReaderMessage())
    }

    @Test fun `Book Club waits for the chosen reader's books`() {
        val chosen = connected.copy(social = SocialSnapshot("7", following = listOf(reader)), preferences = Preferences(readerId = reader.id))
        assertEquals("No books with ratings from both readers are available.", chosen.emptySharedMessage())
        assertEquals("Loading books…", chosen.copy(isRefreshing = true).emptySharedMessage())
        assertEquals("Follow readers on Hardcover to compare your books with theirs.", connected.copy(social = SocialSnapshot("7", followingSyncedAt = 1)).emptySharedMessage())
    }

    @Test fun `My Shelf explains an empty shelf as tvOS does`() {
        val signedOut = LibraryState(isLoading = false)
        assertEquals("Make room for your books" to "Connect a source in Settings to explore your books.", signedOut.emptyShelfTitle(null) to signedOut.emptyShelfHint())
        assertEquals("Make room for your books", connected.copy(configurations = listOf(hardcover.copy(enabled = false))).emptyShelfTitle(null))
        assertEquals("Your shelf is waiting" to "Loading your books…", connected.emptyShelfTitle(null) to connected.emptyShelfHint())
        assertEquals("No books on your shelf match", connected.emptyShelfTitle(ShelfFilter.Author("A. Writer")))
        assertEquals("No books match your shelf choices. Change Collection in Settings → Shelf.", connected.copy(books = listOf(Book(1, "A fictional book"))).emptyShelfHint())
        assertEquals("Your books couldn't load. Check Settings → Sources, then sync again.", connected.copy(failedSources = setOf(Source.HARDCOVER)).emptyShelfHint())
        val synced = connected.copy(snapshots = listOf(SourceSnapshot(Source.HARDCOVER, "7", emptyList(), 1)))
        assertEquals("Your library has no books yet. Books you add appear after the next sync.", synced.emptyShelfHint())
        assertEquals("Loading your books…", synced.copy(isRefreshing = true).emptyShelfHint())
    }

    @Test fun `the drawer marks only an enabled Hardcover login that needs reconnecting, and keeps its profile`() {
        val profile = Reader(7, "robin", "Robin Ash")
        val rejected = LibraryState(configurations = listOf(hardcover.copy(requiresVerification = true, profile = profile)))
        assertEquals(true, rejected.hardcoverNeedsReconnect)
        assertEquals(profile, rejected.owner)
        val off = LibraryState(configurations = listOf(hardcover.copy(enabled = false, requiresVerification = true, profile = profile)))
        assertEquals(false, off.hardcoverNeedsReconnect)
        assertEquals(null, off.owner)
        assertEquals(false, LibraryState().hardcoverNeedsReconnect)
    }
}
