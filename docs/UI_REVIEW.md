# Android TV UI design

## Design decisions

The selected direction is a warm wall with standalone book covers, cream typography, and amber accents. By default a faint walnut (dark) or oak (light) texture sits over a warm gradient; **Settings → General → Wood background** switches to the plain charcoal or cream background. System, Light, and Dark appearance remain available. Text uses the system serif font by default; **Font** switches to sans-serif. Settings always uses the system sans-serif font and shows a serif sample beside the choice.

- Covers stand on a shelf board, with a soft contact shadow at each base that lightens while the cover is focused. Ambient shelves use the same board in dark wood. When every book fits and at least 40% of a shelf is empty, one of three framed photos stands in the empty space; views pick a photo each time they appear, and the two Side by Side shelves always get different photos.
- The drawer lists the enabled views, then **Ambient** and **Settings**. The Ambient page chooses which views ambient mode shows, independent of the drawer once chosen (until then it matches the drawer), plus the view interval and session length; it is the only place to start ambient mode. Data and covers are prepared for views in either set.
- My Shelf, Side by Side, and Shared Reads show up to 40 books (the default). Rows compose only the covers on screen.
- Settings has four tabs: **Views**, **Shelf**, **Sources**, and **General**, each in two columns. Focusing a tab selects it, and entering the tab row returns to the selected tab. Book-limit cards step by five from 5 to 40; their buttons stay enabled at the limits so focus never jumps.
- Per-view choices live on the view: Side by Side has the reader and **Top rated · All time** or **Recently read**; Shared Reads has the reader and **Rating agreement** or **Rating disagreement**. Both open on the first followed reader until the user picks one. Shared Reads ranks books with written reviews from both readers first.
- Following shows four activity cards per screen, each with the cover, the complete title, the reader's update, rating, and date.
- **Date format** (four choices) applies wherever dates appear. **Show spoilers for read books** reveals review spoilers only for books marked read in the connected Hardcover account; ambient mode always hides them.

- Use the native TV modal navigation drawer: a collapsed icon rail expands over content with a scrim. Let native drawer items determine their width, and transfer focus after the destination composes.
- Use the drawer to identify the current destination; omit repeated screen titles and app-brand subtitles from content and ambient mode. Keep header and per-view actions right-aligned and label fictional sample content.
- Keep cover images uncropped and their resting surface transparent. Read image dimensions from the existing local cache off the main thread so the focus outline follows each cover. No cover request is started by browsing or opening details.
- Keep selected-book information below the shelf: title, author, and a reading line with the format icon, format, finish date, and one genre. Comparison rows maintain independent selection and equal-width columns, so books line up between the rows. The Side by Side caption shows the selected book's reading line and both readers' ratings as gold stars.
- Reader names appear with their Hardcover profile photo, prepared with the covers. The signed-in account's own photo is not fetched; "You" shows a person symbol.
- Use a compact ten-bin rating histogram, preserving half-star data and a complete spoken text equivalent. Details, settings, source entry and review dialogs support remote scrolling and increased text size.
- Match ambient presentation to the same tonal design, using cached covers and the existing session/accessibility rules.

The direction follows [Android TV layouts](https://developer.android.com/design/ui/tv/guides/styles/layouts), [navigation drawers](https://developer.android.com/design/ui/tv/guides/components/navigation-drawer), [cards](https://developer.android.com/design/ui/tv/guides/components/cards), and the [focus system](https://developer.android.com/design/ui/tv/guides/styles/focus-system). [Plex](https://support.plex.tv/articles/navigating-the-big-screen-apps/) uses left navigation and horizontal collections; [Netflix](https://www.netflix.com/tudum/articles/netflix-new-tv-layout) emphasizes selected-title information while browsing. These are reference patterns; Bookworms retains its own reading-focused layout.

## Social data and startup

Following activity, the user's rated library and each comparison reader refresh independently. A failed activity feed does not block Side by Side or Shared Reads. Errors are shown in the affected view, with retry; ordinary failures preserve complete cached datasets. Permission revocation and account replacement still clear inaccessible data.

Room snapshot and restore-journal reads use bounded text chunks within transactions. This preserves the version-1 schema and existing saved data while avoiding Android CursorWindow limits for multi-megabyte library rows. Loading failures retain data and expose a retry action rather than leaving an indefinite loading screen.

Fictional sample readers and reviews populate all four views without credentials, network access or persisted social records.

## Verification

See [Verification](VERIFICATION.md) for the build, emulator, screenshot and physical-device evidence locations. Generated artifacts and local ADB captures are under ignored `.local/verification/ui-pass/`.

The optional `UiReviewCaptureTest` uses only fictional data and captures all main screens, expanded navigation, details, source setup, reader selection, review/spoiler dialogs, settings sections, ambient presentation and light appearance. Enable it with `-Pandroid.testInstrumentationRunnerArguments.captureUiReview=true`; screenshots persist under `/sdcard/bookworms-ui-review/api-N/` for explicit ADB retrieval.
