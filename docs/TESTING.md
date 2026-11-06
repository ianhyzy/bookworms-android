# Testing

Use an isolated TV emulator and fictional data for automated tests. Default tests never retrieve live credentials or change a real library. An explicitly authorized, separate preparation command can retrieve a private Hardcover snapshot for offline screenshot review; the automated test suite itself never receives a credential.

## One-command local suite

From the repository root, run:

```sh
scripts/test-local.sh --open
```

The runner builds the app and test APK, runs its own evidence-validation tests, Android lint and every JVM test, then boots fresh disposable TV emulators and runs app instrumentation with the selected screenshot sequence. Every-screen capture is enabled automatically. By default, no saved library is used. Existing AVDs, physical TVs, and credentials are never used by the runner. The run stops its emulator processes and removes only its own disposable AVD data on completion or cancellation.

The explicit matrix lives in [runtime-matrix.json](../TestPlans/runtime-matrix.json):

| Runtime | Display | Purpose |
| --- | --- | --- |
| Android TV 12 / API 31 | 1920 × 1080, 320 dpi | Minimum supported OS, D-pad behavior and storage |
| Google TV 16 / API 36 | 3840 × 2160, 640 dpi | Newer Google TV, native 4K captures and 16 KB pages |

It uses host-native ARM64 or x86-64 system images. Missing images block the run with the exact package to install; the runner never silently replaces a runtime. Boot, build and test commands have deadlines. Run one suite at a time, avoid separate Gradle test invocations during it, and finish source edits first: any source changes during a run invalidate its overall pass.

For faster UI iteration:

```sh
scripts/test-local.sh --ui --open
```

This builds and runs the UI package on API 31, including real D-pad navigation, initialization, details, comparison rows, spoilers, credential setup, focus restoration, lifecycle behavior, and screenshot capture. It skips lint, JVM tests, non-UI instrumentation, and API 36; its report is explicitly labeled UI-only. Add `--show-emulator` to either command to watch the tests in a visible emulator window. Avoid interacting with it while tests run.

### Install the local prerequisites

Use Python 3.10+ on macOS or Linux, Android Studio's JDK or compatible `JAVA_HOME`, SDK command-line tools, Platform Tools and the emulator. The [environment helper](../scripts/android-env.sh) defaults to `.local/sdk` and `.local/gradle`; set `ANDROID_HOME` and `local.properties` consistently for another SDK. Hardware virtualization must be available.

Install the matrix images once. For Apple Silicon:

```sh
source scripts/android-env.sh
"$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" \
  'platform-tools' 'emulator' 'platforms;android-37.0' 'build-tools;37.0.0' \
  'system-images;android-31;android-tv;arm64-v8a' \
  'system-images;android-36;google-tv-ps16k;arm64-v8a'
```

On an x86-64 host, replace `arm64-v8a` with `x86_64`. Accept SDK licenses interactively if prompted. The test command creates its AVDs automatically; Android Studio does not need to be open. The two emulators run sequentially to bound memory use.

### Read the results

Each run prints its report path under ignored `.local/test-runs/<run-id>/`. `--open` opens `report.html`; `latest.txt` contains the latest result directory. Reports include:

- An HTML screenshot gallery with runtime filters and full-resolution images, plus Markdown and machine-readable JSON summaries.
- Exact source commit/fingerprint, runtime/API/ABI/page size, phase duration, command logs and copied JUnit XML.
- By default, 26 fictional screenshots per runtime: all destinations, drawer, details, reviews/spoilers, credential setup, settings sections, ambient display, light mode and five enlarged-text views. Private mode substitutes the 12-image sequence described below.
- Failure logs and a best-effort final emulator screenshot when instrumentation fails.

JVM and instrumentation test tasks are forced to execute on each run; compilation still uses incremental caching. JUnit validation requires every discovered test exactly once with no failure or skip and the correct emulator identity. Capture validation requires this run's ID, a completion manifest, every expected PNG, intact image data and matching dimensions. A stale, partial or skipped capture cannot pass. The validator supports direct JUnit 4 Kotlin tests; unsupported test forms fail explicitly and require updating the discovery code and its tests.

A green report means **automated checks passed**. Human visual review remains pending: inspect the gallery for clipped text, awkward spacing, cover proportions and focus visibility. It does not certify visual perfection, real TalkBack speech, real remote behavior, live accounts, optimized performance, physical-TV readiness, or Play acceptance. Keep Baseline Profile and performance runs separate below.

Exit codes are `0` passed, `1` failed/interrupted/changed source, and `2` blocked by prerequisites or runtime identity. Interrupted reports and skipped phases must never be treated as a pass. If the process is forcibly killed or the host loses power, the report remains running/incomplete; its own AVDs may remain under that run's `avds` directory. Close that specific emulator before removing its run directory. Never remove `.local/signing` or reset another emulator to recover a test run.

Lower-level commands remain available:

```sh
scripts/check.sh                         # Lint, JVM tests, debug APK only
scripts/test-tv.sh emulator-5580         # Existing isolated TV emulator; no capture by default
python3 -m unittest discover -s scripts -p 'test_local*.py'
```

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

Preparation saves the complete owner library, following list, latest 20 activities, complete owner rated/read library, and one followed reader's complete rated/read library. The first followed reader is selected initially; `--reader-id` selects a particular verified followed reader and saves that choice for later preparation. Only visible collections request artwork, with at most 100 distinct covers, 8 MiB per cover and 160 MiB total. Public cover requests have no authorization headers.

Snapshots, cached covers and the reference configuration live under ignored `.local/private-hardcover/`. The command validates the completed snapshot before selecting it; failed or interrupted preparation preserves the prior selected snapshot. Permission or availability failures in optional social data produce sanitized warnings and explicit empty datasets. Missing cover downloads use the app's fallback artwork. Read those warnings when a view is empty; do not invent scores, reviews, readers, or artwork to fill it.

Review the selected snapshot without further account access:

```sh
scripts/test-local.sh --ui --private --open  # API 31 UI checks and private captures
scripts/test-local.sh --private --open       # Full checks and both TV runtimes
```

Add `--show-emulator` to watch. The runner validates and copies the credential-free snapshot into its disposable emulator. Production screens read only prepared metadata and local covers; the review neither resolves the 1Password reference nor makes live library or cover requests. All other unit and instrumentation tests still use fictional data and fake service boundaries. Changes to the upstream library appear only after another explicit preparation.

Private mode captures 12 images per runtime: My Shelf, the drawer, details, Feed, Compare Shelves, Book Club, source settings, ambient display, light shelf/details, and enlarged-text shelf/details. Reviews keep spoilers hidden. If the actual snapshot lacks books or social data, captures show the corresponding empty state. The expected image list is [private-review-captures.json](../scripts/private-review-captures.json); update it together with [PrivateLibraryReview.kt](../app/src/androidTest/java/gay/ian/bookworms/ui/PrivateLibraryReview.kt) when changing this sequence.

Reports identify the private dataset and retain snapshot identity and counts. Private screenshots and reports contain personal reading history and followed-reader information. Keep them under ignored `.local/test-runs/`; never commit them, reuse them for store screenshots, or copy them into fictional fixtures. A passing private run verifies local rendering of that snapshot, not ongoing account connectivity or physical-TV readiness. Inspect the gallery separately for visual issues.

## Required scenarios

- Hardcover QR and read-scope instructions; D-pad navigation through phone pairing, token entry, and return to setup at normal and increased text sizes; canceled entry clears the token. Verify real Google TV phone-keyboard paste separately on hardware.
- Hardcover PAT validation, fixed-query transport, complete pagination, reading-edition precedence, reread deduplication, rate limits, and sanitized errors.
- CWA HTTPS authentication, nested OPDS markup, stable 64-bit IDs, cycles, oversized responses, redirect/origin restrictions, and XML external-entity rejection.
- Merging, all filters/sorts/reverse order, unknown metadata, and intersections performed before the presentation cap.
- Source/reader switching during pending work, expired credentials, missing social permission, independent activity/comparison failures, unfollow cleanup, cache recovery, manual refresh cooldown, and concurrent refresh.
- Multi-megabyte Unicode library/social snapshots and restore journals must reopen without CursorWindow overflow. Failed initialization preserves data and exposes a coalesced retry.
- Backup roundtrip, unsupported/corrupt archives, missing document picker, cancellation, restored account identity, interrupted Room/DataStore import, and invalidated Keystore keys.
- Cold-launch navigation using real D-pad events without test-injected focus; every destination/action; Select/Back detail restoration; long descriptions; independent comparison rows; spoiler reveal; activity recreation; rapid repeated input.
- Explicit display entry, content/view/session deadlines, first-input consumption, background exit, restored screen-on policy, and zero network work during playback.

## Baseline Profiles and performance

On an isolated API 33+ TV emulator (or rooted API 31 test emulator):

```sh
source scripts/android-env.sh
ANDROID_SERIAL=emulator-5582 ./gradlew :app:generateReleaseBaselineProfile \
  -Pandroid.testInstrumentationRunnerArguments.class=gay.ian.bookworms.baselineprofile.BookwormsBaselineProfile
./gradlew :app:bundleRelease
python3 scripts/verify-release.py app/build/outputs/bundle/release/app-release.aab
```

The test-only `baselineprofile` module captures sample-library startup, remote browsing, and details. It also supplies optimized startup and frame-timing benchmarks:
```sh
ANDROID_SERIAL=emulator-5582 ./gradlew :baselineprofile:connectedBenchmarkReleaseAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=gay.ian.bookworms.baselineprofile.BookwormsBenchmarks \
  -Pandroid.testInstrumentationRunnerArguments.androidx.benchmark.enabledRules=Macrobenchmark \
  -Pandroid.testInstrumentationRunnerArguments.androidx.benchmark.suppressErrors=EMULATOR
```

On the API 36 Google TV x86_64 emulator image, the trace processor bundled with `androidx.benchmark` 1.5.0 aborts while parsing traces (`PERFETTO_CHECK` in `trace_processor_impl`), so the benchmarks run their journeys but report no metrics there. Profile generation on that image is unaffected. For rough emulator numbers, install `app-benchmarkRelease.apk`, launch it once so ProfileInstaller runs, and compile it with `adb shell cmd package compile -f -m speed-profile gay.ian.bookworms`. Then use `adb shell am start -W` for cold start and `adb shell dumpsys gfxinfo gay.ian.bookworms` after a scripted `input keyevent` journey for frame timing.

The emulator suppression is only for development measurements; omit it on physical hardware. Keep these runs separate from functional tests and coverage. Commit generated profiles; regenerate after material UI changes. Emulator profile generation is valid, but emulator timing is not evidence of physical TV smoothness.

Before release, use an optimized build on a physical TV to check startup, frame timing, retained memory, actual remote behavior, sustained display rotation, 4K cover sharpness, and readability from a couch. Record device model, OS, app version/build, input sequence, and tooling overhead with results under ignored `.local/` artifacts. Do not claim these checks passed from emulator results.

## Every-screen visual review

Use `scripts/test-local.sh --ui --open` for a fresh, validated fictional gallery without starting an emulator manually. The full command captures both matrix displays. For authorized real-library screenshots, use [Private library review](#private-library-review). The capture fixture uses production composables with fictional books/readers, local placeholder artwork, disabled animations and test-local text scaling; it never retrieves credentials or contacts a library service. These images test layout and navigation, not downloaded artwork quality.

The expected image list is [ui-review-captures.json](../scripts/ui-review-captures.json). When adding a screen, extend `UiReviewCaptureTest` and this list together. Only a complete sequence writes `manifest.json`. A supplied `uiReviewRunId` must be unique. Direct manual capture remains available with `captureUiReview=true`, but the one-command runner supplies identity validation and report collection automatically.

See [UI review](UI_REVIEW.md) for the design rationale. Record human visual findings against a specific run; do not turn an unreviewed screenshot collection into an approved baseline.
