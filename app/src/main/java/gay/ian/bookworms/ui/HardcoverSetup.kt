@file:OptIn(androidx.tv.material3.ExperimentalTvMaterial3Api::class)

package gay.ian.bookworms.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Button
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import gay.ian.bookworms.R

/** Keeps setup readable before opening the system keyboard for a private token. */
@Composable
internal fun HardcoverCredentialDialog(busy: Boolean, model: BookwormsViewModel, dismiss: () -> Unit) {
    var enteringToken by remember { mutableStateOf(false) }
    // Secrets never enter saved instance state, URLs, or the QR resource.
    var token by remember { mutableStateOf("") }
    var visible by remember { mutableStateOf(false) }
    val initialFocus = remember { FocusRequester() }

    TvDialog(dismiss = { if (!busy) dismiss() }, scrollResetKey = enteringToken) {
        Text(stringResource(if (enteringToken) R.string.hardcover_entry_title else R.string.hardcover_setup_title), style = MaterialTheme.typography.headlineSmall)
        if (!enteringToken) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                Column(Modifier.width(180.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Image(
                        painterResource(R.drawable.hardcover_api_qr),
                        contentDescription = stringResource(R.string.hardcover_qr_description),
                        modifier = Modifier.size(180.dp),
                    )
                    Text("hardcover.app/account/api", style = MaterialTheme.typography.bodyMedium)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    FocusableParagraph(stringResource(R.string.hardcover_create_help), Modifier.focusRequester(initialFocus).testTag("hardcover-create-help"))
                    HardcoverScopes()
                    FocusableParagraph(stringResource(R.string.hardcover_scope_help))
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(onClick = { enteringToken = true }) { Text(stringResource(R.string.hardcover_enter_token)) }
                Button(onClick = dismiss) { Text("Cancel") }
            }
        } else {
            FocusableParagraph(stringResource(R.string.hardcover_phone_help), Modifier.focusRequester(initialFocus).testTag("hardcover-phone-help"))
            FocusableParagraph(stringResource(R.string.hardcover_paste_help), Modifier.testTag("hardcover-paste-help"))
            NativeTextField("Personal access token", token, { token = it }, password = !visible)
            Text(stringResource(R.string.hardcover_token_help), style = MaterialTheme.typography.bodyMedium)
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
