@file:OptIn(androidx.tv.material3.ExperimentalTvMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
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
import gay.ian.bookworms.domain.Collection

@Composable
internal fun SettingsScreen(state: LibraryState, model: BookwormsViewModel, busy: Boolean, onConnect: (Source) -> Unit, onExport: () -> Unit, onImport: () -> Unit) {
    var disconnect by remember { mutableStateOf<Source?>(null) }
    var reader by remember { mutableStateOf(false) }
    var advancedExpanded by rememberSaveable { mutableStateOf(false) }
    val prefs = state.preferences
    val tabFocus = LocalSelectedTabFocus.current
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .focusRestorer()
            .focusGroup(),
        verticalArrangement = Arrangement.spacedBy(20.dp),
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 12.dp),
    ) {
        item { SectionTitle("Library sources", "One account per source. Libraries are read-only and combined on your shelf.") }
        // CWA keeps syncing an existing connection, but new connections are not offered.
        val sources = Source.entries.filter { it != Source.CWA || OFFERS_CWA || state.configurations.any { config -> config.source == Source.CWA } }
        items(sources) { source ->
            val isFirstSource = source == sources.first()
            val config = state.configurations.firstOrNull { it.source == source }
            val buttonModifier = if (isFirstSource && tabFocus != null) {
                Modifier.focusProperties { up = tabFocus }
            } else Modifier
            SettingsPanel {
                Text(source.label(), style = MaterialTheme.typography.titleMedium)
                Text(config?.let { "${it.username.ifBlank { it.accountId }}${if (it.requiresVerification) " · Account verification required" else ""}" } ?: "Not connected", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(onClick = { onConnect(source) }, enabled = !busy, modifier = buttonModifier) { Text(if (config == null) "Connect" else if (config.requiresVerification) "Verify account" else "Replace credentials") }
                    if (config != null) {
                        Button(onClick = { model.enable(source, !config.enabled) }, enabled = !busy, modifier = buttonModifier) { Text(if (config.enabled) "Enabled ✓" else "Disabled") }
                        Button(onClick = { disconnect = source }, enabled = !busy, modifier = buttonModifier) { Text("Disconnect") }
                    }
                }
            }
        }
        item { SectionTitle("Your shelf", "Unknown dates, ratings, and lengths stay at the end of every sort.") }
        item {
            SettingsPanel {
                // Owned Books is offered only when a book is owned; a saved choice returns with the option.
                ChoiceRow("Collection", Collection.entries.filter { it != Collection.OWNED || LibraryRules.offersOwned(state.books) },
                    LibraryRules.collection(state.books, prefs), { it.label() }) { choice -> model.preferences { it.copy(collection = choice) } }
                ChoiceRow("Sort by", Sort.entries, prefs.sort, { it.label() }) { choice -> model.preferences { it.copy(sort = choice) } }
                Button(onClick = { model.preferences { it.copy(reversed = !it.reversed) } }) { Text("Reverse order: ${if (prefs.reversed) "On" else "Off"}") }
                NumberSetting("Books shown", prefs.count, { model.preferences { it.copy(count = stepCount(it.count, -1)) } }, { model.preferences { it.copy(count = stepCount(it.count, 1)) } })
                ChoiceRow("Progress bars", ProgressBars.entries, prefs.progressBars, { it.label() }) { choice -> model.preferences { it.copy(progressBars = choice) } }
                Text("Up to three books from your Hardcover Currently Reading shelf lead Read books and All books.", style = MaterialTheme.typography.bodyMedium)
                ChoiceRow("Font", FontStyle.entries, prefs.fontStyle, { it.label() }) { choice -> model.preferences { it.copy(fontStyle = choice) } }
                ChoiceRow("Date format", DateFormat.entries, prefs.dateFormat, { it.label() }) { choice -> model.preferences { it.copy(dateFormat = choice) } }
                Button(onClick = { model.preferences { it.copy(collection = Collection.ALL, sort = Sort.DATE_READ, reversed = false, count = BOOK_LIMIT, progressBars = ProgressBars.VERTICAL) } }) { Text("Reset shelf choices") }
            }
        }
        item { SectionTitle("Views", "Choose the views in the top bar. Social views use your Hardcover account and followed readers.") }
        item {
            SettingsPanel {
                Destination.entries.filter { it != Destination.SETTINGS }.forEach { destination ->
                    val enabled = destination in prefs.orderedViews
                    // The last visible view stays; disabling its button would strand focus, so it explains instead.
                    val last = enabled && prefs.orderedViews.size == 1
                    Button(onClick = { if (!last) model.preferences { it.copy(enabledViews = if (enabled) it.orderedViews.toSet() - destination else it.orderedViews.toSet() + destination) } }) {
                        Text("${destination.title()}: ${if (last) "Shown (last view)" else if (enabled) "Shown" else "Hidden"}")
                    }
                }
                Button(onClick = { reader = true }) { Text("Comparison reader: ${state.readerName() ?: "Choose reader"}") }
                ChoiceRow("Comparison order", ComparisonOrder.entries, prefs.comparisonOrder, { if (it == ComparisonOrder.RATING) "Top rated" else "Recently read" }) { choice -> model.preferences { it.copy(comparisonOrder = choice) } }
                ChoiceRow("Book Club order", SharedReadsOrder.entries, prefs.sharedReadsOrder, { it.label() }) { choice -> model.preferences { it.copy(sharedReadsOrder = choice) } }
                NumberSetting("Books per reader", prefs.comparisonCount, { model.preferences { it.copy(comparisonCount = stepCount(it.comparisonCount, -1)) } }, { model.preferences { it.copy(comparisonCount = stepCount(it.comparisonCount, 1)) } })
                Button(onClick = { model.preferences { it.copy(showSpoilersForRead = !it.showSpoilersForRead) } }) {
                    Text("Show spoilers for read books: ${if (prefs.showSpoilersForRead) "On" else "Off"}")
                }
                Text("When on, reviews with spoilers open without a reveal step for books you've read on Hardcover. Other spoilers stay hidden.", style = MaterialTheme.typography.bodyMedium)
            }
        }
        item { SectionTitle("Display and appearance", "Start display from the header. A remote press exits; playback stops when the app leaves the screen.") }
        item {
            SettingsPanel {
                ChoiceRow("Appearance", Appearance.entries, prefs.appearance, { it.name.lowercase().replaceFirstChar(Char::uppercase) }) { choice -> model.preferences { it.copy(appearance = choice) } }
                ChoiceRow("Switch views every", listOf(5, 10, 15), prefs.viewMinutes, { "$it minutes" }) { choice -> model.preferences { it.copy(viewMinutes = choice) } }
                ChoiceRow("Stop display after", listOf(30, 60, 120, 0), prefs.sessionMinutes, { if (it == 0) "Until stopped" else "$it minutes" }) { choice -> model.preferences { it.copy(sessionMinutes = choice) } }
                Text("Views in display mode", style = MaterialTheme.typography.titleSmall)
                // Independent of the top bar: hiding a view there does not remove it from display mode.
                Destination.entries.filter { it.supportsAmbient }.forEach { destination ->
                    val included = destination in prefs.ambientOrderedViews
                    Button(onClick = { model.preferences { it.copy(ambientViews = if (included) it.ambientOrderedViews.toSet() - destination else it.ambientOrderedViews.toSet() + destination) } }) {
                        Text("${destination.title()}: ${if (included) "Included" else "Left out"}")
                    }
                }
                state.configurations.firstOrNull { it.source == Source.HARDCOVER && it.enabled && it.username.isNotBlank() }?.let { hardcover ->
                    // The choice belongs to the account that turned it on; another account sees it off.
                    val on = prefs.profileQrAccount == hardcover.accountId
                    Button(onClick = { model.preferences { it.copy(profileQrAccount = if (on) null else hardcover.accountId) } }) {
                        Text("Show a QR code for my Hardcover profile: ${if (on) "On" else "Off"}")
                    }
                }
                Text("Books change every minute. My Shelf first shows books you finished on today's date in earlier years. Display mode keeps reviews with spoilers hidden and uses prepared artwork. TalkBack disables automatic presentation.", style = MaterialTheme.typography.bodyMedium)
            }
        }
        item { SectionTitle("Advanced", "Backups, storage inspection, and network diagnostics.") }
        item {
            SettingsPanel {
                Button(
                    onClick = { advancedExpanded = !advancedExpanded },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(if (advancedExpanded) "Hide advanced settings" else "Show advanced settings")
                        Text(if (advancedExpanded) "▲" else "▼")
                    }
                }
                if (advancedExpanded) {
                    SectionTitle("Local storage", "Backups include settings, source configuration, and library snapshots. Credentials, social data, artwork, and diagnostics stay out of exports.")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Button(onClick = onExport, enabled = !busy) { Text("Export backup") }
                        Button(onClick = onImport, enabled = !busy) { Text("Import backup") }
                    }
                    Text("${state.snapshots.sumOf { it.books.size }} source books stored locally · No cloud synchronization", style = MaterialTheme.typography.bodyMedium)

                    SectionTitle("Request status", "Recent sanitized status is kept locally. No analytics or remote crash reporting.")
                    if (state.requests.isEmpty()) {
                        Text("No requests in this session.", style = MaterialTheme.typography.bodyMedium)
                    } else {
                        state.requests.takeLast(20).reversed().forEach { request ->
                            FocusableParagraph("${request.service} · ${request.status} · ${request.durationMs} ms")
                        }
                    }
                }
            }
        }
        item { Spacer(Modifier.height(12.dp)) }
    }
    disconnect?.let { source -> ConfirmationDialog("Disconnect ${source.label()}?", "Remove this account's credentials, local snapshot, and protected artwork from this device.", "Disconnect", busy, { model.disconnect(source); disconnect = null }, { disconnect = null }) }
    if (reader) ReaderDialog(state, model) { reader = false }
}

/** Moves a book count to the next multiple of five in [direction], within 5 to [BOOK_LIMIT]. */
internal fun stepCount(value: Int, direction: Int): Int {
    val next = if (direction > 0) (value / 5 + 1) * 5 else ((value - 1) / 5) * 5
    return next.coerceIn(5, BOOK_LIMIT)
}

@Composable
private fun NumberSetting(label: String, value: Int, decrease: () -> Unit, increase: () -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("$label: $value (max $BOOK_LIMIT)", Modifier.weight(1f))
        // The buttons stay enabled at the limits, because disabling the focused button would move focus.
        Button(onClick = decrease, modifier = Modifier.semantics { contentDescription = "Decrease $label" }) { Text("−") }
        Button(onClick = increase, modifier = Modifier.semantics { contentDescription = "Increase $label" }) { Text("+") }
    }
}

@Composable
private fun <T> ChoiceRow(title: String, choices: List<T>, selected: T, label: (T) -> String, choose: (T) -> Unit) {
    Text(title, style = MaterialTheme.typography.titleSmall)
    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(4.dp)) {
        items(choices) { choice ->
            Button(onClick = { choose(choice) }) { Text("${label(choice)}${if (choice == selected) " ✓" else ""}") }
        }
    }
}

@Composable
private fun SettingsPanel(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface, RoundedCornerShape(16.dp)).padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp), content = content)
}

@Composable
private fun SectionTitle(title: String, description: String) {
    Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, style = MaterialTheme.typography.titleLarge)
        Text(description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun CredentialDialog(source: Source, configuration: SourceConfiguration?, busy: Boolean, model: BookwormsViewModel, dismiss: () -> Unit) {
    if (source == Source.HARDCOVER) {
        HardcoverCredentialDialog(busy, model, dismiss)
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
internal fun ReaderDialog(state: LibraryState, model: BookwormsViewModel, dismiss: () -> Unit) {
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
                !configuration.enabled -> "Enable Hardcover in Library sources to load readers you follow."
                configuration.requiresVerification -> "Verify your Hardcover account in Library sources to load readers you follow."
                state.social?.followingSyncedAt?.let { it > 0 } == true -> "No followed readers are available. Follow a reader on Hardcover, then refresh."
                else -> "Refresh to load readers you follow."
            }
            Text(status, style = MaterialTheme.typography.bodyLarge, color = if (errors.isNotEmpty() && !state.isRefreshing) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
        }
        readers.forEachIndexed { index, reader ->
            Button(onClick = { model.preferences { it.copy(readerId = reader.id) }; dismiss() }, scale = ButtonDefaults.scale(focusedScale = 1f), modifier = Modifier.fillMaxWidth().then(if (index == 0) Modifier.focusRequester(initialFocus) else Modifier)) {
                Text("${reader.name} · @${reader.username}${if (reader.id == state.preferences.readerId) " ✓" else ""}", maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        Button(onClick = dismiss, modifier = if (readers.isEmpty()) Modifier.focusRequester(initialFocus) else Modifier) { Text("Cancel") }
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
internal fun MessageDialog(message: String, dismiss: () -> Unit, action: Pair<String, () -> Unit>? = null) {
    val focus = remember { FocusRequester() }
    TvDialog(dismiss) {
        Text("Bookworms", style = MaterialTheme.typography.headlineSmall)
        Text(message, style = MaterialTheme.typography.bodyLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            action?.let { (label, act) -> Button(onClick = act, modifier = Modifier.focusRequester(focus)) { Text(label) } }
            Button(onClick = dismiss, modifier = if (action == null) Modifier.focusRequester(focus) else Modifier) { Text("Close") }
        }
    }
    LaunchedEffect(Unit) { focus.requestFocus() }
}

@Composable
internal fun TvDialog(dismiss: () -> Unit, scrollResetKey: Any? = Unit, content: @Composable ColumnScope.() -> Unit) {
    val density = LocalDensity.current
    val maximumHeight = with(density) { LocalWindowInfo.current.containerSize.height.toDp() } - 64.dp
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface, LocalDensity provides density) {
            Column(Modifier.fillMaxWidth(.86f).widthIn(max = 820.dp).heightIn(max = maximumHeight).background(MaterialTheme.colorScheme.surface, RoundedCornerShape(20.dp)).padding(24.dp)) {
                remember(scrollResetKey) { androidx.compose.foundation.ScrollState(0) }.let { scroll ->
                    Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(18.dp), content = content)
                }
            }
        }
    }
}

/**
 * Moves focus to [requester] once per [key], after this dialog's window gains focus. A request made
 * before then is replaced when Android focuses the window and Compose picks its own first item.
 * Call it inside the dialog's content so the window focus belongs to the dialog.
 */
@Composable
internal fun InitialDialogFocus(key: Any?, requester: FocusRequester) {
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    var placed by remember(key) { mutableStateOf(false) }
    LaunchedEffect(key, windowFocused) {
        if (windowFocused && !placed) {
            withFrameNanos { }
            placed = runCatching { requester.requestFocus() }.isSuccess
        }
    }
}

internal fun Source.label() = if (this == Source.HARDCOVER) "Hardcover" else "Calibre-Web Automated"
