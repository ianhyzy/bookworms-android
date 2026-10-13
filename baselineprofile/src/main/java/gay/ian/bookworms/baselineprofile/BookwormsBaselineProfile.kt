package gay.ian.bookworms.baselineprofile

import android.content.Intent
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

internal const val BOOKWORMS = "gay.ian.bookworms"

/** Capture actual sample-library launch, remote browsing, details, and view changes without credentials. */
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

    @Test fun openViewsFromTheDrawer() = rule.collect(packageName = BOOKWORMS) {
        pressHome()
        launchBookworms()
        // Each view's default order labels its option button, followed by a menu arrow.
        openView("Compare Shelves", By.textStartsWith("Top rated · All time"))
        openView("Book Club", By.textStartsWith("Rating agreement"))
    }
}

private val DRAWER = listOf("My Shelf", "Year in Review", "Feed", "Compare Shelves", "Book Club", "Friends' Picks", "Ambient", "Settings")

/**
 * Moves Left into the drawer, Up to its first item, Down to `title`, and selects it, then waits for
 * `shown` and browses the first covers. UiAutomator's cached tree does not follow Compose focus, so
 * the journey counts presses instead of reading focus; extra presses at an edge change nothing.
 */
internal fun MacrobenchmarkScope.openView(title: String, shown: BySelector) {
    repeat(6) { device.pressDPadLeft(); device.waitForIdle() }
    repeat(DRAWER.size) { device.pressDPadUp(); device.waitForIdle() }
    repeat(DRAWER.indexOf(title)) { device.pressDPadDown(); device.waitForIdle() }
    device.pressDPadCenter()
    check(device.wait(Until.hasObject(shown), 5_000)) { "$title did not open" }
    device.waitForIdle()
    repeat(3) { device.pressDPadRight(); device.waitForIdle() }
}

internal fun MacrobenchmarkScope.launchBookworms() {
    // A TV-only application deliberately has no phone/tablet LAUNCHER activity.
    startActivityAndWait(Intent(Intent.ACTION_MAIN).setClassName(BOOKWORMS, "$BOOKWORMS.MainActivity")
        .addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER))
    // A fresh install opens the welcome popup once, as the library loads; Back keeps the sample.
    if (device.wait(Until.hasObject(By.text("Welcome to Bookworms")), 1_500)) {
        device.pressBack()
        check(device.wait(Until.gone(By.text("Welcome to Bookworms")), 5_000)) { "Welcome popup did not close" }
    } else if (device.wait(Until.hasObject(By.text("Sign in to Hardcover")), 1_500)) {
        device.pressBack()
        check(device.wait(Until.gone(By.text("Sign in to Hardcover")), 5_000)) { "Sign-in card did not close" }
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
