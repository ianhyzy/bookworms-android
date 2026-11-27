package gay.ian.bookworms.ui

import android.graphics.BitmapFactory
import android.os.Build
import android.util.Log
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * The capture contract that the local runner's `validate_captures` checks, shared by the fictional
 * and private screenshot sequences: one output folder per run and API level, PNGs that are copied
 * to `/sdcard/bookworms-ui-review/[runId/]api-<level>` to survive uninstall, an index, and a
 * `manifest.json` that certifies only a complete sequence.
 */
abstract class ReviewSession {
    protected abstract val compose: ComposeContentTestRule
    protected abstract val device: UiDevice
    private lateinit var output: File
    private lateinit var persistentOutput: String
    private var runId = "manual"
    private val captures = mutableListOf<JSONObject>()

    /**
     * Creates the output folders. A supplied run ID must be new; without one the folder is
     * reused, so a previous completion marker is removed first.
     */
    protected fun startCaptures(requestedId: String?, heading: String) {
        require(requestedId == null || requestedId.matches(Regex("[A-Za-z0-9_-]{1,80}"))) {
            "uiReviewRunId must contain 1–80 letters, digits, underscores, or hyphens"
        }
        runId = requestedId ?: "manual"
        val relativePath = (requestedId?.let { "$it/" } ?: "") + "api-${Build.VERSION.SDK_INT}"
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        output = File(checkNotNull(context.getExternalFilesDir("ui-review")), relativePath)
        persistentOutput = "/sdcard/bookworms-ui-review/$relativePath"
        // UiAutomation executes argument lists directly, so checks use single commands without shell operators.
        if (requestedId != null) {
            check(device.executeShellCommand("ls -d $persistentOutput").trim() != persistentOutput) {
                "Review output already exists; supply a fresh uiReviewRunId: $persistentOutput"
            }
        }
        check(output.isDirectory || output.mkdirs())
        device.executeShellCommand("mkdir -p $persistentOutput")
        check(device.executeShellCommand("stat -c %F $persistentOutput").trim() == "directory") {
            "Could not create review output: $persistentOutput"
        }
        if (requestedId == null) {
            File(output, "manifest.json").delete()
            device.executeShellCommand("rm -f $persistentOutput/manifest.json")
        }
        File(output, "captures.txt").writeText("$heading · Android API ${Build.VERSION.SDK_INT}\n")
    }

    /** Captures the screen once a node matching [expected] is displayed. */
    protected fun capture(name: String, label: String, expected: SemanticsMatcher) {
        compose.waitForIdle()
        val matches = compose.onAllNodes(expected)
        // The name, not the matcher, identifies the screen: private matchers hold library text.
        check(matches.fetchSemanticsNodes().indices.any { runCatching { matches[it].assertIsDisplayed() }.isSuccess }) {
            "The expected review screen is not visible: $name"
        }
        device.waitForIdle(3_000)
        val image = File(output, "$name.png")
        check(device.takeScreenshot(image)) { "Could not capture $name" }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(image.absolutePath, bounds)
        check(bounds.outWidth > 0 && bounds.outHeight > 0) { "The screenshot is not a valid image: ${image.name}" }
        persist(image)
        val index = File(output, "captures.txt")
        index.appendText("${image.name} · $label\n")
        persist(index)
        captures += JSONObject().put("file", image.name).put("label", label)
            .put("width", bounds.outWidth).put("height", bounds.outHeight)
        Log.i(TAG, "Captured $persistentOutput/${image.name}")
    }

    /** Writes the manifest last, so it exists only after every capture succeeded. */
    protected fun finishCaptures(dataset: String) {
        val manifest = File(output, "manifest.json")
        manifest.writeText(JSONObject()
            .put("schemaVersion", 1)
            .put("dataset", dataset)
            .put("runId", runId)
            .put("apiLevel", Build.VERSION.SDK_INT)
            .put("captures", JSONArray(captures))
            .toString(2))
        persist(manifest)
        Log.i(TAG, "Review captures retained at $persistentOutput")
    }

    private fun persist(file: File) {
        // The instrumentation shell owns this copy; the app needs no shared-storage permission.
        val destination = "$persistentOutput/${file.name}"
        require(file.absolutePath.matches(Regex("[A-Za-z0-9_./-]+")) && destination.matches(Regex("[A-Za-z0-9_./-]+")))
        device.executeShellCommand("cp ${file.absolutePath} $destination")
        check(device.executeShellCommand("stat -c %s $destination").trim().toLongOrNull() == file.length()) {
            "The review copy was not written completely: $destination"
        }
    }

    protected fun assertTextScale(label: String, expectedScale: Float) {
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(label, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        check(layouts.isNotEmpty() && layouts.all { it.layoutInput.density.fontScale == expectedScale }) {
            "The rendered $label text did not use font scale $expectedScale"
        }
    }

    protected fun destination(label: String) {
        compose.onNodeWithContentDescription(label).remoteSelect()
    }

    protected fun SemanticsNodeInteraction.focus(): SemanticsNodeInteraction {
        performSemanticsAction(SemanticsActions.RequestFocus)
        compose.waitForIdle()
        return this
    }

    protected fun SemanticsNodeInteraction.remoteSelect(): SemanticsNodeInteraction {
        focus()
        device.pressDPadCenter()
        compose.waitForIdle()
        return this
    }

    private companion object {
        const val TAG = "BookwormsUiReview"
    }
}
