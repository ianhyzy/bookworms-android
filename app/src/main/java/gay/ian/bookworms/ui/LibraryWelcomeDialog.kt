@file:OptIn(androidx.tv.material3.ExperimentalTvMaterial3Api::class)

package gay.ian.bookworms.ui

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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Button
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import gay.ian.bookworms.R

internal enum class WelcomeStage { CHOICES, CONNECTION, PREPARATION }

/**
 * First-launch welcome popup: offers Connect Hardcover and, in builds with the example profile,
 * View example profile. Connecting uses the Hardcover connection card, showing connection progress
 * when approved. Once connected, or while the example profile opens, it shows "Preparing the shelf"
 * until covers and shelf are prepared. A profile that can't be read returns to the choices.
 */
@Composable
internal fun LibraryWelcomeDialog(
    isLibraryReady: Boolean,
    model: BookwormsViewModel,
    busy: Boolean,
    onComplete: () -> Unit,
    onDismiss: () -> Unit,
) {
    var stage by remember { mutableStateOf(WelcomeStage.CHOICES) }
    val connectFocus = remember { FocusRequester() }
    val exampleFocus = remember { FocusRequester() }
    val state by model.library.collectAsStateWithLifecycle()
    val openingExample by model.openingExample.collectAsStateWithLifecycle()
    val exampleFailed by model.exampleFailed.collectAsStateWithLifecycle()
    val failed = exampleFailed == ExampleEntry.WELCOME
    // Set from View example profile until its read ends: the empty shelf counts as ready meanwhile.
    var awaitingExample by remember { mutableStateOf(false) }

    /** Back from each stage; the dialog's window receives Back, so this is its only handler. */
    fun back() {
        when (stage) {
            WelcomeStage.CHOICES -> onDismiss()
            WelcomeStage.CONNECTION -> {
                // The sign-in card stays composed while it fades out, so polling stops here, not when it leaves.
                model.cancelHardcoverLink()
                stage = WelcomeStage.CHOICES
            }
            WelcomeStage.PREPARATION -> onComplete()
        }
    }

    LaunchedEffect(awaitingExample, openingExample) {
        if (awaitingExample && openingExample == null) {
            awaitingExample = false
            if (model.exampleFailed.value == ExampleEntry.WELCOME) stage = WelcomeStage.CHOICES
        }
    }
    // When in PREPARATION, watch for library and artwork readiness to finish automatically.
    LaunchedEffect(stage, isLibraryReady, awaitingExample) {
        if (stage == WelcomeStage.PREPARATION && isLibraryReady && !awaitingExample) {
            onComplete()
        }
    }

    TvDialog(dismiss = ::back) {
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
                            busy = busy,
                            connectFocus = connectFocus,
                            exampleFocus = exampleFocus,
                            offersExample = state.offersExample,
                            exampleFailed = failed,
                            onConnect = { stage = WelcomeStage.CONNECTION },
                            onShowExample = {
                                model.showExample(ExampleEntry.WELCOME)
                                awaitingExample = true
                                stage = WelcomeStage.PREPARATION
                            },
                        )
                    }
                    WelcomeStage.CONNECTION -> {
                        HardcoverLinkContent(
                            busy = busy,
                            reverify = false,
                            model = model,
                            onConnected = { stage = WelcomeStage.PREPARATION },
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
    busy: Boolean,
    connectFocus: FocusRequester,
    exampleFocus: FocusRequester,
    offersExample: Boolean,
    exampleFailed: Boolean,
    onConnect: () -> Unit,
    onShowExample: () -> Unit,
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
            modifier = Modifier.padding(bottom = 8.dp),
        )
        Column(
            verticalArrangement = Arrangement.spacedBy(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Button(
                onClick = onConnect,
                enabled = !busy,
                modifier = Modifier
                    .focusRequester(connectFocus)
                    .testTag("welcome-connect-hardcover")
                    .focusProperties {
                        down = if (offersExample) exampleFocus else FocusRequester.Cancel
                        up = FocusRequester.Cancel
                        left = FocusRequester.Cancel
                        right = FocusRequester.Cancel
                    },
            ) {
                Text(stringResource(R.string.welcome_connect_hardcover))
            }
            if (offersExample) Button(
                onClick = onShowExample,
                enabled = !busy,
                modifier = Modifier
                    .focusRequester(exampleFocus)
                    .testTag("welcome-example-profile")
                    .focusProperties {
                        up = connectFocus
                        down = FocusRequester.Cancel
                        left = FocusRequester.Cancel
                        right = FocusRequester.Cancel
                    },
            ) {
                Text(stringResource(R.string.welcome_example_profile))
            }
        }
        if (exampleFailed) Text(
            stringResource(R.string.example_profile_failed),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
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
