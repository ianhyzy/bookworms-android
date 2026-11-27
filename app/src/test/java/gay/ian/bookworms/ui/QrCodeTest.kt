package gay.ian.bookworms.ui

import org.junit.Assert.*
import org.junit.Test

class QrCodeTest {
    @Test fun `profile codes accept only Hardcover usernames`() {
        assertEquals("https://hardcover.app/@sam.reads_2", hardcoverProfileUrl("sam.reads_2"))
        for (unsafe in listOf(null, "", "sam reads", "sam/../admin", "sam?x=1", "a".repeat(41))) assertNull(unsafe, hardcoverProfileUrl(unsafe))
    }
}
