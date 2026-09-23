@file:OptIn(androidx.tv.material3.ExperimentalTvMaterial3Api::class)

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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalContext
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

internal val LocalMotionEnabled = staticCompositionLocalOf { true }

internal data class DisplayCollections(
    val shelf: List<Book> = emptyList(),
    val mine: List<RatedBook> = emptyList(),
    val theirs: List<RatedBook> = emptyList(),
    val shared: List<SharedRead> = emptyList(),
    val preparedFor: Any? = null,
)

@Composable
fun BookwormsApp(repository: LibraryRepository, artwork: ArtworkRepository, hardcoverLink: HardcoverLinkGateway? = null) {
    val model: BookwormsViewModel = viewModel(factory = BookwormsViewModel.factory(repository, hardcoverLink))
    val state by model.library.collectAsStateWithLifecycle()
    val notice by model.notice.collectAsStateWithLifecycle()
    val busy by model.busy.collectAsStateWithLifecycle()
    val initializationFailed by model.initializationFailed.collectAsStateWithLifecycle()
    val pendingBackup by model.pendingBackup.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var destinationName by rememberSaveable { mutableStateOf(Destination.SHELF.name) }
    val destination = Destination.valueOf(destinationName)
    var detailsJson by rememberSaveable { mutableStateOf<String?>(null) }
    val details = remember(detailsJson) { detailsJson?.let { runCatching { Json.decodeFromString<Book>(it) }.getOrNull() } }
    var credentials by remember { mutableStateOf<Source?>(null) }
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
                LibraryRules.shared(social?.ownBooks.orEmpty(), theirs, input.preferences.comparisonCount, input.preferences.sharedSort),
                preparedFor = preparation,
            )
        }
    }
    val canDisplay = !state.isRefreshing && !state.isPreparingArtwork && !state.isLoading && state.preferences.ambientDestinations.any { target ->
        when (target) {
            Destination.SHELF -> data.shelf.isNotEmpty()
            Destination.FOLLOWING -> !state.social?.activities.isNullOrEmpty()
            Destination.COMPARISON -> data.mine.isNotEmpty() || data.theirs.isNotEmpty()
            Destination.SHARED -> data.shared.isNotEmpty()
            Destination.AMBIENT, Destination.SETTINGS -> false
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
    LaunchedEffect(state.preferences.enabledViews) {
        if (destination != Destination.SETTINGS && destination != Destination.AMBIENT && destination !in state.preferences.enabledViews) destinationName = Destination.SHELF.name
    }
    BackHandler(enabled = ambient) { stopDisplay() }
    BackHandler(enabled = !ambient && details == null && credentials == null && destination != Destination.SHELF) {
        destinationName = Destination.SHELF.name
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
      CompositionLocalProvider(LocalContentColor provides colors.onBackground, LocalMotionEnabled provides accessibility.animations, LocalShelfColor provides shelfColor(dark, state.preferences.woodBackground)) {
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
            if (!ambient) AppBackground(dark, state.preferences.woodBackground)
            if (ambient) {
                AmbientDisplay(state, data, artwork, accessibility.animations, ::stopDisplay)
            } else {
                val drawer = rememberDrawerState(DrawerValue.Closed)
                val contentFocus = remember { FocusRequester() }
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
                        contentFocus.requestFocus()
                        pendingContentFocus = false
                    }
                }
                BackHandler(enabled = drawer.currentValue == DrawerValue.Open && details == null && credentials == null) {
                    contentFocus.requestFocus()
                }
                ModalNavigationDrawer(
                    drawerState = drawer,
                    drawerContent = { drawerValue ->
                        Column(
                            Modifier.fillMaxHeight()
                                .background(MaterialTheme.colorScheme.background)
                                .padding(horizontal = 20.dp, vertical = 32.dp)
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Spacer(Modifier.height(32.dp))
                            Destination.entries.filter { it == Destination.SETTINGS || it == Destination.AMBIENT || it in state.preferences.enabledViews }.forEach { target ->
                                val select = { destinationName = target.name; pendingContentFocus = true }
                                val fontScale = LocalDensity.current.fontScale
                                if (fontScale > 1.1f) {
                                    // Drawer items have a fixed 48 dp height; a native list item can grow with text.
                                    DenseListItem(
                                        selected = target == destination, onClick = select,
                                        modifier = Modifier.width(if (drawerValue == DrawerValue.Open) (256 * fontScale).dp else 56.dp),
                                        leadingContent = { Icon(target.icon(), contentDescription = target.title(), modifier = Modifier.size(24.dp)) },
                                        headlineContent = { if (drawerValue == DrawerValue.Open) Text(target.title(), maxLines = 1) },
                                        shape = ListItemDefaults.shape(shape = CircleShape),
                                        scale = ListItemDefaults.scale(focusedScale = 1f),
                                    )
                                } else {
                                    NavigationDrawerItem(
                                        selected = target == destination,
                                        onClick = select,
                                        leadingContent = { Icon(target.icon(), contentDescription = target.title()) },
                                    ) { Text(target.title(), maxLines = 1, overflow = TextOverflow.Ellipsis) }
                                }
                            }
                        }
                    },
                ) {
                    Column(Modifier.fillMaxSize().padding(start = 116.dp, end = 40.dp, top = 32.dp, bottom = 32.dp).focusRequester(contentFocus).focusGroup()) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (state.sample) {
                                Text("Fictional sample library", modifier = Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onBackground.copy(alpha = .6f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                            } else Spacer(Modifier.weight(1f))
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Button(onClick = model::refresh, enabled = !state.isRefreshing && !busy && !state.isLoading) {
                                    Icon(Icons.Default.Refresh, contentDescription = null, Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(if (state.isRefreshing) "Refreshing…" else "Refresh")
                                }
                            }
                        }
                        Spacer(Modifier.height(16.dp))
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
                            Destination.FOLLOWING -> FollowingScreen(state, artwork, model) { detailsJson = Json.encodeToString(it) }
                            Destination.COMPARISON -> ComparisonScreen(state, data, artwork, model) { detailsJson = Json.encodeToString(it) }
                            Destination.SHARED -> SharedScreen(state, data.shared, artwork, model) { detailsJson = Json.encodeToString(it) }
                            Destination.AMBIENT -> AmbientScreen(state, model, canDisplay) {
                                if (accessibility.talkBack) model.message("Ambient mode is unavailable while TalkBack is active.")
                                else { model.display(true); ambient = true }
                            }
                            Destination.SETTINGS -> SettingsScreen(state, model, busy, systemTypography, onConnect = { credentials = it },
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
            details?.let { book -> BookDetails(book, state, artwork) { detailsJson = null } }
            credentials?.let { source -> CredentialDialog(source, state.configurations.firstOrNull { it.source == source }, busy, model) { credentials = null } }
            pendingBackup?.let { archive ->
                ConfirmationDialog("Replace local library?", "This backup contains ${archive.snapshots.sumOf { it.books.size }} books. It replaces local preferences and source snapshots. Source credentials are not included; accounts must be verified again.", "Restore backup", busy, model::confirmImport, model::discardImport)
            }
            (notice ?: state.message)?.takeIf { !ambient }?.let { message ->
                MessageDialog(message, model::dismissMessage)
            }
        }
    }
    }
}

internal fun Destination.title(): String = when (this) {
    Destination.SHELF -> "My Shelf"
    Destination.FOLLOWING -> "Following"
    Destination.COMPARISON -> "Side by Side"
    Destination.SHARED -> "Shared Reads"
    Destination.AMBIENT -> "Ambient"
    Destination.SETTINGS -> "Settings"
}
private fun Destination.icon() = when (this) {
    Destination.SHELF -> Icons.AutoMirrored.Filled.MenuBook
    Destination.FOLLOWING -> Icons.Default.People
    Destination.COMPARISON -> Icons.Default.ViewWeek
    Destination.SHARED -> Icons.AutoMirrored.Filled.CompareArrows
    Destination.AMBIENT -> Icons.Default.Slideshow
    Destination.SETTINGS -> Icons.Default.Settings
}
private val exitKeys = setOf(Key.DirectionUp, Key.DirectionDown, Key.DirectionLeft, Key.DirectionRight, Key.DirectionCenter, Key.Enter, Key.NumPadEnter, Key.Back, Key.Escape, Key.Spacebar, Key.MediaPlayPause, Key.MediaPlay, Key.MediaPause)
internal fun Context.activity(): Activity? = when (this) { is Activity -> this; is ContextWrapper -> baseContext.activity(); else -> null }
internal data class AccessibilityPreferences(val talkBack: Boolean, val animations: Boolean)
internal val LocalAccessibilityPreferences = staticCompositionLocalOf<AccessibilityPreferences?> { null }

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
 */
@Composable
private fun AppBackground(dark: Boolean, wood: Boolean) {
    if (!wood) {
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background))
        return
    }
    val wall = if (dark) listOf(Color(0xFF30241A), Color(0xFF1F160F)) else listOf(Color(0xFFE8D9BD), Color(0xFFC4AB8A))
    val context = LocalContext.current
    val texture = remember(dark) {
        ImageRequest.Builder(context).data(if (dark) R.drawable.wood_walnut else R.drawable.wood_oak).size(1024).build()
    }
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(wall))) {
        AsyncImage(texture, contentDescription = null, contentScale = ContentScale.Crop, alpha = if (dark) .24f else .42f, modifier = Modifier.fillMaxSize())
    }
}
