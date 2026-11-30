package gay.ian.bookworms.data

import androidx.room.withTransaction
import gay.ian.bookworms.data.storage.*
import gay.ian.bookworms.domain.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import gay.ian.bookworms.data.network.HardcoverClient
import gay.ian.bookworms.data.network.isSafeHttps
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.security.MessageDigest

/** Coordinates complete snapshots, account generations, social datasets, and artwork preparation. */
class DefaultLibraryRepository(
    private val database: BookwormsDatabase,
    private val preferences: DataStorePreferencesRepository,
    private val credentials: CredentialRepository,
    private val hardcover: HardcoverGateway,
    private val cwa: CwaGateway,
    private val artwork: ArtworkRepository,
    private val now: () -> Long = System::currentTimeMillis,
    /** Supplies Hardcover access tokens. */
    private val session: HardcoverSession,
    /** Reads the bundled example profile; `null` in builds without it, which then don't offer it. */
    private val exampleProfile: (suspend () -> ExampleProfile?)? = null,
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
    /**
     * Runs every refresh task, a connection's first social sync included, so an account change
     * cancels them all, including one that a queued task waits for.
     */
    private val refreshes = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext.job))
    /** The latest refresh task; guarded by [refreshGate]. */
    private var refreshTask: RefreshTask? = null
    /**
     * The latest social sync, which runs in a refresh task, set before it starts. A social
     * preference change cancels it alone, so a library sync that is running keeps going.
     */
    @Volatile private var socialPass: Job? = null
    /**
     * Runs every artwork preparation, one at a time under [artworkAccounts], so an account change
     * cancels them all, waiting ones included, instead of waiting for their downloads.
     */
    private val preparations = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext.job))
    /**
     * Refresh tasks that haven't ended, queued ones included, cover preparations that haven't ended,
     * waiting ones included, and connections, which count as both; guarded by [counts].
     * [LibraryState.isRefreshing] and [LibraryState.isPreparingArtwork] are on while theirs is above
     * zero, so each stays on from a request until the last such work ends, also while a connection
     * hands over to the work after it, and a library that a connection saves never shows without the
     * cover indicator.
     */
    private val counts = Any()
    private var refreshing = 0
    private var preparing = 0
    /** Series cover downloads after artwork preparation; guarded by [artworkAccounts]. */
    private var browsingJob: Job? = null
    /** The example profile while it shows; only in memory, so it never syncs or saves. Guarded by [mutations]. */
    private var shownExample: ExampleProfile? = null
    /**
     * Counts account changes, as each starts and as it saves the sources; work that began before
     * either never saves its results. Guarded by [mutations].
     */
    private var generation = 0L
    /** Counts changes to the reader or views that social syncs read; a social sync for older ones stops. Guarded by [mutations]. */
    private var socialGeneration = 0L
    private var lastManual = 0L
    private val socialFailures = mutableMapOf<String, SocialFailure>()
    /** Sources whose saved login the last sync couldn't read from the vault; concurrent because a new connection's social sync can overlap a refresh. */
    private val unreadableVaults: MutableSet<Source> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    override suspend fun initialize() = initialize(prepareArtwork = true)

    /**
     * Opens saved preferences and snapshots; the call that opens them then prepares artwork. Every
     * operation calls this first, so the lock covers only the opening, never the first
     * preparation's downloads. The screensaver passes `false` so that starting it never downloads
     * artwork; it shows only covers already prepared.
     */
    suspend fun initialize(prepareArtwork: Boolean) = withContext(Dispatchers.IO) {
        val opened = initialization.withLock {
            if (initialized) return@withLock false
            preferences.initialize()
            mutations.withLock {
                publish()
                initialized = true
            }
            true
        }
        if (opened && prepareArtwork) prepareArtwork()
    }

    override suspend fun refresh(manual: Boolean, socialOnly: Boolean) {
        initialize()
        val work = refreshGate.withLock {
            val active = refreshTask?.takeIf { it.work.isActive }
            // A social-only refresh follows a social preference change, so it can share a task only
            // if no social sync has started since that task began; otherwise it runs after the task ends.
            active?.takeIf { !socialOnly || socialPass === it.socialBefore }?.work ?: run {
                // A repeated press within the cooldown does nothing, as on tvOS.
                if (manual && now() - lastManual in 0 until MANUAL_COOLDOWN && lastManual != 0L) return
                if (manual) lastManual = now()
                queueRefresh(manual, socialOnly)
            }
        }
        awaitRefresh(work)
    }

    /** Starts a refresh task that runs once the latest one ends, and makes it the latest; hold [refreshGate]. */
    private fun queueRefresh(manual: Boolean, socialOnly: Boolean): Deferred<Unit> {
        val active = refreshTask?.work?.takeIf { it.isActive }
        // Read before the task starts, which can begin its own social sync at once.
        val socialBefore = socialPass
        underWay(refresh = 1)
        val work = refreshes.async { active?.join(); performRefresh(manual, socialOnly) }
        // Also when an account change cancels the task before it starts.
        work.invokeOnCompletion { underWay(refresh = -1) }
        refreshTask = RefreshTask(work, socialBefore)
        return work
    }

    /** Adds `refresh` and `preparation` to the counts of work under way and publishes whether any of each is. */
    private fun underWay(refresh: Int = 0, preparation: Int = 0) = synchronized(counts) {
        refreshing += refresh
        preparing += preparation
        mutable.update { it.copy(isRefreshing = refreshing > 0, isPreparingArtwork = preparing > 0) }
    }

    /** Waits for a refresh task; an account change that cancels it ends the wait without a failure. */
    private suspend fun awaitRefresh(work: Deferred<Unit>) {
        try { work.await() } catch (_: CancellationException) {
            currentCoroutineContext().ensureActive()
        }
    }

    private suspend fun performRefresh(manual: Boolean, socialOnly: Boolean) {
        mutable.update { it.copy(message = null) }
        val expected = mutations.withLock { generation }
        val rows = mutations.withLock { dao.sources() }
        // Social sync skips a Hardcover vault this pass already failed to read, so one sync counts as one failure.
        var hardcoverUnreadable = false
        if (!socialOnly) for (row in rows) {
            currentCoroutineContext().ensureActive()
            val config = json.decodeFromString<SourceConfiguration>(row.configuration)
            val old = row.snapshot?.let { json.decodeFromString<SourceSnapshot>(it) }
            if (!config.enabled || config.requiresVerification) continue
            if (!manual && nextSync(row, old) != null) continue
            try {
                val secret = secret(config.source)
                val (books, series) = when (config.source) {
                    Source.HARDCOVER -> {
                        val reader = hardcover.verify(secret)
                        if (reader.id.toString() != config.accountId) throw AccountMismatch()
                        val kept = old?.takeIf { it.accountId == config.accountId }
                        hardcover.library(secret, kept?.books.orEmpty()).let { it to series(secret, it, kept) }
                    }
                    Source.CWA -> cwa.library(config.server, config.username, secret) to null
                }
                val replacement = SourceSnapshot(config.source, config.accountId, books, now(), series)
                mutations.withLock {
                    if (generation != expected) return
                    dao.putSource(row.copy(snapshot = json.encodeToString(replacement), failedAt = 0))
                    publish()
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                if (failure is UnreadableVault && config.source == Source.HARDCOVER) hardcoverUnreadable = true
                if (!recordFailure(expected, config.source, failure)) return
            }
        }
        if (!hardcoverUnreadable) refreshSocial(expected, manual)
        prepareArtwork()
    }

    /**
     * When the source of `row`, whose last snapshot is `snapshot`, next syncs on its own: a day
     * after that snapshot, and five minutes after a failed sync, whichever is later. `null` once a
     * sync is due, also when the clock reads earlier than either time.
     */
    private fun nextSync(row: SourceRow, snapshot: SourceSnapshot?): Long? {
        val now = now()
        return listOfNotNull(
            snapshot?.syncedAt?.takeIf { now - it in 0 until FRESHNESS }?.plus(FRESHNESS),
            row.failedAt.takeIf { it != 0L && now - it in 0 until FAILURE_BACKOFF }?.plus(FAILURE_BACKOFF),
        ).maxOrNull()
    }

    /**
     * The saved secret, with a Hardcover login renewed when due. A missing login fails with
     * [SourceFailure.Kind.AUTHENTICATION]; a vault that fails to read throws [UnreadableVault].
     */
    private suspend fun secret(source: Source): String {
        val secret = try { if (source == Source.HARDCOVER) session.token() else credentials.read(source) }
            catch (failure: SourceFailure) { throw failure }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { throw UnreadableVault(failure) }
            ?: throw SourceFailure(SourceFailure.Kind.AUTHENTICATION, "Reconnect this source to refresh its library.")
        unreadableVaults -= source
        return secret
    }

    /**
     * Saves a failed sync of `source` and reports it. An ended login, a different account, or a
     * vault that stays unreadable asks to reconnect; the secret stays saved. Returns `false`
     * without changes once an account change has made `expected` stale.
     */
    private suspend fun recordFailure(expected: Long, source: Source, failure: Exception): Boolean = mutations.withLock {
        if (generation != expected) return@withLock false
        val row = dao.sources().firstOrNull { it.source == source.name } ?: return@withLock false
        val config = json.decodeFromString<SourceConfiguration>(row.configuration)
        // A vault that may be briefly unavailable, such as after boot, gets one more sync; one that
        // stays unreadable asks to reconnect, and the new login replaces it.
        val unreadable = failure is UnreadableVault && !unreadableVaults.add(source)
        val invalidAccount = failure is AccountMismatch || (failure as? SourceFailure)?.kind == SourceFailure.Kind.AUTHENTICATION || unreadable
        dao.putSource(row.copy(failedAt = now(), configuration = if (invalidAccount)
            json.encodeToString(config.copy(requiresVerification = true)) else row.configuration))
        // The saved profile stays with the account, so the drawer keeps whose login it was.
        if (invalidAccount && source == Source.HARDCOVER) dao.clearSocial()
        publish()
        mutable.update { it.copy(message = safeMessage(failure, source)) }
        true
    }

    /**
     * Syncs the social datasets the enabled views need, as [socialPass]. It stops quietly when an
     * account change or a social preference change makes its results stale; the change's own sync
     * takes over.
     */
    private suspend fun refreshSocial(expected: Long, manual: Boolean) = tracked({ socialPass = it }) {
        try { syncSocial(expected, manual) } catch (_: Stale) { }
    }

    private suspend fun syncSocial(expected: Long, manual: Boolean) {
        val (expectedSocial, current) = mutations.withLock { socialGeneration to mutable.value }
        /** Throws [Stale] once a newer account or social preference change supersedes this sync; hold [mutations]. */
        fun checkCurrent() { if (generation != expected || socialGeneration != expectedSocial) throw Stale() }
        val config = current.configurations.firstOrNull { it.source == Source.HARDCOVER && it.enabled && !it.requiresVerification } ?: return
        val settings = current.preferences
        val comparisonViews = settings.activeViews.intersect(setOf(Destination.COMPARISON, Destination.SHARED))
        // Friends' Picks ranks feed ratings and followed readers' libraries against the reader's own library.
        val pickViews = settings.activeViews.intersect(setOf(Destination.FRIENDS_PICKS))
        val feedViews = settings.activeViews.intersect(setOf(Destination.FOLLOWING, Destination.FRIENDS_PICKS))
        val socialViews = comparisonViews + feedViews
        var social = current.social?.takeIf { it.ownerId == config.accountId } ?: SocialSnapshot(config.accountId)
        suspend fun persist(next: SocialSnapshot) {
            mutations.withLock {
                checkCurrent()
                dao.putSocial(SocialRow(payload = json.encodeToString(next)))
                social = next
                publishSocial(next)
            }
        }
        /**
         * Keeps only the libraries and failures of `readers`, the synced readers and their views, so
         * turning a view off or a reader leaving the set drops that reader's data and errors without
         * a download. A saved library now used only by Friends' Picks keeps only what picks read.
         */
        suspend fun retainReaders(readers: Map<Long, Set<Destination>>) {
            mutations.withLock {
                checkCurrent()
                val failed = socialFailures.keys.removeAll { it.startsWith("reader.") && it.removePrefix("reader.").toLongOrNull() !in readers.keys }
                val trimmed = readers.filter { (id, views) -> views == PICKS_ONLY && id in social.readerBooks && id !in social.pickOnlyReaders }.keys
                if (trimmed.isNotEmpty() || (social.readerBooks.keys + social.readerSyncedAt.keys + social.pickOnlyReaders).any { it !in readers }) {
                    social = social.copy(
                        readerBooks = social.readerBooks.filterKeys { it in readers }.mapValues { (id, books) -> if (id in trimmed) pickRatings(books) else books },
                        readerSyncedAt = social.readerSyncedAt.filterKeys { it in readers },
                        pickOnlyReaders = social.pickOnlyReaders.intersect(readers.keys) + trimmed,
                    )
                    dao.putSocial(SocialRow(payload = json.encodeToString(social)))
                    publishSocial(social)
                } else if (failed) publishSocial(social)
            }
        }
        /** Saves `profile` as the verified account's [SourceConfiguration.profile], outside the social snapshot. */
        suspend fun saveProfile(profile: Reader?) {
            mutations.withLock {
                checkCurrent()
                val row = dao.sources().firstOrNull { it.source == Source.HARDCOVER.name } ?: return
                val saved = json.decodeFromString<SourceConfiguration>(row.configuration)
                if (saved.accountId != config.accountId || saved.profile == profile) return
                dao.putSource(row.copy(configuration = json.encodeToString(saved.copy(profile = profile))))
                publish()
            }
        }
        if (socialViews.isEmpty()) return retainReaders(emptyMap())
        // The library sync may not run in this pass, so a failed login read here can ask to reconnect too.
        val token = try { secret(Source.HARDCOVER) } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { recordFailure(expected, Source.HARDCOVER, failure); return }
        /**
         * Runs `request` for `dataset` when it is due. A denial saves `denied(social)`, which keeps
         * the snapshot by default, or clears the social data when that is `null`, and asks to
         * reconnect with the social permissions. Failures show only in Settings → Sources and in
         * the views' own empty text, never in a dialog.
         */
        suspend fun load(
            dataset: String,
            syncedAt: Long,
            denied: (SocialSnapshot) -> SocialSnapshot? = { it },
            request: suspend () -> Unit,
        ): Boolean {
            val (due, blocked) = mutations.withLock {
                checkCurrent()
                val failure = socialFailures[dataset]
                val backingOff = failure != null && now() - failure.at in 0 until FAILURE_BACKOFF
                (manual || ((syncedAt == 0L || now() - syncedAt !in 0 until FRESHNESS) && !backingOff)) to
                    (backingOff && failure.blocksRefresh)
            }
            if (!due) return !blocked
            try {
                request()
                mutations.withLock {
                    checkCurrent()
                    socialFailures.remove(dataset)
                    publishSocial(social)
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (stale: Stale) { throw stale }
            catch (failure: Exception) {
                val kind = (failure as? SourceFailure)?.kind
                // A rejected login fails the source as a library sync does: it asks to reconnect and clears social data.
                if (kind == SourceFailure.Kind.AUTHENTICATION) {
                    recordFailure(expected, Source.HARDCOVER, failure)
                    return false
                }
                return mutations.withLock {
                    checkCurrent()
                    // The login still works, so Settings → Sources shows Disconnect Hardcover.
                    val message = if (kind == SourceFailure.Kind.PERMISSION)
                        "Bookworms needs permission to see the readers you follow. Disconnect Hardcover, then connect it again to allow it."
                    else safeMessage(failure, Source.HARDCOVER)
                    val cleared = if (kind == SourceFailure.Kind.PERMISSION) denied(social) else social
                    socialFailures[dataset] = SocialFailure(now(), message, blocksRefresh = cleared == null, SourceFailure.failsSocialLoad(dataset, kind))
                    if (cleared == null) dao.clearSocial()
                    else if (cleared != social) {
                        social = cleared
                        dao.putSocial(SocialRow(payload = json.encodeToString(cleared)))
                    }
                    publishSocial(cleared)
                    cleared != null
                }
            }
            return true
        }
        if (!load("following", social.followingSyncedAt, denied = { null }) {
            val readers = hardcover.following(token, config.accountId.toLong())
            // The profile must belong to the verified account: a mismatch saves no photo, and a failed
            // request keeps the saved profile.
            val profile = try { Result.success(hardcover.owner(token)?.takeIf { it.id.toString() == config.accountId }) }
                catch (failure: SourceFailure) { Result.failure(failure) }
            val allowed = readers.map { it.id }.toSet()
            mutations.withLock {
                checkCurrent()
                val currentPreferences = preferences.preferences.value
                if (currentPreferences.readerId != null && currentPreferences.readerId !in allowed) {
                    preferences.update(currentPreferences.copy(readerId = null))
                }
            }
            persist(social.copy(following = readers, followingSyncedAt = now(), syncedAt = now(),
                activities = social.activities.filter { it.reader.id in allowed },
                readerBooks = social.readerBooks.filterKeys { it in allowed },
                readerSyncedAt = social.readerSyncedAt.filterKeys { it in allowed }))
            profile.onSuccess { saveProfile(it) }
        }) return
        // Independent datasets retain their own backoff. A feed failure must not block shelves or
        // picks, and selecting another reader must not inherit the previous reader's failed request.
        if (feedViews.isNotEmpty() && !load(
            "activities", social.activitiesSyncedAt,
            denied = { it.copy(activities = emptyList(), activitiesSyncedAt = 0) },
        ) {
            val activities = hardcover.activities(token, social.following.map { it.id })
            persist(social.copy(activities = activities, activitiesSyncedAt = now(), syncedAt = now()))
        }) return
        if ((comparisonViews + pickViews).isNotEmpty() && !load(
            "own", social.ownBooksSyncedAt,
            denied = { it.copy(ownBooks = emptyList(), ignoredBooks = emptySet(), ownBooksSyncedAt = 0) },
        ) {
            val books = hardcover.ratedBooks(token, config.accountId.toLong())
            // Friends' Picks trusts the Ignored shelf once ownBooksSyncedAt is set, so a failure fails this
            // dataset and keeps the previous pair rather than saving a library without it.
            val ignored = hardcover.ignoredBooks(token, config.accountId.toLong())
            persist(social.copy(ownBooks = books, ignoredBooks = ignored, ownBooksSyncedAt = now(), syncedAt = now()))
        }) return
        // Comparison views open on the first followed reader until the user chooses one.
        val reader = mutations.withLock {
            checkCurrent()
            val current = preferences.preferences.value
            val chosen = current.readerId?.takeIf { id -> social.following.any { it.id == id } } ?: social.following.firstOrNull()?.id
            if (chosen != current.readerId) {
                preferences.update(current.copy(readerId = chosen))
                publishSocial(social)
            }
            chosen
        }
        // Each library has its own reader.<id> daily gate, shared by Compare Shelves and Friends' Picks.
        val readers = LibraryRules.syncedReaders(social, reader, settings.activeViews)
        // Only these readers are retained; stale readers cannot expand the disk cache indefinitely.
        retainReaders(readers)
        for ((id, views) in readers) {
            val picksOnly = views == PICKS_ONLY
            // A picks-only library lacks lower-rated reads, so Compare Shelves and Book Club download it again.
            val syncedAt = if (!picksOnly && id in social.pickOnlyReaders) 0L else social.readerSyncedAt[id] ?: 0L
            if (!load("reader.$id", syncedAt) {
                // A followed reader can keep their library private. That library saves as empty with
                // its sync date, so it waits for the daily gate like any other and asks for nothing;
                // the reader's own login is fine.
                val library = try { hardcover.ratedBooks(token, id) } catch (denied: SourceFailure) {
                    if (denied.kind != SourceFailure.Kind.PERMISSION) throw denied
                    emptyList()
                }
                val books = if (picksOnly) pickRatings(library) else library
                persist(social.copy(readerBooks = social.readerBooks + (id to books), readerSyncedAt = social.readerSyncedAt + (id to now()),
                    pickOnlyReaders = if (picksOnly) social.pickOnlyReaders + id else social.pickOnlyReaders - id, syncedAt = now()))
            }) return
        }
    }

    override suspend fun connectHardcover(login: HardcoverLogin) = withContext(Dispatchers.IO) {
        initialize()
        val token = login.accessToken
        connect(Source.HARDCOVER) { expected ->
            var installed = false
            try {
                val reader = hardcover.verify(token)
                ensureSameAccount(Source.HARDCOVER, reader.id.toString())
                val previous = mutable.value.snapshots.firstOrNull { it.source == Source.HARDCOVER && it.accountId == reader.id.toString() }
                val books = hardcover.library(token, previous?.books.orEmpty())
                install(expected, SourceConfiguration(Source.HARDCOVER, reader.id.toString(), username = reader.username), books, login.encoded(), series(token, books, previous))
                installed = true
            } finally {
                // A link the TV doesn't keep would otherwise stay on Hardcover's Authorized Apps page.
                if (!installed) login.refreshToken?.let(session::revokeLater)
            }
        }
    }

    override suspend fun connectCwa(server: String, username: String, password: String) = withContext(Dispatchers.IO) {
        initialize()
        val url = server.trim().toHttpUrlOrNull()
        require(url != null && url.isSafeHttps() && url.query == null && url.fragment == null) {
            "Enter an HTTPS CWA address without embedded credentials or query parameters."
        }
        require(username.isNotBlank() && username.length <= 256 && password.isNotBlank()) { "Enter a username and password." }
        val canonical = url.toString().trimEnd('/')
        val identity = MessageDigest.getInstance("SHA-256").digest((canonical + "\n" + username).toByteArray()).joinToString("") { "%02x".format(it) }
        connect(Source.CWA) { expected ->
            ensureSameAccount(Source.CWA, identity)
            val books = cwa.library(canonical, username, password)
            install(expected, SourceConfiguration(Source.CWA, identity, server = canonical, username = username), books, password)
        }
    }

    /**
     * Runs a connection to `source` as an account change, with the refresh and cover indicators on.
     * `block` saves the account with [install], and the connection returns then, as on tvOS: the
     * account's covers start preparing, and for Hardcover its social data syncs as a refresh task
     * beside them, even after a denied daily attempt. That work keeps the indicators on, and a later
     * account change cancels it. Every failure, including a newer account change that superseded
     * this one, reaches the caller as a [SourceFailure] with a safe message, which the sign-in shows
     * where the reader asked to connect; only real cancellation is rethrown.
     */
    private suspend fun connect(source: Source, block: suspend (expected: Long) -> Unit) {
        val expected = beginAccountChange()
        // The covers count from the start, so the state that first shows the saved library already
        // says they're preparing; the welcome waits for them.
        underWay(refresh = 1, preparation = 1)
        mutable.update { it.copy(message = null) }
        try {
            block(expected)
            startPreparation()
            // Queued even when the caller stops waiting, because the account is saved. A task that
            // began meanwhile read the previous sources and saves nothing, so this one follows it.
            if (source == Source.HARDCOVER) withContext(NonCancellable) {
                refreshGate.withLock { queueRefresh(manual = true, socialOnly = true) }
            }
        }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) {
            throw SourceFailure((failure as? SourceFailure)?.kind ?: SourceFailure.Kind.NETWORK, safeMessage(failure, source))
        } finally { underWay(refresh = -1, preparation = -1) }
    }

    /**
     * Fetches every series of `books`. Series are an enhancement: a failure keeps the sync complete,
     * without a message, and keeps the series of `previous`, which callers pass only for the same
     * account, for the series it couldn't fetch.
     */
    private suspend fun series(token: String, books: List<Book>, previous: SourceSnapshot?): List<SeriesInfo>? =
        try { hardcover.series(token, books.flatMap { it.seriesIds }.toSet(), previous?.series) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { previous?.series }

    /**
     * A source that needs verification, such as after Hardcover rejected its login, keeps its
     * snapshot for the account it belongs to; only that account can verify it.
     */
    private fun ensureSameAccount(source: Source, identity: String) {
        val previous = mutable.value.configurations.firstOrNull { it.source == source }
        if (previous != null && previous.requiresVerification && previous.accountId != identity) throw AccountMismatch()
    }

    /**
     * Starts an account change: the old account's syncs and cover preparations stop instead of
     * finishing, and the change returns once every sync has ended.
     */
    private suspend fun beginAccountChange(): Long {
        val result = mutations.withLock { ++generation }
        refreshGate.withLock {
            // All are cancelled before any is awaited, so a queued task can't start when the one it waits for ends.
            refreshes.coroutineContext.job.run {
                cancelChildren()
                children.toList().forEach { it.join() }
            }
            refreshTask = null
        }
        // After the syncs end, so a preparation that one started is stopped too.
        preparations.coroutineContext.job.cancelChildren()
        return result
    }

    /**
     * Saves an account change's sources and starts a new [generation], so work that read them
     * before, such as a refresh that began during a connection, never saves over the change.
     * Account changes serialize with artwork snapshot capture, not just file-cache mutation. The
     * artwork lock comes first, so waiting for a preparation to end never holds [mutations], which
     * preference presses need.
     */
    private suspend fun <T> mutateAccounts(block: suspend () -> T): T = artworkAccounts.withLock {
        mutations.withLock { withContext(NonCancellable) { block().also { generation++ } } }
    }

    private suspend fun install(expected: Long, connected: SourceConfiguration, books: List<Book>, secret: String, series: List<SeriesInfo>? = null) {
        mutateAccounts {
            if (generation != expected) throw Stale()
            val oldRow = dao.sources().firstOrNull { it.source == connected.source.name }
            val oldConfig = oldRow?.let { json.decodeFromString<SourceConfiguration>(it.configuration) }
            // Reconnecting the same account, such as after Hardcover rejected its login, keeps its covers.
            // It also keeps its saved profile until the next social sync replaces it.
            val sameAccount = oldConfig?.accountId == connected.accountId
            val config = connected.copy(profile = oldConfig?.profile?.takeIf { sameAccount })
            // A vault that can't be read must not keep the new login from replacing it.
            val oldSecret = try { credentials.read(config.source) } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }
            // Any other connection deletes the source's covers, protected ones included, before the vault
            // changes, and keeps downloads still running from saving theirs.
            if (!sameAccount) artwork.invalidate(config.source)
            // A process death between vault and Room commits must never pair a new password
            // with the previous server. The old snapshot stays readable but cannot make requests.
            if (oldRow != null && oldConfig != null) dao.putSource(oldRow.copy(configuration = json.encodeToString(oldConfig.copy(requiresVerification = true))))
            try {
                credentials.write(config.source, secret)
                database.withTransaction {
                    dao.putSource(SourceRow(config.source.name, json.encodeToString(config), json.encodeToString(SourceSnapshot(config.source, config.accountId, books, now(), series))))
                    if (config.source == Source.HARDCOVER) dao.clearSocial()
                }
            } catch (failure: Exception) {
                // Restore the vault before removing the durable verification guard. A secret that couldn't
                // be read is removed rather than restored.
                if (oldSecret == null) credentials.remove(config.source) else credentials.write(config.source, oldSecret)
                if (oldRow == null) dao.deleteSource(config.source.name) else dao.putSource(oldRow)
                publish()
                throw failure
            }
            // Reconnecting replaces the saved link, and nothing keeps its refresh token afterwards.
            if (config.source == Source.HARDCOVER) refreshTokenOf(oldSecret)
                ?.takeIf { it != refreshTokenOf(secret) }?.let(session::revokeLater)
            socialFailures.clear()
            // The new login starts a new count of failed vault reads.
            unreadableVaults -= config.source
            publish()
        }
    }

    /** A saved Hardcover secret's refresh token; `null` for a login without one or one that can't be read. */
    private fun refreshTokenOf(saved: String?): String? =
        saved?.let { runCatching { HardcoverLogin.decode(it).refreshToken }.getOrNull() }

    override suspend fun setSourceEnabled(source: Source, enabled: Boolean) = withContext(Dispatchers.IO) {
        initialize()
        beginAccountChange()
        mutateAccounts {
            val row = dao.sources().firstOrNull { it.source == source.name } ?: return@mutateAccounts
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
            database.withTransaction {
                dao.deleteSource(source.name)
                if (source == Source.HARDCOVER) dao.clearSocial()
            }
            // An unreadable vault has nothing to revoke; the reader can still remove the TV on Hardcover.
            val revocable = if (source != Source.HARDCOVER) null else try { refreshTokenOf(credentials.read(source)) }
                catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }
            // The snapshot is already gone, so a login the vault fails to remove still ends at
            // Hardcover and loses its protected artwork; Settings → Sources then says so.
            val removed = try { credentials.remove(source); true } catch (_: Exception) { false }
            revocable?.let(session::revokeLater)
            artwork.invalidate(source)
            if (source == Source.HARDCOVER) {
                preferences.update(preferences.preferences.value.copy(readerId = null))
                socialFailures.clear()
            }
            publish()
            if (!removed) mutable.update { it.copy(message = "The saved ${if (source == Source.HARDCOVER) "Hardcover" else "CWA"} login could not be removed.") }
        }
        prepareArtwork()
    }

    /** The Year in Review year whose covers are prepared; `null` means the most recent year. */
    @Volatile private var reviewYear: Int? = null

    override suspend fun selectReviewYear(year: Int?) = withContext(Dispatchers.IO) {
        if (reviewYear == year) return@withContext
        reviewYear = year
        prepareArtwork()
    }

    /** The My Shelf filter whose books are prepared with the unfiltered shelf; held in memory only. */
    @Volatile private var shelfFilter: ShelfFilter? = null

    override suspend fun filterShelf(filter: ShelfFilter?) = withContext(Dispatchers.IO) {
        if (shelfFilter == filter) return@withContext
        shelfFilter = filter
        prepareArtwork()
    }

    override suspend fun communityReviews(book: Book): List<CommunityReview> = withContext(Dispatchers.IO) {
        val (expected, state) = mutations.withLock { generation to mutable.value }
        if (Source.HARDCOVER !in book.sources) return@withContext emptyList()
        val signIn = SourceFailure(SourceFailure.Kind.AUTHENTICATION, "Connect Hardcover in Settings → Sources to read community reviews.")
        val config = state.configurations.firstOrNull { it.source == Source.HARDCOVER && it.enabled && !it.requiresVerification } ?: throw signIn
        fun failed(failure: Exception) = SourceFailure((failure as? SourceFailure)?.kind ?: SourceFailure.Kind.NETWORK, REVIEWS_FAILED)
        // A login that is missing or that Hardcover ended asks to connect, as a missing configuration does.
        val token = try { secret(Source.HARDCOVER) } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { throw if ((failure as? SourceFailure)?.kind == SourceFailure.Kind.AUTHENTICATION) signIn else failed(failure) }
        val reviews = try {
            // The verified account's block list filters the reviews.
            hardcover.reviews(token, book.id, config.accountId.toLong())
        }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { throw failed(failure) }
        // Reviews belong to the account that requested them, just like saved social data.
        mutations.withLock { if (generation != expected) throw signIn }
        reviews
    }

    override suspend fun updatePreferences(preferences: Preferences) = updatePreferences { preferences }

    /**
     * Applies `transform` to the current preferences atomically, validates the result, and publishes it without
     * re-reading saved libraries, so a remote press changes the screen at once. Artwork preparation
     * and any social refresh the change needs follow afterward, outside the lock.
     */
    override suspend fun updatePreferences(transform: (Preferences) -> Preferences) = withContext(Dispatchers.IO) {
        initialize()
        val socialChanged = mutations.withLock {
            val previous = mutable.value.preferences
            val next = transform(previous).validated()
            if (next == previous) return@withContext
            val socialChanged = previous.readerId != next.readerId || previous.activeViews != next.activeViews
            // A new reader or view set makes a running social sync stale; a library sync carries on.
            if (socialChanged) ++socialGeneration
            preferences.update(next)
            if (previous.readerId != next.readerId) socialFailures.keys.removeAll { it.startsWith("reader.") }
            mutable.update { it.copy(preferences = next).withSocialFailures() }
            socialChanged
        }
        if (socialChanged) socialPass?.cancel()
        prepareArtwork()
        if (socialChanged) refresh(socialOnly = true)
    }

    /**
     * Shows the example profile, as tvOS's `showExample()`, when the state offers it. A connection
     * that starts during the read wins, and the example then doesn't show. Showing it completes the
     * welcome, as on tvOS. Returns whether it shows, after its covers are prepared.
     */
    override suspend fun showExample(): Boolean = withContext(Dispatchers.IO) {
        initialize()
        val load = exampleProfile ?: return@withContext false
        val expected = mutations.withLock { generation.takeIf { mutable.value.offersExample } } ?: return@withContext false
        val profile = load() ?: return@withContext false
        val shown = mutations.withLock {
            (generation == expected && dao.sources().isEmpty()).also { shows ->
                if (!shows) return@also
                shownExample = profile
                preferences.update(preferences.preferences.value.copy(welcomeCompleted = true))
                publish()
            }
        }
        if (shown) prepareArtwork()
        shown
    }

    /** What Friends' Picks reads from a followed reader's library: high ratings, without reviews. This bounds the saved row. */
    private fun pickRatings(books: List<RatedBook>) = books.filter { (it.rating ?: 0.0) >= LibraryRules.PICK_MINIMUM_RATING }.map { it.copy(review = null) }

    /** Publishes the saved libraries, social data, and preferences; hold [mutations]. */
    private suspend fun publish() {
        // Each saved source with its configuration and snapshot, decoded once.
        val saved = dao.sources().map { row ->
            Triple(row, json.decodeFromString<SourceConfiguration>(row.configuration), row.snapshot?.let { json.decodeFromString<SourceSnapshot>(it) })
        }
        val configs = saved.map { it.second }
        val snapshots = saved.mapNotNull { it.third }
        val active = snapshots.filter { snapshot -> configs.any { it.source == snapshot.source && it.enabled && it.accountId == snapshot.accountId } }
        // A saved source ends the example profile, whose books must never mix with a real library.
        // The year and shelf filter chosen meanwhile can name its books, so they go with it, as on tvOS.
        if (configs.isNotEmpty() && shownExample != null) {
            shownExample = null
            reviewYear = null
            shelfFilter = null
        }
        val example = shownExample
        val merged = example?.books ?: LibraryRules.merge(active)
        val owner = configs.firstOrNull { it.source == Source.HARDCOVER && it.enabled }?.accountId
        // Without a source there is no owner, so the example profile shows no social data.
        val social = dao.social()?.let { json.decodeFromString<SocialSnapshot>(it.payload) }?.takeIf { it.ownerId == owner }
        val series = example?.series ?: active.filter { it.source == Source.HARDCOVER }.flatMap { it.series.orEmpty() }
        val bySeries = series.associateBy { it.id }
        // Equal values keep the published instances, so Compose keys compare by identity instead of
        // walking whole libraries on the main thread.
        val failed = saved.filter { (row) -> row.failedAt != 0L }.map { (_, config) -> config.source }.toSet()
        val nextSyncs = saved.filter { (_, config) -> config.enabled && !config.requiresVerification }
            .mapNotNull { (row, config, snapshot) -> nextSync(row, snapshot)?.let { config.source to it } }.toMap()
        mutable.update { it.copy(preferences = preferences.preferences.value, configurations = configs, snapshots = snapshots,
            books = if (merged == it.books) it.books else merged, social = if (social == it.social) it.social else social,
            example = example != null, offersExample = exampleProfile != null && configs.isEmpty() && example == null,
            isLoading = false, series = if (bySeries == it.series) it.series else bySeries,
            failedSources = failed, nextSyncs = nextSyncs).withSocialFailures() }
    }

    /**
     * Publishes `social`, the verified account's snapshot after a social sync step, with the
     * preferences and social failures; hold [mutations]. Saved libraries didn't change, so unlike
     * [publish] this reads no rows. Social syncs run only for a connected account.
     */
    private fun publishSocial(social: SocialSnapshot?) = mutable.update {
        it.copy(preferences = preferences.preferences.value, social = if (social == it.social) it.social else social).withSocialFailures()
    }

    /** `this` with [socialFailures] as the views and Settings → Sources read them; hold [mutations]. */
    private fun LibraryState.withSocialFailures() = this@DefaultLibraryRepository.socialFailures.values.let { failures ->
        copy(socialFailures = failures.map { it.message }.distinct(), socialLoadFailed = failures.any { it.loadFailure })
    }

    /**
     * Prepares the covers the views show once earlier preparations end, and returns when this one
     * ends, also when an account change stops it.
     */
    private suspend fun prepareArtwork() = startPreparation().join()

    /**
     * Starts preparing the covers the views show once earlier preparations end, without waiting for
     * it. [LibraryState.isPreparingArtwork] is on from now until it ends, also when an account change
     * stops it before it starts.
     */
    private fun startPreparation(): Job {
        underWay(preparation = 1)
        return preparations.launch { artworkAccounts.withLock { prepareArtworkNow() } }
            .apply { invokeOnCompletion { underWay(preparation = -1) } }
    }

    /** Prepares the covers the views show; call through [startPreparation]. */
    private suspend fun prepareArtworkNow() {
        // Library covers come first; a newer preparation replaces pending series cover downloads.
        browsingJob?.cancel()
        try {
            val snapshot = mutable.value
            val preferences = snapshot.preferences
            // The covers the views show, by the views' own rules.
            val collections = snapshot.displayCollections(currentDate(now()), shelfFilter)
            // Browsing covers follow the unfiltered shelf, which a cleared filter returns to.
            val shelf = if (shelfFilter == null) collections.shelf else LibraryRules.select(snapshot.books, preferences)
            val social = snapshot.social
            val years = collections.years
            val covers = buildList {
                addAll(shelf)
                // A filter applies before the shelf's limit, so it can reach books past the unfiltered 40.
                if (shelfFilter != null) addAll(collections.shelf)
                addAll(collections.mine.map { it.book })
                addAll(collections.theirs.map { it.book })
                addAll(collections.shared.map { it.book })
                addAll(collections.picks.map { it.book })
                addAll(collections.onThisDay)
                // Year in Review shows the year the reader chose, and ambient mode the most recent one.
                addAll((years.firstOrNull { it.year == reviewYear } ?: years.firstOrNull())?.shelf.orEmpty())
                if (Destination.YEAR_IN_REVIEW in preferences.ambientDestinations) addAll(years.firstOrNull()?.shelf.orEmpty())
                // Feed reads the social snapshot directly: its 20 newest events, each with a book.
                if (Destination.FOLLOWING in snapshot.preparedViews) addAll(social?.activities.orEmpty().mapNotNull { it.book })
            }
            // Photos for the readers the views name: the selected reader first, then each pick's first fans, feed authors, and other follows.
            val reader = preferences.readerId
            val readers = social?.following.orEmpty().sortedByDescending { it.id == reader }
            val avatars = (listOfNotNull(snapshot.owner) + readers.take(1) + collections.picks.flatMap { it.fans.take(3) } + social?.activities.orEmpty().map { it.reader } + readers)
                .distinctBy { it.id }.take(40).mapNotNull { it.avatarArtwork() }
            artwork.prepare(covers.distinctBy { Triple(it.id, it.coverSource, it.coverUrl) } + avatars, snapshot.configurations)
            val browsing = browsingCovers(snapshot, shelf)
            // Not tracked by isPreparingArtwork, so ambient and the shelf never wait for series covers.
            browsingJob = scope.launch {
                try { artwork.prefetchBrowsing(browsing, snapshot.configurations) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { } // Optional covers; details show placeholders until a later preparation.
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        // Covers that couldn't be prepared show substitute art until a later preparation; like a
        // sync, preparation never interrupts the reader.
        catch (_: Exception) { }
    }

    /**
     * Runs `block` as a child job that `track` receives before it starts, so another path can
     * cancel this work alone; the caller carries on once it ends either way.
     */
    private suspend fun tracked(track: (Job) -> Unit, block: suspend CoroutineScope.() -> Unit) {
        coroutineScope { launch(start = CoroutineStart.LAZY, block = block).also(track).start() }
    }

    /**
     * Series covers in download order: series of the shelf's books first, then the rest by ID. An
     * owned Hardcover book uses its own cover; one with a CWA cover needs credentials and is skipped.
     */
    private fun browsingCovers(state: LibraryState, shelf: List<Book>): List<String> {
        val owned = state.books.filter { Source.HARDCOVER in it.sources }.associateBy { it.id }
        return (shelf.flatMap { it.seriesIds } + state.series.keys.sorted()).distinct().mapNotNull { state.series[it] }.flatMap { it.books }
            .mapNotNull { entry -> val own = owned[entry.id]; if (own == null) entry.coverUrl else own.coverUrl.takeIf { own.coverSource == Source.HARDCOVER } }
            .distinct()
    }

    /**
     * The reader-facing sentence for a failed sync or connection of `source`, without server
     * details. Settings → Sources shows these beside its buttons, so they name those buttons rather
     * than Settings, as on tvOS.
     */
    private fun safeMessage(failure: Exception, source: Source): String {
        val name = if (source == Source.HARDCOVER) "Hardcover" else "CWA"
        val hardcover = source == Source.HARDCOVER
        if (failure is AccountMismatch) return "This source belongs to a different account. Disconnect it before connecting another account."
        if (failure is UnreadableVault) return "Bookworms couldn't read the saved $name login on this TV. Previously saved books remain available."
        if (failure is Stale) return "Sources changed while $name was connecting. Connect again."
        return when ((failure as? SourceFailure)?.kind) {
            SourceFailure.Kind.AUTHENTICATION -> if (hardcover) SourceFailure.REJECTED_HARDCOVER_LOGIN
                else "Reconnect CWA to refresh. Previously saved books remain available."
            SourceFailure.Kind.PERMISSION -> if (hardcover) HardcoverClient.PERMISSION_MESSAGE
                else "CWA denied access to this data. Previously saved books remain available."
            // Only the Hardcover client tells a timeout apart; CWA reports every connection failure as NETWORK.
            SourceFailure.Kind.TIMEOUT -> HardcoverClient.TIMEOUT_MESSAGE
            SourceFailure.Kind.RATE_LIMIT -> "$name is limiting requests. Try again in five minutes."
            SourceFailure.Kind.INVALID_INPUT -> "Check the $name connection details."
            SourceFailure.Kind.INVALID_DATA -> "$name returned incomplete or invalid data. The previous snapshot was kept."
            else -> if (source == Source.CWA) "CWA could not refresh. Check the server, connection, and Android local network permission. Saved books remain available."
                else "$name could not refresh. Check the connection; previously saved books remain available."
        }
    }
    /** A refresh task and [socialPass] as it began, which tells whether the task's social sync has started. */
    private class RefreshTask(val work: Deferred<Unit>, val socialBefore: Job?)
    /** A social dataset's failed sync; `loadFailure` sets [LibraryState.socialLoadFailed]. */
    private data class SocialFailure(val at: Long, val message: String, val blocksRefresh: Boolean, val loadFailure: Boolean)
    private class AccountMismatch : Exception()
    /** The vault failed to read a source's saved login for a reason other than its absence. */
    private class UnreadableVault(cause: Exception) : Exception(cause)
    /** A newer account change, or for a social sync a newer social preference change, superseded this work; it saves nothing. */
    private class Stale : Exception()
    companion object {
        const val FRESHNESS = 24 * 60 * 60 * 1000L
        const val FAILURE_BACKOFF = 5 * 60 * 1000L
        const val MANUAL_COOLDOWN = 10 * 1000L
        private val PICKS_ONLY = setOf(Destination.FRIENDS_PICKS)
    }
}
