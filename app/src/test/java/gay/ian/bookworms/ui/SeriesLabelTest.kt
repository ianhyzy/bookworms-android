package gay.ian.bookworms.ui

import gay.ian.bookworms.domain.SeriesMembership
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import java.util.Locale

class SeriesLabelTest {
    private val previous = Locale.getDefault()
    @Before fun useUsNumbers() = Locale.setDefault(Locale.US)
    @After fun restoreLocale() = Locale.setDefault(previous)

    private fun trio(position: Double?, size: Int? = 3) = SeriesMembership(1, "A Fictional Trio", position, size = size)

    @Test fun `names the place in the series when the size includes it`() {
        assertEquals("A Fictional Trio 2 of 3", seriesLabel(trio(2.0)))
        assertEquals("A Fictional Trio 2.5 of 3", seriesLabel(trio(2.5)))
        assertEquals("2 of 3", seriesPlace(trio(2.0)))
    }

    @Test fun `falls back to the book number or the name alone`() {
        assertEquals("A Fictional Trio Book 4", seriesLabel(trio(4.0)))
        assertEquals("A Fictional Trio Book 0.5", seriesLabel(trio(0.5)))
        assertEquals("A Fictional Trio Book 2", seriesLabel(trio(2.0, size = null)))
        assertEquals("A Fictional Trio", seriesLabel(trio(null)))
        assertNull(seriesPlace(trio(null)))
    }
}
