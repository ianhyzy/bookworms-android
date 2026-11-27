# Release readiness

Use this checklist for each candidate. Local builds, emulator passes, physical-TV checks, and Google Play acceptance establish different facts. An earlier result applies only to the artifact and environment it names.

The repository contains the implementation, test fixtures, launcher and store assets, signing helper, and release-validation tooling. It does not establish the current Play Console state, public policy hosting, or completion of the physical checks below.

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

1. Select a version name and an unused, increasing version code in [the application build](../app/build.gradle.kts). Check the existing Play application before choosing the code; discarding a release draft does not make an uploaded code reusable.
2. Follow [testing](TESTING.md): run lint, JVM tests, the debug build, and instrumentation on API 31 and a newer Google TV image. Exercise the 16 KB image separately. Review failures, unexpected skips, and missing evidence.
3. Regenerate Baseline Profiles after material UI changes and inspect the generated source changes. Build the optimized release bundle in a separate Gradle invocation.
4. Validate the exact bundle with bundletool and `scripts/verify-release.py`. The repository verifier checks packaged profiles, the presence of both ARM ABIs when native code exists, 64-bit ELF segment alignment, and accidental packaging of signing material (`.jks`, `.keystore`, `.p12`, `.pfx`, `.key`, or `.pem` files). It does not validate signing, manifest policy, Play acceptance, or runtime behavior.
5. Inspect generated APKs for 16 KB ZIP alignment and verify startup on the 16 KB TV emulator. Confirm native-library support for both 32-bit and 64-bit ARM for the final dependency set.
6. Sign with the existing upload key and validate that exact signed artifact. Never regenerate an existing app's upload key for routine updates. Keep the key and its recovery material outside Git.

Use [release preparation](RELEASING.md) for commands and [Internal testing](INTERNAL_TESTING.md) for signing and the dedicated Android TV track. A development-signed preview is useful for authorized local tests but is not the Play upload artifact.

## Physical-TV gates

Record each result against the exact optimized candidate. Retain the device model, Android version, ABI, app version/code, artifact hash, input method, and relevant tooling overhead.

| Area | Required evidence |
| --- | --- |
| Remote navigation | Cold launch; every destination and action; left drawer expansion; rapid input; independent comparison rows; details and review scrolling; focus and scroll restoration; Back to Android Home without loops. |
| Visual quality | Couch-distance text, safe margins, standalone uncropped covers, 1080p and native 4K presentation, System/Light/Dark appearance, and enlarged text without clipped controls. |
| Accessibility | Real TalkBack spoken feedback, rating-chart text equivalents, disabled animations, and presentation stopping while TalkBack is active. |
| Performance | Optimized startup, scrolling/frame timing, retained memory, and sustained use. Functional passes and focus-event timing alone do not prove smooth frames. |
| Display sessions | Content and view rotation, 30/60/120-minute sessions, until-stopped mode, first-input exit without activation, background exit, cleared screen-on requests, and device Energy Saver behavior. |
| Source access | Authorized read-only Hardcover/CWA setup, a real device-link sign-in through `api.hardcover.app/oauth2/device` and a token renewal through `api.hardcover.app/oauth2/token` (tests answer both with a mock server), real Google TV phone-keyboard paste, required read scopes, authenticated covers, access denial, expired credentials, local-network permission where applicable, and offline recovery. |
| Account isolation | Account replacement during requests, protected artwork invalidation, retained cached metadata after reconnection failures, and no prior-account social data after replacement. |
| Local storage | A matching-certificate update over a populated earlier install keeps sources, preferences, credentials, and cached libraries without signing in again. |

Use fictional fixtures for automated failure and interruption scenarios. Do not deliberately invalidate or wipe a user's real library or Keystore to reproduce a test. Preserve accounts during physical checks; additional hands-on gates remain pending unless candidate-specific evidence records them.

## Store and distribution gates

Check the existing Play Console application before making changes. Local preparation does not authorize publishing a new release.

- Confirm the final application ID, version code, signing setup, tester access, countries, content rating, pricing, review contact, and current target-SDK eligibility.
- Use the dedicated Android TV testing/release track with the required Leanback manifest feature. A mobile-track validation error is not a reason to enable phones.
- Recheck Google's [TV app quality requirements](https://developer.android.com/docs/quality-guidelines/tv-app-quality) for the candidate, including applicable native ABIs, 16 KB support, launcher assets, and device compatibility. Do not treat a historical requirements review as current acceptance.
- Validate the final signed App Bundle and inspect actual Play errors. Keep R8 mapping information; supply matching native symbols when available. A missing third-party native symbol file is separate from a bundle rejection.
- Review the [listing draft](store/LISTING.md) and [store assets](store/ASSETS.md). Capture unaltered screenshots from the candidate with fictional or authorized content, and confirm artwork and source-service distribution rights.
- Add this Android app to the [published privacy policy](https://ian.gay/bookworms-privacy-policy/), which covers only the Apple TV, iPhone, and Mac apps, before the next Play release or listing update. Describe Android Keystore credential storage and the absence of iCloud. Verify the policy and support URLs, and complete Data safety declarations from the real data flows in [privacy](PRIVACY.md), including source credentials.
- Provide authorized read-only reviewer access and instructions for features requiring an account. Sample mode alone does not verify social-source integration.
- Verify install and update through the TV's Google Play account using the tester opt-in flow. A local ADB install does not establish Play availability, distribution signing compatibility, or store acceptance.

## Record and retain evidence

Follow [verification](VERIFICATION.md) for local artifact locations. Store logs, screenshots, benchmark results, and hashes under ignored `.local/` paths. Keep these procedures in Git, not private library captures or stale measurements presented as current results.

For each delivery, report what passed, what was tested only on an emulator, what was checked on physical hardware, and which release gates remain unverified. Do not call the candidate store-ready because it builds, installs, or uploads successfully.
