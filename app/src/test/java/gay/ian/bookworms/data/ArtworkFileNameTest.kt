package gay.ian.bookworms.data

import org.junit.Assert.assertEquals
import org.junit.Test

class ArtworkFileNameTest {
    /** Cached covers are found by these names, so the encoding must match the one that wrote them. */
    @Test fun `hex encoding matches the format that named existing cache files`() {
        val bytes = ByteArray(256) { it.toByte() }
        assertEquals(bytes.joinToString("") { "%02x".format(it) }, bytes.toHexString())
    }
}
