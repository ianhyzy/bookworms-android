# Architecture

One application module owns Android UI and production behavior. The separate `baselineprofile` test module generates performance profiles; it is not another application.

- `domain` defines immutable serializable models, source/repository interfaces, source merging, shelf selection, comparisons, and fictional fixtures.
- `data/network` implements fixed read-only Hardcover GraphQL documents and bounded CWA OPDS requests with provider-specific authentication.
- `data/storage` owns Room snapshots, DataStore preferences, Keystore-encrypted credentials, and the backup codec.
- `DefaultLibraryRepository` coordinates source snapshots, account generations, refresh gates, social data, artwork preparation, and a sanitized local request ledger.
- `DefaultArtworkRepository` prepares authenticated artwork and reader profile photos into a bounded local cache (240 entries). Hardcover supplies a preferred cover and a fallback: the sharper portrait of the reading edition's image and the book's default image, rejecting images under 300 pixels or nearly square. A failed cover falls back to the alternate and is retried once. UI callers receive cached paths, never credentials or remote requests.
- `ui` owns Compose for TV screens and the ViewModel. Native TV Material controls, Foundation scrolling, Android focus, lifecycle, and Back handling define interaction.

Source snapshots are complete before replacement. CWA contributes ownership; Hardcover retains reading metadata when normalized title and author match. Display limits never truncate the stored library or change the shared-book intersection. Identifiers are 64-bit.

Account changes invalidate outstanding results and protected artwork. Library metadata survives temporary failures and lost credentials. Social data is local, scoped to the verified Hardcover account, with at most one comparison reader's library retained, and excluded from exports.

Room and DataStore restore use a journal so interruption cannot publish mismatched settings and snapshots. Backups are validated before the active state changes. Credentials are separate from snapshots and never serialized into the interchange format.

The parent workspace's Apple-specific architecture, controls, focus rules, and release tooling do not apply. The Android app shares product behavior and licensed branding only.
