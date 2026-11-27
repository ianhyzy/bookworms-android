# Release readiness

Use this checklist for each candidate. Local builds, emulator passes, physical-TV checks, and a published GitHub release establish different facts. An earlier result applies only to the artifact and environment it names.

The repository contains the implementation, test fixtures, launcher assets, the GitHub signing setup script, the Play bundle signing script, the release workflow, and release-validation tooling. It does not establish public policy hosting or completion of the physical checks below.

## Product and data constraints

Preserve these constraints while preparing a release:

- Android/Google TV only, Android 12/API 31 or later, with native D-pad, Select, and Back behavior.
- Cover-only presentation. No AI generation, ebook reader, home-screen book carousel, or cloud synchronization.
- One active Hardcover account and one active CWA account; enabled libraries can be combined with source provenance. Access remains read-only.
- Local metadata, preferences, and social caches; device-only encrypted credentials. Android cloud backup and device transfer exclude all app data.
- No analytics, advertising, or remote crash-reporting SDK. Diagnostics remain local and sanitized.
- Ambient display starts explicitly, uses cached content, and exits on input, backgrounding, session expiry, or active TalkBack. The screensaver uses the same presentation, starts from the TV's idle timer, and ends on any input. Device Energy Saver remains authoritative.

See [architecture](ARCHITECTURE.md), [privacy](PRIVACY.md), and [UI review](UI_REVIEW.md) for implemented behavior.

## Candidate build and automated checks

1. Select a version name and a version code above every code used on GitHub or Google Play in [the application build](../app/build.gradle.kts). Android refuses to install a lower version code over a higher one.
2. Follow [testing](TESTING.md): run lint, JVM tests, the debug build, and instrumentation on API 31 and a newer Google TV image. Exercise the 16 KB image separately. Review failures, unexpected skips, and missing evidence.
3. Regenerate Baseline Profiles after material UI changes and inspect the generated source changes.
4. The [release workflow](../.github/workflows/release.yml) builds the signed APK, verifies its signature with `apksigner`, and runs `scripts/verify-release.py` on it. The verifier checks the packaged Baseline Profile, the presence of both ARM ABIs when native code exists, 64-bit ELF segment alignment, and accidental packaging of signing material (`.jks`, `.keystore`, `.p12`, `.pfx`, `.key`, or `.pem` files). It does not validate the manifest or runtime behavior.
5. Verify startup on the 16 KB TV emulator. Confirm native-library support for both 32-bit and 64-bit ARM for the final dependency set.
6. Sign the APK with the GitHub release key and the Play bundle with the upload key in `.local/signing`. Never replace either key for a routine update, because copies signed with another key can't update in place. Keep both keys and their passwords out of Git.

Use [releasing](RELEASING.md) for the signing setup, the example profile, and the tag that publishes a release.

## Physical-TV gates

Record each result against the exact optimized candidate. Retain the device model, Android version, ABI, app version/code, artifact hash, input method, and relevant tooling overhead.

| Area | Required evidence |
| --- | --- |
| Remote navigation | Cold launch; every destination and action; left drawer expansion; rapid input; independent comparison rows; details and review scrolling; focus and scroll restoration; Back to Android Home without loops. |
| Visual quality | Couch-distance text, safe margins, standalone uncropped covers, 1080p and native 4K presentation, System/Light/Dark appearance, and enlarged text without clipped controls. |
| Accessibility | Real TalkBack spoken feedback, rating-chart text equivalents, disabled animations, and presentation stopping while TalkBack is active. |
| Performance | Optimized startup, scrolling/frame timing, retained memory, and sustained use. Functional passes and focus-event timing alone do not prove smooth frames. |
| Display sessions | Content and view rotation, 30/60/120-minute sessions, until-stopped mode, first-input exit without activation, background exit, cleared screen-on requests, and device Energy Saver behavior. |
| Source access | Authorized read-only Hardcover/CWA setup, a real device-link sign-in through `api.hardcover.app/oauth2/device` and a token renewal through `api.hardcover.app/oauth2/token` (tests answer both with a mock server), required read scopes, authenticated covers, access denial, expired credentials, local-network permission where applicable, and offline recovery. |
| Account isolation | Account replacement during requests, protected artwork invalidation, retained cached metadata after reconnection failures, and no prior-account social data after replacement. |
| Local storage | A matching-certificate update over a populated earlier install keeps sources, preferences, credentials, and cached libraries without signing in again. |

Use fictional fixtures for automated failure and interruption scenarios. Do not deliberately invalidate or wipe a user's real library or Keystore to reproduce a test. Preserve accounts during physical checks; additional hands-on gates remain pending unless candidate-specific evidence records them.

## Distribution gates

- Confirm that the release workflow published the APK, marked the release latest, and linked its notes to the install prompt. See [check the release](RELEASING.md#check-the-release).
- Build, sign, and validate the bundle for Google Play's closed test from the release's tag, and confirm that Play Console accepts it on the Android TV track. See [Google Play closed test](GOOGLE_PLAY.md).
- Recheck Google's [TV app quality requirements](https://developer.android.com/docs/quality-guidelines/tv-app-quality) for the Play release and the sideloaded APK, including target SDK, native ABIs, 16 KB support, launcher icon and banner (whose missing app name breaks TV-BN on purpose; see [Google Play closed test](GOOGLE_PLAY.md#android-tv-form-factor)), and device compatibility.
- Install the published APK with the README's [install prompt](../README.md) on a TV with no earlier copy, and with `adb install -r` over the previous GitHub release. Install the Play release through the closed test on a TV that has the previous Play release.
- Confirm that the example profile in the APK is the intended one, because every reader can see it.

## Record and retain evidence

Follow [verification](VERIFICATION.md) for local artifact locations. Store logs, screenshots, benchmark results, and hashes under ignored `.local/` paths. Keep these procedures in Git, not private library captures or stale measurements presented as current results.

For each delivery, report what passed, what was tested only on an emulator, what was checked on physical hardware, and which release gates remain unverified. Do not call the candidate release-ready because it builds, installs, or publishes successfully.
