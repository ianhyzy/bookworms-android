package gay.ian.bookworms.data

import gay.ian.bookworms.domain.CredentialRepository
import gay.ian.bookworms.domain.HardcoverLogin
import gay.ian.bookworms.domain.Source
import gay.ian.bookworms.domain.SourceFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Hands out the saved Hardcover access token and renews a hardcover.app/link login with its
 * refresh token before the access token expires or after Hardcover rejects it.
 *
 * Hardcover's access tokens last about a week. Each refresh token works once: renewal returns a
 * new pair, and sending a spent refresh token revokes the whole login. So this is the only code
 * that spends refresh tokens, and the app has one instance per process. A mutex serializes
 * renewals; the exchange and its save finish even when the caller is cancelled; and the save is a
 * compare-and-set, so a renewal that finishes after Disconnect or a new connection discards its
 * result instead of restoring the old login. Renewal happens only during syncs and explicit review
 * requests, never while browsing.
 */
class HardcoverSession(
    private val vault: CredentialRepository,
    /** Spends a refresh token; see `HardcoverLinkClient.refresh`. */
    private val exchange: suspend (refreshToken: String) -> HardcoverLogin,
    private val now: () -> Long = System::currentTimeMillis,
    /** Ends a login at Hardcover; see `HardcoverLinkClient.revoke`. */
    private val revoke: suspend (refreshToken: String) -> Unit,
    /** Runs revocations, which outlive the request that started them. */
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    private val lock = Mutex()
    /**
     * The newest renewed access token and every access token its login replaced in this process. A
     * request that began with any replaced token gets the newest one, from [latest] before it is sent
     * or from [renew] once rejected, however many renewals happened since. Renewing a login that
     * isn't the head, such as a new connection's, starts a new chain. Written only while holding [lock].
     */
    @Volatile private var renewals: Renewals? = null

    /**
     * The token to send in place of `token`: the newest renewal's token when a renewal replaced
     * `token`, so the rest of a sync skips tokens Hardcover already rejected. Reads memory only.
     */
    fun latest(token: String): String = renewals?.takeIf { token in it.replaced }?.head ?: token

    /**
     * The saved access token, renewed first once [renewsAt] arrives; `null` without a saved login. When early renewal fails for a reason that may pass, the current token is
     * returned and renewal is tried again on the next request Hardcover rejects or the next sync.
     * Fails with [SourceFailure.Kind.AUTHENTICATION] when Hardcover ended the login.
     */
    suspend fun token(): String? = lock.withLock {
        val (saved, login) = load() ?: return@withLock null
        val expiresAt = login.expiresAt
        if (login.refreshToken == null || expiresAt == null || now() < renewsAt(login, expiresAt)) return@withLock login.accessToken
        try { renew(saved, login) }
        catch (failure: SourceFailure) {
            if (failure.kind == SourceFailure.Kind.AUTHENTICATION) throw failure
            login.accessToken
        }
    }

    /**
     * A replacement for `rejected`, an access token Hardcover just refused: the saved token when an
     * earlier renewal already replaced `rejected`, otherwise a renewed one. `null` when `rejected`
     * isn't this login's token, such as a new connection's token, or the login can't be renewed.
     */
    suspend fun renew(rejected: String): String? = lock.withLock {
        val (saved, login) = load() ?: return@withLock null
        when {
            login.accessToken != rejected -> login.accessToken.takeIf { renewals?.let { it.head == login.accessToken && rejected in it.replaced } == true }
            login.refreshToken == null -> null
            else -> renew(saved, login)
        }
    }

    private suspend fun load() = vault.read(Source.HARDCOVER)?.let { it to HardcoverLogin.decode(it) }

    /**
     * Spends `login`'s refresh token and saves the result while `saved` is still the saved login.
     * ponytail: a save that fails after Hardcover rotated the token loses the login, and the reader
     * reconnects; keep the new login in memory too if Keystore writes prove unreliable.
     */
    private suspend fun renew(saved: String, login: HardcoverLogin): String? = withContext(NonCancellable) {
        val next = exchange(checkNotNull(login.refreshToken))
        if (!vault.replace(Source.HARDCOVER, saved, next.encoded())) {
            // Disconnect or a new connection replaced the login meanwhile, so nothing keeps the
            // rotated refresh token; end it, or Hardcover's Authorized Apps page keeps listing it.
            next.refreshToken?.takeIf { it != login.refreshToken }?.let(::revokeLater)
            return@withContext null
        }
        val chain = renewals?.takeIf { it.head == login.accessToken }?.replaced.orEmpty()
        renewals = Renewals(next.accessToken, chain + login.accessToken)
        next.accessToken
    }

    /**
     * Ends `refreshToken`'s login at Hardcover in [scope] without waiting. A failure, for example
     * offline, is ignored and not retried: the reader can still remove the TV on Hardcover's site.
     * Only links have refresh tokens; a personal access token is never revoked, since the reader
     * may use it elsewhere.
     */
    fun revokeLater(refreshToken: String) {
        scope.launch {
            try { revoke(refreshToken) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { }
        }
    }

    /**
     * When `login`'s access token, which expires at `expiresAt`, renews early: [RENEW_MARGIN]
     * before it expires, or halfway through a token that lasts under two margins, so a short-lived
     * token doesn't rotate the refresh token at every sync. A login saved without its issue time
     * uses the whole margin until its next renewal saves one.
     */
    private fun renewsAt(login: HardcoverLogin, expiresAt: Long): Long =
        expiresAt - (login.issuedAt?.let { minOf(RENEW_MARGIN, (expiresAt - it) / 2) } ?: RENEW_MARGIN)

    /** `head`, the saved login's access token, and the access tokens that renewals replaced on the way to it. */
    private data class Renewals(val head: String, val replaced: Set<String>)

    companion object {
        /** The longest an access token renews before it expires: one day of its week. */
        const val RENEW_MARGIN = 24 * 60 * 60 * 1000L
    }
}
