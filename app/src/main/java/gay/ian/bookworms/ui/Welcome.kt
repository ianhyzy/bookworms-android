@file:OptIn(androidx.tv.material3.ExperimentalTvMaterial3Api::class)

package gay.ian.bookworms.ui

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import androidx.tv.material3.*

/** First-launch stages: the two choices, then shelf preparation after Hardcover connects. */
internal enum class WelcomeStage { CHOICES, PREPARING }

/**
 * Opens on a first launch without a saved account, snapshot or completed welcome. Back from the
 * choices closes it without completing, so it returns next launch; Back while preparing completes it.
 */
@Composable
internal fun WelcomeDialog(stage: WelcomeStage, connect: () -> Unit, explore: () -> Unit, dismiss: () -> Unit) {
    val focus = remember { FocusRequester() }
    TvDialog(dismiss = dismiss, scrollResetKey = stage) {
        when (stage) {
            WelcomeStage.CHOICES -> {
                Text("Welcome to Bookworms", style = MaterialTheme.typography.headlineSmall)
                FocusableParagraph("Connect your Hardcover account to show your library, reading year, and the readers you follow on your TV. Bookworms only reads your account.")
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(onClick = connect, modifier = Modifier.focusRequester(focus)) { Text("Connect Hardcover") }
                    Button(onClick = explore) { Text("Explore the sample library") }
                }
            }
            WelcomeStage.PREPARING -> {
                Text("Preparing the shelf", style = MaterialTheme.typography.headlineSmall)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    LoadingSpinner(Modifier.size(28.dp))
                    Text("Loading covers and arranging your books…", style = MaterialTheme.typography.bodyLarge)
                }
                Button(onClick = dismiss, modifier = Modifier.focusRequester(focus)) { Text("Continue in the background") }
            }
        }
        InitialDialogFocus(stage, focus)
    }
}
