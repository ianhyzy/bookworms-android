package gay.ian.bookworms.baselineprofile

import android.content.Intent
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

internal const val BOOKWORMS = "gay.ian.bookworms"

/** Capture actual sample-library launch, remote browsing and details without credentials. */
@RunWith(AndroidJUnit4::class)
class BookwormsBaselineProfile {
    @get:Rule val rule = BaselineProfileRule()

    @Test fun startup() = rule.collect(
        packageName = BOOKWORMS,
        includeInStartupProfile = true,
    ) {
        pressHome()
        launchBookworms()
    }

    @Test fun browseAndOpenDetails() = rule.collect(packageName = BOOKWORMS) {
        pressHome()
        launchBookworms()
        browseShelf()
    }
}

internal fun MacrobenchmarkScope.launchBookworms() {
    // A TV-only application deliberately has no phone/tablet LAUNCHER activity.
    startActivityAndWait(Intent(Intent.ACTION_MAIN).setClassName(BOOKWORMS, "$BOOKWORMS.MainActivity")
        .addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER))
    // A fresh install opens the welcome popup over the shelf, focused on Connect Hardcover. UI Automator
    // reads only the active window, so the shelf behind the popup is invisible until it closes.
    val welcome = By.text("Explore the sample library")
    check(device.wait(Until.hasObject(By.descContains("Open details")), 10_000) || device.hasObject(welcome)) { "Sample shelf did not open" }
    if (device.wait(Until.hasObject(welcome), 2_000)) {
        // Choosing the sample library with the remote completes the welcome, so later launches skip it.
        device.pressDPadDown()
        device.pressDPadCenter()
        check(device.wait(Until.gone(welcome), 5_000)) { "Welcome popup did not close" }
        check(device.wait(Until.hasObject(By.descContains("Open details")), 5_000)) { "Sample shelf did not open" }
    }
    device.waitForIdle()
}

internal fun MacrobenchmarkScope.browseShelf() {
    device.pressDPadRight()
    device.pressDPadDown()
    repeat(4) { device.pressDPadRight(); device.waitForIdle() }
    device.pressDPadCenter()
    check(device.wait(Until.hasObject(By.text("Back to shelf")), 5_000)) { "Remote did not open book details" }
    device.pressDPadRight()
    repeat(4) { device.pressDPadDown(); device.waitForIdle() }
    device.pressBack()
    check(device.wait(Until.gone(By.text("Back to shelf")), 5_000))
}
