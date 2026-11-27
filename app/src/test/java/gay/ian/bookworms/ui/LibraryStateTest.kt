package gay.ian.bookworms.ui

import gay.ian.bookworms.domain.*
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The account and reader rules the drawer and the reader picker read from [LibraryState]. */
class LibraryStateTest {
    private val hardcover = SourceConfiguration(Source.HARDCOVER, "7")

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

    @Test fun `the example profile's drawer holds every view without social data, and the reader's choice returns after it`() {
        val choice = Preferences(enabledViews = setOf(Destination.FOLLOWING), ambientViews = setOf(Destination.SHARED))
        val example = LibraryState(preferences = choice, example = true)
        assertEquals(EXAMPLE_VIEWS, example.drawerViews)
        assertEquals(setOf(Destination.SHELF, Destination.YEAR_IN_REVIEW, Destination.SHARED), example.preparedViews)
        assertEquals(listOf(Destination.FOLLOWING), example.copy(example = false).drawerViews)
    }

    @Test fun `Random reader picks another followed reader, else the chosen one, and nobody once a sync empties the list`() {
        val chosen = Reader(8, "sky")
        val other = Reader(9, "rowan")
        fun state(vararg following: Reader) = LibraryState(social = SocialSnapshot("7", following = following.toList()), preferences = Preferences(readerId = chosen.id))
        repeat(20) { seed -> assertEquals(other, state(chosen, other).randomReader(Random(seed))) }
        assertEquals(chosen, state(chosen).randomReader())
        assertNull(state().randomReader())
        assertNull(LibraryState().randomReader())
    }
}
