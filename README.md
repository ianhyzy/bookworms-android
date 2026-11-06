# Bookworms for Android TV

Bookworms displays your reading libraries on Android TV and Google TV running Android 12 or later. The app uses Kotlin and Compose for TV, with native D-pad navigation, a left navigation drawer, full book covers, and a warm charcoal background with cream text and amber accents.

This directory is an independent Git repository. It builds without the Apple app or a companion server.

This initial source version is intended for development and testing. Repository publication does not certify Google Play production readiness; physical-TV accessibility, performance, and release-specific checks remain in the [release checklist](docs/RELEASE_READINESS.md).

## Build

Use Android Studio Quail 4 (2026.1.4) or a compatible newer version. Install Android SDK 37, Build Tools 37.0.0, and a TV emulator image. Point `local.properties` at your SDK using `sdk.dir=/absolute/path/to/sdk`. That file is ignored by Git.

The checked-in Gradle wrapper pins Gradle 9.6.0. The project uses Android Gradle Plugin 9.4.0, Kotlin 2.4.20, and Compose for TV 1.1.0. Android Studio's bundled JDK is suitable.

```sh
scripts/test-local.sh --open       # Full local TV test suite and screenshot report
scripts/test-local.sh --ui --open  # Faster UI iteration
```

The scripts use Android Studio's bundled JDK on macOS if `JAVA_HOME` is unset. They default to a project-local SDK under `.local/sdk`; set `ANDROID_HOME` and `local.properties` for another location. Open this directory in Android Studio to use the IDE SDK and emulator tools.

The full suite creates disposable Android TV 12 (1080p) and Google TV 16 (4K, 16 KB) emulators, runs lint and tests, and captures every screen. See [Testing](docs/TESTING.md) for prerequisites, the report gallery, and physical-device limitations.

Tests use fictional data by default. To review your own Hardcover library after explicitly authorizing access, prepare a private snapshot once with the 1Password CLI, then reuse it offline:

```sh
scripts/prepare-private-hardcover.sh --secret-reference 'op://VAULT/ITEM/FIELD'
scripts/test-local.sh --ui --private --open
```

Replace the reference with your existing Hardcover token field; never paste a token into the command. Run `scripts/prepare-private-hardcover.sh` again to refresh using the saved local reference. The token stays in host memory; only credential-free metadata and covers reach the disposable emulator. Private data and screenshot reports stay under ignored `.local` directories. See [Private library review](docs/TESTING.md#private-library-review) for full-matrix runs, comparison readers, and limitations.

## Connect your libraries

Open **Settings → Library sources → Hardcover → Connect**. The two-step guide shows a QR code for [Hardcover’s API page](https://hardcover.app/account/api), lists all five required read scopes, and explains how to paste a Personal Access Token with the Google TV phone remote. Leave write permissions and full access off. The app verifies the account before saving the credential. See [Hardcover setup](docs/HARDCOVER_AUTHENTICATION.md) for the complete steps.

Settings currently hides new Calibre Web Automated (CWA) connections; an existing CWA connection keeps syncing and can be managed or disconnected. For CWA, enter the HTTPS server address and a local account with OPDS access. Configure HTTPS with a certificate trusted by Android. For a private Tailscale server, connect Tailscale on the TV separately. Android 17 requires local-network permission for a CWA server on the LAN; the source settings provide the permission action.

One active account per provider is supported. The app only reads metadata and cover artwork; it never downloads ebooks or writes to your source accounts. Without a connection, labeled fictional books and readers are available in every view.

## Browse

- **My Shelf:** All or Read books (Owned books when a CWA library has one), with up to three current reads first and their progress; sort by reading date, rating, publication year, title, author, length, or Hot Takes. The limit defaults to 40 and changes in steps of five.
- **Year in Review:** Each year's books, pages, ratings, busiest month, genres, formats, records, and covers; rereads count in each year they were read.
- **Feed:** Recent activities from readers you follow.
- **Compare Shelves:** Your Hardcover books alongside one followed reader.
- **Book Club:** Shared rated books, each reader's score, and written reviews with explicit spoiler reveal.
- **Friends' Picks:** Books readers you follow rated 4 stars or higher that you haven't read.

Select a cover for details, including the book's series and the followed readers who read it; author and genre buttons narrow My Shelf. Back returns to the same book. The full library remains cached behind the display limit. Manual refresh bypasses freshness checks, with a ten-second cooldown. Automatic refresh uses a 24-hour freshness window and five-minute failure backoff. Sources requiring reconnection remain offline. Temporary failures preserve the previous complete snapshot.

**Start display** starts a foreground presentation of enabled views with cached content. The first remote input exits. This mode is not a system screensaver replacement and does not override the TV's Energy Saver settings.

## Store and restore

Library metadata and settings stay on the TV. Credentials are encrypted with Android Keystore keys and excluded from backups. There is no cloud synchronization, analytics, advertising, or remote crash-reporting SDK.

Storage settings export and import versioned JSON backups through a compatible Android document picker. A TV without a compatible picker cannot export/import until one is installed. Export contains reading metadata and non-secret source configuration; keep the file in a location you trust. It excludes credentials, social caches, downloaded artwork, and request history. Restore requires confirmation and matching account verification before source refresh.

AI spines, ebook reading, Fire TV support, home-screen book carousels, and cross-platform cloud sync are outside this release.

For installation and updates through Google Play, use the [Internal testing guide](docs/INTERNAL_TESTING.md).

Use the [verification guide](docs/VERIFICATION.md) to locate candidate-specific evidence and the [release-readiness checklist](docs/RELEASE_READINESS.md) to track remaining gates.

Contributors should start with [CONTRIBUTING.md](CONTRIBUTING.md), [AGENTS.md](AGENTS.md) and [development setup](docs/DEVELOPMENT.md). See [architecture](docs/ARCHITECTURE.md), [UI design](docs/UI_REVIEW.md), [testing](docs/TESTING.md), [privacy](docs/PRIVACY.md), [release preparation](docs/RELEASING.md), and [asset licenses](docs/ASSETS.md).

## License

Bookworms is licensed under the [MIT License](LICENSE). Third-party materials retain their respective licenses; see [artwork and attribution](docs/ASSETS.md).
