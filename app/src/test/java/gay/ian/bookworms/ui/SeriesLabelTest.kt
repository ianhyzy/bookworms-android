package gay.ian.bookworms.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class SeriesLabelTest {
    @Test fun `names the place in the series when the size includes it`() {
        assertEquals("A Fictional Trio 2 of 3", seriesLabel("A Fictional Trio", 2.0, 3))
        assertEquals("A Fictional Trio 2.5 of 3", seriesLabel("A Fictional Trio", 2.5, 3))
    }

    @Test fun `falls back to the book number or the name alone`() {
        assertEquals("A Fictional Trio Book 4", seriesLabel("A Fictional Trio", 4.0, 3))
        assertEquals("A Fictional Trio Book 0.5", seriesLabel("A Fictional Trio", 0.5, 3))
        assertEquals("A Fictional Trio Book 2", seriesLabel("A Fictional Trio", 2.0, null))
        assertEquals("A Fictional Trio", seriesLabel("A Fictional Trio", null, 3))
    }
}
