@file:OptIn(androidx.tv.material3.ExperimentalTvMaterial3Api::class, androidx.compose.ui.ExperimentalComposeUiApi::class)

package gay.ian.bookworms.ui

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.content.ActivityNotFoundException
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
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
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

internal val LocalMotionEnabled = staticCompositionLocalOf { true }

internal data class DisplayCollections(
    val shelf: List<Book> = emptyList(),
    val mine: List<RatedBook> = emptyList(),
    val theirs: List<RatedBook> = emptyList(),
    val shared: List<SharedRead> = emptyList(),
    val years: List<YearInReview> = emptyList(),
    val picks: List<FriendPick> = emptyList(),
    val preparedFor: Any? = null,
) {
    /** Whether ambient mode has content to show for [destination]. */
    fun hasContent(destination: Destination, state: LibraryState) = when (destination) {
        Destination.SHELF -> shelf.isNotEmpty()
        Destination.FOLLOWING -> !state.social?.activities.isNullOrEmpty()
        Destination.COMPARISON -> mine.isNotEmpty() || theirs.isNotEmpty()
        Destination.SHARED -> shared.isNotEmpty()
        Destination.YEAR_IN_REVIEW -> years.isNotEmpty()
        Destination.FRIENDS_PICKS -> picks.isNotEmpty()
        Destination.SETTINGS -> false
    }
}

@Composable
fun BookwormsApp(repository: LibraryRepository, artwork: ArtworkRepository) {
    val model: BookwormsViewModel = viewModel(factory = BookwormsViewModel.factory(repository))
    val state by model.library.collectAsStateWithLifecycle()
    val notice by model.notice.collectAsStateWithLifecycle()
    val busy by model.busy.collectAsStateWithLifecycle()
    val initializationFailed by model.initializationFailed.collectAsStateWithLifecycle()
    val pendingBackup by model.pendingBackup.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var destinationName by rememberSaveable { mutableStateOf(state.preferences.orderedViews.first().name) }
    val destination = Destination.valueOf(destinationName)
    var detailsJson by rememberSaveable { mutableStateOf<String?>(null) }
    val details = remember(detailsJson) { detailsJson?.let { runCatching { Json.decodeFromString<Book>(it) }.getOrNull() } }
    // Details can narrow My Shelf to an author or genre; that shelf, and details opened from it, sit over the details.
    var filterJson by rememberSaveable { mutableStateOf<String?>(null) }
    val filter = remember(filterJson) { filterJson?.let { runCatching { Json.decodeFromString<ShelfFilter>(it) }.getOrNull() } }
    var filteredDetailsJson by rememberSaveable { mutableStateOf<String?>(null) }
    val filteredDetails = remember(filteredDetailsJson) { filteredDetailsJson?.let { runCatching { Json.decodeFromString<Book>(it) }.getOrNull() } }
    var credentials by remember { mutableStateOf<Source?>(null) }
    var welcomeStage by rememberSaveable { mutableStateOf<WelcomeStage?>(null) }
    var welcomeClosed by rememberSaveable { mutableStateOf(false) }
    val needsWelcome = !state.isLoading && state.configurations.isEmpty() && state.snapshots.isEmpty() && !state.preferences.welcomeCompleted
    LaunchedEffect(needsWelcome) { if (needsWelcome && !welcomeClosed && welcomeStage == null) welcomeStage = WelcomeStage.CHOICES }
    // Connecting from the welcome popup moves it on to preparing the shelf, which ends once covers are ready.
    LaunchedEffect(welcomeStage, state.configurations.isNotEmpty(), state.isRefreshing, state.isPreparingArtwork) {
        if (welcomeStage == WelcomeStage.CHOICES && state.configurations.isNotEmpty()) welcomeStage = WelcomeStage.PREPARING
        if (welcomeStage == WelcomeStage.PREPARING && !state.isRefreshing && !state.isPreparingArtwork) {
            model.preferences { it.copy(welcomeCompleted = true) }
            welcomeStage = null
        }
    }
    var ambient by remember { mutableStateOf(false) }
    var suppressedKey by remember { mutableStateOf<Key?>(null) }
    val accessibility = LocalAccessibilityPreferences.current ?: rememberAccessibilityPreferences()
    val input = state
    val preparation = remember(input.books, input.social, input.preferences) { Any() }
    val data by produceState(DisplayCollections(), preparation) {
        value = withContext(Dispatchers.Default) {
            val social = input.social
            val theirs = social?.readerBooks?.get(input.preferences.readerId).orEmpty()
            DisplayCollections(
                LibraryRules.select(input.books, input.preferences),
                LibraryRules.comparison(social?.ownBooks.orEmpty(), input.preferences),
                LibraryRules.comparison(theirs, input.preferences),
                LibraryRules.shared(social?.ownBooks.orEmpty(), theirs, input.preferences.comparisonCount, input.preferences.sharedReadsOrder),
                LibraryRules.yearsInReview(input.books),
                social?.let { LibraryRules.friendsPicks(it, input.books) }.orEmpty(),
                preparedFor = preparation,
            )
        }
    }
    ReportDrawnWhen {
        !state.isLoading && data.preparedFor === preparation
    }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) {
        model.export(context.contentResolver, it)
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        model.inspectImport(context.contentResolver, it)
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
                Lifecycle.Event.ON_START -> { observedStart = true; model.foreground() }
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
    val home = state.preferences.orderedViews.first()
    LaunchedEffect(state.preferences.enabledViews) {
        // Hiding the current view moves to the first visible one.
        if (destination != Destination.SETTINGS && destination !in state.preferences.orderedViews) destinationName = home.name
    }
    BackHandler(enabled = ambient) { stopDisplay() }
    val dark = when (state.preferences.appearance) {
        Appearance.LIGHT -> false
        Appearance.DARK -> true
        Appearance.SYSTEM -> {
            val mode = LocalConfiguration.current.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK
            mode != android.content.res.Configuration.UI_MODE_NIGHT_NO
        }
    }
    // ColorScheme has identity equality; a new instance per recomposition would invalidate every
    // theme reader, so state emissions and tab focus would recompose the whole screen.
    val colors = remember(dark) { if (dark) darkColorScheme(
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
    ) }
    val fontFamily = if (state.preferences.fontStyle == FontStyle.SERIF) FontFamily.Serif else FontFamily.SansSerif
    val typography = remember(state.preferences.fontStyle) {
        val defaultTypography = Typography()
        Typography(
            displayLarge = defaultTypography.displayLarge.copy(fontFamily = fontFamily),
            displayMedium = defaultTypography.displayMedium.copy(fontFamily = fontFamily),
            displaySmall = defaultTypography.displaySmall.copy(fontFamily = fontFamily),
            headlineLarge = defaultTypography.headlineLarge.copy(fontFamily = fontFamily),
            headlineMedium = defaultTypography.headlineMedium.copy(fontFamily = fontFamily),
            headlineSmall = defaultTypography.headlineSmall.copy(fontFamily = fontFamily),
            titleLarge = defaultTypography.titleLarge.copy(fontFamily = fontFamily),
            titleMedium = defaultTypography.titleMedium.copy(fontFamily = fontFamily),
            titleSmall = defaultTypography.titleSmall.copy(fontFamily = fontFamily),
            bodyLarge = defaultTypography.bodyLarge.copy(fontFamily = fontFamily),
            bodyMedium = defaultTypography.bodyMedium.copy(fontFamily = fontFamily),
            bodySmall = defaultTypography.bodySmall.copy(fontFamily = fontFamily),
            labelLarge = defaultTypography.labelLarge.copy(fontFamily = fontFamily),
            labelMedium = defaultTypography.labelMedium.copy(fontFamily = fontFamily),
            labelSmall = defaultTypography.labelSmall.copy(fontFamily = fontFamily),
        )
    }
    MaterialTheme(colorScheme = colors, typography = typography) {
      CompositionLocalProvider(LocalContentColor provides colors.onBackground, LocalMotionEnabled provides accessibility.animations, LocalTextStyle provides LocalTextStyle.current.copy(fontFamily = fontFamily)) {
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).onPreviewKeyEvent { event ->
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
                AmbientDisplay(state, data, artwork, accessibility.animations, ::stopDisplay)
            } else {
                val enabledDestinations = remember(state.preferences.enabledViews) {
                    state.preferences.orderedViews + Destination.SETTINGS
                }
                val selectedTabIndex = enabledDestinations.indexOf(destination).coerceAtLeast(0)
                val contentFocus = remember { FocusRequester() }
                val selectedTabFocus = remember { FocusRequester() }
                val refreshFocus = remember { FocusRequester() }
                val startDisplayFocus = remember { FocusRequester() }
                val focusManager = LocalFocusManager.current
                var pendingContentFocus by remember { mutableStateOf(false) }
                var initialFocusPlaced by rememberSaveable { mutableStateOf(false) }
                val windowFocused = LocalWindowInfo.current.isWindowFocused
                LaunchedEffect(state.isLoading, windowFocused, data.preparedFor) {
                    if (!state.isLoading && data.preparedFor === preparation && windowFocused && !initialFocusPlaced && details == null && credentials == null) {
                        withFrameNanos { }
                        contentFocus.requestFocus()
                        initialFocusPlaced = true
                    }
                }
                LaunchedEffect(destination, pendingContentFocus) {
                    if (pendingContentFocus) {
                        pendingContentFocus = false
                        withFrameNanos { }
                        if (!focusManager.moveFocus(FocusDirection.Down)) {
                            contentFocus.requestFocus()
                        }
                    }
                }
                BackHandler(enabled = !ambient && destination != home && details == null && credentials == null) {
                    destinationName = home.name
                    pendingContentFocus = true
                }
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(start = 32.dp, end = 32.dp, top = 16.dp, bottom = 16.dp),
                ) {
                    val density = LocalDensity.current
                    // Seven tabs leave no room for labeled header buttons: beside the tabs they show only icons
                    // (TalkBack reads their names); at large text sizes they take their own labeled line.
                    val compactHeader = density.fontScale > 1.2f
                    val refreshLabel = if (state.isRefreshing || busy) "Syncing…" else "Refresh"
                    val headerButtons: @Composable () -> Unit = {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Button(
                                onClick = model::refresh,
                                enabled = !state.isRefreshing && !busy && !state.isLoading,
                                modifier = Modifier
                                    .semantics { contentDescription = refreshLabel }
                                    .focusRequester(refreshFocus)
                                    .focusProperties {
                                        left = selectedTabFocus
                                        right = startDisplayFocus
                                        down = if (compactHeader) selectedTabFocus else contentFocus
                                        up = FocusRequester.Cancel
                                    },
                                contentPadding = PaddingValues(
                                    horizontal = if (density.fontScale > 1.2f) 8.dp else 14.dp,
                                    vertical = 4.dp,
                                ),
                            ) {
                                if (state.isRefreshing || busy) {
                                    LoadingSpinner(Modifier.size(16.dp), strokeWidth = 2.dp)
                                } else {
                                    Icon(Icons.Default.Refresh, contentDescription = null, Modifier.size(16.dp))
                                }
                                if (compactHeader) {
                                    Spacer(Modifier.width(4.dp))
                                    Text(refreshLabel)
                                }
                            }
                            Button(
                                onClick = {
                                    if (accessibility.talkBack) model.message("Display mode is unavailable while TalkBack is active.")
                                    else { model.display(true); ambient = true }
                                },
                                enabled = !state.isRefreshing && !state.isPreparingArtwork && !state.isLoading && state.preferences.ambientOrderedViews.any { data.hasContent(it, state) },
                                modifier = Modifier
                                    .semantics { contentDescription = "Start display" }
                                    .focusRequester(startDisplayFocus)
                                    .focusProperties {
                                        left = refreshFocus
                                        right = FocusRequester.Cancel
                                        down = if (compactHeader) selectedTabFocus else contentFocus
                                        up = FocusRequester.Cancel
                                    },
                                contentPadding = PaddingValues(
                                    horizontal = if (density.fontScale > 1.2f) 8.dp else 14.dp,
                                    vertical = 4.dp,
                                ),
                            ) {
                                Icon(Icons.Default.PlayArrow, contentDescription = null, Modifier.size(16.dp))
                                if (compactHeader) {
                                    Spacer(Modifier.width(4.dp))
                                    Text("Start display")
                                }
                            }
                        }
                    }
                    if (compactHeader) Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), horizontalArrangement = Arrangement.End) { headerButtons() }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TabRow(
                            selectedTabIndex = selectedTabIndex,
                            modifier = Modifier.weight(1f, fill = false),
                        ) {
                            // Seven tabs and the header buttons fit on one line only without tab icons.
                            val showIcon = density.fontScale <= 1.2f && enabledDestinations.size <= 6
                            enabledDestinations.forEachIndexed { index, target ->
                                val isFirstTab = index == 0
                                val isLastTab = index == enabledDestinations.lastIndex
                                val tabModifier = Modifier
                                    .then(if (target == destination) Modifier.focusRequester(selectedTabFocus) else Modifier)
                                    .focusProperties {
                                        if (isFirstTab) left = FocusRequester.Cancel
                                        if (isLastTab) right = refreshFocus
                                    }
                                Tab(
                                    selected = target == destination,
                                    modifier = tabModifier.semantics(mergeDescendants = true) {
                                        contentDescription = target.title()
                                    },
                                    onFocus = {
                                        if (destination != target) {
                                            destinationName = target.name
                                        }
                                    },
                                    onClick = {
                                        destinationName = target.name
                                        pendingContentFocus = true
                                    },
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        modifier = Modifier.padding(
                                            horizontal = if (density.fontScale > 1.2f) 0.dp else 6.dp,
                                            vertical = 2.dp,
                                        ),
                                    ) {
                                        if (showIcon) {
                                            Icon(target.icon(), contentDescription = null, modifier = Modifier.size(18.dp))
                                        }
                                        Text(target.title(), maxLines = 1, style = MaterialTheme.typography.titleSmall)
                                    }
                                }
                            }
                        }
                        if (!compactHeader) headerButtons()
                    }
                    Spacer(Modifier.height(8.dp))
                    CompositionLocalProvider(LocalSelectedTabFocus provides selectedTabFocus) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                                .focusRequester(contentFocus)
                                .focusProperties {
                                    onExit = {
                                        if (requestedFocusDirection == FocusDirection.Up) {
                                            selectedTabFocus.requestFocus()
                                            cancelFocusChange()
                                        }
                                    }
                                }
                                .focusGroup(),
                        ) {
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
                                Destination.SHELF -> ShelfScreen(state, data.shelf, artwork) { detailsJson = Json.encodeToString(it) }
                                Destination.YEAR_IN_REVIEW -> YearInReviewScreen(state, data.years, artwork, model) { detailsJson = Json.encodeToString(it) }
                                Destination.FOLLOWING -> FollowingScreen(state, artwork, model) { detailsJson = Json.encodeToString(it) }
                                Destination.COMPARISON -> ComparisonScreen(state, data, artwork, model) { detailsJson = Json.encodeToString(it) }
                                Destination.SHARED -> SharedScreen(state, data.shared, artwork, model) { detailsJson = Json.encodeToString(it) }
                                Destination.FRIENDS_PICKS -> FriendsPicksScreen(state, data.picks, artwork, model) { detailsJson = Json.encodeToString(it) }
                                Destination.SETTINGS -> SettingsScreen(state, model, busy, onConnect = { credentials = it },
                                    onExport = {
                                        try { exportLauncher.launch("bookworms-backup.json") }
                                        catch (_: ActivityNotFoundException) { model.message("No document picker is installed. Install a compatible file manager to export a backup.") }
                                    }, onImport = {
                                        try { importLauncher.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }
                                        catch (_: ActivityNotFoundException) { model.message("No document picker is installed. Install a compatible file manager to import a backup.") }
                                    },
                                )
                            }
                        }
                    }
                }
            }
            details?.let { book -> BookDetails(book, state, artwork, model,
                onFilter = { filterJson = Json.encodeToString(it) }, openBook = { detailsJson = Json.encodeToString(it) }) { detailsJson = null } }
            filter?.let { active ->
                FilteredShelf(active, state, artwork, open = { filteredDetailsJson = Json.encodeToString(it) },
                    clear = { filterJson = null; filteredDetailsJson = null; detailsJson = null; destinationName = Destination.SHELF.name },
                    dismiss = { filterJson = null })
            }
            filteredDetails?.let { book -> BookDetails(book, state, artwork, model,
                onFilter = { filterJson = Json.encodeToString(it); filteredDetailsJson = null },
                openBook = { filteredDetailsJson = Json.encodeToString(it) }) { filteredDetailsJson = null } }
            welcomeStage?.takeIf { credentials == null && !ambient }?.let { stage ->
                WelcomeDialog(stage, connect = { credentials = Source.HARDCOVER },
                    explore = { model.preferences { it.copy(welcomeCompleted = true) }; welcomeStage = null },
                    dismiss = {
                        if (stage == WelcomeStage.PREPARING) model.preferences { it.copy(welcomeCompleted = true) }
                        welcomeStage = null; welcomeClosed = true
                    })
            }
            credentials?.let { source -> CredentialDialog(source, state.configurations.firstOrNull { it.source == source }, busy, model) { credentials = null } }
            pendingBackup?.let { archive ->
                ConfirmationDialog("Replace local library?", "This backup contains ${archive.snapshots.sumOf { it.books.size }} books. It replaces local preferences and source snapshots. Source credentials are not included; accounts must be verified again.", "Restore backup", busy, model::confirmImport, model::discardImport)
            }
            (notice ?: state.message)?.takeIf { !ambient }?.let { message ->
                // An expired or rejected login opens the device-link dialog, which requests a code at once.
                val relink = state.configurations.any { it.source == Source.HARDCOVER && it.requiresVerification } && credentials == null
                MessageDialog(message, model::dismissMessage, action = if (relink) "Link Hardcover" to {
                    model.dismissMessage(); credentials = Source.HARDCOVER
                } else null)
            }
        }
    }
    }
}

internal fun Destination.title(): String = when (this) {
    Destination.SHELF -> "My Shelf"
    Destination.YEAR_IN_REVIEW -> "Year in Review"
    Destination.FOLLOWING -> "Feed"
    Destination.COMPARISON -> "Compare Shelves"
    Destination.SHARED -> "Book Club"
    Destination.FRIENDS_PICKS -> "Friends' Picks"
    Destination.SETTINGS -> "Settings"
}
private fun Destination.icon() = when (this) {
    Destination.SHELF -> Icons.AutoMirrored.Filled.MenuBook
    Destination.YEAR_IN_REVIEW -> Icons.Default.CalendarMonth
    Destination.FOLLOWING -> Icons.Default.People
    Destination.COMPARISON -> Icons.Default.ViewWeek
    Destination.SHARED -> Icons.AutoMirrored.Filled.CompareArrows
    Destination.FRIENDS_PICKS -> Icons.Default.Favorite
    Destination.SETTINGS -> Icons.Default.Settings
}
private val exitKeys = setOf(Key.DirectionUp, Key.DirectionDown, Key.DirectionLeft, Key.DirectionRight, Key.DirectionCenter, Key.Enter, Key.NumPadEnter, Key.Back, Key.Escape, Key.Spacebar, Key.MediaPlayPause, Key.MediaPlay, Key.MediaPause)
internal fun Context.activity(): Activity? = when (this) { is Activity -> this; is ContextWrapper -> baseContext.activity(); else -> null }
internal data class AccessibilityPreferences(val talkBack: Boolean, val animations: Boolean)
internal val LocalAccessibilityPreferences = staticCompositionLocalOf<AccessibilityPreferences?> { null }
internal val LocalSelectedTabFocus = staticCompositionLocalOf<FocusRequester?> { null }

@Composable
private fun rememberAccessibilityPreferences(): AccessibilityPreferences {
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
