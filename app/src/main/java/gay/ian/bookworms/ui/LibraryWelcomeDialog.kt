@file:OptIn(androidx.tv.material3.ExperimentalTvMaterial3Api::class)

package gay.ian.bookworms.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Button
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import gay.ian.bookworms.R
import gay.ian.bookworms.domain.LibraryState

internal enum class WelcomeStage { CHOICES, CONNECTION, PREPARATION }

/**
 * First-launch welcome popup: offers "Connect Hardcover" or "Explore sample library".
 * Connecting uses the Hardcover connection card, showing connection progress when approved.
 * Once connected, or when exploring the sample library, shows "Preparing your library" until
 * covers and shelf are prepared.
 */
@Composable
internal fun LibraryWelcomeDialog(
    state: LibraryState,
    isLibraryReady: Boolean,
    model: BookwormsViewModel,
    busy: Boolean,
    onComplete: () -> Unit,
    onDismiss: () -> Unit,
) {
    var stage by remember { mutableStateOf(WelcomeStage.CHOICES) }
    val connectFocus = remember { FocusRequester() }
    val sampleFocus = remember { FocusRequester() }

    BackHandler(enabled = stage == WelcomeStage.CHOICES) { onDismiss() }
    BackHandler(enabled = stage == WelcomeStage.CONNECTION) {
        model.cancelHardcoverLink()
        stage = WelcomeStage.CHOICES
    }
    BackHandler(enabled = stage == WelcomeStage.PREPARATION) { onComplete() }

    // When in PREPARATION, watch for library and artwork readiness to finish automatically.
    LaunchedEffect(stage, isLibraryReady) {
        if (stage == WelcomeStage.PREPARATION && isLibraryReady) {
            onComplete()
        }
    }

    TvDialog(
        dismiss = {
            when (stage) {
                WelcomeStage.CHOICES -> onDismiss()
                WelcomeStage.CONNECTION -> {
                    model.cancelHardcoverLink()
                    stage = WelcomeStage.CHOICES
                }
                WelcomeStage.PREPARATION -> onComplete()
            }
        },
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .testTag("library-welcome"),
            contentAlignment = Alignment.Center,
        ) {
            AnimatedContent(
                targetState = stage,
                transitionSpec = { fadeIn() togetherWith fadeOut() },
                label = "welcomeStage",
            ) { currentStage ->
                when (currentStage) {
                    WelcomeStage.CHOICES -> {
                        WelcomeChoices(
                            isLoading = state.isLoading,
                            busy = busy,
                            connectFocus = connectFocus,
                            sampleFocus = sampleFocus,
                            onConnect = { stage = WelcomeStage.CONNECTION },
                            onExploreSample = { stage = WelcomeStage.PREPARATION },
                        )
                    }
                    WelcomeStage.CONNECTION -> {
                        HardcoverConnectionContent(
                            busy = busy,
                            reverify = false,
                            model = model,
                            onConnected = { stage = WelcomeStage.PREPARATION },
                            onCancel = {
                                model.cancelHardcoverLink()
                                stage = WelcomeStage.CHOICES
                            },
                        )
                    }
                    WelcomeStage.PREPARATION -> {
                        WelcomePreparation()
                    }
                }
            }
        }
    }

    LaunchedEffect(stage) {
        if (stage == WelcomeStage.CHOICES) {
            connectFocus.requestFocus()
        }
    }
}

@Composable
private fun WelcomeChoices(
    isLoading: Boolean,
    busy: Boolean,
    connectFocus: FocusRequester,
    sampleFocus: FocusRequester,
    onConnect: () -> Unit,
    onExploreSample: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        Icon(
            Icons.AutoMirrored.Filled.MenuBook,
            contentDescription = null,
            modifier = Modifier.size(64.dp),
            tint = MaterialTheme.colorScheme.primary,
        )
        Text(
            stringResource(R.string.welcome_title),
            style = MaterialTheme.typography.headlineLarge,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
        )
        Text(
            stringResource(R.string.welcome_subtitle),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(bottom = 8.dp),
        )
        Column(
            verticalArrangement = Arrangement.spacedBy(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Button(
                onClick = onConnect,
                enabled = !busy && !isLoading,
                modifier = Modifier
                    .focusRequester(connectFocus)
                    .testTag("welcome-connect-hardcover")
                    .focusProperties {
                        down = sampleFocus
                        up = FocusRequester.Cancel
                        left = FocusRequester.Cancel
                        right = FocusRequester.Cancel
                    },
            ) {
                Text(stringResource(R.string.welcome_connect_hardcover))
            }
            Button(
                onClick = onExploreSample,
                enabled = !busy && !isLoading,
                modifier = Modifier
                    .focusRequester(sampleFocus)
                    .testTag("welcome-sample-library")
                    .focusProperties {
                        up = connectFocus
                        down = FocusRequester.Cancel
                        left = FocusRequester.Cancel
                        right = FocusRequester.Cancel
                    },
            ) {
                Text(stringResource(R.string.welcome_sample_library))
            }
        }
        if (isLoading) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(top = 8.dp),
            ) {
                BusyIndicator()
                Text(stringResource(R.string.welcome_please_wait), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
private fun WelcomePreparation() {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 40.dp)
            .testTag("welcome-preparing-library"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        BusyIndicator(size = 48.dp)
        Text(
            stringResource(R.string.welcome_preparing_title),
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
        )
        Text(
            stringResource(R.string.welcome_preparing_step1),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Text(
            stringResource(R.string.welcome_preparing_step2),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}
