package gay.ian.bookworms.data

import androidx.room.withTransaction
import gay.ian.bookworms.data.network.HardcoverClient
import gay.ian.bookworms.data.storage.*
import gay.ian.bookworms.domain.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.security.MessageDigest

/** Coordinates complete snapshots, account generations and a bounded, non-sensitive request ledger. */
class DefaultLibraryRepository(
    private val database: BookwormsDatabase,
    private val preferences: DataStorePreferencesRepository,
    private val credentials: CredentialRepository,
    private val hardcover: HardcoverGateway,
    private val cwa: CwaGateway,
    private val artwork: ArtworkRepository,
    private val backup: BackupRepository = JsonBackupRepository(),
    private val now: () -> Long = System::currentTimeMillis,
) : LibraryRepository {
    private val mutable = MutableStateFlow(LibraryState())
    override val state = mutable.asStateFlow()
    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }
    private val dao = database.records()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutations = Mutex()
    private val artworkAccounts = Mutex()
    private val initialization = Mutex()
    private val refreshGate = Mutex()
    private var initialized = false
    private var refreshTask: Deferred<Unit>? = null
    private var generation = 0L
    private var lastManual = 0L
    private val socialFailures = mutableMapOf<String, SocialFailure>()
    private val renewalGate = Mutex()
    private var renewal: Deferred<String?>? = null
    /** Bumped whenever the saved Hardcover login is installed, removed or restored, under [mutations]. */
    private var credentialGeneration = 0L
    /** Renewed tokens the vault refused; used for the rest of the process and saved again at the next request. */
    private var unsavedTokens: OAuthTokens? = null
    /** A refresh token Hardcover rejected; sending it again would only fail again. */
    private var rejectedRefreshToken: String? = null

    override suspend fun initialize() = withContext(Dispatchers.IO) {
        initialization.withLock {
            if (initialized) return@withLock
            preferences.initialize()
            mutations.withLock {
                recoverRestore()
                publish()
                initialized = true
            }
            prepareArtwork()
        }
    }

    override suspend fun refresh(manual: Boolean, socialOnly: Boolean) {
        initialize()
        val work = refreshGate.withLock {
            refreshTask?.takeIf { it.isActive } ?: run {
                if (manual && now() - lastManual in 0 until MANUAL_COOLDOWN && lastManual != 0L) {
                    mutable.update { it.copy(message = "Please wait a moment before refreshing again.") }
                    return
                }
                if (manual) lastManual = now()
                scope.async { performRefresh(manual, socialOnly) }.also { refreshTask = it }
            }
        }
        try { work.await() } catch (_: CancellationException) {
            currentCoroutineContext().ensureActive()
        }
    }

    private suspend fun performRefresh(manual: Boolean, socialOnly: Boolean) {
        mutable.update { it.copy(isRefreshing = true, message = null) }
        try {
            val expected = mutations.withLock { generation }
            val rows = mutations.withLock { dao.sources() }
            if (!socialOnly) for (row in rows) {
                currentCoroutineContext().ensureActive()
                val config = json.decodeFromString<SourceConfiguration>(row.configuration)
                val old = row.snapshot?.let { json.decodeFromString<SourceSnapshot>(it) }
                if (!config.enabled || config.requiresVerification) continue
                if (!manual && old != null && now() - old.syncedAt in 0 until FRESHNESS) continue
                if (!manual && row.failedAt != 0L && now() - row.failedAt in 0 until FAILURE_BACKOFF) continue
                try {
                    val replacement = when (config.source) {
                        Source.HARDCOVER -> withHardcover { token ->
                            val reader = hardcover.verify(token)
                            if (reader.id.toString() != config.accountId) throw AccountMismatch()
                            val books = hardcover.library(token)
                            SourceSnapshot(config.source, config.accountId, books, now(),
                                seriesFor(token, books, old?.takeIf { it.accountId == config.accountId }?.series.orEmpty()))
                        }
                        Source.CWA -> SourceSnapshot(config.source, config.accountId, cwa.library(config.server, config.username,
                            credentials.read(config.source) ?: throw SourceFailure(SourceFailure.Kind.AUTHENTICATION, "Reconnect this source to refresh its library.")), now())
                    }
                    mutations.withLock {
                        if (generation != expected) return
                        dao.putSource(row.copy(snapshot = json.encodeToString(replacement), failedAt = 0))
                        publish()
                    }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) {
                    mutations.withLock {
                        if (generation != expected) return
                        val invalidAccount = failure is AccountMismatch || (failure as? SourceFailure)?.kind == SourceFailure.Kind.AUTHENTICATION
                        dao.putSource(row.copy(failedAt = now(), configuration = if (invalidAccount)
                            json.encodeToString(config.copy(requiresVerification = true)) else row.configuration))
                        if (invalidAccount) {
                            if (config.source == Source.HARDCOVER) dao.clearSocial()
                            publish()
                        }
                        mutable.update { it.copy(message = safeMessage(failure, config.source)) }
                    }
                }
            }
            refreshSocial(expected, manual)
            prepareArtwork()
        } finally { mutable.update { it.copy(isRefreshing = false) } }
    }

    private suspend fun refreshSocial(expected: Long, manual: Boolean) {
        val current = mutable.value
        val config = current.configurations.firstOrNull { it.source == Source.HARDCOVER && it.enabled && !it.requiresVerification } ?: return
        val settings = current.preferences
        // Views shown in navigation or chosen for ambient mode need their datasets.
        val comparisonViews = settings.activeViews.intersect(setOf(Destination.COMPARISON, Destination.SHARED))
        val picks = Destination.FRIENDS_PICKS in settings.activeViews
        val feedViews = settings.activeViews.intersect(setOf(Destination.FOLLOWING, Destination.FRIENDS_PICKS))
        val socialViews = comparisonViews + feedViews
        if (socialViews.isEmpty()) return
        if (storedHardcoverTokens() == null) return
        var social = current.social?.takeIf { it.ownerId == config.accountId } ?: SocialSnapshot(config.accountId)
        suspend fun persist(next: SocialSnapshot) {
            mutations.withLock {
                if (generation != expected) throw CancellationException("Source changed")
                dao.putSocial(SocialRow(payload = json.encodeToString(next)))
                social = next
                publish()
            }
        }
        suspend fun load(
            dataset: String,
            syncedAt: Long,
            views: Set<Destination>,
            denied: (SocialSnapshot) -> SocialSnapshot?,
            request: suspend () -> Unit,
        ): Boolean {
            val (due, blocked) = mutations.withLock {
                if (generation != expected) throw CancellationException("Source changed")
                val failure = socialFailures[dataset]
                val backingOff = failure != null && now() - failure.at in 0 until FAILURE_BACKOFF
                (manual || ((syncedAt == 0L || now() - syncedAt !in 0 until FRESHNESS) && !backingOff)) to
                    (backingOff && failure.blocksRefresh)
            }
            if (!due) return !blocked
            try {
                request()
                mutations.withLock {
                    if (generation != expected) throw CancellationException("Source changed")
                    socialFailures.remove(dataset)
                    publish()
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                return mutations.withLock {
                    if (generation != expected) throw CancellationException("Source changed")
                    val kind = (failure as? SourceFailure)?.kind
                    val message = if (kind == SourceFailure.Kind.PERMISSION)
                        "Hardcover denied access. Reconnect with read:social and read:users, along with the library read permissions."
                    else safeMessage(failure, Source.HARDCOVER)
                    val cleared = when (kind) {
                        SourceFailure.Kind.AUTHENTICATION -> null
                        SourceFailure.Kind.PERMISSION -> denied(social)
                        else -> social
                    }
                    socialFailures[dataset] = SocialFailure(now(), message, views, blocksRefresh = cleared == null)
                    if (cleared == null) dao.clearSocial()
                    else if (cleared != social) {
                        social = cleared
                        dao.putSocial(SocialRow(payload = json.encodeToString(cleared)))
                    }
                    publish()
                    mutable.update { it.copy(message = message) }
                    cleared != null
                }
            }
            return true
        }
        if (!load("following", social.followingSyncedAt, socialViews, denied = { null }) {
            // Blocked readers leave followed readers, so their cached data goes at this refresh too.
            val blocked = withHardcover { hardcover.blocked(it, config.accountId.toLong()) }
            val readers = withHardcover { hardcover.following(it, config.accountId.toLong()) }.filter { it.id !in blocked }
            val allowed = readers.map { it.id }.toSet()
            mutations.withLock {
                if (generation != expected) throw CancellationException("Source changed")
                val currentPreferences = preferences.preferences.value
                // Comparison views would otherwise stay empty until a reader is chosen.
                if (currentPreferences.readerId == null || currentPreferences.readerId !in allowed) {
                    preferences.update(currentPreferences.copy(readerId = readers.randomOrNull()?.id))
                }
            }
            persist(social.copy(following = readers, followingSyncedAt = now(), syncedAt = now(),
                activities = social.activities.filter { it.reader.id in allowed },
                readerBooks = social.readerBooks.filterKeys { it in allowed },
                readerSyncedAt = social.readerSyncedAt.filterKeys { it in allowed }))
        }) return
        // Independent datasets retain their own backoff. A feed failure must not block shelves,
        // and selecting another reader must not inherit the previous reader's failed request.
        // Friends' Picks reads feed ratings even when the Feed view is off; then a failed feed
        // request doesn't stop the library downloads.
        if (feedViews.isNotEmpty() && !load(
            "activities", social.activitiesSyncedAt, feedViews,
            denied = { it.copy(activities = emptyList(), activitiesSyncedAt = 0) },
        ) {
            val activities = withHardcover { hardcover.activities(it, config.accountId.toLong()) }.take(20)
            persist(social.copy(activities = activities, activitiesSyncedAt = now(), syncedAt = now()))
        } && Destination.FOLLOWING in feedViews) return
        if (comparisonViews.isNotEmpty() && !load(
            "own", social.ownBooksSyncedAt, comparisonViews,
            denied = { it.copy(ownBooks = emptyList(), ownBooksSyncedAt = 0) },
        ) {
            val books = withHardcover { hardcover.ratedBooks(it, config.accountId.toLong()) }
            persist(social.copy(ownBooks = books, ownBooksSyncedAt = now(), syncedAt = now()))
        }) return
        val reader = mutable.value.preferences.readerId?.takeIf { id -> social.following.any { it.id == id } }
        // The selected reader and, for Friends' Picks, up to ten of the most active readers in the feed.
        val wanted = (listOfNotNull(reader.takeIf { comparisonViews.isNotEmpty() }) +
            (if (picks) LibraryRules.picksReaders(social) else emptyList())).distinct()
        // Only wanted readers are retained, so stale readers cannot expand the disk cache indefinitely.
        if (social.readerBooks.keys.any { it !in wanted }) persist(social.copy(
            readerBooks = social.readerBooks.filterKeys { it in wanted }, readerSyncedAt = social.readerSyncedAt.filterKeys { it in wanted }))
        for (id in wanted) {
            val views = buildSet { if (id == reader) addAll(comparisonViews); if (picks) add(Destination.FRIENDS_PICKS) }
            load("reader.$id", social.readerSyncedAt[id] ?: 0, views,
                denied = { it.copy(readerBooks = it.readerBooks - id, readerSyncedAt = it.readerSyncedAt - id) },
            ) {
                val books = withHardcover { hardcover.ratedBooks(it, id) }
                persist(social.copy(readerBooks = social.readerBooks + (id to books), readerSyncedAt = social.readerSyncedAt + (id to now()), syncedAt = now()))
            }
        }
    }

    /** Series are an enhancement: a failure keeps the library sync complete with the previous series. */
    private suspend fun seriesFor(token: String, books: List<Book>, previous: List<SeriesInfo>): List<SeriesInfo> {
        val ids = books.flatMap { book -> listOfNotNull(book.seriesId) + book.seriesMemberships.map { it.seriesId } }.toSet()
        if (ids.isEmpty()) return emptyList()
        return try { hardcover.series(token, ids, previous) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { previous }
    }

    private fun decodeTokens(secret: String): OAuthTokens =
        (if (secret.startsWith("{")) runCatching { json.decodeFromString<OAuthTokens>(secret) }.getOrNull() else null) ?: OAuthTokens(secret)

    private suspend fun storedHardcoverTokens(): OAuthTokens? = unsavedTokens ?: credentials.read(Source.HARDCOVER)?.let(::decodeTokens)

    /**
     * The access token to use now. A token due for renewal (see [renewalDue]) is renewed first; a
     * renewal that fails keeps the current token, which may still work until it expires.
     */
    private suspend fun hardcoverToken(): String? {
        unsavedTokens?.let { pending ->
            mutations.withLock {
                if (unsavedTokens === pending && runCatching { credentials.write(Source.HARDCOVER, json.encodeToString(pending)) }.isSuccess) unsavedTokens = null
            }
        }
        val tokens = storedHardcoverTokens() ?: return null
        val due = renewalDue(tokens) ?: return tokens.accessToken
        if (now() < due) return tokens.accessToken
        return try { renewHardcover(tokens.accessToken) ?: tokens.accessToken }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { tokens.accessToken }
    }

    /**
     * Runs [block] with the Hardcover access token. When Hardcover rejects it (HTTP 401), renews the
     * login once and repeats [block] with the new token.
     */
    private suspend fun <T> withHardcover(block: suspend (String) -> T): T {
        val token = hardcoverToken() ?: throw SourceFailure(SourceFailure.Kind.AUTHENTICATION, "Reconnect Hardcover to refresh.")
        return try { block(token) } catch (failure: SourceFailure) {
            if (failure.kind != SourceFailure.Kind.AUTHENTICATION) throw failure
            val renewed = try { renewHardcover(token) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { null }
            if (renewed == null || renewed == token) throw failure
            block(renewed)
        }
    }

    /**
     * One renewal at a time: callers that need a token during a renewal share its result. The
     * renewal runs in the repository scope so cancelling a sync never loses tokens Hardcover rotated.
     */
    private suspend fun renewHardcover(rejected: String): String? {
        val work = renewalGate.withLock {
            renewal?.takeIf { it.isActive } ?: scope.async { performRenewal(rejected) }.also { renewal = it }
        }
        return work.await()
    }

    private suspend fun performRenewal(rejected: String): String? {
        val current = storedHardcoverTokens() ?: return null
        val refreshToken = current.refreshToken?.takeIf { it.isNotBlank() }
        // Another caller already renewed, or a personal access token has nothing to renew.
        if (current.accessToken != rejected || refreshToken == null) return current.accessToken
        if (refreshToken == rejectedRefreshToken) throw SourceFailure(SourceFailure.Kind.AUTHENTICATION, "The Hardcover login is invalid or expired.")
        val expected = mutations.withLock { credentialGeneration }
        val issued = now()
        val renewed = try { hardcover.refreshOAuthToken(HardcoverClient.DEFAULT_CLIENT_ID, refreshToken) }
            catch (failure: SourceFailure) {
                if (failure.kind == SourceFailure.Kind.AUTHENTICATION) rejectedRefreshToken = refreshToken
                throw failure
            }
        val tokens = renewed.copy(refreshToken = renewed.refreshToken ?: refreshToken, createdAt = issued)
        val kept = mutations.withLock {
            if (credentialGeneration != expected) return@withLock false
            try { credentials.write(Source.HARDCOVER, json.encodeToString(tokens)); unsavedTokens = null }
            catch (_: Exception) { unsavedTokens = tokens }
            true
        }
        if (!kept) {
            // The login was removed or replaced meanwhile; nothing keeps the rotated token, so end it.
            tokens.refreshToken?.takeIf { it != refreshToken }?.let { revokeQuietly(it) }
            return storedHardcoverTokens()?.accessToken
        }
        return tokens.accessToken
    }

    /** Sends one revocation without waiting; a failure (for example offline) is not retried. */
    private fun revokeQuietly(refreshToken: String) {
        scope.launch { runCatching { hardcover.revokeOAuthToken(HardcoverClient.DEFAULT_CLIENT_ID, refreshToken) } }
    }

    override suspend fun connectHardcoverOAuth(tokens: OAuthTokens) = withContext(Dispatchers.IO) {
        initialize()
        val expected = beginAccountChange()
        val issued = tokens.copy(createdAt = now())
        var installed = false
        mutable.update { it.copy(isRefreshing = true, message = null) }
        try {
            val reader = hardcover.verify(issued.accessToken)
            ensureRestoreIdentity(Source.HARDCOVER, reader.id.toString())
            val books = hardcover.library(issued.accessToken)
            val series = seriesFor(issued.accessToken, books, emptyList())
            install(expected, SourceConfiguration(Source.HARDCOVER, reader.id.toString(), username = reader.username), books, json.encodeToString(issued), series)
            installed = true
            refreshSocial(expected, true)
            prepareArtwork()
        } catch (cancelled: CancellationException) {
            if (!installed) issued.refreshToken?.let(::revokeQuietly)
            throw cancelled
        }
        catch (failure: Exception) {
            // A sign-in the app doesn't keep would otherwise stay listed on Hardcover's Authorized Apps page.
            if (!installed) issued.refreshToken?.let(::revokeQuietly)
            val message = safeMessage(failure, Source.HARDCOVER)
            mutable.update { it.copy(message = message) }
            throw SourceFailure((failure as? SourceFailure)?.kind ?: SourceFailure.Kind.NETWORK, message)
        } finally { mutable.update { it.copy(isRefreshing = false) } }
    }

    override suspend fun requestHardcoverDeviceAuth(): DeviceAuth =
        hardcover.requestDeviceCode(HardcoverClient.DEFAULT_CLIENT_ID)

    override suspend fun pollHardcoverDeviceToken(deviceCode: String): OAuthPollResult =
        hardcover.pollDeviceToken(HardcoverClient.DEFAULT_CLIENT_ID, deviceCode)

    override suspend fun connectHardcover(token: String) = withContext(Dispatchers.IO) {
        initialize()
        val trimmed = token.trim().removePrefix("Bearer ").trim()
        require(trimmed.isNotBlank() && trimmed.length <= 8192) { "Enter a valid Hardcover access token." }
        val expected = beginAccountChange()
        mutable.update { it.copy(isRefreshing = true, message = null) }
        try {
            val reader = hardcover.verify(trimmed)
            ensureRestoreIdentity(Source.HARDCOVER, reader.id.toString())
            val books = hardcover.library(trimmed)
            install(expected, SourceConfiguration(Source.HARDCOVER, reader.id.toString(), username = reader.username), books, trimmed)
            refreshSocial(expected, true)
            prepareArtwork()
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) {
            val message = safeMessage(failure, Source.HARDCOVER)
            mutable.update { it.copy(message = message) }
            throw SourceFailure((failure as? SourceFailure)?.kind ?: SourceFailure.Kind.NETWORK, message)
        } finally { mutable.update { it.copy(isRefreshing = false) } }
    }

    override suspend fun connectCwa(server: String, username: String, password: String) = withContext(Dispatchers.IO) {
        initialize()
        val url = server.trim().toHttpUrlOrNull()
        require(url != null && url.isHttps && url.username.isEmpty() && url.password.isEmpty() && url.query == null && url.fragment == null) {
            "Enter an HTTPS CWA address without embedded credentials or query parameters."
        }
        require(username.isNotBlank() && username.length <= 256 && password.isNotBlank()) { "Enter a username and password." }
        val canonical = url.toString().trimEnd('/')
        val identity = MessageDigest.getInstance("SHA-256").digest((canonical + "\n" + username).toByteArray()).joinToString("") { "%02x".format(it) }
        val expected = beginAccountChange()
        mutable.update { it.copy(isRefreshing = true, message = null) }
        try {
            ensureRestoreIdentity(Source.CWA, identity)
            val books = cwa.library(canonical, username, password)
            install(expected, SourceConfiguration(Source.CWA, identity, server = canonical, username = username), books, password)
            prepareArtwork()
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) {
            val message = safeMessage(failure, Source.CWA)
            mutable.update { it.copy(message = message) }
            throw SourceFailure((failure as? SourceFailure)?.kind ?: SourceFailure.Kind.NETWORK, message)
        }
        finally { mutable.update { it.copy(isRefreshing = false) } }
    }

    private fun ensureRestoreIdentity(source: Source, identity: String) {
        val previous = mutable.value.configurations.firstOrNull { it.source == source }
        if (previous != null && previous.requiresVerification && previous.accountId != identity) throw AccountMismatch()
    }

    private suspend fun beginAccountChange(): Long {
        val result = mutations.withLock { ++generation }
        refreshGate.withLock { refreshTask?.cancelAndJoin(); refreshTask = null }
        return result
    }

    /** Account changes serialize with artwork snapshot capture, not just file-cache mutation. */
    private suspend fun <T> mutateAccounts(block: suspend () -> T): T = mutations.withLock {
        artworkAccounts.withLock { withContext(NonCancellable) { block() } }
    }

    private suspend fun install(expected: Long, config: SourceConfiguration, books: List<Book>, secret: String, series: List<SeriesInfo> = emptyList()) {
        mutateAccounts {
            if (generation != expected) throw CancellationException("A newer connection superseded this one")
            val oldRow = dao.sources().firstOrNull { it.source == config.source.name }
            val oldSecret = credentials.read(config.source)
            artwork.invalidate(config.source)
            // A process death between vault and Room commits must never pair a new password
            // with the previous server. The old snapshot stays readable but cannot make requests.
            if (oldRow != null) {
                val oldConfig = json.decodeFromString<SourceConfiguration>(oldRow.configuration)
                dao.putSource(oldRow.copy(configuration = json.encodeToString(oldConfig.copy(requiresVerification = true))))
            }
            try {
                credentials.write(config.source, secret)
                if (config.source == Source.HARDCOVER) { credentialGeneration++; unsavedTokens = null; rejectedRefreshToken = null }
                database.withTransaction {
                    dao.putSource(SourceRow(config.source.name, json.encodeToString(config), json.encodeToString(SourceSnapshot(config.source, config.accountId, books, now(), series))))
                    if (config.source == Source.HARDCOVER) dao.clearSocial()
                }
            } catch (failure: Exception) {
                // Restore the vault before removing the durable verification guard.
                if (oldSecret == null) credentials.remove(config.source) else credentials.write(config.source, oldSecret)
                if (oldRow == null) dao.deleteSource(config.source.name) else dao.putSource(oldRow)
                publish()
                throw failure
            }
            socialFailures.clear()
            publish()
        }
    }

    override suspend fun setSourceEnabled(source: Source, enabled: Boolean) = withContext(Dispatchers.IO) {
        initialize()
        beginAccountChange()
        mutations.withLock {
            val row = dao.sources().firstOrNull { it.source == source.name } ?: return@withLock
            val config = json.decodeFromString<SourceConfiguration>(row.configuration)
            dao.putSource(row.copy(configuration = json.encodeToString(config.copy(enabled = enabled))))
            publish()
        }
        prepareArtwork()
    }

    override suspend fun disconnect(source: Source) = withContext(Dispatchers.IO) {
        initialize()
        beginAccountChange()
        mutateAccounts {
            val revocable = if (source == Source.HARDCOVER) storedHardcoverTokens()?.refreshToken else null
            database.withTransaction {
                dao.deleteSource(source.name)
                if (source == Source.HARDCOVER) dao.clearSocial()
            }
            if (source == Source.HARDCOVER) { credentialGeneration++; unsavedTokens = null }
            credentials.remove(source)
            // A personal access token has no refresh token and may be used elsewhere, so only OAuth logins are revoked.
            revocable?.let(::revokeQuietly)
            artwork.invalidate(source)
            if (source == Source.HARDCOVER) {
                preferences.update(preferences.preferences.value.copy(readerId = null))
                socialFailures.clear()
            }
            publish()
        }
        prepareArtwork()
    }

    override suspend fun updatePreferences(preferences: Preferences) = withContext(Dispatchers.IO) {
        initialize()
        val previous = mutable.value.preferences
        val socialChanged = previous.readerId != preferences.readerId || previous.activeViews != preferences.validated().activeViews
        val expected = if (socialChanged) beginAccountChange() else null
        mutations.withLock {
            if (expected != null && generation != expected) return@withContext
            this@DefaultLibraryRepository.preferences.update(preferences)
            if (previous.readerId != preferences.readerId) socialFailures.keys.removeAll { it.startsWith("reader.") }
            publish()
        }
        prepareArtwork()
        if (socialChanged) refresh(socialOnly = true)
    }

    override suspend fun communityReviews(book: Book): List<CommunityReview> = withContext(Dispatchers.IO) {
        val current = mutable.value
        if (current.sample) return@withContext SampleLibrary.reviews
        require(Source.HARDCOVER in book.sources) { "Community reviews are available for Hardcover books." }
        val config = current.configurations.firstOrNull { it.source == Source.HARDCOVER && it.enabled && !it.requiresVerification }
            ?: throw SourceFailure(SourceFailure.Kind.AUTHENTICATION, "Connect Hardcover to read community reviews.")
        if (storedHardcoverTokens() == null) throw SourceFailure(SourceFailure.Kind.AUTHENTICATION, "Connect Hardcover to read community reviews.")
        try { withHardcover { token -> hardcover.reviews(token, book.id, hardcover.blocked(token, config.accountId.toLong())) } }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { throw SourceFailure((failure as? SourceFailure)?.kind ?: SourceFailure.Kind.NETWORK, safeMessage(failure, Source.HARDCOVER)) }
    }

    override suspend fun exportBackup(): ByteArray = withContext(Dispatchers.IO) {
        initialize()
        mutations.withLock {
            val current = mutable.value
            backup.encode(BackupArchive(exportedAt = now(), preferences = current.preferences,
                configurations = current.configurations.map { it.copy(requiresVerification = true) }, snapshots = current.snapshots))
        }
    }
    override suspend fun inspectBackup(bytes: ByteArray): BackupArchive = withContext(Dispatchers.Default) { backup.decode(bytes) }

    override suspend fun restoreBackup(archive: BackupArchive) = withContext(Dispatchers.IO) {
        initialize()
        // Revalidate public callers, even if they skipped inspectBackup.
        val checked = backup.decode(backup.encode(archive))
        beginAccountChange()
        mutateAccounts {
            val previous = PreviousData(preferences.preferences.value, dao.sources(), dao.social())
            database.withTransaction {
                dao.putJournal(RestoreJournal(previous = json.encodeToString(previous)))
                dao.clearSources()
                dao.clearSocial()
                checked.configurations.forEach { config ->
                    val snapshot = checked.snapshots.firstOrNull { it.source == config.source }
                    dao.putSource(SourceRow(config.source.name, json.encodeToString(config.copy(requiresVerification = true)), snapshot?.let { json.encodeToString(it) }))
                }
            }
            withContext(NonCancellable) {
                try {
                    preferences.update(checked.preferences)
                    dao.clearJournal()
                } catch (failure: Exception) {
                    recoverRestore()
                    throw failure
                }
                // Once committed, finish invalidation/publication even if the document caller goes away.
                // Verification flags prevent an old credential from being used if vault cleanup fails.
                credentialGeneration++
                unsavedTokens = null
                for (source in Source.entries) {
                    runCatching { credentials.remove(source) }
                    runCatching { artwork.invalidate(source) }
                }
                socialFailures.clear()
                publish()
                mutable.update { it.copy(message = "Backup restored. Reconnect matching source accounts to refresh.") }
            }
        }
        prepareArtwork()
    }

    private suspend fun recoverRestore() {
        val journal = dao.journal() ?: return
        val old = json.decodeFromString<PreviousData>(journal.previous)
        // The journal stays until both stores are restored, so repeating recovery is safe.
        preferences.update(old.preferences)
        database.withTransaction {
            dao.clearSources()
            old.sources.forEach { dao.putSource(it) }
            dao.clearSocial()
            old.social?.let { dao.putSocial(it) }
            dao.clearJournal()
        }
    }

    private suspend fun publish() {
        val rows = dao.sources()
        val configs = rows.map { json.decodeFromString<SourceConfiguration>(it.configuration) }
        val snapshots = rows.mapNotNull { it.snapshot?.let { encoded -> json.decodeFromString<SourceSnapshot>(encoded) } }
        val active = snapshots.filter { snapshot -> configs.any { it.source == snapshot.source && it.enabled && it.accountId == snapshot.accountId } }
        val sample = configs.isEmpty()
        val books = if (sample) SampleLibrary.books else LibraryRules.merge(active)
        val owner = configs.firstOrNull { it.source == Source.HARDCOVER && it.enabled }?.accountId
        val social = if (sample) SampleLibrary.social else dao.social()?.let { json.decodeFromString<SocialSnapshot>(it.payload) }?.takeIf { it.ownerId == owner }
        val settings = preferences.preferences.value.let { if (sample) it.copy(readerId = SampleLibrary.reader.id) else it }
        mutable.update { it.copy(preferences = settings, configurations = configs, snapshots = snapshots,
            books = books, social = social, sample = sample, isLoading = false,
            socialErrors = Destination.entries.mapNotNull { view ->
                socialFailures.values.filter { view in it.views }.map { it.message }.distinct()
                    .takeIf { it.isNotEmpty() }?.let { view to it.joinToString(" ") }
            }.toMap()) }
    }

    private suspend fun prepareArtwork() = artworkAccounts.withLock {
        mutable.update { it.copy(isPreparingArtwork = true) }
        try {
            val snapshot = mutable.value
            val views = snapshot.preferences.activeViews
            val selected = if (Destination.SHELF in views) LibraryRules.select(snapshot.books, snapshot.preferences) else emptyList()
            val social = snapshot.social
            val extras = buildList {
                if (Destination.YEAR_IN_REVIEW in views) {
                    val years = LibraryRules.yearsInReview(snapshot.books)
                    addAll((years.firstOrNull { it.year == snapshot.preferences.reviewYear } ?: years.firstOrNull())?.shelf.orEmpty())
                }
                if (Destination.FOLLOWING in views) addAll(social?.activities.orEmpty().mapNotNull { it.book }.take(20))
                if (Destination.COMPARISON in views) {
                    addAll(LibraryRules.comparison(social?.ownBooks.orEmpty(), snapshot.preferences).map { it.book })
                    addAll(LibraryRules.comparison(social?.readerBooks?.get(snapshot.preferences.readerId).orEmpty(), snapshot.preferences).map { it.book })
                }
                if (Destination.FRIENDS_PICKS in views && social != null) addAll(LibraryRules.friendsPicks(social, snapshot.books).map { it.book })
                if (Destination.SHARED in views) addAll(LibraryRules.shared(social?.ownBooks.orEmpty(), social?.readerBooks?.get(snapshot.preferences.readerId).orEmpty(), snapshot.preferences.comparisonCount, snapshot.preferences.sharedReadsOrder).map { it.book })
            }
            // Shelf, Year in Review, feed, both comparison rows, shared reads and picks at their limits.
            artwork.prepare((selected + extras).distinctBy { Triple(it.id, it.coverSource, it.coverUrl) }.take(BOOK_LIMIT * 6), snapshot.configurations)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { mutable.update { it.copy(message = "Some covers could not be prepared. Cached books remain available.") } }
        finally { mutable.update { it.copy(isPreparingArtwork = false) } }
    }

    fun recordRequest(record: RequestRecord) {
        val safe = record.copy(
            service = record.service.filter { it.isLetterOrDigit() || it in " -_" }.take(32),
            status = record.status.takeIf { it.matches(Regex("[A-Za-z0-9 _-]{1,48}")) } ?: "Request finished",
            durationMs = record.durationMs.coerceIn(0, 300_000),
        )
        mutable.update { it.copy(requests = (listOf(safe) + it.requests).take(40)) }
    }
    override fun clearMessage() { mutable.update { it.copy(message = null) } }

    private fun safeMessage(failure: Exception, source: Source): String {
        val name = if (source == Source.HARDCOVER) "Hardcover" else "CWA"
        if (failure is AccountMismatch) return "This source belongs to a different account. Disconnect it before connecting another account."
        return when ((failure as? SourceFailure)?.kind) {
            SourceFailure.Kind.AUTHENTICATION -> "Reconnect $name to refresh. Previously saved books remain available."
            SourceFailure.Kind.PERMISSION -> "$name denied access to this data. Previously saved books remain available."
            SourceFailure.Kind.RATE_LIMIT -> "$name is limiting requests. Try again in five minutes."
            SourceFailure.Kind.INVALID_INPUT -> "Check the $name connection details."
            SourceFailure.Kind.INVALID_DATA -> "$name returned incomplete or invalid data. The previous snapshot was kept."
            else -> if (source == Source.CWA) "CWA could not refresh. Check the server, connection, and Android local network permission. Saved books remain available."
                else "$name could not refresh. Check the connection; previously saved books remain available."
        }
    }
    private data class SocialFailure(val at: Long, val message: String, val views: Set<Destination>, val blocksRefresh: Boolean)
    private class AccountMismatch : Exception()
    @Serializable private data class PreviousData(val preferences: Preferences, val sources: List<SourceRow>, val social: SocialRow?)
    companion object {
        const val FRESHNESS = 24 * 60 * 60 * 1000L
        const val FAILURE_BACKOFF = 5 * 60 * 1000L
        const val MANUAL_COOLDOWN = 10 * 1000L
        private const val RENEWAL_MARGIN = 24 * 60 * 60 * 1000L

        /**
         * When an OAuth access token is due for renewal: a day before it expires, or halfway through
         * a lifetime shorter than two days. `null` for a token without a refresh token or expiry.
         */
        internal fun renewalDue(tokens: OAuthTokens): Long? {
            if (tokens.refreshToken.isNullOrBlank()) return null
            val lifetime = (tokens.expiresIn ?: return null).takeIf { it > 0 }?.times(1000) ?: return null
            return tokens.createdAt + lifetime - minOf(RENEWAL_MARGIN, lifetime / 2)
        }
    }
}
