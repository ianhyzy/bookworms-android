package gay.ian.bookworms.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class RatingTextTest {
    @Test fun `ratings read as a star and at most one decimal`() {
        assertEquals(listOf("★4.5", "★4", "★4.2", "★4", "★0.5"), listOf(4.5, 4.0, 4.23, 3.96, 0.5).map { it.stars() })
        assertEquals("4.5", 4.5.score())
    }
}
