# Android TV data sources

This file defines supported library data sources, connection methods, deduplication rules, and storage boundaries for Bookworms on Android TV. See [views](VIEWS.md) for display settings and options.

## Available sources

Configure sources in **Settings → Library sources**. The app supports one active account per provider, operating in a read-only manner without modifying remote accounts or downloading ebook binaries.

| Source | Connection method | Available data |
| --- | --- | --- |
| **Hardcover** | OAuth 2.0 Device Authorization Grant (with verification code and QR code) or direct Personal Access Token. The app [renews OAuth logins](docs/HARDCOVER_AUTHENTICATION.md#token-renewal). Enabled by default upon connection. | Library books, authors, descriptions, cover URLs, every finished read's date, read status and shelf, progress and start date of current reads, audiobook listening times, personal ratings, community ratings and distributions, publication years, page counts, formats, series, and genres. Social access provides followed-reader profiles, avatars, activity feeds, ratings, written reviews, and your Hardcover block list. |
| **Calibre-Web Automated (CWA)** | HTTPS OPDS endpoint with username and password. On Android 15+ (API 35+), requests local network runtime permission when accessing LAN servers. Disabled by default, and hidden in Settings while `OFFERS_CWA` is false unless a CWA source is already connected; the client, saved configuration, and sync remain. | Owned ebooks, authors, descriptions, categories/genres, publication dates, and authenticated cover images. Does not supply personal ratings or finish dates; catalog timestamps are not used as reading dates. |

### Credential security and isolation

- Credentials (OAuth tokens and HTTP basic passwords) are stored exclusively in the device-local Android Keystore-backed encrypted vault (`KeyStoreSecretVault`).
- Secrets never touch logs, diagnostic exports, screenshots, or backup archives.
- Replacing or disconnecting an account purges associated credentials, local cached social snapshots, and protected artwork.

## Combining and deduplicating data

- **Hardcover library**: Leaves out books with the **Ignored** status. Deduplicated by unique Hardcover book ID (`Long`). Keeps every finished read's date, newest first (`Book.finishedDates`); the newest is the finish date. A book without the list, as in snapshots saved before rereads were fetched, counts one read when it has a finish date. A book on **Currently Reading** keeps the latest unfinished read's start date and progress: Hardcover's percentage, else logged pages divided by the read edition's (then the library edition's, then the book's) page count, else logged seconds divided by the audio length; capped at 100%. Prefers edition-specific metadata over generic work metadata. For covers, considers the reader's edition, the book's default image, and its five most-read editions whose language matches the device or is unrecorded. Skips images under 300 pixels on the shorter side and nearly square images (usually author photos or audiobook art), then prefers portrait art and the larger image; the reader's edition counts as 20% taller. A reader's edition in another language is used only when no other image can serve.
- **CWA catalog**: Derives stable 64-bit IDs from SHA-256 hashes of the server address, username, and catalog entry ID.
- **Combined shelf**: Hardcover books merge only when their Hardcover IDs match, so two Hardcover books with the same title and author stay separate. A CWA book joins the Hardcover book whose title and author match after normalizing (diacritics removed, whitespace collapsed, lowercase); without one, or when the title is empty or the author unknown, it stays separate. Hardcover data takes precedence; CWA confirms ownership and supplements missing metadata.
- **Series**: The library query records each book's series memberships: series ID, trimmed name, position, featured and compilation flags, and size (primary book count, else total). Rows without a series or name are skipped. Each sync then fetches the names and main books of every series the books belong to, in batches of 50, keeping the most-read book at each whole-number position and only HTTPS covers. A failed series request keeps the library sync complete and keeps the previous snapshot's series.
- **Blocked readers**: Each refresh of followed readers and each community-review request first reads the readers you blocked on Hardcover. Blocked readers are left out of followed readers, so Feed, Compare Shelves, Book Club, and Friends' Picks drop their cached data at that refresh, and their community reviews don't appear. A failed block-list request fails that refresh or review request.
- **Feed**: Deduplicated by activity ID and book ID, keeping the latest event per book across all followed readers. Events without a book are left out.
- **Reader libraries**: Deduplicated by reader ID and Hardcover book ID, leaving out books with the **Ignored** status. Books require a personal rating (for **Top rated**) or a finish date (for **Recently read**).
- **Friends' Picks**: Combines ratings of 4–5 from synced followed-reader libraries and feed activity, one rating per reader and book, leaving out books in your Hardcover library that you finished or marked read. Ranked by reader count, then average rating, then title and ID. Downloads the libraries of up to 10 followed readers, most feed activity first, then following order; each library uses its own daily freshness gate. Friends' Picks downloads the feed even when the Feed view is off; then a failed feed request doesn't stop the library downloads.
- **Friends who read this**: Book details look up the book in every synced followed-reader library; readers you no longer follow are left out.
- **Year in Review**: Groups the combined library by the year and month of each finish date; a book joins each year it was finished in once, as of its latest finish that year. Skips books without a valid date. Statistics use every book in the year; genres count the first three English genres of each book. The cover shelf keeps every book when the year has at most 40, otherwise the 40 highest rated (unrated last, ties by most recent finish), in reading order.
- **Book Club**: Complete reader libraries are intersected by book ID before applying display limits to ensure shared titles are not omitted by shelf truncation. Evaluated with multi-tier ranking:
  1. Books with written reviews from both readers.
  2. Books with a written review from one reader.
  3. Books with ratings only.
  Within each tier, books are sorted by combined rating agreement or rating difference depending on user selection.

## Display limits and controls

| Collection | Default count | Bounds and controls |
| --- | --- | --- |
| **My Shelf** | 40 books | Steps of five from 5 to 40. Saved counts below 5 are kept until changed. |
| **Year in Review** | Up to 40 covers for the chosen year | Fixed. Statistics include every book finished that year. |
| **Feed** | Up to 20 activities | Fixed at 20 latest events. |
| **Friends' Picks** | 40 books from up to 10 readers' libraries | Fixed. |
| **Compare Shelves** | 40 books per row | Steps of five from 5 to 40 books per reader. |
| **Book Club** | 40 books | Shares the comparison count setting. |
| **Community reviews** | Up to 50 reviews | Fetched only when the details ratings box is selected; never cached or prefetched. |
| **Book details** | Single book | Displays selected edition metadata and cached artwork. |
| **Ambient mode** | Entire prepared library | Rotates through prepared books and social activities. |

## Fetch boundaries and freshness

| Dataset | Request strategy | Safety boundaries |
| --- | --- | --- |
| **Hardcover library** | Paged GraphQL query (100 books per page) | Max 100 pages (10,000 books). Requires short final page to confirm complete ingestion. Partial or failed syncs preserve existing complete snapshots. |
| **Followed readers & libraries** | Paged GraphQL query (100 entries per page) | Bounded to 1,000 pages per dataset. |
| **Feed activity** | Latest 100 events per group of up to 200 followed readers | One request per group; merged, deduplicated, and limited to 20 events. |
| **Series** | Batches of 50 series IDs | Requested after a complete library page set; a failure keeps the previous series. |
| **Block list** | Paged GraphQL query (100 entries per page) | Bounded to 100 pages. |
| **CWA catalog** | Bounded OPDS Atom XML feed | Bounded to 500 pages and 50,000 entries. Enforces strict HTTPS, same-origin credential redirection protection, and disables XML external entities (XXE). |

- **Transient retries**: Hardcover requests that fail with a server error, timeout, or dropped connection retry after about 2 and then 4 seconds, each with up to a second of jitter. A rate limit retries once when Retry-After is at most 30 seconds away. Authentication, permission, and GraphQL errors do not retry.
- **Active views**: Social datasets and artwork load only for views shown in the top bar or chosen for display mode.
- **Freshness window**: Ingested datasets remain fresh for 24 hours.
- **Failure backoff**: Failed network requests enter a 5-minute exponential backoff.
- **Manual refresh**: Manual sync via header button or Settings enforces a 10-second cooldown to prevent request floods.
- **Artwork preparation**: Artwork is fetched and cached in the background before browsing, avoiding runtime network requests during scrolling, focus changes, or ambient mode.

## Local persistence and backup

- **Room database**: Durable local storage for source snapshots, merged books, and social data.
- **DataStore Preferences**: Stores UI settings, view selections, font styles, date formats, and sorting choices.
- **Backup and restore**: Manual export creates a single JSON archive (`BackupArchive` schema v1). Contains preferences, source configurations (server URLs and usernames), and book snapshots. Strictly excludes credentials, tokens, social data, artwork, and diagnostics. Archives are validated for schema integrity and matching checksums before restoring.
