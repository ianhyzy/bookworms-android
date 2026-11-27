# Android contributor instructions

These instructions apply throughout this independent Bookworms Android/Google TV repository. Follow explicit user instructions when they change the task's scope or requirements. Keep changes inside this repository; the sibling tvOS app and parent workspace are outside its build and Git history.

The owner's standing rules for tests, review, merging, design sign-off, devices, and sessions are in the Standing rules section of the workspace `AGENTS.md` (`~/Developer/BookwormsApps/AGENTS.md`). Read that section before you work in this checkout or in a worktree of it, because a worktree is outside the workspace folder.

## Start here

Bookworms is a Kotlin and Compose for TV app for Android 12/API 31 and later. Use Android TV components, Android focus/navigation, accessibility, and lifecycle behavior. Product behavior and licensed branding may be shared with other platforms; Apple APIs, UI mechanisms, remote assumptions, and release tooling do not apply. Never edit the README.md without explicit instructions.

| Task | Starting points |
| --- | --- |
| App lifecycle and dependencies | [MainActivity.kt](app/src/main/java/gay/ian/bookworms/MainActivity.kt), [BookwormsApplication.kt](app/src/main/java/gay/ian/bookworms/BookwormsApplication.kt) |
| Navigation, screen state, and focus | [BookwormsApp.kt](app/src/main/java/gay/ian/bookworms/ui/BookwormsApp.kt), [BookwormsViewModel.kt](app/src/main/java/gay/ian/bookworms/ui/BookwormsViewModel.kt) |
| Shelf, social views, and details | [LibraryScreens.kt](app/src/main/java/gay/ian/bookworms/ui/LibraryScreens.kt), [BookDetails.kt](app/src/main/java/gay/ian/bookworms/ui/BookDetails.kt) |
| Sources, refresh, and account isolation | [DefaultLibraryRepository.kt](app/src/main/java/gay/ian/bookworms/data/DefaultLibraryRepository.kt), [network adapters](app/src/main/java/gay/ian/bookworms/data/network) |
| Models, sorting, and intersections | [Models.kt](app/src/main/java/gay/ian/bookworms/domain/Models.kt), [LibraryRules.kt](app/src/main/java/gay/ian/bookworms/domain/LibraryRules.kt) |
| Artwork preparation | [DefaultArtworkRepository.kt](app/src/main/java/gay/ian/bookworms/data/DefaultArtworkRepository.kt) |
| Persistence and credentials | [Storage implementations](app/src/main/java/gay/ian/bookworms/data/storage), [Room schemas](app/schemas) |
| Ambient presentation | [AmbientDisplay.kt](app/src/main/java/gay/ian/bookworms/ui/AmbientDisplay.kt), [DisplayTimeline.kt](app/src/main/java/gay/ian/bookworms/ui/DisplayTimeline.kt) |
| Build, versions, and profiles | [app/build.gradle.kts](app/build.gradle.kts), [dependency catalog](gradle/libs.versions.toml), [baselineprofile](baselineprofile) |

Read [development](docs/DEVELOPMENT.md), [architecture](docs/ARCHITECTURE.md), [UI design](docs/UI_REVIEW.md), [testing](docs/TESTING.md), and [privacy](docs/PRIVACY.md) before changing the corresponding behavior. Use [releasing](docs/RELEASING.md) and [release readiness](docs/RELEASE_READINESS.md) for distribution through GitHub Releases, and [Google Play closed test](docs/GOOGLE_PLAY.md) for the same version on Google Play. Preserve [asset attribution](docs/ASSETS.md).

Run commands from this repository root:

| Purpose | Command |
| --- | --- |
| Select local toolchain paths | `source scripts/android-env.sh` |
| Full local suite, TV matrix, screenshot report | `scripts/test-local.sh --open` |
| Quick API 31 UI iteration and captures | `scripts/test-local.sh --ui --open` |
| Explicitly authorized private Hardcover preparation | `scripts/prepare-private-hardcover.sh --secret-reference op://VAULT/ITEM/FIELD` |
| Offline review using the prepared private snapshot | `scripts/test-local.sh --ui --private --open` |
| Lint, JVM tests, and debug APK | `scripts/check.sh` |
| Instrumentation on an isolated TV emulator | `scripts/test-tv.sh emulator-SERIAL` |
| Optimized release APK | `./gradlew :app:assembleRelease` after selecting the toolchain |
| Packaged profile and native-library checks | `python3 scripts/verify-release.py app/build/outputs/apk/release/app-release-unsigned.apk` |

Use the checked-in wrapper and pinned dependency catalog. Build the release APK separately from lint to avoid concurrent release-generation tasks contending for generated files. Follow [Testing](docs/TESTING.md) for Baseline Profile generation and device checks.

## Product and native TV behavior

- Preserve My Shelf, Year in Review, Feed (`Destination.FOLLOWING`), Compare Shelves, Book Club, Friends' Picks, Ambient, and Settings. Use native Compose for TV controls (`androidx.tv.material3`) with Compose Foundation scrolling layouts.
- Keep standalone uncropped covers, warm charcoal/cream/amber styling, one genre in shelf captions (up to three in details), and a compact accessible rating distribution. Preserve System/Light/Dark appearance.
- Every action must work with D-pad, Select, and Back. Keep the left drawer reachable, preserve independent comparison-row selection, and restore book focus and scroll position after details. Back must reach Android Home without loops.
- Respect TalkBack, increased text size, and disabled animations. Provide text equivalents for charts, focusable scrolling text, and explicit spoiler reveal. Use stable book keys and native focus APIs; do not repair focus with arbitrary delays or synthetic key injection in production.
- In-app ambient display starts only through an explicit action; the system screensaver (`BookwormsDream`) starts only from the TV's own idle timer. Both use cached content with no network requests; consume the first exit input, stop on backgrounding/session expiry/TalkBack, and clear screen-on flags on every exit. Respect device Energy Saver.
- AI/generated spines, cloud synchronization, ebook reading, and home-screen book carousels are outside the implemented Android scope. Do not enable or invent them while translating another platform's behavior.

## Data, concurrency, and privacy

- Support one active Hardcover account and one CWA account. Combine enabled libraries with source provenance; never mix prior-account data after credential replacement.
- Leave out readers the user blocked on Hardcover wherever other readers' content appears, including future views, settings, and pickers. `HardcoverClient.following()` and `reviews()` apply the block list; if it fails to load, fail the request rather than show unfiltered content.
- Keep access read-only. Use fixed allowlisted Hardcover GraphQL queries, verified account identities, Kotlin `Long` identifiers, complete pagination, and reading-edition metadata. CWA ownership must not invent reading dates or ratings.
- Require HTTPS, bounded OPDS pagination, same-origin CWA credential delivery, and disabled XML external entities. Credentials must not follow cross-origin redirects.
- Preserve complete prior snapshots after failed or partial refreshes. Keep the 24-hour freshness window, five-minute failure backoff, ten-second manual cooldown, concurrent-request coalescing, and stale-response/account-generation guards. Fetch social datasets only for enabled views and isolate their failures.
- Retain complete libraries for sorting and shared-read intersections before applying display limits. Preserve bounded transactional reads for large Room snapshots.
- Prepare bounded artwork collections before browsing. Focus movement, details, and display rotation read cached artwork without network requests. Keep expensive parsing, merging, sorting, image preparation, and decoding off the main thread with structured coroutines; do not swallow cancellation.
- Store credentials only in the device-only Android Keystore-backed vault. Keep literal secrets out of source, arguments, logs, screenshots, exports, fixtures, and Git. Account replacement invalidates social data, pending work, and protected artwork.
- A source that requires verification, for example after Hardcover rejects its login or a sync finds a different account, keeps its snapshot and skips refresh. Only the same account can reconnect it; connecting another account requires Disconnect first.
- Keep diagnostics sanitized and local. No analytics, advertising, remote crash-reporting SDK, automatic cloud backup, or device credential transfer.

## Writing and documentation

- Follow [Google's technical writing guidance](https://developers.google.com/style/highlights). Use active voice, precise terms, descriptive links, and sentence-case headings.
- Describe implemented behavior and verified limitations. Check defaults, paths, commands, and versions against code; update affected reference documents and entry points together.
- Keep proposed features and release gates distinct from implemented behavior. Remove stale candidate claims and resolved-issue narratives from permanent instructions.
- Keep dated results, traces, screenshots of real libraries, and performance measurements in ignored local result artifacts. Do not present an earlier passing run as evidence for changed code.
- Comments explain intent, boundaries, cancellation, focus timing, and invariants. Avoid comments that narrate obvious operations. Preserve third-party licenses and asset attribution; do not invent a license for the owner's code.

## Tests and review

- Default automated tests use deterministic fictional fixtures and fake external-service boundaries. They never retrieve real credentials or contact live/paid services. Control asynchronous completion and clocks; do not hide flaky behavior behind arbitrary sleeps or repeated retries.
- When the user explicitly authorizes live Hardcover data for local review, use the separate manual `scripts/prepare-private-hardcover.sh` workflow. It resolves an `op://` reference in host memory and uses production read-only queries to prepare credential-free metadata and bounded artwork under ignored `.local/private-hardcover`. Do not put a literal token in a command, environment variable, file, test, or emulator. Later preparation can reuse the ignored reference configuration; `--reader-id` selects one verified followed reader.
- `--private` changes the screenshot dataset only; other tests retain fake boundaries. Review uses the prepared snapshot and cached covers without live library requests. Preserve explicit denied/empty data states and inspect preparation warnings. Private screenshots contain personal and followed-reader data: keep them and their reports local, excluded from Git and store assets. Never replace committed fictional fixtures with private data.
- Prefer `scripts/test-local.sh` for the full local suite and `--ui` for focused UI iteration. Read the fresh report and inspect relevant screenshots; a generated gallery does not itself constitute visual approval. Finish source edits before the final run.
- Run lint, JVM tests, a debug build, and relevant TV instrumentation for behavior changes. Major navigation/data changes require minimum-API and current Google TV coverage. Keep real D-pad journeys that do not first inject semantic focus.
- Verify account changes, denied access, partial refreshes, large snapshots, Keystore invalidation, focus restoration, spoiler controls, recreation, and display exit when affected.
- Regenerate Baseline Profiles after material UI changes. Check optimized artifacts, ABI coverage, and 16 KB compatibility. Separate functional tests and profile collection from repeatable physical-TV performance measurements.
- Documentation-only changes need command/path/link and staged-content review; do not claim new runtime tests unless they ran. Record skipped, blocked, emulator, physical-device, and release results separately.
- Do not reset, uninstall, replace credentials, or run fixture instrumentation on a physical user's app to make a test pass. Use a matching-certificate update when authorized and preserve saved data.

## Before you push

Check each item that your change touches. These are the problems that reviews have found most often here.

- **Cancellation.** Every `catch` that can receive `CancellationException` rethrows it, and so does code that handles a `runCatching` failure.
- **Hardcover tokens.** Only HTTP 400 or 401 with OAuth error `invalid_grant` ends a login. Keep the token for `invalid_client`, other OAuth errors, timeouts, and malformed replies. Only JSON strings are token fields; a number, Boolean, object, or array is `SourceFailure.Kind.INVALID_DATA`. When a social-only sync can't use the login, ask the reader to reconnect.
- **Failed fetches.** A failed fetch, such as the Ignored shelf or the block list, fails its dataset; never treat it as an empty list.
- **Frame rate.** Every screen holds 60 fps on Google TV and Android TV. Keep sorting, filtering, formatting, and parsing out of composition, or in `remember` or `derivedStateOf`; read scroll, animation, and focus progress in layout or draw lambdas, such as `Modifier.offset { }` or `graphicsLayer { }`; give lazy lists stable keys; and keep network, database, and image decoding off the main thread and out of focus movement. No animation delays D-pad input, focus, or navigation.
- **Legibility.** Text is sized in sp, never dp, and is at least 12 sp. Text colors meet WCAG contrast against their background, 4.5:1 or 3:1 for large text, in the System, Light, and Dark appearances.
- **Tests.** At least one test builds each client with its production defaults and routes the request to MockWebServer through an interceptor that calls `chain.proceed`. Fixtures use invented titles and names.
- **Docs.** Search `docs/` for each name your change touches and correct every statement. Report `README.md` statements that need a change instead of editing them. Don't document a feature its flag turns off.

## Review

- Before a pull request merges into `main`, run the `defect-review` and `slop-review` skills once on its diff. For a change to how the app looks, run them after the owner approves the design.
- High-severity findings block a merge. Lower findings never block testing, merging, or installs, but fix them, because they include real bugs: the small ones in the same pull request, and the larger ones in one follow-up pull request.
- Review again at most once, and only after a fix that changes credentials, a shared record, or concurrency, or that fixes a blocking finding. Put findings that appear later in the follow-up pull request, not in another round on the same one.
- When you decline a finding, give the reason in the pull request.
- The Standing rules section of the workspace `AGENTS.md` holds the full review and merge rules.

## Git, versioning, and releases

- Keep this an independent repository; never initialize or commit the parent folder or sibling app. Verify author/committer identity before a commit. Keep identity changes repository-local unless explicitly requested.
- Commit source, tests, wrapper files, Room schemas, generated Baseline Profiles, and owned design sources. Exclude SDKs, caches, build outputs, device captures, exports, diagnostics, private keys, and signing material. Inspect staged paths and content before committing.
- Local commits do not authorize a remote, push, tag, or release. Follow the user's actual scope without asking again for actions already authorized.
- `app/build.gradle.kts` owns `versionName` and `versionCode`; preserve application ID `gay.ian.bookworms`. [Release readiness](docs/RELEASE_READINESS.md#candidate-build-and-automated-checks) explains how to choose them; don't bump versions for routine local edits.
- Releases are signed APKs on GitHub Releases, published by the [release workflow](.github/workflows/release.yml) when a version tag is pushed; [Releasing](docs/RELEASING.md) has the steps. The same version then goes to Google Play's closed test for Android TV, whose testers join the Google group `bookworms-beta`; [Google Play closed test](docs/GOOGLE_PLAY.md) has the steps.
- Reuse the GitHub release key in the repository secrets and 1Password. Never generate a replacement key to fix a routine signing issue or expose its password; `scripts/setup-release-signing.py` refuses to replace it without `--replace`. `.local/signing` holds the Play upload key, which signs the bundles for the closed test; keep it, because it is durable private material, not build cache.
- The example profile is the owner's private reading. It lives in the draft release `example-profile`, never in Git. A locally signed APK does not establish physical-TV readiness.
