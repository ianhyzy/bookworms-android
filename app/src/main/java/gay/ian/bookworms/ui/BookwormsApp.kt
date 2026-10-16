@file:OptIn(androidx.tv.material3.ExperimentalTvMaterial3Api::class)

package gay.ian.bookworms.ui

import android.accessibilityservice.AccessibilityServiceInfo
import android.graphics.Bitmap
import android.graphics.Picture
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.toSize
import coil3.toBitmap
import kotlin.math.roundToInt
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.WindowManager
import android.view.accessibility.AccessibilityManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.ReportDrawnWhen
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.automirrored.filled.CompareArrows
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.PinnableContainer
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.Brush
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import gay.ian.bookworms.R
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.tv.material3.*
import gay.ian.bookworms.domain.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.time.LocalDate

internal val LocalMotionEnabled = staticCompositionLocalOf { true }

internal data class DisplayCollections(
    val shelf: List<Book> = emptyList(),
    val mine: List<RatedBook> = emptyList(),
    val theirs: List<RatedBook> = emptyList(),
    val shared: List<SharedRead> = emptyList(),
    /** Year in Review statistics for every year with a finished book, most recent first; empty while neither the drawer nor ambient mode uses the view. */
    val years: List<YearInReview> = emptyList(),
    /** Friends' Picks in ranked order; empty while neither the drawer nor ambient mode uses the view. */
    val picks: List<FriendPick> = emptyList(),
    /** Up to [ON_THIS_DAY_LIMIT] books finished on this date in earlier years; empty unless ambient mode shows My Shelf. */
    val onThisDay: List<Book> = emptyList(),
    /** The year of the date [onThisDay] was chosen for, for "years ago" labels. */
    val onThisDayYear: Int = 0,
    /** The filter [shelf] was selected with. */
    val shelfFilter: ShelfFilter? = null,
    /** The preferences these collections were prepared with; views compare them to show pending choices. */
    val preferences: Preferences? = null,
    val preparedFor: Any? = null,
) {
    internal fun canDisplayAmbient(preferences: Preferences, social: SocialSnapshot?): Boolean =
        preferences.ambientDestinations.any { target ->
            when (target) {
                Destination.SHELF -> shelf.isNotEmpty()
                Destination.YEAR_IN_REVIEW -> years.isNotEmpty()
                Destination.FOLLOWING -> !social?.activities.isNullOrEmpty()
                Destination.COMPARISON -> mine.isNotEmpty() || theirs.isNotEmpty()
                Destination.SHARED -> shared.isNotEmpty()
                Destination.FRIENDS_PICKS -> picks.isNotEmpty()
                Destination.AMBIENT, Destination.SETTINGS -> false
            }
        }
}

/**
 * A view change waiting for its prepared books; `entry` is the book the view focuses first. With
 * `closesDetails`, the open details close only after the changed view takes focus.
 */
private data class ShelfChange(val filter: ShelfFilter?, val entry: Book?, val closesDetails: Boolean = false)

/** Saves open details as JSON only when the activity saves its state. */
private val DetailsSaver = Saver<Book?, String>(
    save = { book -> book?.let { Json.encodeToString(it) } },
    restore = { runCatching { Json.decodeFromString<Book>(it) }.getOrNull() },
)

@Composable
fun BookwormsApp(repository: LibraryRepository, artwork: ArtworkRepository, hardcoverLink: HardcoverLinkGateway? = null) {
    val model: BookwormsViewModel = viewModel(factory = BookwormsViewModel.factory(repository, hardcoverLink))
    val state by model.library.collectAsStateWithLifecycle()
    val notice by model.notice.collectAsStateWithLifecycle()
    val busy by model.busy.collectAsStateWithLifecycle()
    val initializationFailed by model.initializationFailed.collectAsStateWithLifecycle()
    val shelfFilter by model.shelfFilter.collectAsStateWithLifecycle()
    val filterOrigin by model.filterOrigin.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var destinationName by rememberSaveable { mutableStateOf(Destination.SHELF.name) }
    val destination = Destination.valueOf(destinationName)
    var details by rememberSaveable(stateSaver = DetailsSaver) { mutableStateOf<Book?>(null) }
    // The cover whose Select opened the details, and its pinned lazy item. They are not saved: after
    // recreation, closing enters the view.
    var detailsOrigin by remember { mutableStateOf<FocusRequester?>(null) }
    val originPin = remember { arrayOfNulls<PinnableContainer.PinnedHandle>(1) }
    val recordOrigin = remember {
        { cover: FocusRequester, item: PinnableContainer? ->
            originPin[0]?.release()
            originPin[0] = item?.pin()
            detailsOrigin = cover
        }
    }
    fun clearOrigin() {
        originPin[0]?.release()
        originPin[0] = null
        detailsOrigin = null
    }
    val contentFocus = remember { FocusRequester() }
    // True only while focus returns from details to the view, the one time it may leave the page.
    val leavingDetails = remember { BooleanArray(1) }
    /** Moves focus from the page into the view while the page still covers it. */
    fun focusViewUnderDetails(target: FocusRequester?) {
        leavingDetails[0] = true
        try { if (target?.requestFocus() != true) contentFocus.requestFocus() } finally { leavingDetails[0] = false }
    }
    /** Returns focus to the cover that opened the details, or enters the view, before the page leaves, so focus never drops to the drawer. */
    fun closeDetails() {
        if (details == null) return
        focusViewUnderDetails(detailsOrigin)
        clearOrigin()
        details = null
    }
    var credentials by remember { mutableStateOf<Source?>(null) }
    var welcomeDismissed by rememberSaveable { mutableStateOf(false) }
    var welcomePresented by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(state.isLoading, state.shouldOfferWelcome) {
        if (!state.isLoading && state.shouldOfferWelcome && !welcomeDismissed) {
            welcomePresented = true
        }
    }
    val showWelcome = welcomePresented && !welcomeDismissed
    var ambient by remember { mutableStateOf(false) }
    var suppressedKey by remember { mutableStateOf<Key?>(null) }
    val accessibility = LocalAccessibilityPreferences.current ?: rememberAccessibilityPreferences()
    val input = state
    // Read again when the app returns and when a presentation starts, so a new day is picked up but never changes mid-presentation.
    var today by remember { mutableStateOf(LocalDate.now()) }
    val preparation = remember(input.books, input.social, input.preferences, today, shelfFilter) { Any() }
    val data by produceState(DisplayCollections(), preparation) {
        value = withContext(Dispatchers.Default) { input.displayCollections(preparation, today, shelfFilter) }
    }
    var shelfChange by remember { mutableStateOf<ShelfChange?>(null) }
    val shelfReady = shelfChange.let { it == null || data.shelfFilter == it.filter }
    val canDisplay = !state.isRefreshing && !state.isPreparingArtwork && !state.isLoading && data.canDisplayAmbient(state.preferences, state.social)
    ReportDrawnWhen {
        !state.isLoading && data.preparedFor === preparation
    }
    fun stopDisplay() {
        // ON_STOP can pause recomposition, so release the window request synchronously.
        context.activity()?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        ambient = false
        model.display(false)
    }
    DisposableEffect(lifecycle, model) {
        var observedStart = false
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> { observedStart = true; today = LocalDate.now(); model.foreground() }
                Lifecycle.Event.ON_STOP -> stopDisplay()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        if (!observedStart && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) model.foreground()
        onDispose { lifecycle.removeObserver(observer); model.display(false) }
    }
    LaunchedEffect(accessibility.talkBack) { if (accessibility.talkBack) stopDisplay() }
    DisposableEffect(ambient, accessibility.animations, accessibility.talkBack) {
        val window = context.activity()?.window
        if (ambient && accessibility.animations && !accessibility.talkBack) {
            window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose { window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
    LaunchedEffect(state.preferences.enabledViews) {
        // A hidden view moves to the first one still in the drawer.
        if (destination != Destination.SETTINGS && destination != Destination.AMBIENT && destination !in state.preferences.enabledViews) destinationName = state.preferences.drawerViews.first().name
    }
    BackHandler(enabled = ambient) { stopDisplay() }
    // Back returns to the first drawer view, then leaves the app.
    val homeView = state.preferences.drawerViews.first()
    BackHandler(enabled = !ambient && details == null && credentials == null && !showWelcome && destination != homeView) {
        destinationName = homeView.name
    }
    // Back on a shelf that details filtered clears the filter and reopens those details over their view, once.
    BackHandler(enabled = !ambient && details == null && credentials == null && !showWelcome && destination == Destination.SHELF && shelfFilter != null && filterOrigin != null) {
        val (book, view) = filterOrigin ?: return@BackHandler
        model.filterShelf(null)
        shelfChange = ShelfChange(null, book)
        destinationName = view.name
        // The view composes again under the details; closing them enters it at `book`.
        clearOrigin()
        details = book
    }
    val dark = when (state.preferences.appearance) {
        Appearance.LIGHT -> false
        Appearance.DARK -> true
        Appearance.SYSTEM -> {
            val mode = LocalConfiguration.current.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK
            mode != android.content.res.Configuration.UI_MODE_NIGHT_NO
        }
    }
    val colors = if (dark) darkColorScheme(
        primary = Color(0xFFF1CAA0), onPrimary = Color(0xFF33220D),
        background = Color(0xFF151411), onBackground = Color(0xFFF5F0E8),
        surface = Color(0xFF24231F), onSurface = Color(0xFFF5F0E8),
        surfaceVariant = Color(0xFF36332E), onSurfaceVariant = Color(0xFFC9C1B7),
        secondaryContainer = Color(0xFF332D24), onSecondaryContainer = Color(0xFFF1CAA0),
        inverseSurface = Color(0xFFF5F0E8), inverseOnSurface = Color(0xFF27221B),
    ) else lightColorScheme(
        primary = Color(0xFF705021), onPrimary = Color.White,
        background = Color(0xFFF6F1E8), onBackground = Color(0xFF27221B),
        surface = Color(0xFFEAE2D6), onSurface = Color(0xFF27221B),
        surfaceVariant = Color(0xFFE0D6C8), onSurfaceVariant = Color(0xFF594F42),
        secondaryContainer = Color(0xFFE8D3B5), onSecondaryContainer = Color(0xFF483213),
        inverseSurface = Color(0xFF332D24), inverseOnSurface = Color(0xFFF5F0E8),
    )
    val systemTypography = MaterialTheme.typography
    val typography = remember(state.preferences.font) {
        if (state.preferences.font == FontStyle.SERIF) systemTypography.withFamily(FontFamily.Serif) else systemTypography
    }
    MaterialTheme(colorScheme = colors, typography = typography) {
      CompositionLocalProvider(LocalContentColor provides colors.onBackground, LocalMotionEnabled provides accessibility.animations,
          LocalAccessibilityPreferences provides accessibility, LocalShelfColor provides shelfColor(dark, state.preferences.woodBackground),
          LocalBookTextGround provides bookTextGround(dark, state.preferences.woodBackground)) {
        Box(Modifier.fillMaxSize().onPreviewKeyEvent { event ->
            if (suppressedKey == event.key) {
                if (event.type == KeyEventType.KeyUp) suppressedKey = null
                true
            } else if (ambient && event.type == KeyEventType.KeyDown && event.key in exitKeys) {
                suppressedKey = event.key
                stopDisplay()
                true
            } else false
        }) {
            if (ambient) {
                AmbientDisplay(state, data, artwork, ::stopDisplay)
            } else Box(Modifier.fillMaxSize().graphicsLayer {
                // Open details are an opaque page. The views beneath stay composed with their scroll and
                // focus state, skip drawing, and, being transparent, are hidden from TalkBack.
                alpha = if (details == null) 1f else 0f
            }) {
                AppBackground(dark, state.preferences.woodBackground)
                val drawer = rememberDrawerState(DrawerValue.Closed)
                var pendingContentFocus by remember { mutableStateOf(false) }
                var initialFocusPlaced by rememberSaveable { mutableStateOf(false) }
                val windowFocused = LocalWindowInfo.current.isWindowFocused
                LaunchedEffect(state.isLoading, windowFocused, data.preparedFor, showWelcome) {
                    if (!state.isLoading && data.preparedFor === preparation && windowFocused && !initialFocusPlaced && details == null && credentials == null && !showWelcome) {
                        withFrameNanos { }
                        contentFocus.requestFocus()
                        initialFocusPlaced = true
                    }
                }
                LaunchedEffect(destination, pendingContentFocus) {
                    if (pendingContentFocus) {
                        contentFocus.requestFocus()
                        pendingContentFocus = false
                    }
                }
                LaunchedEffect(shelfChange, shelfReady) {
                    val change = shelfChange
                    if (change != null && shelfReady) {
                        // The view composed with the change; its covers lay out before focus enters.
                        withFrameNanos { }
                        if (change.closesDetails) {
                            focusViewUnderDetails(null)
                            clearOrigin()
                            details = null
                        // Details reopened over the view keep focus; closing them enters it at `entry`.
                        } else if (details == null) contentFocus.requestFocus()
                        shelfChange = null
                    }
                }
                BackHandler(enabled = drawer.currentValue == DrawerValue.Open && details == null && credentials == null && !showWelcome) {
                    contentFocus.requestFocus()
                }
                CompositionLocalProvider(LocalDetailsOrigin provides recordOrigin, LocalDetailsReturn provides detailsOrigin) {
                ModalNavigationDrawer(
                    drawerState = drawer,
                    drawerContent = { drawerValue ->
                        Column(
                            Modifier.fillMaxHeight().testTag("navigation-drawer")
                                .background(MaterialTheme.colorScheme.background)
                                .padding(horizontal = 8.dp, vertical = 24.dp)
                                .verticalScroll(rememberScrollState()),
                            // Eight 48 dp items and the 40 dp header fit a 540 dp screen without scrolling.
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            // The signed-in reader's photo and name head the open drawer; the fixed height keeps the rail from shifting.
                            Box(Modifier.height(40.dp), contentAlignment = Alignment.CenterStart) {
                                val owner = state.social?.owner
                                if (drawerValue == DrawerValue.Open && owner != null) ReaderLabel(owner.name, owner, state, artwork, MaterialTheme.typography.titleMedium, Modifier.padding(start = 12.dp))
                            }
                            Destination.entries.filter { it == Destination.SETTINGS || it == Destination.AMBIENT || it in state.preferences.enabledViews }.forEach { target ->
                                val select = { destinationName = target.name; pendingContentFocus = true }
                                // While a view change prepares, its old view leaves composition; the drawer must not take
                                // the dropped focus, or it opens until focus moves to the prepared view.
                                val preparing = Modifier.focusProperties { canFocus = shelfChange == null }
                                val fontScale = LocalDensity.current.fontScale
                                if (fontScale > 1.1f) {
                                    // Drawer items have a fixed 48 dp height; a native list item can grow with text.
                                    DenseListItem(
                                        selected = target == destination, onClick = select,
                                        modifier = preparing.width(if (drawerValue == DrawerValue.Open) (256 * fontScale).dp else 56.dp),
                                        leadingContent = { Icon(target.icon(), contentDescription = target.title(), modifier = Modifier.size(24.dp)) },
                                        headlineContent = { if (drawerValue == DrawerValue.Open) Text(target.title(), maxLines = 1) },
                                        shape = ListItemDefaults.shape(shape = CircleShape),
                                        scale = ListItemDefaults.scale(focusedScale = 1f),
                                    )
                                } else {
                                    NavigationDrawerItem(
                                        selected = target == destination,
                                        onClick = select,
                                        modifier = preparing,
                                        leadingContent = { Icon(target.icon(), contentDescription = target.title()) },
                                    ) { Text(target.title(), maxLines = 1, overflow = TextOverflow.Ellipsis) }
                                }
                            }
                        }
                    },
                ) {
                    // The collapsed rail is 72 dp wide: 56 dp items with 8 dp on each side.
                    Column(Modifier.fillMaxSize().padding(start = 92.dp, end = 40.dp, top = 32.dp, bottom = 32.dp).focusRequester(contentFocus).focusGroup()) {
                        // Views own their top row; manual refresh lives in Settings → Sources.
                        if (state.sample) {
                            Text("Fictional sample library", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onBackground.copy(alpha = .6f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.height(12.dp))
                        }
                        if (state.isLoading) {
                            Column {
                                StatusPanel(
                                    if (initializationFailed) "Your saved library could not be opened" else "Opening your library",
                                    if (initializationFailed) "Your saved books and accounts have been kept. Try opening the library again." else "Preparing local books and settings…",
                                )
                                if (initializationFailed) Button(onClick = model::retryInitialization, enabled = !busy) {
                                    Text(if (busy) "Opening…" else "Retry opening library")
                                }
                            }
                        } else when (destination) {
                            // Back from a filtered shelf recomposes the view it was opened from; `entry` is the book whose details reopen over it.
                            Destination.YEAR_IN_REVIEW -> YearInReviewScreen(state, data.years, artwork, model, shelfChange?.entry) { details = it }
                            Destination.SHELF -> if (shelfReady) ShelfScreen(state, data.shelf, artwork, data.shelfFilter, shelfChange?.entry,
                                onClearFilter = { model.filterShelf(null); shelfChange = ShelfChange(null, it) }) { details = it }
                            Destination.FOLLOWING -> FollowingScreen(state, artwork, model, shelfChange?.entry) { details = it }
                            Destination.COMPARISON -> ComparisonScreen(state, data, artwork, model, shelfChange?.entry) { details = it }
                            Destination.SHARED -> SharedScreen(state, data.shared, artwork, model, shelfChange?.entry, sorting = data.preferences?.sharedSort != state.preferences.sharedSort) { details = it }
                            Destination.FRIENDS_PICKS -> FriendsPicksScreen(state, data.picks, artwork, shelfChange?.entry) { details = it }
                            Destination.AMBIENT -> AmbientScreen(state, model, canDisplay, systemTypography) {
                                if (accessibility.talkBack) model.message("Ambient mode is unavailable while TalkBack is active.")
                                else { today = LocalDate.now(); model.display(true); ambient = true }
                            }
                            Destination.SETTINGS -> SettingsScreen(state, model, busy, systemTypography, onConnect = { credentials = it })
                        }
                    }
                }
                }
            }
            details?.let { book ->
                BookDetails(book, state, artwork, model::communityReviews,
                    // Without My Shelf in the drawer, the author and genres are text.
                    onShowShelf = { filter: ShelfFilter ->
                        // A repeated press while the first choice prepares keeps that choice and the view it came from.
                        if (shelfChange?.closesDetails != true) {
                            model.filterShelf(filter, book to destination)
                            // The changed shelf focuses the opened book, which matches its own author and genres.
                            // Choosing the filter My Shelf already shows keeps the shelf and its focus.
                            if (destination != Destination.SHELF || filter != data.shelfFilter) {
                                // Closing enters the changed shelf at this book, not the cover that opened the details.
                                clearOrigin()
                                shelfChange = ShelfChange(filter, book, closesDetails = true)
                            } else closeDetails()
                            destinationName = Destination.SHELF.name
                        }
                    }.takeIf { Destination.SHELF in state.preferences.enabledViews },
                    onOpenBook = { details = it },
                    exitAllowed = { leavingDetails[0] },
                    dismiss = ::closeDetails,
                )
            }
            if (showWelcome) {
                LibraryWelcomeDialog(
                    state = state,
                    isLibraryReady = !state.isLoading && !state.isPreparingArtwork && !state.isRefreshing && data.preparedFor === preparation && shelfReady,
                    model = model,
                    busy = busy,
                    onComplete = {
                        model.preferences { it.copy(welcomeCompleted = true, signInOffered = true) }
                        welcomePresented = false
                        welcomeDismissed = true
                    },
                    onDismiss = {
                        welcomePresented = false
                        welcomeDismissed = true
                    },
                )
            }
            credentials?.let { source ->
                CredentialDialog(source, state.configurations.firstOrNull { it.source == source }, busy, model) {
                    credentials = null
                }
            }
            (notice ?: state.message)?.takeIf { !ambient }?.let { message ->
                MessageDialog(message, model::dismissMessage)
            }
        }
    }
    }
}

/**
 * Sorts, compares, and intersects the snapshot for display; call off the main thread. `today` chooses
 * the on-this-day books. `shelfFilter` applies before the shelf's sort and limit.
 */
internal fun LibraryState.displayCollections(preparedFor: Any?, today: LocalDate, shelfFilter: ShelfFilter? = null): DisplayCollections {
    val theirs = social?.readerBooks?.get(preferences.readerId).orEmpty()
    return DisplayCollections(
        LibraryRules.select(shelfFilter?.let { filter -> books.filter(filter::matches) } ?: books, preferences),
        LibraryRules.comparison(social?.ownBooks.orEmpty(), preferences),
        LibraryRules.comparison(theirs, preferences),
        LibraryRules.shared(social?.ownBooks.orEmpty(), theirs, preferences.comparisonCount, preferences.sharedSort),
        // Year in Review uses every enabled source's books, ignoring the shelf's collection and count.
        years = if (Destination.YEAR_IN_REVIEW in preferences.activeViews) YearInReview.all(books) else emptyList(),
        picks = if (Destination.FRIENDS_PICKS in preferences.activeViews) social?.let { LibraryRules.friendPicks(it) }.orEmpty() else emptyList(),
        // From every enabled source's books, like Year in Review, not the shelf's selection.
        onThisDay = if (Destination.SHELF in preferences.ambientDestinations) finishedOnThisDay(books, today).take(ON_THIS_DAY_LIMIT) else emptyList(),
        onThisDayYear = today.year,
        shelfFilter = shelfFilter,
        preferences = preferences,
        preparedFor = preparedFor,
    )
}

/**
 * The ground [BookText] fits House of Leaves' blue to on the browsing views: in the dark appearance
 * the lightest one, the surface variant; in the light one the darkest, the oak wall's lower end or,
 * without wood, the surface variant.
 */
private fun bookTextGround(dark: Boolean, wood: Boolean) = when {
    dark -> HouseOfLeaves.DARK_GROUND
    wood -> Color(0xFFC4AB8A)
    else -> Color(0xFFE0D6C8)
}

internal fun Destination.title(): String = when (this) {
    Destination.SHELF -> "My Shelf"
    Destination.YEAR_IN_REVIEW -> "Year in Review"
    // The view is shown as Feed; the constant keeps its saved name, FOLLOWING.
    Destination.FOLLOWING -> "Feed"
    Destination.COMPARISON -> "Compare Shelves"
    Destination.SHARED -> "Book Club"
    Destination.FRIENDS_PICKS -> "Friends' Picks"
    Destination.AMBIENT -> "Ambient"
    Destination.SETTINGS -> "Settings"
}
private fun Destination.icon() = when (this) {
    Destination.SHELF -> Icons.AutoMirrored.Filled.MenuBook
    Destination.YEAR_IN_REVIEW -> Icons.Default.CalendarMonth
    Destination.FOLLOWING -> Icons.Default.HistoryEdu
    Destination.COMPARISON -> Icons.Default.ViewWeek
    Destination.SHARED -> Icons.AutoMirrored.Filled.CompareArrows
    Destination.FRIENDS_PICKS -> Icons.Default.ThumbUp
    Destination.AMBIENT -> Icons.Default.Slideshow
    Destination.SETTINGS -> Icons.Default.Settings
}
private val exitKeys = setOf(Key.DirectionUp, Key.DirectionDown, Key.DirectionLeft, Key.DirectionRight, Key.DirectionCenter, Key.Enter, Key.NumPadEnter, Key.Back, Key.Escape, Key.Spacebar, Key.MediaPlayPause, Key.MediaPlay, Key.MediaPause)
internal fun Context.activity(): Activity? = when (this) { is Activity -> this; is ContextWrapper -> baseContext.activity(); else -> null }
internal data class AccessibilityPreferences(val talkBack: Boolean, val animations: Boolean)
internal val LocalAccessibilityPreferences = staticCompositionLocalOf<AccessibilityPreferences?> { null }

@Composable
internal fun rememberAccessibilityPreferences(): AccessibilityPreferences {
    val context = LocalContext.current
    val manager = remember { context.getSystemService(AccessibilityManager::class.java) }
    fun screenReaderEnabled() = manager?.let { it.isTouchExplorationEnabled || it.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_SPOKEN).isNotEmpty() } == true
    var talkBack by remember { mutableStateOf(screenReaderEnabled()) }
    fun animationsEnabled() = Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
    var animations by remember { mutableStateOf(animationsEnabled()) }
    DisposableEffect(manager, context) {
        val listener = AccessibilityManager.TouchExplorationStateChangeListener { talkBack = screenReaderEnabled() }
        val stateListener = AccessibilityManager.AccessibilityStateChangeListener { talkBack = screenReaderEnabled() }
        manager?.addTouchExplorationStateChangeListener(listener)
        manager?.addAccessibilityStateChangeListener(stateListener)
        val servicesObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) { talkBack = screenReaderEnabled() }
        }
        context.contentResolver.registerContentObserver(Settings.Secure.getUriFor(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES), false, servicesObserver)
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) { animations = animationsEnabled() }
        }
        context.contentResolver.registerContentObserver(Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), false, observer)
        onDispose {
            manager?.removeTouchExplorationStateChangeListener(listener)
            manager?.removeAccessibilityStateChangeListener(stateListener)
            context.contentResolver.unregisterContentObserver(observer)
            context.contentResolver.unregisterContentObserver(servicesObserver)
        }
    }
    return AccessibilityPreferences(talkBack, animations)
}

/** Applies one font family to every text style while keeping sizes and weights. */
internal fun Typography.withFamily(family: FontFamily) = Typography(
    displayLarge = displayLarge.copy(fontFamily = family), displayMedium = displayMedium.copy(fontFamily = family),
    displaySmall = displaySmall.copy(fontFamily = family), headlineLarge = headlineLarge.copy(fontFamily = family),
    headlineMedium = headlineMedium.copy(fontFamily = family), headlineSmall = headlineSmall.copy(fontFamily = family),
    titleLarge = titleLarge.copy(fontFamily = family), titleMedium = titleMedium.copy(fontFamily = family),
    titleSmall = titleSmall.copy(fontFamily = family), bodyLarge = bodyLarge.copy(fontFamily = family),
    bodyMedium = bodyMedium.copy(fontFamily = family), bodySmall = bodySmall.copy(fontFamily = family),
    labelLarge = labelLarge.copy(fontFamily = family), labelMedium = labelMedium.copy(fontFamily = family),
    labelSmall = labelSmall.copy(fontFamily = family),
)

/**
 * Draws the wall behind every browsing view: a warm gradient under a faint walnut or oak texture,
 * or the plain theme background when wood is off. The 2K texture is decoded at 1024 px because it
 * is blended at low opacity.
 *
 * TV GPUs repaint the whole wall on every frame. Once the texture loads, the gradient and texture
 * are rendered once into a screen-sized image, so later frames draw one image instead of a gradient
 * and a scaled, blended texture. The live layers draw until that image is ready, or if it fails.
 */
@Composable
private fun AppBackground(dark: Boolean, wood: Boolean) {
    if (!wood) {
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background))
        return
    }
    val wall = if (dark) listOf(Color(0xFF30241A), Color(0xFF1F160F)) else listOf(Color(0xFFE8D9BD), Color(0xFFC4AB8A))
    val alpha = if (dark) .24f else .42f
    val context = LocalContext.current
    val density = LocalDensity.current
    val texture = remember(dark) {
        ImageRequest.Builder(context).data(if (dark) R.drawable.wood_walnut else R.drawable.wood_oak).size(1024).build()
    }
    var size by remember { mutableStateOf(IntSize.Zero) }
    var loaded by remember(dark) { mutableStateOf<Bitmap?>(null) }
    var rendered by remember(dark, size) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(loaded, size) {
        val source = loaded ?: return@LaunchedEffect
        if (size == IntSize.Zero) return@LaunchedEffect
        // No suspension inside, so a failure here is never cancellation; the live layers stay.
        rendered = withContext(Dispatchers.Default) { runCatching { renderWall(source, wall, alpha, size, density) }.getOrNull() }
    }
    val image = rendered
    Box(Modifier.fillMaxSize().onSizeChanged { size = it }
        .then(if (image != null) Modifier.drawBehind { drawImage(image) } else Modifier.background(Brush.verticalGradient(wall)))) {
        if (image == null) AsyncImage(
            texture, contentDescription = null, contentScale = ContentScale.Crop, alpha = alpha, modifier = Modifier.fillMaxSize(),
            onSuccess = { loaded = it.result.image.toBitmap() },
        )
    }
}

/**
 * Renders the wall as [AppBackground]'s live layers draw it: the gradient, then the texture cropped
 * to fill and centered. The hardware renderer draws it, so filtering and blending match the screen.
 */
private fun renderWall(texture: Bitmap, wall: List<Color>, alpha: Float, screen: IntSize, density: Density): ImageBitmap {
    val picture = Picture()
    CanvasDrawScope().draw(density, LayoutDirection.Ltr, Canvas(picture.beginRecording(screen.width, screen.height)), screen.toSize()) {
        drawRect(Brush.verticalGradient(wall))
        val source = Size(texture.width.toFloat(), texture.height.toFloat())
        val scale = ContentScale.Crop.computeScaleFactor(source, size)
        val scaled = IntSize((source.width * scale.scaleX).roundToInt(), (source.height * scale.scaleY).roundToInt())
        drawImage(texture.asImageBitmap(), dstOffset = Alignment.Center.align(scaled, screen, layoutDirection), dstSize = scaled, alpha = alpha)
    }
    picture.endRecording()
    return Bitmap.createBitmap(picture, screen.width, screen.height, Bitmap.Config.HARDWARE).asImageBitmap()
}
