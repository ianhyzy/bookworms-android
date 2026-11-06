# Android TV UI design

## Design decisions

The selected direction is a full-screen warm charcoal background, cream typography, amber accents, and standalone book covers. Light and System appearance remain available. The app no longer renders wood textures or an enclosing bookshelf panel.

- Use the native TV modal navigation drawer: a collapsed icon rail expands over content with a scrim. Let native drawer items determine their width, and transfer focus after the destination composes.
- Use the drawer to identify the current destination; omit repeated screen titles and app-brand subtitles from content and display mode. Keep header actions right-aligned and label fictional sample content.
- Keep cover images uncropped and their resting surface transparent. Read image dimensions from the existing local cache off the main thread so the focus outline follows each cover. No cover request is started by browsing or opening details.
- Keep selected-book information below the shelf, with format icons and the most-tagged English genre. Comparison rows maintain independent selection and show the selected title and score.
- Use a compact ten-bin rating histogram, preserving half-star data and a complete spoken text equivalent. Details, settings, source entry and review dialogs support remote scrolling and increased text size.
- Match ambient presentation to the same tonal design, using cached covers and the existing session/accessibility rules.

The direction follows [Android TV layouts](https://developer.android.com/design/ui/tv/guides/styles/layouts), [navigation drawers](https://developer.android.com/design/ui/tv/guides/components/navigation-drawer), [cards](https://developer.android.com/design/ui/tv/guides/components/cards), and the [focus system](https://developer.android.com/design/ui/tv/guides/styles/focus-system). [Plex](https://support.plex.tv/articles/navigating-the-big-screen-apps/) uses left navigation and horizontal collections; [Netflix](https://www.netflix.com/tudum/articles/netflix-new-tv-layout) emphasizes selected-title information while browsing. These are reference patterns; Bookworms retains its own reading-focused layout.

## Social data and startup

Feed activity, the user's rated library, and each followed reader's library refresh independently. A failed activity feed does not block Compare Shelves, Book Club, or Friends' Picks. Errors are shown in the affected view, with retry; ordinary failures preserve complete cached datasets. Permission revocation and account replacement still clear inaccessible data.

Room snapshot and restore-journal reads use bounded text chunks within transactions. This preserves the version-1 schema and existing saved data while avoiding Android CursorWindow limits for multi-megabyte library rows. Loading failures retain data and expose a retry action rather than leaving an indefinite loading screen.

Fictional sample readers and reviews populate all four views without credentials, network access or persisted social records.

## Verification

See [Verification](VERIFICATION.md) for the build, emulator, screenshot and physical-device evidence locations. Generated artifacts and local ADB captures are under ignored `.local/verification/ui-pass/`.

The optional `UiReviewCaptureTest` uses only fictional data and captures all main screens, expanded navigation, details, source setup, reader selection, review/spoiler dialogs, settings sections, ambient presentation and light appearance. Enable it with `-Pandroid.testInstrumentationRunnerArguments.captureUiReview=true`; screenshots persist under `/sdcard/bookworms-ui-review/api-N/` for explicit ADB retrieval.
