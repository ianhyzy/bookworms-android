package gay.ian.bookworms.ui

import androidx.compose.ui.graphics.Color
import gay.ian.bookworms.domain.Book
import org.junit.Assert.*
import org.junit.Test

class HouseOfLeavesTest {
    private val novel = Book(1, "House of Leaves", "Mark Z. Danielewski")

    @Test fun recognizesTheNovelByAuthorAndTitleInAnyEdition() {
        assertTrue(HouseOfLeaves.isNovel(novel))
        assertTrue(HouseOfLeaves.isNovel(Book(99, "HOUSE OF LEAVES: The Remastered Full-Color Edition", "Mark Z. Danielewski, Zampanò")))
        assertTrue(HouseOfLeaves.isNovel(Book(98, "House of Leaves (2nd ed.)", "mark z. danielewski")))
        assertFalse("Another author's book of the same name", HouseOfLeaves.isNovel(Book(1, "House of Leaves", "A. Writer")))
        assertFalse("Another book by the author", HouseOfLeaves.isNovel(Book(2, "Only Revolutions", "Mark Z. Danielewski")))
        assertFalse(HouseOfLeaves.isNovel(Book(3, "The House of Leaves and Branches", "Mark Z. Danielewski")))
    }

    @Test fun findsWholeWordHouseInAnyCasePluralAndPossessive() {
        val text = "House, HOUSE, house's, house’s, houses; not household, lighthouse, or Houseboat."
        val words = HouseOfLeaves.houseRanges(text).map { text.substring(it) }
        assertEquals(listOf("House", "HOUSE", "house's", "house’s", "houses"), words)
        assertTrue(HouseOfLeaves.houseRanges("households and lighthouses").isEmpty())
    }

    @Test fun annotatesOnlyTheHouseWords() {
        val lettering = HouseOfLeaves.lettering(Color.White)
        val text = HouseOfLeaves.annotate("The house on Ash Tree Lane", lettering, 2f)
        assertEquals("The house on Ash Tree Lane", text.text)
        assertEquals(listOf(4 to 9), text.spanStyles.map { it.start to it.end })
        assertEquals(lettering.blue, text.spanStyles.single().item.color)
    }

    @Test fun theBlueStaysTheNovelsOnWhiteAndGlowsThere() {
        val lettering = HouseOfLeaves.lettering(Color.White)
        assertEquals(HouseOfLeaves.NOVEL_BLUE, lettering.blue)
        assertTrue("A blue darker than its ground glows", lettering.glows)
    }

    @Test fun theBlueMovesOnlyAsFarAsContrastNeeds() {
        for (ground in listOf(HouseOfLeaves.DARK_GROUND, Color(0xFF151411), Color(0xFFC4AB8A), Color(0xFFE0D6C8), Color(0xFF24231F))) {
            val lettering = HouseOfLeaves.lettering(ground)
            assertTrue("Passes on $ground", HouseOfLeaves.passes(lettering.blue, ground))
            assertTrue(HouseOfLeaves.contrast(lettering.blue, ground) >= 4.5)
            assertTrue(kotlin.math.abs(HouseOfLeaves.apca(lettering.blue, ground)) >= 60)
            assertNotEquals("Still blue, not the plain ink, on $ground", lettering.blue, if (lettering.glows) Color.Black else Color.White)
            assertTrue("Blue stays the strongest channel", lettering.blue.blue > lettering.blue.red && lettering.blue.blue > lettering.blue.green)
        }
        val dark = HouseOfLeaves.lettering(HouseOfLeaves.DARK_GROUND)
        assertFalse("A blue lighter than its ground has no glow", dark.glows)
        // One step less would fail: the blue moved no farther than needed.
        val ground = Color(0xFFC4AB8A)
        val cream = HouseOfLeaves.lettering(ground)
        assertTrue(cream.glows)
        assertFalse(HouseOfLeaves.passes(lighter(cream.blue), ground))
    }

    /** A color about one OKLab lightness step lighter, approximated by a small sRGB lift. */
    private fun lighter(color: Color) = Color((color.red + .012f).coerceAtMost(1f), (color.green + .012f).coerceAtMost(1f), (color.blue + .012f).coerceAtMost(1f))
}
