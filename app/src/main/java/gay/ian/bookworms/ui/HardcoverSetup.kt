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
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Button
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import gay.ian.bookworms.R
import gay.ian.bookworms.domain.DeviceAuth
import gay.ian.bookworms.domain.OAuthPollResult
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/** Keeps setup readable before opening the system keyboard for a private token. */
@Composable
internal fun HardcoverCredentialDialog(busy: Boolean, model: BookwormsViewModel, dismiss: () -> Unit) {
    var enteringToken by remember { mutableStateOf(false) }
    var deviceAuth by remember { mutableStateOf<DeviceAuth?>(null) }
    var deviceAuthLoading by remember { mutableStateOf(false) }
    var deviceAuthError by remember { mutableStateOf<String?>(null) }
    var refreshAuthKey by remember { mutableIntStateOf(0) }

    // Secrets never enter saved instance state, URLs, or the QR resource.
    var token by remember { mutableStateOf("") }
    var visible by remember { mutableStateOf(false) }
    val initialFocus = remember { FocusRequester() }

    LaunchedEffect(refreshAuthKey, enteringToken) {
        if (!enteringToken) {
            deviceAuthLoading = true
            deviceAuthError = null
            try {
                deviceAuth = model.requestHardcoverDeviceAuth()
            } catch (e: Exception) {
                deviceAuthError = e.message ?: "Could not request authorization code."
            } finally {
                deviceAuthLoading = false
            }
        }
    }

    LaunchedEffect(deviceAuth) {
        val auth = deviceAuth ?: return@LaunchedEffect
        var intervalSeconds = auth.interval.coerceAtLeast(3)
        while (isActive) {
            delay(intervalSeconds * 1000L)
            when (val result = model.pollHardcoverDeviceToken(auth.deviceCode)) {
                is OAuthPollResult.Success -> {
                    model.hardcoverOAuth(result.tokens, dismiss)
                    break
                }
                is OAuthPollResult.Pending -> {
                    // Continue waiting
                }
                is OAuthPollResult.SlowDown -> {
                    intervalSeconds = result.intervalSeconds.coerceAtLeast(intervalSeconds + 5)
                }
                is OAuthPollResult.AccessDenied -> {
                    deviceAuthError = "Authorization was denied on your device."
                    break
                }
                is OAuthPollResult.ExpiredToken -> {
                    // An expired code is replaced at once rather than left for the reader to renew.
                    deviceAuth = null
                    refreshAuthKey++
                    break
                }
                is OAuthPollResult.Error -> {
                    deviceAuthError = result.message
                    break
                }
            }
        }
    }

    TvDialog(dismiss = { if (!busy) dismiss() }, scrollResetKey = enteringToken) {
        Text(stringResource(if (enteringToken) R.string.hardcover_entry_title else R.string.hardcover_setup_title), style = MaterialTheme.typography.headlineSmall)
        if (!enteringToken) {
            if (deviceAuthLoading && deviceAuth == null) {
                Column(
                    Modifier.fillMaxWidth().height(220.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    LoadingSpinner(Modifier.size(36.dp), strokeWidth = 3.dp)
                    Spacer(Modifier.height(16.dp))
                    Text("Requesting authorization code from Hardcover…", style = MaterialTheme.typography.bodyLarge)
                }
            } else if (deviceAuthError != null && deviceAuth == null) {
                Column(Modifier.fillMaxWidth().padding(vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(deviceAuthError ?: "Failed to connect.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Button(onClick = { refreshAuthKey++ }) { Text("Get link code") }
                        Button(onClick = { enteringToken = true }) { Text(stringResource(R.string.hardcover_enter_token)) }
                        Button(onClick = dismiss) { Text("Cancel") }
                    }
                }
            } else {
                val auth = deviceAuth
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                    Column(Modifier.width(180.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        val qrBitmap = auth?.let { rememberQrBitmap(it.verificationUriComplete, sizePx = 360) }
                        if (qrBitmap != null) {
                            Image(
                                bitmap = qrBitmap,
                                contentDescription = stringResource(R.string.hardcover_qr_description),
                                modifier = Modifier.size(180.dp).border(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.2f), RoundedCornerShape(8.dp)),
                            )
                        } else {
                            Image(
                                painterResource(R.drawable.hardcover_api_qr),
                                contentDescription = stringResource(R.string.hardcover_qr_description),
                                modifier = Modifier.size(180.dp),
                            )
                        }
                        Text("hardcover.app/link", style = MaterialTheme.typography.bodyMedium)
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        FocusableParagraph(
                            stringResource(R.string.hardcover_create_help),
                            Modifier.focusRequester(initialFocus).testTag("hardcover-create-help"),
                        )
                        if (auth != null) {
                            Box(
                                modifier = Modifier
                                    .border(2.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(8.dp))
                                    .padding(horizontal = 20.dp, vertical = 8.dp),
                            ) {
                                Text(
                                    text = auth.userCode,
                                    style = MaterialTheme.typography.headlineLarge.copy(
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = 4.sp,
                                    ),
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                            }
                            if (busy) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f), RoundedCornerShape(8.dp))
                                        .padding(10.dp),
                                ) {
                                    LoadingSpinner(Modifier.size(22.dp), strokeWidth = 2.5.dp)
                                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(
                                            "Authorization approved!",
                                            style = MaterialTheme.typography.titleSmall,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                        Text(
                                            "Connecting and downloading your library & covers…",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurface,
                                        )
                                    }
                                }
                            } else if (deviceAuthError != null) {
                                Text(
                                    deviceAuthError!!,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            } else {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.padding(vertical = 4.dp),
                                ) {
                                    LoadingSpinner(Modifier.size(16.dp), strokeWidth = 2.dp)
                                    Text(
                                        "Waiting for authorization on your device…",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                        HardcoverScopes()
                        FocusableParagraph(stringResource(R.string.hardcover_scope_help))
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    // A failed or rejected connection retries with a fresh link code; otherwise New code replaces the shown one.
                    Button(onClick = { deviceAuth = null; refreshAuthKey++ }, enabled = !busy && !deviceAuthLoading) {
                        Text(if (deviceAuthError != null) "Get link code" else "New code")
                    }
                    Button(onClick = { enteringToken = true }, enabled = !busy) { Text(stringResource(R.string.hardcover_enter_token)) }
                    Button(onClick = dismiss, enabled = !busy) { Text("Cancel") }
                }
            }
        } else {
            FocusableParagraph(stringResource(R.string.hardcover_phone_help), Modifier.focusRequester(initialFocus).testTag("hardcover-phone-help"))
            FocusableParagraph(stringResource(R.string.hardcover_paste_help), Modifier.testTag("hardcover-paste-help"))
            NativeTextField("Personal access token", token, { token = it }, password = !visible)
            Text(stringResource(R.string.hardcover_token_help), style = MaterialTheme.typography.bodyMedium)
            if (busy) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f), RoundedCornerShape(8.dp))
                        .padding(10.dp),
                ) {
                    LoadingSpinner(Modifier.size(20.dp), strokeWidth = 2.5.dp)
                    Text("Verifying token and syncing your library…", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(onClick = { visible = !visible }, enabled = !busy) { Text(if (visible) "Hide secret" else "Show secret") }
                Button(onClick = {
                    val submitted = token.trim()
                    token = ""
                    visible = false
                    model.hardcover(submitted, dismiss)
                }, enabled = !busy && token.isNotBlank()) { Text(if (busy) "Verifying…" else "Verify and connect") }
                Button(onClick = dismiss, enabled = !busy) { Text("Cancel") }
            }
            Button(onClick = { enteringToken = false; visible = false }, enabled = !busy) { Text(stringResource(R.string.hardcover_setup_instructions)) }
        }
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
