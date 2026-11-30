# Development setup

Read [contributor instructions](../AGENTS.md) before editing. Run commands from this repository's root. This is a standalone Android project; its source, assets, tests, and build configuration do not depend on another platform's checkout.

## Toolchain

Open the repository in Android Studio. Use a JDK compatible with the pinned Android Gradle Plugin and Gradle wrapper; Android Studio's bundled JDK is the local default. Java and Kotlin compilation target JVM 17.

Install Android SDK Platform 37, Build Tools 37.0.0, Platform Tools, and TV emulator images for API 31 and a newer Google TV release. Include a 16 KB image for native-library checks. The application supports Android 12/API 31 and later.

The sources of truth are:

| Configuration | File |
| --- | --- |
| Gradle version and distribution checksum | [Wrapper properties](../gradle/wrapper/gradle-wrapper.properties) |
| Plugin and dependency versions | [Version catalog](../gradle/libs.versions.toml) |
| SDK levels, app version, R8, and dependency declarations | [Application build](../app/build.gradle.kts) |
| Profile-generation and benchmark module | [Baseline Profile build](../baselineprofile/build.gradle.kts) |
| Local toolchain paths | [Toolchain lookup](../scripts/android_env.py) |

Use the checked-in `./gradlew`; a system Gradle installation is unnecessary. Every repository script resolves the toolchain through the toolchain lookup, and `source scripts/android-env.sh` loads the same paths into a bash or zsh shell. The SDK is `sdk.dir` from an ignored `local.properties` file, which Gradle also prefers, else `ANDROID_HOME`, else `.local/sdk`. Paths already set in `JAVA_HOME` and `GRADLE_USER_HOME` are kept; otherwise Gradle uses `.local/gradle`, and the JDK is Android Studio's bundled JDK on macOS or Windows, else the newest installed Eclipse Temurin 17 on Windows. An empty variable counts as unset. The lookup configures paths but does not install tools.

For a different SDK, put `sdk.dir=/absolute/path/to/sdk` in `local.properties`; Gradle and the scripts both read it before `ANDROID_HOME`. Where neither JDK is installed, set `JAVA_HOME`.

## Build and test

```sh
scripts/test-local.sh --open
scripts/test-local.sh --ui --open
```

The full suite creates isolated disposable API 31 and API 36 TV emulators, runs lint/JVM/instrumentation checks, and produces an HTML screenshot gallery. `--ui` runs the quicker API 31 UI suite. Install the pinned matrix images once using [Testing](TESTING.md); no manually started emulator is needed. Existing AVDs and physical TVs are not used. `scripts/check.sh` remains available for build checks without an emulator. On Windows, use `scripts\test-local.ps1` and `scripts\check.ps1`; see [Testing](TESTING.md#windows).

For direct Gradle and ADB commands, load the same environment first:

```sh
source scripts/android-env.sh
./gradlew :app:assembleDebug
adb devices
```

The debug APK is `app/build/outputs/apk/debug/app-debug.apk`. Build the release APK in a separate invocation from lint and tests:

```sh
./gradlew :app:assembleRelease
python3 scripts/verify-release.py app/build/outputs/apk/release/app-release-unsigned.apk
```

The release build enables code and resource shrinking. Gradle signs it only when the GitHub release key's environment variables are set, as in the release workflow; otherwise, the APK is unsigned. See [releasing](RELEASING.md) for signing and publication.

Follow [testing](TESTING.md) for the emulator matrix, real D-pad events, screen captures, Baseline Profile generation, and performance measurement. Profiles under `app/src/release/generated/baselineProfiles` are checked-in build inputs; regenerate them after material navigation or rendering changes. A successful build does not establish functional or physical-TV verification.

## Example profile

The owner's example profile is his real reading history, so it stays out of Git: `.gitignore` lists the repository-root `ExampleProfile/` folder. The app build copies `ExampleProfile/*.json` into the APK's assets under `ExampleProfile/` whenever the folder exists, and a build without `ExampleProfile/library-v1.json` doesn't offer **View example profile**. For a local build, export it with the Apple TV repository's script, `python3 -I scripts/export-example-profile.py --out ExampleProfile` in `tvos`, and copy that folder's `library-v1.json` and `cover-choices-v1.json` into this repository's `ExampleProfile/`. Android reads only those two files. Tests never read it; they use fictional profiles. Keep screenshots of it under the ignored `.local/`.

## Stable identifiers

| Purpose | Identifier |
| --- | --- |
| Application ID and namespace | `gay.ian.bookworms` |
| Application class | `BookwormsApplication` |
| Launcher activity | `gay.ian.bookworms.MainActivity` |
| Room database | `bookworms.db` |
| DataStore preferences | `bookworms_preferences` |

Changing the application ID or signing certificate prevents ordinary in-place updates. Renaming storage files can orphan a saved library. Treat identifier and schema changes as compatibility work, not branding edits.

The [manifest](../app/src/main/AndroidManifest.xml) requires Leanback, makes touch input optional, and declares the TV launcher entry. Keep the app TV-only.

## Data and account boundaries

See [architecture](ARCHITECTURE.md) for module responsibilities and [privacy](PRIVACY.md) before changing retention or external transfers.

- Keep complete source snapshots in Room; display limits apply after filtering, sorting, and full-library intersections. Preserve chunked reads for large Unicode snapshots and social payloads so they do not exceed a database cursor window.
- Keep Room schemas in `app/schemas`. Schema changes need an explicit migration and retained-data verification; destructive migration is not routine recovery.
- Credentials use a device-only Android Keystore-backed vault. Lost or invalidated keys require source reconnection; do not copy vault files between devices or put tokens in commands, fixtures, logs, or Git.
- Use fixed read-only Hardcover queries and same-origin authenticated HTTPS requests for CWA. Account changes must invalidate stale responses and social caches. Disconnect, and connecting another account, must delete the source's prepared covers, protected ones included.
- Focus movement, details, and ambient display consume prepared local artwork. Network requests and expensive decoding, sorting, and merging belong outside composable rendering and remote-input handlers.

Automated tests use fictional libraries and fake network responses by default. Real source checks are separate, explicitly authorized read-only exercises through the normal credential UI or the [private preparation workflow](TESTING.md#private-library-review). Use [Hardcover setup](HARDCOVER_AUTHENTICATION.md) for the sign-in card and read scopes.

## Work with a physical TV

Use the owner's authorized TV and select its ADB serial explicitly. Devices supporting Wireless debugging use pairing and connection ports shown in Developer options; other TVs may expose network ADB after enabling debugging. Accept the authorization prompt on the TV. Do not assume one port or pairing flow works for every model.

An authorized local APK update must use the same signing certificate as the installed app. Compare the candidate certificate with the recorded installation certificate before updating. GitHub releases, Google Play's copies, and local debug builds carry separate signing identities; an APK signed with one can't update an app installed with another ([Releasing](RELEASING.md) and [Google Play closed test](GOOGLE_PLAY.md) explain the keys).

```sh
source scripts/android-env.sh
BOOKWORMS_DEVICE='authorized-device-serial'
adb -s "$BOOKWORMS_DEVICE" get-state
"$ANDROID_HOME/build-tools/37.0.0/apksigner" verify --print-certs /path/to/bookworms.apk
# Continue only after confirming the installed and candidate certificates match.
adb -s "$BOOKWORMS_DEVICE" install -r /path/to/bookworms.apk
adb -s "$BOOKWORMS_DEVICE" shell am start -n gay.ian.bookworms/.MainActivity
```

Preserve accounts and saved data. Do not uninstall the app or clear its storage to work around signing, startup, or refresh failures. Avoid capturing credential-entry screens or retrieving private app files. Store authorized screenshots and sanitized diagnostics under ignored `.local/` paths.

Use a release-equivalent optimized build for physical performance checks. Record the device, OS, ABI, artifact hash, input sequence, and measurement overhead. Emulator timing and instrumented functional runs do not establish couch-distance readability, spoken TalkBack behavior, frame pacing, or sustained display-session behavior.

## Repository and release hygiene

Keep source, the Gradle wrapper, exported Room schemas, generated profiles, owned branding, licensed assets, and maintained documentation in Git. Keep SDKs, caches, build products, signing material, credentials, screenshots of real accounts, and dated result artifacts out of Git. Preserve [asset attribution](ASSETS.md).

Before a commit, inspect the staged changes for private data and generated build output. For documentation-only edits, verify commands, implementation claims, and relative links; do not imply that app tests were rerun. Keep candidate gates in [release readiness](RELEASE_READINESS.md), procedures in [testing](TESTING.md), and exact results in ignored local artifacts described by [verification](VERIFICATION.md).
