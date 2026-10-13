# Google Play upload artwork

These PNGs use the approved Bookworms SVG: two pink worms reading the purple book. The characters, gaze, colors, and page/cover order are preserved. Export layouts are independent Android assets.

| Play Console field | Upload | Format |
| --- | --- | --- |
| App icon | [icon-512.png](icon-512.png) | 512×512, 32-bit RGBA PNG, sRGB, 25,617 bytes |
| Feature graphic | [feature-1024x500.png](feature-1024x500.png) | 1024×500, 24-bit RGB PNG, sRGB, no alpha |
| Android TV banner | [banner-1280x720.png](banner-1280x720.png) | 1280×720, 24-bit RGB PNG, sRGB, no alpha |

The store icon is a full opaque square with an alpha channel, no baked corner mask, and no exterior drop shadow. Google Play applies its own mask and shadow. The store icon is below Google's 1 MB limit. The feature graphic and TV banner contain no alpha channel. All exports contain an sRGB ICC profile.

`banner-320x180.png` is a launcher-size preview. Use **banner-1280x720.png** in Play Console's Android TV banner field.

## Accessible descriptions

- App icon: Two pink bookworms reading a purple book together on a cream background.
- Feature graphic: Bookworms. Your reading, on the big screen. Two pink worms share a purple book.
- TV banner: Two pink worms reading a purple book above the name Bookworms.

## Reproduce or edit

The independent canonical artwork is [bookworms.svg](../../design/icon/bookworms.svg). Generated, editable store layouts are [icon.svg](../../design/play/icon.svg), [feature.svg](../../design/play/feature.svg), and [tv-banner.svg](../../design/play/tv-banner.svg). Edit `scripts/generate-assets.cjs` for repeatable layout changes; rerunning the generator replaces the generated SVGs.

With Node.js installed, install the pinned image renderer once:

```sh
npm install --prefix .local/artwork sharp@0.35.4
node scripts/generate-assets.cjs --store-only
```

`--store-only` exports the three Play PNGs and their SVG layouts without updating launcher resources or rebuilding the app. Store artwork can be uploaded independently of the signed app bundle. Running the generator without that flag also exports Android launcher resources; build a new app version to distribute launcher changes.

The generator verifies dimensions, PNG channel count, 8-bit channels, embedded sRGB, and the icon file-size limit. These exports were also visually inspected for cropping, centering, legibility, and preserved artwork.

## Google specifications

- [Play preview assets: icon, feature graphic, and TV banner](https://support.google.com/googleplay/android-developer/answer/9866151?hl=en-GB)
- [Play icon design specifications](https://developer.android.com/distribute/google-play/resources/icon-design-specifications)
- [Android TV launcher icon and banner guidelines](https://developer.android.com/design/ui/tv/guides/system/tv-app-icon-guidelines)

## Current app screenshots

`screenshot-shelf-1920x1080.png` and `screenshot-details-1920x1080.png` are direct 1920×1080 captures of the charcoal UI on the Android TV emulator, with clearly fictional books and rating fixtures and no credentials or personal library data. They predate the current shelf board, drawer views, and details layout. Refresh them from the candidate before a store update; checked-in assets do not establish what is currently published in Play Console.
