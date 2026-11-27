package gay.ian.bookworms.data

import gay.ian.bookworms.domain.CredentialRepository
import gay.ian.bookworms.domain.HardcoverLogin
import gay.ian.bookworms.domain.Source
import gay.ian.bookworms.domain.SourceFailure
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class HardcoverSessionTest {
    private val day = 24 * 60 * 60 * 1000L
    private var time = 100 * day
    private val vault = FakeVault()
    private val spent = mutableListOf<String>()
    /** Each exchange waits for this gate when set, so tests control when Hardcover answers. */
    private var gate: CompletableDeferred<Unit>? = null
    private var failure: SourceFailure? = null
    private val revoked = mutableListOf<String>()
    private var revocationFailure: Exception? = null
    private val session = HardcoverSession(vault, { refresh ->
        spent += refresh
        gate?.await()
        failure?.let { throw it }
        HardcoverLogin("fixture-access-${spent.size + 1}", "fixture-refresh-${spent.size + 1}", time + 7 * day)
    }, now = { time }, revoke = { refresh ->
        revoked += refresh
        revocationFailure?.let { throw it }
    }, scope = CoroutineScope(Dispatchers.Unconfined))

    private fun saveLink(expiresIn: Long = 7 * day) =
        vault.values.put(Source.HARDCOVER, HardcoverLogin("fixture-access-1", "fixture-refresh-1", time + expiresIn).encoded())
    private fun saved() = vault.values[Source.HARDCOVER]?.let(HardcoverLogin::decode)

    @Test fun `a token with days left is used without spending the refresh token`() = runTest {
        saveLink()
        assertEquals("fixture-access-1", session.token())
        assertTrue(spent.isEmpty())
    }

    @Test fun `a token near expiry is renewed once and the rotated login saved`() = runTest {
        saveLink(expiresIn = day)
        assertEquals("fixture-access-2", session.token())
        assertEquals("fixture-access-2", session.token())
        assertEquals(listOf("fixture-refresh-1"), spent)
        assertEquals(HardcoverLogin("fixture-access-2", "fixture-refresh-2", time + 7 * day), saved())
    }

    @Test fun `a login renews a day before it expires or halfway through a short one`() = runTest {
        fun saveIssued(lifetime: Long) = vault.values.put(Source.HARDCOVER, HardcoverLogin("fixture-access-1", "fixture-refresh-1", time + lifetime, issuedAt = time).encoded())
        saveIssued(7 * day)
        time += 6 * day - 1
        assertEquals("fixture-access-1", session.token())
        time += 1
        assertEquals("fixture-access-2", session.token())
        // A token that lasts a day renews after half of it, not at once.
        saveIssued(day)
        time += day / 2 - 1
        assertEquals("fixture-access-1", session.token())
        time += 1
        assertEquals("fixture-access-3", session.token())
        assertEquals(listOf("fixture-refresh-1", "fixture-refresh-1"), spent)
    }

    @Test fun `a login saved without its issue time renews a day before it expires`() = runTest {
        saveLink(expiresIn = day + 1)
        assertEquals("fixture-access-1", session.token())
        time += 1
        assertEquals("fixture-access-2", session.token())
    }

    @Test fun `a login without a refresh token is never renewed`() = runTest {
        val login = HardcoverLogin("fixture-access-only").encoded()
        vault.values[Source.HARDCOVER] = login
        assertEquals("fixture-access-only", session.token())
        assertNull(session.renew("fixture-access-only"))
        assertTrue(spent.isEmpty())
        assertEquals(login, vault.values[Source.HARDCOVER])
    }

    @Test fun `a bare token that token entry saved must be signed in again`() = runTest {
        vault.values[Source.HARDCOVER] = "fixture-pasted-token"
        val failure = runCatching { session.token() }.exceptionOrNull() as SourceFailure
        assertEquals(SourceFailure.Kind.AUTHENTICATION, failure.kind)
        assertEquals("fixture-pasted-token", vault.values[Source.HARDCOVER])
    }

    @Test fun `concurrent rejections spend the refresh token once`() = runTest {
        saveLink()
        gate = CompletableDeferred()
        val renewals = List(3) { async { session.renew("fixture-access-1") } }
        runCurrent()
        gate!!.complete(Unit)
        assertEquals(List(3) { "fixture-access-2" }, renewals.awaitAll())
        assertEquals(listOf("fixture-refresh-1"), spent)
    }

    @Test fun `a sync's first token maps to the newest one after two renewals`() = runTest {
        saveLink()
        assertEquals("fixture-access-2", session.renew("fixture-access-1"))
        assertEquals("fixture-access-3", session.renew("fixture-access-2"))
        assertEquals("fixture-access-3", session.latest("fixture-access-1"))
        assertEquals("fixture-access-3", session.renew("fixture-access-1"))
        assertEquals(listOf("fixture-refresh-1", "fixture-refresh-2"), spent)
    }

    @Test fun `a new connection's login doesn't answer for the previous login's tokens`() = runTest {
        saveLink()
        assertEquals("fixture-access-2", session.renew("fixture-access-1"))
        vault.values[Source.HARDCOVER] = HardcoverLogin("fixture-new-access", "fixture-new-refresh", time + 7 * day).encoded()
        assertNull(session.renew("fixture-access-1"))
    }

    @Test fun `a token from another login is never answered with the saved one`() = runTest {
        saveLink()
        assertNull("A new connection's rejected token must not fall back to the saved account", session.renew("fixture-new-account"))
        assertTrue(spent.isEmpty())
    }

    @Test fun `a renewal that finishes after Disconnect does not restore the login`() = runTest {
        saveLink()
        gate = CompletableDeferred()
        val renewal = async { session.renew("fixture-access-1") }
        runCurrent()
        vault.remove(Source.HARDCOVER)
        gate!!.complete(Unit)
        assertNull(renewal.await())
        assertNull(vault.values[Source.HARDCOVER])
        assertEquals("Nothing keeps the rotated login, so it is ended at Hardcover", listOf("fixture-refresh-2"), revoked)
    }

    @Test fun `a saved renewal revokes nothing and a failed revocation is ignored`() = runTest {
        saveLink(expiresIn = day)
        assertEquals("fixture-access-2", session.token())
        assertTrue(revoked.isEmpty())
        revocationFailure = SourceFailure(SourceFailure.Kind.NETWORK, "Offline")
        session.revokeLater("fixture-refresh-2")
        assertEquals(listOf("fixture-refresh-2"), revoked)
        assertEquals("fixture-access-2", saved()?.accessToken)
    }

    @Test fun `a cancelled sync still saves the login Hardcover rotated`() = runTest {
        saveLink(expiresIn = day)
        gate = CompletableDeferred()
        val sync = launch { session.token() }
        runCurrent()
        sync.cancel()
        gate!!.complete(Unit)
        sync.join()
        assertEquals("fixture-access-2", saved()?.accessToken)
    }

    @Test fun `an ended login fails as authentication and stays saved for reconnecting`() = runTest {
        saveLink(expiresIn = day)
        failure = SourceFailure(SourceFailure.Kind.AUTHENTICATION, "Ended")
        try { session.token(); fail("Expected authentication failure") }
        catch (error: SourceFailure) { assertEquals(SourceFailure.Kind.AUTHENTICATION, error.kind) }
        assertEquals("fixture-access-1", saved()?.accessToken)
    }

    @Test fun `a network failure during early renewal keeps using the current token`() = runTest {
        saveLink(expiresIn = day)
        failure = SourceFailure(SourceFailure.Kind.NETWORK, "Offline")
        assertEquals("fixture-access-1", session.token())
        assertEquals("fixture-refresh-1", saved()?.refreshToken)
    }

    @Test fun `logins round-trip through the vault form`() {
        val login = HardcoverLogin("fixture-access", "fixture-refresh", 42)
        assertEquals(login, HardcoverLogin.decode(login.encoded()))
        assertEquals(HardcoverLogin("fixture-access"), HardcoverLogin.decode(HardcoverLogin("fixture-access").encoded()))
        assertFalse(login.toString().contains("fixture"))
    }

    private class FakeVault : CredentialRepository {
        val values = mutableMapOf<Source, String>()
        override suspend fun read(source: Source) = values[source]
        override suspend fun write(source: Source, secret: String) { values[source] = secret }
        override suspend fun remove(source: Source) { values.remove(source) }
        override suspend fun replace(source: Source, expected: String, secret: String) = (values[source] == expected).also { if (it) values[source] = secret }
    }
}
