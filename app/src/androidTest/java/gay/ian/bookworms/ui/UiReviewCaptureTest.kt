package gay.ian.bookworms.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Optional visual review with fictional accounts by default and no device network or credential access.
 * An explicit privateFixtureRunId instead loads a host-prepared, credential-free local snapshot.
 * Run this class with instrumentation argument captureUiReview=true; [ReviewSession] describes
 * where the captures go.
 */
@RunWith(AndroidJUnit4::class)
class UiReviewCaptureTest {
    // Queue composition continuations when background preparation returns to the test UI.
    // JUnit reads rules only through public getters.
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun captureEveryScreenForVisualReview() {
        assumeTrue("Enable this optional capture with captureUiReview=true", InstrumentationRegistry.getArguments().getString("captureUiReview") == "true")
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        val privateRunId = InstrumentationRegistry.getArguments().getString("privateFixtureRunId")
        if (privateRunId != null) PrivateLibraryReview(compose, device, privateRunId).capture()
        else FictionalLibraryReview(compose, device).capture()
    }
}
