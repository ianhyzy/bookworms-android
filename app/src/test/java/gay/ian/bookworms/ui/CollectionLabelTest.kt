package gay.ian.bookworms.ui

import gay.ian.bookworms.domain.Collection
import org.junit.Assert.assertEquals
import org.junit.Test

class CollectionLabelTest {
    @Test fun `collections use the Apple apps' names`() {
        assertEquals(listOf("Read books", "Owned books", "All books"), Collection.entries.map { it.label() })
    }
}
