@file:OptIn(androidx.tv.material3.ExperimentalTvMaterial3Api::class)

package gay.ian.bookworms.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Button
import androidx.tv.material3.MaterialTheme
import gay.ian.bookworms.R

/**
 * Connects Hardcover with a hardcover.app/link code when the device-link client is available,
 * with personal access token entry as a fallback. `reverify` explains that the saved login needs
 * signing in again.
 */
@Composable
internal fun HardcoverCredentialDialog(busy: Boolean, reverify: Boolean, model: BookwormsViewModel, dismiss: () -> Unit) {
    TvDialog(dismiss = { if (!busy) dismiss() }) {
        HardcoverConnectionContent(
            busy = busy,
            reverify = reverify,
            model = model,
            onConnected = dismiss,
            onCancel = dismiss,
        )
    }
}

/**
 * The inner content of the Hardcover connection screen, embeddable inside a dialog or welcome sheet.
 */
@Composable
internal fun HardcoverConnectionContent(
    busy: Boolean,
    reverify: Boolean,
    model: BookwormsViewModel,
    onConnected: () -> Unit,
    onCancel: () -> Unit,
) {
    var usingToken by remember { mutableStateOf(!model.canLink) }
    if (usingToken) {
        HardcoverTokenContent(
            busy = busy,
            model = model,
            onConnected = onConnected,
            onCancel = {
                if (model.canLink) usingToken = false
                else onCancel()
            },
        )
    } else {
        HardcoverLinkContent(
            busy = busy,
            reverify = reverify,
            model = model,
            onConnected = onConnected,
            useToken = {
                model.cancelHardcoverLink()
                usingToken = true
            },
        )
    }
}

/**
 * The sign-in card: instructions, the link code, and status on the left, a large QR code on the
 * right that opens Hardcover's link page, with the code filled in when Hardcover provides that page. It has no Cancel button; Back closes it. Both buttons stay mounted, so a new code never
 * removes the focused control. Once Hardcover approves, the card shows the connection progress.
 */
@Composable
private fun HardcoverLinkContent(
    busy: Boolean,
    reverify: Boolean,
    model: BookwormsViewModel,
    onConnected: () -> Unit,
    useToken: () -> Unit,
) {
    val link by model.link.collectAsStateWithLifecycle()
    val connecting = link?.connecting == true
    val initialFocus = remember { FocusRequester() }
    val newCodeFocus = remember { FocusRequester() }
    val manualEntryFocus = remember { FocusRequester() }

    // Polling lasts only while this content is shown.
    DisposableEffect(Unit) {
        model.startHardcoverLink(onConnected)
        onDispose { model.cancelHardcoverLink() }
    }

    if (connecting) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(vertical = 32.dp, horizontal = 24.dp)
                .testTag("hardcover-connection-progress"),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            BusyIndicator(36.dp)
            Text(
                stringResource(R.string.hardcover_connecting_title),
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.SemiBold,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
            Text(
                link?.status.orEmpty().ifEmpty { stringResource(R.string.hardcover_checking_signin) },
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    } else {
        Text(stringResource(R.string.hardcover_link_title), style = MaterialTheme.typography.headlineSmall)
        if (reverify) Text(stringResource(R.string.hardcover_link_reverify), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(36.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                FocusableParagraph(
                    stringResource(R.string.hardcover_link_instructions),
                    Modifier.weight(1f, fill = false).focusRequester(initialFocus).testTag("hardcover-instructions"),
                )
                link?.userCode?.let { code ->
                    Box(
                        Modifier
                            .width(IntrinsicSize.Max)
                            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = .1f), RoundedCornerShape(14.dp))
                            .padding(horizontal = 16.dp, vertical = 2.dp)
                    ) {
                        FocusableParagraph(
                            code,
                            Modifier.testTag("hardcover-link-code"),
                            MaterialTheme.typography.displaySmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 4.sp,
                            ),
                        )
                    }
                }
                Text(
                    link?.status.orEmpty(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Button(
                        onClick = { model.startHardcoverLink(onConnected) },
                        enabled = !busy,
                        modifier = Modifier
                            .focusRequester(newCodeFocus)
                            .testTag("hardcover-new-code")
                            .focusProperties {
                                right = manualEntryFocus
                                left = FocusRequester.Cancel
                            },
                    ) {
                        Text(stringResource(R.string.hardcover_new_code))
                    }
                    Button(
                        onClick = useToken,
                        enabled = !busy,
                        modifier = Modifier
                            .focusRequester(manualEntryFocus)
                            .testTag("hardcover-manual-entry")
                            .focusProperties {
                                left = newCodeFocus
                                right = FocusRequester.Cancel
                            },
                    ) {
                        Text(stringResource(R.string.hardcover_use_token))
                    }
                }
            }
            Box(
                Modifier
                    .background(Color.White, RoundedCornerShape(16.dp))
                    .padding(12.dp)
                    .testTag("hardcover-token-qr")
            ) {
                // A prefilled page saves typing the code; the bundled code opens the plain link page.
                link?.pageUrl?.let { QrCode(it, stringResource(R.string.hardcover_link_code_qr_description), Modifier.size(200.dp)) }
                    ?: Image(
                        painterResource(R.drawable.hardcover_link_qr),
                        contentDescription = stringResource(R.string.hardcover_link_qr_description),
                        modifier = Modifier.size(200.dp),
                    )
            }
        }
        LaunchedEffect(Unit) { initialFocus.requestFocus() }
    }
}

/** Keeps setup readable before opening the system keyboard for a private token. */
@Composable
private fun HardcoverTokenContent(
    busy: Boolean,
    model: BookwormsViewModel,
    onConnected: () -> Unit,
    onCancel: () -> Unit,
) {
    var enteringToken by remember { mutableStateOf(false) }
    // Secrets never enter saved instance state, URLs, or the QR resource.
    var token by remember { mutableStateOf("") }
    var visible by remember { mutableStateOf(false) }
    val initialFocus = remember { FocusRequester() }

    Text(stringResource(if (enteringToken) R.string.hardcover_entry_title else R.string.hardcover_setup_title), style = MaterialTheme.typography.headlineSmall)
    if (!enteringToken) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            Column(Modifier.width(180.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Image(
                    painterResource(R.drawable.hardcover_api_qr),
                    contentDescription = stringResource(R.string.hardcover_qr_description),
                    modifier = Modifier.size(180.dp),
                )
                Text(stringResource(R.string.hardcover_api_address), style = MaterialTheme.typography.bodyMedium)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                FocusableParagraph(stringResource(R.string.hardcover_create_help), Modifier.focusRequester(initialFocus).testTag("hardcover-create-help"))
                HardcoverScopes()
                FocusableParagraph(stringResource(R.string.hardcover_scope_help))
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = { enteringToken = true }) { Text(stringResource(R.string.hardcover_enter_token)) }
            Button(onClick = onCancel) { Text(stringResource(R.string.hardcover_cancel)) }
        }
    } else {
        FocusableParagraph(stringResource(R.string.hardcover_phone_help), Modifier.focusRequester(initialFocus).testTag("hardcover-phone-help"))
        FocusableParagraph(stringResource(R.string.hardcover_paste_help), Modifier.testTag("hardcover-paste-help"))
        NativeTextField(stringResource(R.string.hardcover_token_field), token, { token = it }, password = !visible)
        Text(stringResource(R.string.hardcover_token_help), style = MaterialTheme.typography.bodyMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = { visible = !visible }, enabled = !busy) { Text(stringResource(if (visible) R.string.hardcover_hide_token else R.string.hardcover_show_token)) }
            Button(onClick = {
                val submitted = token.trim()
                token = ""
                visible = false
                model.hardcover(submitted, onConnected)
            }, enabled = !busy && token.isNotBlank()) { Text(stringResource(if (busy) R.string.hardcover_verifying else R.string.hardcover_verify)) }
            Button(onClick = onCancel, enabled = !busy) { Text(stringResource(R.string.hardcover_cancel)) }
        }
        Button(onClick = { enteringToken = false; visible = false }, enabled = !busy) { Text(stringResource(R.string.hardcover_setup_instructions)) }
    }
    LaunchedEffect(enteringToken) { initialFocus.requestFocus() }
}

@Composable
private fun HardcoverScopes() {
    var focused by remember { mutableStateOf(false) }
    Column(
        Modifier.fillMaxWidth()
            .semantics(mergeDescendants = true) { }
            .border(if (focused) 2.dp else 0.dp, if (focused) MaterialTheme.colorScheme.primary else Color.Transparent, RoundedCornerShape(6.dp))
            .onFocusChanged { focused = it.isFocused }.focusable().padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        listOf("read:me:content", "read:library", "read:catalog:data", "read:social", "read:users").forEach { scope ->
            Text(scope, style = MaterialTheme.typography.bodyLarge)
        }
    }
}
