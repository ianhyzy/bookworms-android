package gay.ian.bookworms.ui

import gay.ian.bookworms.domain.*
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class DisplayCollectionsTest {
    @Test fun ambientShelfLeadsWithAtMostFiveBooksFinishedOnThisDate() {
        val books = (1L..7L).map { Book(it, "Book $it", "Author", finishedDate = "${2010 + it}-10-04") } + Book(8, "Today", "Author", finishedDate = "2026-10-04")
        val today = LocalDate.of(2026, 10, 4)
        val shown = LibraryState(books = books).displayCollections(today)
        assertEquals(listOf(7L, 6, 5, 4, 3), shown.onThisDay.map { it.id })
        assertEquals(2026, shown.onThisDayYear)
        val withoutShelf = LibraryState(books = books, preferences = Preferences(ambientViews = setOf(Destination.FOLLOWING))).displayCollections(today)
        assertTrue(withoutShelf.onThisDay.isEmpty())
    }

    @Test fun yearsArePreparedForAmbientModeWithoutTheDrawer() {
        val books = listOf(Book(1, "A", finishedDate = "2026-01-01"))
        val today = LocalDate.of(2026, 10, 4)
        val ambientOnly = Preferences(enabledViews = setOf(Destination.SHELF), ambientViews = setOf(Destination.YEAR_IN_REVIEW))
        assertEquals(listOf(2026), LibraryState(books = books, preferences = ambientOnly).displayCollections(today).years.map { it.year })
        val neither = Preferences(enabledViews = setOf(Destination.SHELF), ambientViews = setOf(Destination.SHELF))
        assertTrue(LibraryState(books = books, preferences = neither).displayCollections(today).years.isEmpty())
    }

    @Test fun friendsPicksNameUpToThreeFansThenCountTheRest() {
        val readers = listOf("Rae", "Imogen", "Sam", "Alex", "Jo").mapIndexed { index, name -> Reader(index + 1L, name.lowercase(), name) }
        fun pick(fans: Int) = FriendPick(Book(1, "A"), readers.take(fans), 4.5)
        assertEquals("Rae", pick(1).lovedBy())
        assertEquals("Rae and Imogen", pick(2).lovedBy())
        assertEquals("Rae, Imogen, and Sam", pick(3).lovedBy())
        assertEquals("Rae, Imogen, Sam, and 2 more", pick(5).lovedBy())
    }

    @Test fun shelfFilterAppliesBeforeTheSortAndLimit() {
        val recent = (1L..41L).map { Book(it, "Recent $it", "Sam Vale", finishedDate = "2026-01-01") }
        val older = listOf(Book(42, "Cedar", "Alex Rowan", finishedDate = "2012-05-01"), Book(43, "Aspen", "Alex Rowan", finishedDate = "2010-05-01"), Book(44, "Birch", "Alex Rowan", finishedDate = "2011-05-01"))
        val state = LibraryState(books = recent + older)
        val today = LocalDate.of(2026, 10, 4)
        assertTrue(state.displayCollections(today).shelf.none { it.author == "Alex Rowan" })
        val filter = ShelfFilter.Author("Alex Rowan")
        val filtered = state.displayCollections(today, filter)
        assertEquals(listOf(42L, 44, 43), filtered.shelf.map { it.id })
        assertEquals(filter, filtered.shelfFilter)
        val byTitle = state.copy(preferences = Preferences(sort = Sort.TITLE, count = 2)).displayCollections(today, filter)
        assertEquals(listOf(43L, 44), byTitle.shelf.map { it.id })
    }

    @Test fun ambientViewsAreTheChosenViewsWithContentInDrawerOrder() {
        val empty = DisplayCollections()
        assertTrue(empty.ambientViews(Preferences(ambientViews = setOf(Destination.SHELF)), null).isEmpty())

        val withShelf = DisplayCollections(shelf = listOf(Book(1, "A")))
        assertEquals(listOf(Destination.SHELF), withShelf.ambientViews(Preferences(ambientViews = setOf(Destination.SHELF)), null))
        assertTrue(withShelf.ambientViews(Preferences(ambientViews = setOf(Destination.FOLLOWING)), null).isEmpty())

        val years = DisplayCollections(years = YearInReview.all(listOf(Book(1, "A", finishedDate = "2026-01-01"))))
        assertEquals(listOf(Destination.YEAR_IN_REVIEW), years.ambientViews(Preferences(ambientViews = setOf(Destination.YEAR_IN_REVIEW)), null))
        assertTrue(empty.ambientViews(Preferences(ambientViews = setOf(Destination.YEAR_IN_REVIEW)), null).isEmpty())

        val social = SocialSnapshot("1", activities = listOf(Activity(1, Reader(2, "r2", "R"), Book(1, "A"), "summary", "")))
        assertEquals(listOf(Destination.FOLLOWING), empty.ambientViews(Preferences(ambientViews = setOf(Destination.FOLLOWING)), social))

        val chosen = Preferences(ambientViews = linkedSetOf(Destination.FOLLOWING, Destination.YEAR_IN_REVIEW, Destination.SHELF))
        assertEquals(listOf(Destination.SHELF, Destination.YEAR_IN_REVIEW, Destination.FOLLOWING), withShelf.copy(years = years.years).ambientViews(chosen, social))
    }

    @Test fun comparisonsArePreparedOnlyForViewsInUse() {
        val reader = Reader(2, "fictional-reader", "Rae Linden")
        val shared = RatedBook(Book(1, "The Orchard at Night", "Alex Rowan"), 4.0, readAt = "2026-01-01")
        val social = SocialSnapshot("1", following = listOf(reader), ownBooks = listOf(shared), readerBooks = mapOf(reader.id to listOf(shared)))
        val today = LocalDate.of(2026, 10, 4)
        val all = LibraryState(social = social, preferences = Preferences(readerId = reader.id)).displayCollections(today)
        assertEquals(listOf(1L), all.mine.map { it.book.id })
        assertEquals(listOf(1L), all.theirs.map { it.book.id })
        assertEquals(listOf(1L), all.shared.map { it.book.id })
        val shelfOnly = Preferences(readerId = reader.id, enabledViews = setOf(Destination.SHELF), ambientViews = setOf(Destination.SHELF))
        val unused = LibraryState(social = social, preferences = shelfOnly).displayCollections(today)
        assertTrue(unused.mine.isEmpty() && unused.theirs.isEmpty() && unused.shared.isEmpty())
    }
}
