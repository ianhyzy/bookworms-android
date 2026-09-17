# Testing

Use an isolated TV emulator and fictional data for automated tests. Tests never retrieve live credentials or change a real library.

## Local verification

```sh
scripts/check.sh
scripts/test-tv.sh emulator-5580
```

Reports are under `app/build/reports/tests`, `app/build/reports/androidTests`, and `app/build/reports/lint-results-*.html`. Inspect failures rather than counting a successful compile as a test pass. The test script accepts emulator serials only; it does not reset connected physical devices.

Test Android TV API 31 (the minimum supported release) and a newer Google TV image. Include the 16 KB Google TV image when available. Use both 1080p and 4K configurations for visual checks. Enable increased text size and disabled animations in emulator settings; verify the real TalkBack interaction on hardware before release.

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

The emulator suppression is only for development measurements; omit it on physical hardware. Keep these runs separate from functional tests and coverage. Commit generated profiles; regenerate after material UI changes. Emulator profile generation is valid, but emulator timing is not evidence of physical TV smoothness.

Before release, use an optimized build on a physical TV to check startup, frame timing, retained memory, actual remote behavior, sustained display rotation, 4K cover sharpness, and readability from a couch. Record device model, OS, app version/build, input sequence, and tooling overhead with results under ignored `.local/` artifacts. Do not claim these checks passed from emulator results.

## Every-screen visual review

On an isolated TV emulator, run the fictional fixture capture with:

```sh
ANDROID_SERIAL=emulator-5580 ./gradlew :app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=gay.ian.bookworms.ui.UiReviewCaptureTest \
  -Pandroid.testInstrumentationRunnerArguments.captureUiReview=true
adb -s emulator-5580 pull /sdcard/bookworms-ui-review/api-31 .local/verification/ui-review
```

The 21 screenshots persist outside the fixture app so test-runner cleanup does not remove them. The optional capture is skipped in ordinary suites. All image and reader data is fictional. Delete the shell-owned review directory after retrieval if it is no longer needed. See [UI review](UI_REVIEW.md) for the design rationale and repair scope.
