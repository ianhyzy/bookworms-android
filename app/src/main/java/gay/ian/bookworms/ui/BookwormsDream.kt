package gay.ian.bookworms.ui

import android.service.dreams.DreamService
import androidx.compose.runtime.*
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.font.FontFamily
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.darkColorScheme
import gay.ian.bookworms.BookwormsApplication
import gay.ian.bookworms.domain.FontStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate

/**
 * The system screensaver: the ambient presentation of the saved library, started by the TV's own
 * idle timer. It reads only saved snapshots and prepared covers, so it makes no network requests.
 * Any remote press ends it, because the dream is not interactive. The TV's power settings, not the
 * app's session length, decide how long it runs.
 *
 * DreamService is not a lifecycle owner, so this class supplies the lifecycle and saved-state
 * owners Compose requires.
 */
class BookwormsDream : DreamService(), LifecycleOwner, SavedStateRegistryOwner {
    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedState = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val savedStateRegistry: SavedStateRegistry get() = savedState.savedStateRegistry

    override fun onCreate() {
        super.onCreate()
        savedState.performRestore(null)
        lifecycleRegistry.currentState = Lifecycle.State.CREATED
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        isInteractive = false
        isFullscreen = true
        isScreenBright = true
        val container = (application as BookwormsApplication).container
        val view = ComposeView(this).apply {
            setViewTreeLifecycleOwner(this@BookwormsDream)
            setViewTreeSavedStateRegistryOwner(this@BookwormsDream)
            setContent {
                val accessibility = rememberAccessibilityPreferences()
                LaunchedEffect(accessibility.talkBack) { if (accessibility.talkBack) finish() }
                LaunchedEffect(Unit) { container.repository.initialize(prepareArtwork = false) }
                val library by container.repository.state.collectAsStateWithLifecycle()
                // The TV's timers end the dream, so the in-app session limit does not apply.
                val state = library.copy(preferences = library.preferences.copy(sessionMinutes = 0))
                // Read once, so a dream that runs past midnight keeps its on-this-day books.
                val today = remember { LocalDate.now() }
                val preparation = remember(library.books, library.social, library.preferences, today) { Any() }
                val data by produceState(DisplayCollections(), preparation) {
                    value = withContext(Dispatchers.Default) { library.displayCollections(preparation, today) }
                }
                val collectionsReady = data.preparedFor === preparation
                val canDisplay = data.canDisplayAmbient(library.preferences, library.social)
                LaunchedEffect(library.isLoading, collectionsReady, canDisplay) {
                    if (!library.isLoading && collectionsReady && !canDisplay) finish()
                }
                val typography = MaterialTheme.typography.let { if (library.preferences.font == FontStyle.SERIF) it.withFamily(FontFamily.Serif) else it }
                MaterialTheme(colorScheme = darkColorScheme(), typography = typography) {
                    CompositionLocalProvider(LocalMotionEnabled provides accessibility.animations) {
                        if (!library.isLoading && collectionsReady && !accessibility.talkBack && canDisplay) {
                            AmbientDisplay(state, data, container.artwork, ::finish)
                        }
                    }
                }
            }
        }
        setContentView(view)
    }

    override fun onDreamingStarted() {
        super.onDreamingStarted()
        lifecycleRegistry.currentState = Lifecycle.State.RESUMED
    }

    override fun onDreamingStopped() {
        lifecycleRegistry.currentState = Lifecycle.State.CREATED
        super.onDreamingStopped()
    }

    override fun onDestroy() {
        lifecycleRegistry.currentState = Lifecycle.State.DESTROYED
        super.onDestroy()
    }
}
