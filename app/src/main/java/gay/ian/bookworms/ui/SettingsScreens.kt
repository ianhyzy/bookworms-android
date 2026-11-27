@file:OptIn(androidx.tv.material3.ExperimentalTvMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)

package gay.ian.bookworms.ui

import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.ScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.input.key.*
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.*
import gay.ian.bookworms.domain.*

/**
 * Offers Calibre Web Automated in Settings. Off while the published privacy policy names Hardcover
 * as the only source; the client, storage, and sync code remain for when it returns. Turning it on
 * also needs `android.permission.ACCESS_LOCAL_NETWORK` declared in the manifest again, for CWA
 * servers on a home network.
 */
private const val OFFERS_CWA = false

private enum class SettingsSection(val title: String) { VIEWS("Views"), SHELF("Shelf"), SOURCES("Sources"), GENERAL("General") }

/**
 * Library, source, and app-wide choices in four tabbed sections. Per-view choices such as the
 * comparison reader and order live on their views; ambient timing lives on the Ambient page.
 */
@Composable
internal fun SettingsScreen(state: LibraryState, model: BookwormsViewModel, busy: Boolean, onConnect: (Source) -> Unit) {
    var disconnect by remember { mutableStateOf<Source?>(null) }
    var sectionName by rememberSaveable { mutableStateOf(SettingsSection.VIEWS.name) }
    val section = SettingsSection.valueOf(sectionName)
    val prefs = state.preferences
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        val selectedTab = remember { FocusRequester() }
        // Entering the row lands on the selected tab, because focusing a tab selects it.
        TabRow(selectedTabIndex = section.ordinal, modifier = Modifier.focusRestorer(selectedTab)) {
            SettingsSection.entries.forEach { tab ->
                Tab(selected = tab == section, onFocus = { sectionName = tab.name }, modifier = if (tab == section) Modifier.focusRequester(selectedTab) else Modifier) {
                    Text(tab.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
                }
            }
        }
        Column(Modifier.fillMaxSize().verticalScroll(remember(section) { ScrollState(0) }).padding(horizontal = 8.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            when (section) {
                SettingsSection.VIEWS -> Columns({
                    SettingLabel("Views", "Choose which views appear in the menu. At least one stays on. Choose ambient views on the Ambient page.")
                    prefs.drawerViews.size.let { shown ->
                        BROWSING_VIEWS.forEach { destination ->
                            val enabled = destination in prefs.enabledViews
                            // The last visible view stays on.
                            ToggleRow(destination.title(), enabled, enabled = !(enabled && shown == 1)) { model.preferences { it.copy(enabledViews = if (enabled) it.enabledViews - destination else it.enabledViews + destination) } }
                        }
                    }
                }) {
                    SettingLabel("Spoilers", "Control review spoilers across views.")
                    ToggleRow("Show spoilers for read books", prefs.spoilersForRead) { model.preferences { it.copy(spoilersForRead = !it.spoilersForRead) } }
                    Note(if (prefs.spoilersForRead) "Showing spoilers for books you have read on Hardcover. Ambient mode always hides them." else "Always hiding review spoilers. Select Reveal spoilers on a review to read it.")
                    CountCard("Comparison limit", "Books per reader in Compare Shelves and Book Club. Choose the reader and order on each view.", prefs.comparisonCount) { value -> model.preferences { it.copy(comparisonCount = value) } }
                }
                SettingsSection.SHELF -> Columns({
                    SettingLabel("Collection", "Choose which books appear. Read Books and All books lead with up to ${LibraryRules.READING_LIMIT} current reads; Read Books then shows read books.")
                    // Only CWA marks books owned, so Owned is offered only when it would show something or is already chosen.
                    val owned = remember(state.books) { state.books.any { it.isOwned } }
                    val collections = gay.ian.bookworms.domain.Collection.entries.filter { it != gay.ian.bookworms.domain.Collection.OWNED || owned || prefs.collection == it }
                    ChoiceRow(null, collections, prefs.collection, { it.label() }) { choice -> model.preferences { it.copy(collection = choice) } }
                    SettingLabel("Order", "Unknown dates, ratings, and lengths stay last in either order.")
                    ChoiceRow(null, Sort.entries, prefs.sort, { it.label() }) { choice -> model.preferences { it.copy(sort = choice) } }
                    ToggleRow("Reverse order", prefs.reversed) { model.preferences { it.copy(reversed = !it.reversed) } }
                    SettingLabel("Progress bars", "How current reads show progress on My Shelf and in ambient mode.")
                    ChoiceRow(null, ProgressStyle.entries, prefs.progressStyle, { it.label() }) { choice -> model.preferences { it.copy(progressStyle = choice) } }
                }) {
                    CountCard("Books shown", "Books from enabled sources on My Shelf.", prefs.count) { value -> model.preferences { it.copy(count = value) } }
                    Button(onClick = {
                        val defaults = Preferences()
                        model.preferences { it.copy(collection = defaults.collection, sort = defaults.sort, reversed = defaults.reversed, count = defaults.count, progressStyle = defaults.progressStyle) }
                    }) { Text("Reset shelf choices") }
                }
                SettingsSection.SOURCES -> {
                    Note(if (OFFERS_CWA) "One account per source. Libraries are read-only and combined on your shelf. The app refreshes when it opens if your library is more than a day old."
                        else "Your library is read-only. The app refreshes when it opens if your library is more than a day old.")
                    Columns({ SourcePanel(Source.HARDCOVER, state, busy, model, onConnect) { disconnect = it } }) {
                        if (OFFERS_CWA) SourcePanel(Source.CWA, state, busy, model, onConnect) { disconnect = it }
                    }
                    // Unavailable while no enabled source has a working login, such as after Hardcover rejects it.
                    // A sync in progress leaves it enabled and ignores presses, so focus stays on the button
                    // the reader pressed; the spinner beside it shows the sync, as on tvOS.
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Button(onClick = { if (!state.isRefreshing && !busy) model.refresh() }, enabled = state.canSync,
                            modifier = Modifier.testTag("sync-now").semantics { if (state.isRefreshing) stateDescription = "Syncing" }) {
                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Sync now")
                        }
                        if (state.isRefreshing) BusyIndicator(24.dp)
                    }
                    Note("${state.snapshots.sumOf { it.books.size }} source books stored locally · No cloud synchronization")
                }
                SettingsSection.GENERAL -> Columns({
                    SettingLabel("Appearance", "Follow the system or choose a color scheme.")
                    ChoiceRow(null, Appearance.entries, prefs.appearance, { it.name.lowercase().replaceFirstChar(Char::uppercase) }) { choice -> model.preferences { it.copy(appearance = choice) } }
                    ToggleRow("Wood background", prefs.woodBackground) { model.preferences { it.copy(woodBackground = !it.woodBackground) } }
                    Note("Turn off for a plain dark or light background across all views.")
                    SettingLabel("Font", "Used throughout the app except Settings and the Ambient page.")
                    ChoiceRow(null, FontStyle.entries, prefs.font, { if (it == FontStyle.SERIF) "Serif" else "Sans-serif" }) { choice -> model.preferences { it.copy(font = choice) } }
                    Text("Hardcover.app is a great way to discover new books and share your favorite reads with friends.", style = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Serif))
                }) {
                    SettingLabel("Date format", "Choose how dates appear.")
                    ChoiceRow(null, DateStyle.entries, prefs.dateStyle, { it.label }) { choice -> model.preferences { it.copy(dateStyle = choice) } }
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
    disconnect?.let { source -> ConfirmationDialog("Disconnect ${source.label()}?", "Remove this account's credentials, local snapshot, and protected artwork from this device.", "Disconnect", busy, { model.disconnect(source); disconnect = null }, { disconnect = null }) }
}

@Composable
private fun SourcePanel(source: Source, state: LibraryState, busy: Boolean, model: BookwormsViewModel, onConnect: (Source) -> Unit, onDisconnect: (Source) -> Unit) {
    val config = state.configurations.firstOrNull { it.source == source }
    SettingsPanel {
        Text(source.label(), style = MaterialTheme.typography.titleMedium)
        Note(config?.let { "${it.username.ifBlank { it.accountId }}${if (it.requiresVerification) " · Account verification required" else ""}" } ?: "Not connected")
        // Sync marks a login Hardcover rejected as needing verification; the saved login stays until a new link replaces it.
        if (source == Source.HARDCOVER && config?.requiresVerification == true) {
            Text("Your Hardcover login expired or needs to be confirmed. Select Reconnect Hardcover to resume syncing.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
        }
        if (config != null) ToggleRow("Enabled", config.enabled, enabled = !busy) { model.enable(source, !config.enabled) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (source == Source.HARDCOVER) {
                // One account button that keeps its slot, so focus stays on it as its label changes. A working
                // login offers only Disconnect. A login needing verification also offers Disconnect, because only
                // the same account can reconnect it.
                val reconnect = config?.requiresVerification == true
                Button(onClick = { if (config == null || reconnect) onConnect(source) else onDisconnect(source) }, enabled = !busy) {
                    Text(if (config == null) "Connect Hardcover" else if (reconnect) "Reconnect Hardcover" else "Disconnect Hardcover")
                }
                if (reconnect) Button(onClick = { onDisconnect(source) }, enabled = !busy) { Text("Disconnect Hardcover") }
            } else {
                Button(onClick = { onConnect(source) }, enabled = !busy) { Text(if (config == null) "Connect" else if (config.requiresVerification) "Verify account" else "Replace credentials") }
                if (config != null) Button(onClick = { onDisconnect(source) }, enabled = !busy) { Text("Disconnect") }
            }
        }
    }
}

/** Lays out a section in two equal columns to use widescreen space. */
@Composable
private fun Columns(leading: @Composable ColumnScope.() -> Unit, trailing: @Composable ColumnScope.() -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(48.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(16.dp), content = leading)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(16.dp), content = trailing)
    }
}

/**
 * Sets a book limit in steps of five, from 5 to [BOOK_LIMIT]. The buttons stay enabled at the limits and do
 * nothing there, because disabling the focused button would move focus elsewhere.
 */
@Composable
private fun CountCard(title: String, description: String, value: Int, set: (Int) -> Unit) {
    SettingLabel(title, description)
    Row(horizontalArrangement = Arrangement.spacedBy(28.dp), verticalAlignment = Alignment.CenterVertically) {
        CountButton(Icons.Default.Remove, "Decrease $title", atLimit = value <= 5) { if (value > 5) set(((value - 1) / 5 * 5).coerceAtLeast(5)) }
        Column(
            Modifier.background(MaterialTheme.colorScheme.surface, RoundedCornerShape(24.dp)).padding(horizontal = 28.dp, vertical = 10.dp)
                .semantics(mergeDescendants = true) {},
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("$value", style = MaterialTheme.typography.displaySmall)
            Text("of $BOOK_LIMIT books", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        CountButton(Icons.Default.Add, "Increase $title", atLimit = value >= BOOK_LIMIT) { if (value < BOOK_LIMIT) set((value / 5 * 5 + 5).coerceAtMost(BOOK_LIMIT)) }
    }
}

@Composable
private fun CountButton(icon: ImageVector, label: String, atLimit: Boolean, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.semantics { contentDescription = label; if (atLimit) stateDescription = "At limit" }) {
        Icon(icon, contentDescription = null, modifier = Modifier.alpha(if (atLimit) .35f else 1f))
    }
}

@Composable
internal fun ToggleRow(label: String, checked: Boolean, enabled: Boolean = true, note: String? = null, toggle: () -> Unit) {
    ListItem(
        selected = false, onClick = toggle, enabled = enabled,
        headlineContent = { Text(label) },
        // Part of the focusable row, so TalkBack, which on TV reads only what has focus, reads it too.
        supportingContent = note?.let { { Text(it) } },
        trailingContent = { Switch(checked = checked, onCheckedChange = null, enabled = enabled) },
        scale = ListItemDefaults.scale(focusedScale = 1f),
        modifier = Modifier.semantics { role = Role.Switch; toggleableState = ToggleableState(checked) },
    )
}

@Composable
internal fun <T> ChoiceRow(title: String?, choices: List<T>, selected: T, label: (T) -> String, choose: (T) -> Unit) {
    title?.let { Text(it, style = MaterialTheme.typography.titleSmall) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        choices.forEach { choice ->
            // Keyed so a chip keeps its focus when choosing it removes an earlier chip, such as Owned.
            key(choice) { FilterChip(selected = choice == selected, onClick = { choose(choice) }) { Text(label(choice)) } }
        }
    }
}

@Composable
private fun SettingsPanel(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface, RoundedCornerShape(16.dp)).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
}

@Composable
private fun SettingLabel(title: String, description: String) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.titleLarge)
        Note(description)
    }
}

@Composable
private fun Note(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun CredentialDialog(source: Source, configuration: SourceConfiguration?, busy: Boolean, model: BookwormsViewModel, dismiss: () -> Unit) {
    if (source == Source.HARDCOVER) {
        HardcoverCredentialDialog(busy, configuration?.requiresVerification == true, model, dismiss)
        return
    }
    // Credential text is intentionally absent from saved instance state and ViewModel state.
    val initialFocus = remember { FocusRequester() }
    var server by remember { mutableStateOf(configuration?.server.orEmpty()) }
    var username by remember { mutableStateOf(configuration?.username.orEmpty()) }
    var password by remember { mutableStateOf("") }
    var visible by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val needsLanPermission = source == Source.CWA && Build.VERSION.SDK_INT >= 37
    var lanAllowed by remember { mutableStateOf(!needsLanPermission || context.checkSelfPermission("android.permission.ACCESS_LOCAL_NETWORK") == PackageManager.PERMISSION_GRANTED) }
    fun connect() {
        val submitted = password; password = ""
        model.cwa(server.trim(), username.trim(), submitted, dismiss)
    }
    val lanPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        lanAllowed = allowed
        if (!allowed) model.message("Local network access was denied. Public HTTPS Calibre-Web servers can still connect. Existing library data is preserved.")
    }
    TvDialog(dismiss = { if (!busy) dismiss() }) {
        Text("Connect ${source.label()}", style = MaterialTheme.typography.headlineSmall)
        Text("Enter an HTTPS Calibre-Web Automated OPDS server and your account. Covers and catalog requests stay on the same server.")
        NativeTextField("Server URL", server, { server = it }, modifier = Modifier.focusRequester(initialFocus), keyboard = KeyboardType.Uri)
        NativeTextField("Username", username, { username = it })
        NativeTextField("Password", password, { password = it }, password = !visible)
        if (needsLanPermission) {
            Text("Local network access is needed for Calibre-Web servers on your home network.", style = MaterialTheme.typography.bodyMedium)
            Button(onClick = { lanPermission.launch("android.permission.ACCESS_LOCAL_NETWORK") }, enabled = !lanAllowed) {
                Text(if (lanAllowed) "Local network access allowed" else "Allow local network access")
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = { visible = !visible }) { Text(if (visible) "Hide secret" else "Show secret") }
            Button(onClick = {
                connect()
            }, enabled = !busy && server.isNotBlank() && username.isNotBlank() && password.isNotBlank()) { Text(if (busy) "Verifying…" else "Verify and connect") }
            Button(onClick = dismiss, enabled = !busy) { Text("Cancel") }
        }
    }
    LaunchedEffect(Unit) { initialFocus.requestFocus() }
}

@Composable
internal fun NativeTextField(label: String, value: String, change: (String) -> Unit, modifier: Modifier = Modifier, password: Boolean = false, keyboard: KeyboardType = KeyboardType.Text) {
    var focused by remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val imeVisible = WindowInsets.isImeVisible
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = MaterialTheme.typography.labelLarge)
        BasicTextField(
            value = value, onValueChange = change, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = if (password) KeyboardType.Password else keyboard, autoCorrectEnabled = false, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = {
                keyboardController?.hide()
                focusManager.moveFocus(FocusDirection.Down)
            }),
            visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            modifier = modifier.fillMaxWidth().semantics { contentDescription = label }.onFocusChanged { focused = it.isFocused }
                .onPreviewKeyEvent { event ->
                    // A single-line field yields vertical remote movement after the IME closes.
                    val direction = when (event.key) {
                        Key.DirectionDown -> FocusDirection.Down
                        Key.DirectionUp -> FocusDirection.Up
                        else -> null
                    }
                    if (!imeVisible && direction != null) {
                        if (event.type == KeyEventType.KeyDown) focusManager.moveFocus(direction)
                        event.type == KeyEventType.KeyDown || event.type == KeyEventType.KeyUp
                    } else false
                }
                .border(if (focused) 3.dp else 1.dp, if (focused) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = .4f), RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.background, RoundedCornerShape(8.dp)).padding(14.dp),
            decorationBox = { inner -> Box { if (value.isEmpty()) Text("Select to enter ${label.lowercase()}", color = MaterialTheme.colorScheme.onSurface.copy(alpha = .55f)); inner() } },
        )
    }
}

@Composable
internal fun ReaderDialog(state: LibraryState, model: BookwormsViewModel, artwork: ArtworkRepository, dismiss: () -> Unit) {
    val initialFocus = remember { FocusRequester() }
    val readers = state.social?.following.orEmpty()
    TvDialog(dismiss) {
        Text("Choose a followed reader", style = MaterialTheme.typography.headlineSmall)
        if (readers.isEmpty()) {
            val configuration = state.configurations.firstOrNull { it.source == Source.HARDCOVER }
            val errors = listOfNotNull(state.socialErrors[Destination.COMPARISON], state.socialErrors[Destination.SHARED]).distinct()
            val status = when {
                state.isRefreshing -> "Loading readers you follow…"
                errors.isNotEmpty() -> errors.joinToString(" ")
                configuration == null -> "Connect Hardcover and refresh to load readers you follow."
                !configuration.enabled -> "Enable Hardcover in Settings → Sources to load readers you follow."
                configuration.requiresVerification -> "Select Reconnect Hardcover in Settings → Sources to load readers you follow."
                state.social?.followingSyncedAt?.let { it > 0 } == true -> "No followed readers are available. Follow a reader on Hardcover, then refresh."
                else -> "Refresh to load readers you follow."
            }
            Text(status, style = MaterialTheme.typography.bodyLarge, color = if (errors.isNotEmpty() && !state.isRefreshing) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
        }
        readers.forEachIndexed { index, reader ->
            Button(onClick = { model.preferences { it.copy(readerId = reader.id) }; dismiss() }, scale = ButtonDefaults.scale(focusedScale = 1f), modifier = Modifier.fillMaxWidth().then(if (index == 0) Modifier.focusRequester(initialFocus) else Modifier)) {
                ReaderLabel("${reader.name} · @${reader.username}${if (reader.id == state.preferences.readerId) " ✓" else ""}", reader, state, artwork, MaterialTheme.typography.labelLarge)
            }
        }
        Button(onClick = dismiss, modifier = if (readers.isEmpty()) Modifier.focusRequester(initialFocus) else Modifier) { Text("Cancel") }
    }
    LaunchedEffect(Unit) { initialFocus.requestFocus() }
}

/** Lists `options` with a check on `selected`, which takes focus; choosing one closes the dialog. */
@Composable
internal fun <T> OptionDialog(title: String, options: List<T>, selected: T, label: (T) -> String, dismiss: () -> Unit, choose: (T) -> Unit) {
    val initialFocus = remember { FocusRequester() }
    TvDialog(dismiss) {
        Text(title, style = MaterialTheme.typography.headlineSmall)
        options.forEach { option ->
            Button(onClick = { choose(option) }, scale = ButtonDefaults.scale(focusedScale = 1f),
                modifier = Modifier.fillMaxWidth().then(if (option == selected) Modifier.focusRequester(initialFocus) else Modifier)) {
                Text("${label(option)}${if (option == selected) " ✓" else ""}")
            }
        }
    }
    LaunchedEffect(Unit) { initialFocus.requestFocus() }
}

@Composable
internal fun ConfirmationDialog(title: String, text: String, confirmLabel: String, busy: Boolean, confirm: () -> Unit, dismiss: () -> Unit) {
    val cancelFocus = remember { FocusRequester() }
    TvDialog(dismiss = { if (!busy) dismiss() }) {
        Text(title, style = MaterialTheme.typography.headlineSmall)
        Text(text, style = MaterialTheme.typography.bodyLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = dismiss, enabled = !busy, modifier = Modifier.focusRequester(cancelFocus)) { Text("Cancel") }
            Button(onClick = confirm, enabled = !busy) { Text(if (busy) "Working…" else confirmLabel) }
        }
    }
    LaunchedEffect(Unit) { cancelFocus.requestFocus() }
}

@Composable
internal fun MessageDialog(message: String, dismiss: () -> Unit) {
    val focus = remember { FocusRequester() }
    TvDialog(dismiss) {
        Text("Bookworms", style = MaterialTheme.typography.headlineSmall)
        Text(message, style = MaterialTheme.typography.bodyLarge)
        Button(onClick = dismiss, modifier = Modifier.focusRequester(focus)) { Text("Close") }
    }
    LaunchedEffect(Unit) { focus.requestFocus() }
}

@Composable
internal fun TvDialog(dismiss: () -> Unit, scrollResetKey: Any? = Unit, scroll: androidx.compose.foundation.ScrollState? = null, content: @Composable ColumnScope.() -> Unit) {
    val density = LocalDensity.current
    val maximumHeight = with(density) { LocalWindowInfo.current.containerSize.height.toDp() } - 64.dp
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface, LocalDensity provides density, LocalBookTextGround provides MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxWidth(.86f).widthIn(max = 820.dp).heightIn(max = maximumHeight).background(MaterialTheme.colorScheme.surface, RoundedCornerShape(20.dp)).padding(24.dp)) {
                (scroll ?: remember(scrollResetKey) { androidx.compose.foundation.ScrollState(0) }).let { scroll ->
                    Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(18.dp), content = content)
                }
            }
        }
    }
}

internal fun Source.label() = if (this == Source.HARDCOVER) "Hardcover" else "Calibre-Web Automated"

/** Shows work in progress, without animating when the TV's animation setting is off. */
@Composable
internal fun BusyIndicator(size: androidx.compose.ui.unit.Dp = 20.dp) {
    val rotation = if (LocalMotionEnabled.current) {
        val transition = rememberInfiniteTransition(label = "Sync progress")
        val angle by transition.animateFloat(0f, 360f,
            infiniteRepeatable(tween(1000, easing = LinearEasing)), label = "Sync rotation")
        angle
    } else 0f
    val color = LocalContentColor.current
    Canvas(Modifier.size(size).semantics { progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate }) {
        drawArc(color, rotation, 270f, useCenter = false, style = Stroke(width = 2.dp.toPx()))
    }
}
