package gay.ian.bookworms.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

class RatingTextTest {
    @Test fun `ratings read as a star and at most one decimal in the reader's locale`() {
        val previous = Locale.getDefault()
        try {
            Locale.setDefault(Locale.US)
            assertEquals(listOf("★4.5", "★4", "★4.2", "★4", "★0.5"), listOf(4.5, 4.0, 4.23, 3.96, 0.5).map { it.stars() })
            Locale.setDefault(Locale.GERMANY)
            assertEquals("★4,5", 4.5.stars())
        } finally { Locale.setDefault(previous) }
    }
}
