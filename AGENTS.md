# Android contributor instructions

These instructions apply throughout this independent Bookworms Android/Google TV repository. Follow explicit user instructions when they change the task's scope or requirements. Keep changes inside this repository; the sibling tvOS app and parent workspace are outside its build and Git history.

## Start here

Bookworms is a Kotlin and Compose for TV app for Android 12/API 31 and later. Use Android TV components, Android focus/navigation, accessibility, and lifecycle behavior. Product behavior and licensed branding may be shared with other platforms; Apple APIs, UI mechanisms, remote assumptions, and release tooling do not apply.

| Task | Starting points |
| --- | --- |
| App lifecycle and dependencies | [MainActivity.kt](app/src/main/java/gay/ian/bookworms/MainActivity.kt), [BookwormsApplication.kt](app/src/main/java/gay/ian/bookworms/BookwormsApplication.kt) |
| Navigation, screen state, and focus | [BookwormsApp.kt](app/src/main/java/gay/ian/bookworms/ui/BookwormsApp.kt), [BookwormsViewModel.kt](app/src/main/java/gay/ian/bookworms/ui/BookwormsViewModel.kt) |
| Shelf, social views, and details | [LibraryScreens.kt](app/src/main/java/gay/ian/bookworms/ui/LibraryScreens.kt), [BookDetails.kt](app/src/main/java/gay/ian/bookworms/ui/BookDetails.kt) |
| Sources, refresh, and account isolation | [DefaultLibraryRepository.kt](app/src/main/java/gay/ian/bookworms/data/DefaultLibraryRepository.kt), [network adapters](app/src/main/java/gay/ian/bookworms/data/network) |
| Models, sorting, and intersections | [Models.kt](app/src/main/java/gay/ian/bookworms/domain/Models.kt), [LibraryRules.kt](app/src/main/java/gay/ian/bookworms/domain/LibraryRules.kt) |
| Artwork preparation | [DefaultArtworkRepository.kt](app/src/main/java/gay/ian/bookworms/data/DefaultArtworkRepository.kt) |
| Persistence, credentials, and restore | [Storage implementations](app/src/main/java/gay/ian/bookworms/data/storage), [Room schemas](app/schemas) |
| Ambient presentation | [AmbientDisplay.kt](app/src/main/java/gay/ian/bookworms/ui/AmbientDisplay.kt), [DisplayTimeline.kt](app/src/main/java/gay/ian/bookworms/ui/DisplayTimeline.kt) |
| Build, versions, and profiles | [app/build.gradle.kts](app/build.gradle.kts), [dependency catalog](gradle/libs.versions.toml), [baselineprofile](baselineprofile) |

Read [development](docs/DEVELOPMENT.md), [architecture](docs/ARCHITECTURE.md), [UI design](docs/UI_REVIEW.md), [testing](docs/TESTING.md), and [privacy](docs/PRIVACY.md) before changing the corresponding behavior. Use [release preparation](docs/RELEASING.md) and [release readiness](docs/RELEASE_READINESS.md) for distribution. Preserve [asset attribution](docs/ASSETS.md) and [store artwork sources](docs/store/ASSETS.md).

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
| Optimized release bundle | `./gradlew :app:bundleRelease` after selecting the toolchain |
| Packaged profile and native-library checks | `python3 scripts/verify-release.py app/build/outputs/bundle/release/app-release.aab` |

Use the checked-in wrapper and pinned dependency catalog. Build the release bundle separately from lint to avoid concurrent release-generation tasks contending for generated files. Follow [Testing](docs/TESTING.md) for Baseline Profile generation and device checks.

## Product and native TV behavior

- Preserve My Shelf, Year in Review, Feed, Compare Shelves, Book Club, Friends' Picks, and Settings. Any view except Settings can be hidden, but one view always stays visible; ambient mode chooses its views separately. Use native Compose for TV controls (`androidx.tv.material3`) with Compose Foundation scrolling layouts.
- Keep standalone uncropped covers, warm charcoal/cream/amber styling, the most-tagged English genre in captions (up to three in details), format icons, and a compact accessible rating distribution. Preserve System/Light/Dark appearance.
- Every action must work with D-pad, Select, and Back. Keep the left drawer reachable, preserve independent comparison-row selection, and restore book focus and scroll position after details. Back must reach Android Home without loops.
- Respect TalkBack, increased text size, and disabled animations. Provide text equivalents for charts, focusable scrolling text, and explicit spoiler reveal. Use stable book keys and native focus APIs; do not repair focus with arbitrary delays or synthetic key injection in production.
- Ambient display starts only through an explicit action. Use cached content; consume the first exit input, stop on backgrounding/session expiry/TalkBack, and clear screen-on flags on every exit. Respect device Energy Saver.
- AI/generated spines, Book Wall, companion spine designs and series looks, cloud synchronization, ebook reading, and home-screen book carousels are outside the implemented Android scope. Do not enable or invent them while translating another platform's behavior.

## Data, concurrency, and privacy

- Support one active Hardcover account and one CWA account. Settings offers CWA only while `OFFERS_CWA` is true (currently false); an existing CWA connection keeps syncing and stays manageable. Combine enabled libraries with source provenance; never mix prior-account data after credential replacement.
- Keep access read-only. Retry Hardcover 5xx, timeouts, and dropped connections after about 2 and 4 seconds, and a 429 once when Retry-After is at most 30 seconds; never retry authentication or permission failures. Renew OAuth logins a day before expiry (or halfway through a short lifetime) and once after a 401, one renewal at a time; never resend a refresh token, treat only HTTP 400/401 `invalid_grant` as a rejected one, and revoke OAuth logins on disconnect. Community reviews are the only per-book request and run only when the user selects the details ratings box. Use fixed allowlisted Hardcover GraphQL queries, verified account identities, Kotlin `Long` identifiers, complete pagination, and reading-edition metadata. CWA ownership must not invent reading dates or ratings.
- Require HTTPS, bounded OPDS pagination, same-origin CWA credential delivery, and disabled XML external entities. Credentials must not follow cross-origin redirects.
- Preserve complete prior snapshots after failed or partial refreshes. Keep the 24-hour freshness window, five-minute failure backoff, ten-second manual cooldown, concurrent-request coalescing, and stale-response/account-generation guards. Fetch social datasets only for enabled views and isolate their failures.
- Retain complete libraries for sorting and shared-read intersections before applying display limits. Preserve bounded transactional reads for large Room snapshots and the restore journal.
- Prepare bounded artwork collections before browsing. Focus movement, details, and display rotation read cached artwork without network requests. Keep expensive parsing, merging, sorting, image preparation, and decoding off the main thread with structured coroutines; do not swallow cancellation.
- Store credentials only in the device-only Android Keystore-backed vault. Keep literal secrets out of source, arguments, logs, screenshots, exports, fixtures, and Git. Account replacement invalidates social data, pending work, and protected artwork.
- Manual backups contain preferences, non-secret source configuration, and source snapshots. Exclude credentials, social caches, artwork, and diagnostics. Validate the complete archive before confirmed replacement; interrupted restore must preserve coherent previous data. Require matching account verification before restored sources refresh.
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
- Verify account changes, denied access, partial refreshes, large snapshots, corrupt/interrupted backup, Keystore invalidation, missing/canceled document pickers, focus restoration, spoiler controls, recreation, and display exit when affected.
- Regenerate Baseline Profiles after material UI changes. Check optimized artifacts, ABI coverage, and 16 KB compatibility. Separate functional tests and profile collection from repeatable physical-TV performance measurements.
- Documentation-only changes need command/path/link and staged-content review; do not claim new runtime tests unless they ran. Record skipped, blocked, emulator, physical-device, and Play results separately.
- Do not reset, uninstall, replace credentials, or run fixture instrumentation on a physical user's app to make a test pass. Use a matching-certificate update when authorized and preserve saved data.

## Git, versioning, and releases

- Keep this an independent repository; never initialize or commit the parent folder or sibling app. Verify author/committer identity before a commit. Keep identity changes repository-local unless explicitly requested.
- Commit source, tests, wrapper files, Room schemas, generated Baseline Profiles, owned design sources, and documented fictional store assets. Exclude SDKs, caches, build outputs, device captures, exports, diagnostics, private keys, and signing material. Inspect staged paths and content before committing.
- Local commits do not authorize a remote, push, Play upload, tester invitation, or publication. Follow the user's actual scope without asking again for actions already authorized.
- `app/build.gradle.kts` owns `versionName` and `versionCode`; preserve application ID `gay.ian.bookworms`. Increase the code for each new upload candidate after checking Play's highest used code. Never assume deleting a draft frees a code, and do not bump versions for routine local edits.
- Reuse the existing upload key. `.local/signing` contains durable private material, not disposable build cache. Never generate a replacement key to fix a routine signing issue or expose its password.
- Preserve each upload candidate and its mapping/symbols with source commit, toolchain, expected version, hashes, and results in ignored local artifacts. Validate the exact signed candidate and use the dedicated Android TV track. A locally signed APK/AAB does not establish Play acceptance or physical-TV readiness.

<!-- BACKLOG.MD GUIDELINES START -->
<!-- backlog.md-instructions-version: 1.52.0 -->
<CRITICAL_INSTRUCTION>

## Backlog.md Workflow

This project uses Backlog.md for task and project management.

**At the beginning of each conversation in this project, run `backlog instructions overview` before answering or taking action. Re-read it only if you have not read it yet in the current conversation.**

Use the overview to decide whether to search, read, create, or update Backlog tasks.

Before task lifecycle actions, read the matching detailed guide:
- `backlog instructions task-creation` before creating or splitting tasks
- `backlog instructions task-execution` before planning, changing status or assignee, adding a plan or implementation notes, or implementing task work
- `backlog instructions task-finalization` before checking acceptance criteria, writing final summaries, or moving tasks to terminal statuses

Use `backlog <command> --help` before running unfamiliar commands. Help shows options, fields, and examples.

Do not edit Backlog task, draft, document, decision, or milestone markdown files directly. Use the `backlog` CLI so metadata, relationships, and history stay consistent.

</CRITICAL_INSTRUCTION>
<!-- BACKLOG.MD GUIDELINES END -->
