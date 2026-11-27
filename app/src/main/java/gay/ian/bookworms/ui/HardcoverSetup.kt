@file:OptIn(androidx.tv.material3.ExperimentalTvMaterial3Api::class)

package gay.ian.bookworms.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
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
 * Connects Hardcover with a hardcover.app/link code, the only way to sign in, as on tvOS.
 * `reverify` explains that the saved login needs signing in again.
 */
@Composable
internal fun HardcoverCredentialDialog(busy: Boolean, reverify: Boolean, model: BookwormsViewModel, dismiss: () -> Unit) {
    TvDialog(dismiss = { if (!busy) dismiss() }) {
        HardcoverLinkContent(busy = busy, reverify = reverify, model = model, onConnected = dismiss)
    }
}

/**
 * The sign-in card, embeddable inside a dialog or the welcome sheet: instructions, the link code,
 * and status on the left, a large QR code on the right that opens Hardcover's link page, with the
 * code filled in when Hardcover provides that page. It has no Cancel button; Back closes it. New
 * code stays mounted, so a new code never removes the focused control. Once Hardcover approves,
 * the card shows the connection progress.
 */
@Composable
internal fun HardcoverLinkContent(
    busy: Boolean,
    reverify: Boolean,
    model: BookwormsViewModel,
    onConnected: () -> Unit,
) {
    val link by model.link.collectAsStateWithLifecycle()
    val connecting = link?.connecting == true
    val initialFocus = remember { FocusRequester() }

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
                    Modifier.focusRequester(initialFocus).testTag("hardcover-instructions"),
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
                Button(
                    onClick = { model.startHardcoverLink(onConnected) },
                    enabled = !busy,
                    modifier = Modifier.testTag("hardcover-new-code"),
                ) {
                    Text(stringResource(R.string.hardcover_new_code))
                }
            }
            Box(
                Modifier
                    .background(Color.White, RoundedCornerShape(16.dp))
                    .padding(12.dp)
                    .testTag("hardcover-link-qr")
            ) {
                // A prefilled page saves typing the code; until Hardcover offers one, the code opens the plain link page.
                link?.pageUrl?.let { QrCode(it, stringResource(R.string.hardcover_link_code_qr_description), Modifier.size(200.dp)) }
                    ?: QrCode(HARDCOVER_LINK_PAGE, stringResource(R.string.hardcover_link_qr_description), Modifier.size(200.dp))
            }
        }
        LaunchedEffect(Unit) { initialFocus.requestFocus() }
    }
}
