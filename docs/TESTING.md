# Testing

Use an isolated TV emulator and fictional data for automated tests. Default tests never retrieve live credentials or change a real library. An explicitly authorized, separate preparation command can retrieve a private Hardcover snapshot for offline screenshot review; the automated test suite itself never receives a credential.

## One-command local suite

From the repository root, run:

```sh
scripts/test-local.sh --open
```

The runner builds the app and test APK, runs its own evidence-validation tests, Android lint and every JVM test, then boots fresh disposable TV emulators and runs app instrumentation with the selected screenshot sequence. Every-screen capture is enabled automatically. By default, no saved library is used. Existing AVDs, physical TVs, and credentials are never used by the runner. The run stops its emulator processes and removes only its own disposable AVD data on completion or cancellation. On its own emulators it marks setup complete and turns off the Google TV launcher, whose **Set up Google TV** prompt can otherwise open over a test and take its remote keys.

The explicit matrix lives in [runtime-matrix.json](../TestPlans/runtime-matrix.json):

| Runtime | Display | Purpose |
| --- | --- | --- |
| Android TV 12 / API 31 | 1920 × 1080, 320 dpi | Minimum supported OS, D-pad behavior and storage |
| Google TV 16 / API 36 | 3840 × 2160, 640 dpi | Newer Google TV, native 4K captures and 16 KB pages |

It uses host-native ARM64 or x86-64 system images, except that an x86-64 host runs API 31 on the 32-bit `x86` Android TV image, because Google publishes no x86-64 image for it; the matrix declares this with the runtime's `abiOverrides`. Missing images block the run with the exact package to install; the runner never silently replaces a runtime. Boot, build and test commands have deadlines. Run one suite at a time, avoid separate Gradle test invocations during it, and finish source edits first: any source changes during a run invalidate its overall pass.

For faster UI iteration:

```sh
scripts/test-local.sh --ui --open
```

This builds and runs the UI package on API 31, including real D-pad navigation, initialization, details, comparison rows, spoilers, credential setup, focus restoration, lifecycle behavior, and screenshot capture. It skips lint, JVM tests, non-UI instrumentation, and API 36; its report is explicitly labeled UI-only. Add `--show-emulator` to either command to watch the tests in a visible emulator window. Avoid interacting with it while tests run.

### Install the local prerequisites

Use Python 3.10+, Android Studio's JDK or compatible `JAVA_HOME`, SDK command-line tools, Platform Tools and the emulator. The scripts find the JDK, SDK, and Gradle home as [Development setup](DEVELOPMENT.md#toolchain) describes. The [environment helper](../scripts/android-env.sh), which you can source from bash or zsh, loads the same paths into your shell and stops with an error when it can't find the repository. Hardware virtualization must be available.

Install the matrix images once. For Apple Silicon:

```sh
source scripts/android-env.sh
"$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" \
  'platform-tools' 'emulator' 'platforms;android-37.0' 'build-tools;37.0.0' \
  'system-images;android-31;android-tv;arm64-v8a' \
  'system-images;android-36;google-tv-ps16k;arm64-v8a'
```

On an x86-64 host, install `system-images;android-31;android-tv;x86` and `system-images;android-36;google-tv-ps16k;x86_64` instead. Accept SDK licenses interactively if prompted. The test command creates its AVDs automatically; Android Studio does not need to be open. The two emulators run sequentially to bound memory use.

### Read the results

Each run prints its report path under ignored `.local/test-runs/<run-id>/`. `--open` opens `report.html`; `latest.txt` contains the latest result directory. Reports include:

- An HTML screenshot gallery with runtime filters and full-resolution images, plus Markdown and machine-readable JSON summaries.
- Exact source commit/fingerprint, runtime/API/ABI/page size, phase duration, command logs and copied JUnit XML.
- By default, 43 fictional screenshots per runtime: all destinations, drawer, details, the series pop-up with a book not out yet, the list of a book's series, details of a book read in print and on audio, of an audiobook with a recorded length, and of a book with no ratings or description, an author-filtered shelf, reviews/spoilers, **Select reader** with followed readers and none selected, Settings → Sources before and right after **Disconnect Hardcover**, the device-link sign-in card, settings sections, ambient display, Book Club and a Feed review with spoilers in ambient mode, light mode, the Horizontal progress style, a Hardcover login that needs reconnecting (the drawer with its mark and kept photo, and Settings → Sources), Feed after its activity failed to load, Compare Shelves with an empty Following list, five enlarged-text views, and a fresh install: the welcome before sign-in, then a fictional example profile's shelf, Settings while it shows, and the sign-in its **Connect Hardcover** opens. Private mode substitutes the 20-image sequence described below.
- Failure logs and a best-effort final emulator screenshot when instrumentation fails.

JVM and instrumentation test tasks are forced to execute on each run; compilation still uses incremental caching. JUnit validation requires every discovered test exactly once with no failure or skip and the correct emulator identity. Capture validation requires this run's ID, a completion manifest, every expected PNG, intact image data and matching dimensions. A stale, partial or skipped capture cannot pass. The validator supports direct JUnit 4 Kotlin tests; unsupported test forms fail explicitly and require updating the discovery code and its tests.

A green report means **automated checks passed**. Human visual review remains pending: inspect the gallery for clipped text, awkward spacing, cover proportions and focus visibility. It does not certify visual perfection, real TalkBack speech, real remote behavior, live accounts, optimized performance, or physical-TV readiness. Keep Baseline Profile and performance runs separate below.

Exit codes are `0` passed, `1` failed/interrupted/changed source, and `2` blocked by prerequisites or runtime identity. Interrupted reports and skipped phases must never be treated as a pass. If the process is forcibly killed or the host loses power, the report remains running/incomplete; its own AVDs may remain under that run's `avds` directory. Close that specific emulator before removing its run directory. Never remove `.local/signing` or reset another emulator to recover a test run.

Lower-level commands remain available:

```sh
scripts/check.sh                         # Lint, JVM tests, debug APK only
scripts/test-tv.sh emulator-5580         # Existing isolated TV emulator; no capture by default
python3 -m unittest discover -s scripts -p 'test_*.py'
```

### Windows

On Windows, run the PowerShell wrappers from the repository root. They find the toolchain the same way as the other scripts and pass their arguments on:

```powershell
scripts\test-local.ps1 --open        # Same suite as scripts/test-local.sh
scripts\check.ps1                    # Lint, JVM tests, debug APK only
```

Windows refuses symbolic links without extra privilege, so the runner's symlink-rejection tests are skipped there; run them on macOS or Linux before changing fixture validation.

## Private library review

Use this optional workflow only after the account owner explicitly authorizes read-only access. Install and sign in to the 1Password CLI (`op`), and use the existing Hardcover Personal Access Token field. The preparation command uses the app's production read-only queries and parser; it does not update the upstream library.

Prepare the first snapshot with a secret reference, not a literal token:

```sh
scripts/prepare-private-hardcover.sh --secret-reference 'op://VAULT/ITEM/FIELD'
```

Replace `VAULT/ITEM/FIELD` with the 1Password reference. Approve 1Password access if prompted. The token is resolved in host process memory, never written to disk, included in command arguments, or transferred to the emulator. An ignored configuration saves only the reference and optional comparison-reader ID, so later refreshes use:

```sh
scripts/prepare-private-hardcover.sh
```

Preparation saves the account's profile (name and photo, which the drawer shows), the complete owner library with its current reads and series, the following list and latest 20 activities without blocked readers, the complete owner rated/read library, and the complete rated/read libraries of the readers the app would sync (see [architecture](ARCHITECTURE.md)). The first followed reader is selected initially; `--reader-id` selects a particular verified followed reader and saves that choice for later preparation. A block list that cannot load fails the following and activity datasets rather than saving unfiltered readers. Each reader library or series request that fails adds a warning instead of stopping preparation. Artwork covers the visible collections, Friends' Picks and the photos of each pick's first three fans, books finished on this date, and then series books, with at most 200 distinct images, 8 MiB per image and 160 MiB total. Public image requests have no authorization headers.

Snapshots, cached covers and the reference configuration live under ignored `.local/private-hardcover/`. The command validates the completed snapshot before selecting it, then removes the previously selected one. Failed or interrupted preparation removes its partial data and preserves the prior selected snapshot. A snapshot without series data is rejected; prepare a new one. Permission or availability failures in optional social data produce sanitized warnings and explicit empty datasets. Missing cover downloads use the app's fallback artwork. Read those warnings when a view is empty; do not invent scores, reviews, readers, or artwork to fill it.

Review the selected snapshot without further account access:

```sh
scripts/test-local.sh --ui --private --open  # API 31 UI checks and private captures
scripts/test-local.sh --private --open       # Full checks and both TV runtimes
```

Add `--show-emulator` to watch. The runner validates and copies the credential-free snapshot into its disposable emulator. Production screens read only prepared metadata and local covers; the review neither resolves the 1Password reference nor makes live library or cover requests. All other unit and instrumentation tests still use fictional data and fake service boundaries. Changes to the upstream library appear only after another explicit preparation.

Private mode captures 20 images per runtime: My Shelf, the drawer, the drawer with **Settings** focused, which marks Hardcover as needing reconnecting because the review has no credentials (with the kept photo when the snapshot was prepared with the profile), details, Feed, Compare Shelves, Book Club, source settings, ambient display, light shelf/details, enlarged-text shelf/details, Friends' Picks, and details variants from the first shelf book that has each: the series pop-up of a book in one series, the list of a book's series, a series pop-up with a book not out yet on the page it opens on, a book read in print and on audio, an audiobook with a recorded length, and a book with no ratings or description. When the snapshot has no such book, that capture shows the shelf and its label says the variant is unavailable, so the sequence stays complete; snapshots prepared before series memberships were saved have no series lists until they are prepared again. Reviews keep spoilers hidden. If the actual snapshot lacks books or social data, captures show the corresponding empty state. The expected image list is [private-review-captures.json](../scripts/private-review-captures.json); update it together with [PrivateLibraryReview.kt](../app/src/androidTest/java/gay/ian/bookworms/ui/PrivateLibraryReview.kt) when changing this sequence.

Reports identify the private dataset and retain snapshot identity and counts. Private screenshots and reports contain personal reading history and followed-reader information. Keep them under ignored `.local/test-runs/`; never commit them, reuse them for store screenshots, or copy them into fictional fixtures. A passing private run verifies local rendering of that snapshot, not ongoing account connectivity or physical-TV readiness. Inspect the gallery separately for visual issues.

## Required scenarios

- The Hardcover sign-in card at normal and increased text sizes: the link code, the QR code, D-pad navigation to **New code**, and Back closing it.
- Hardcover fixed-query transport, complete pagination, reading-edition precedence, language-filtered cover candidates, the square-art fallback and the Apple TV's cover choices, covers kept from the last sync unless a low-quality one has a sharp replacement, every finished read of the reader's own books (newest first) with one per book for other readers, Ignored books left out, token renewal after HTTP 401, a Hasura token error, or a token with no account, transient retries, rate limits, review likes, unknown spoiler flags, blocked readers left out of following and reviews with a failed block list failing the request, followed readers and feed events with withheld profiles left out, the newest feed event per book without bookless events, and sanitized errors.
- Community-review requests pending during account replacement or disconnect must not return the previous account’s results.
- The example profile, with fictional profiles only: reading the exporter's library and cover choices, leaving out invalid choices and rejecting another account or version; showing it in memory without social data or syncs; no offer in a build without it or with a saved source; a connection during its read winning, and connecting ending it; the welcome's **View example profile**, its preparation card, and its failure message, which the empty shelf doesn't repeat; the empty shelf's **View example profile**, unavailable while the example loads, focus entering the example's shelf, and focus staying in the drawer when the reader moves there during the read; its drawer, label, locked Settings → Views, and **Connect Hardcover** reached with Down from the shelf, whose connection enters the account's shelf, while a connection from Settings → Sources keeps focus on the account button, both with the account's covers and social sync still under way; ending the example clearing the session's year and shelf filter, and the repository's, whose covers then follow the account's latest year and unfiltered shelf; kept covers staying with their own account, never a replaced account's or the example's; and the duplicate-book and edition checks.
- CWA HTTPS authentication, nested OPDS markup, entries without files left out, the first of repeated IDs kept, stable 64-bit IDs, cycles, oversized responses, redirect/origin restrictions, and XML external-entity rejection.
- Merging by Hardcover ID with CWA joining by title and author, all filters/sorts/reverse order, numbers by value in title, author, and reader-name order, unknown metadata, intersections performed before the presentation cap, and saved preferences that keep their other choices when one value is unknown.
- Source/reader switching during pending work, expired credentials, a social request whose login Hardcover rejects asking the reader to reconnect, missing social permission, a followed reader's denied library saved as empty without a message, independent activity/comparison failures, Friends' Picks ranking and its reader-library bound, unfollow cleanup, cache recovery, manual refresh cooldown, and concurrent refresh. A connection returns once its library is saved, with its covers and, for Hardcover, its first social sync still under way side by side, and the refresh and cover indicators stay on until they end, also for work stopped before it starts. An account change cancels every refresh task, including one that a queued task waits for and a connection's first social sync, and returns only after each has ended; a refresh that began during a connection never saves the previous account over the new one. A Disconnect during the launch's first cover preparation, with another preparation waiting behind it, stops both and returns at once.
- Multi-megabyte Unicode library and social snapshots must reopen without CursorWindow overflow. Failed initialization preserves data and exposes a coalesced retry.
- Database upgrade from version 1 with saved libraries and social data intact, reconnection of a source that needs verification by the same account only, a reconnection of the same account keeping its covers while another account's connection deletes them, invalidated Keystore keys, the vault's compare-and-set replace, a removal that fails while the vault file remains and a Disconnect that still revokes the link and invalidates artwork before reporting it, a vault that stays unreadable reaching Reconnect from library or social syncs, and a sync that renews a due login, asks to reconnect when Hardcover ended it (also when only social data syncs), or keeps the current token when renewal fails on the network, and syncs that pass the account's last books so their covers stay.
- Settings: Left from the first tab reaches the drawer; **Progress bars** choices are reachable below **Reverse order**; choosing **All books** keeps focus when the empty **Owned books** chip disappears; **Disconnect Hardcover** acts at once and keeps focus on the account button, which becomes **Connect Hardcover**; a login that needs verification offers **Reconnect Hardcover** and **Disconnect Hardcover** with **Sync now** unavailable; the sign-in card shows the link code and QR code, and Back closes it. A first launch without sources opens the [welcome popup](HARDCOVER_AUTHENTICATION.md), whose connection opens the shelf once its covers are prepared, without waiting for the social sync; Back lands on the empty shelf's **View example profile**, not the drawer, whose hint text takes no focus.
- Friends' Picks from the drawer: Right through covers, details and Back restore the cover, Left reaches the drawer, Back returns to the pick, and Back again opens My Shelf.
- Cold-launch navigation using real D-pad events without test-injected focus; every destination/action; Select/Back detail restoration, including to a cover other than a filtered shelf's entry book; remote moves from open details never reaching the drawer or a cover beneath; the details order of Back, author and series, first genre, and description, and Down from the author reaching **Reviews** for a book with no ratings or description; the series list's focus and Back through the list, a series label that focus skips when nothing can open, and the series pop-up's paging, its start on the first book for a book the series gives no position, and cover-only opening; the details author and genre filters, the shelf's clear button, and Back reopening the details that set the filter with focus on its author or genre button, with no drawer item taking focus on any frame of either transition; long descriptions; independent comparison rows; spoiler reveal, and ambient Feed showing a read book's spoiler review only with **Show spoilers for read books** on; activity recreation; rapid repeated input. Settings must restore both its default Views tab and a selected Shelf tab. Scope drawer-label assertions to the drawer so identically named view toggles cannot satisfy them.
- Explicit display entry, content/view/session deadlines, first-input consumption, background exit, restored screen-on policy, and zero network work during playback. Check the system screensaver separately, including TalkBack enabled before entry and enabled during playback.

## Baseline Profiles and performance

On an isolated API 33+ TV emulator (or rooted API 31 test emulator):

```sh
source scripts/android-env.sh
./gradlew :baselineprofile:clean
ANDROID_SERIAL=emulator-5582 ./gradlew :app:generateReleaseBaselineProfile \
  -Pandroid.testInstrumentationRunnerArguments.class=gay.ian.bookworms.baselineprofile.BookwormsBaselineProfile
./gradlew :app:assembleRelease
python3 scripts/verify-release.py app/build/outputs/apk/release/app-release-unsigned.apk
```

The plugin merges every capture left in `baselineprofile/build`, so the clean step keeps rules for removed code out of the generated profile. When the plugin copies the result into `app/src/release/generated/baselineProfiles`, the app build marks every method rule hot (`H`): ART compiles only hot methods ahead of time, and captures mark most methods startup (`S`) or post-startup (`P`) only. The test-only `baselineprofile` module needs a build with the [example profile](DEVELOPMENT.md#example-profile), the only library the app shows without a sign-in. It closes the first-launch welcome with Back and opens the example from the empty My Shelf at each launch, since the example shows only in memory. It captures startup to the example's shelf, remote browsing, details, and Year in Review, and opens Compare Shelves and Book Club from the drawer on their empty states. It also supplies optimized startup and frame-timing benchmarks; the frame-timing one browses the example's shelf:
```sh
ANDROID_SERIAL=emulator-5582 ./gradlew :baselineprofile:connectedBenchmarkReleaseAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=gay.ian.bookworms.baselineprofile.BookwormsBenchmarks \
  -Pandroid.testInstrumentationRunnerArguments.androidx.benchmark.enabledRules=Macrobenchmark \
  -Pandroid.testInstrumentationRunnerArguments.androidx.benchmark.suppressErrors=EMULATOR
```

The emulator suppression is only for development measurements; omit it on physical hardware. Keep these runs separate from functional tests and coverage. Commit generated profiles; regenerate after material UI changes. Emulator profile generation is valid, but emulator timing is not evidence of physical TV smoothness.

An `adb install` that streams incrementally skips ART compilation, so `adb shell dumpsys package dexopt` reports `run-from-apk` and the app runs interpreted. Before measuring, install with `adb install -r --no-incremental`, launch the app once so ProfileInstaller writes its Baseline Profile, then run `adb shell cmd package compile -m speed-profile -f gay.ian.bookworms`; `dumpsys package dexopt` then reports `speed-profile`, as after a Play install.

Before release, check an optimized build on a physical TV against the [physical-TV gates](RELEASE_READINESS.md#physical-tv-gates), and keep the results under ignored `.local/` artifacts. Do not claim these checks passed from emulator results.

## Every-screen visual review

Use `scripts/test-local.sh --ui --open` for a fresh, validated fictional gallery without starting an emulator manually. The full command captures both matrix displays. For authorized real-library screenshots, use [Private library review](#private-library-review). The capture fixture uses production composables with fictional books/readers, including a fictional example profile in place of the owner's, local placeholder artwork (substitute covers, plus a generated plain cover for the current read so its progress shows), disabled animations and test-local text scaling; it never retrieves credentials or contacts a library service. These images test layout and navigation, not downloaded artwork quality.

The expected image list is [ui-review-captures.json](../scripts/ui-review-captures.json). When adding a screen, extend `UiReviewCaptureTest` and this list together. Only a complete sequence writes `manifest.json`. A supplied `uiReviewRunId` must be unique. Direct manual capture remains available with `-Pandroid.testInstrumentationRunnerArguments.captureUiReview=true`; it writes to `/sdcard/bookworms-ui-review/api-N/` for ADB retrieval, while the one-command runner adds a run ID, identity validation, and report collection. `ReviewSession` holds the capture steps that the fictional and private sequences share.

See [UI review](UI_REVIEW.md) for the design rationale. Record human visual findings against a specific run; do not turn an unreviewed screenshot collection into an approved baseline.
