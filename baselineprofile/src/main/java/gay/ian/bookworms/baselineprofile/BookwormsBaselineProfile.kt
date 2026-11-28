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

/**
 * Captures launch to the example profile's shelf, remote browsing, details, Year in Review, and
 * views opened from the drawer, without credentials. The release build must bundle the example
 * profile, the only library the app shows without a sign-in.
 */
@RunWith(AndroidJUnit4::class)
class BookwormsBaselineProfile {
    @get:Rule val rule = BaselineProfileRule()

    @Test fun startup() = rule.collect(
        packageName = BOOKWORMS,
        includeInStartupProfile = true,
    ) {
        pressHome()
        launchBookworms()
        // A reader's own library opens on its shelf, so startup includes drawing one.
        openExample()
    }

    @Test fun browseAndOpenDetails() = rule.collect(packageName = BOOKWORMS) {
        pressHome()
        launchBookworms()
        openExample()
        browseShelf()
        openView("Year in Review", By.text("Books read"))
    }

    @Test fun openViewsFromTheDrawer() = rule.collect(packageName = BOOKWORMS) {
        pressHome()
        launchBookworms()
        // The example profile's drawer has no social views, so this journey opens them without a
        // library, on their empty states.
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
 * The example profile's shorter drawer keeps My Shelf and Year in Review at the same places.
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

/** Launches the app; a fresh install's welcome closes with Back, which leaves the empty My Shelf. */
internal fun MacrobenchmarkScope.launchBookworms() {
    // A TV-only application deliberately has no phone/tablet LAUNCHER activity.
    startActivityAndWait(Intent(Intent.ACTION_MAIN).setClassName(BOOKWORMS, "$BOOKWORMS.MainActivity")
        .addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER))
    if (device.wait(Until.hasObject(By.text("Welcome to Bookworms")), 1_500)) {
        device.pressBack()
        check(device.wait(Until.gone(By.text("Welcome to Bookworms")), 5_000)) { "Welcome popup did not close" }
    }
    device.waitForIdle()
}

/**
 * Opens the example profile with the empty My Shelf's View example profile, which has focus after
 * launch, and waits for its shelf. It shows only in memory, so each launch opens it again.
 */
internal fun MacrobenchmarkScope.openExample() {
    check(device.wait(Until.hasObject(By.text("View example profile")), 5_000)) { "The build doesn't bundle the example profile" }
    device.pressDPadCenter()
    // UiAutomator reads the accessibility tree, which leaves out the Example profile label, so the
    // shelf replacing the button shows that the example opened.
    check(device.wait(Until.gone(By.text("View example profile")), 10_000)) { "The example profile did not open" }
    // The first opening downloads the shelf's covers; the shelf draws them once they're prepared.
    check(device.wait(Until.gone(By.text("Preparing covers…")), 60_000)) { "The example's covers weren't prepared" }
    device.waitForIdle()
}

/** From the example's first cover, moves along the shelf, opens details, scrolls them, and goes back. */
internal fun MacrobenchmarkScope.browseShelf() {
    repeat(4) { device.pressDPadRight(); device.waitForIdle() }
    device.pressDPadCenter()
    check(device.wait(Until.hasObject(By.text("Back to shelf")), 5_000)) { "Remote did not open book details" }
    device.pressDPadRight()
    repeat(4) { device.pressDPadDown(); device.waitForIdle() }
    device.pressBack()
    check(device.wait(Until.gone(By.text("Back to shelf")), 5_000))
}
