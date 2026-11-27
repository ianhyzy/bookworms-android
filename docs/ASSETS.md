# Artwork and licenses

Bookworms branding is adapted from Ian Hyzy's original Bookworms artwork and is covered by this repository's [MIT License](../LICENSE).

## Launcher icon and TV banner

The launcher icon and the TV banner are adaptive icons in the 3D style of the Apple TV, iPhone, and Mac apps: two pink worms reading over an open purple book, on the cream paper gradient of those icons (`#FCF3E0` at the top to `#EFE0C2` at the bottom).

- **Launcher icon** (`android:icon`, [`ic_launcher.xml`](../app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml)): the whole book and both worms, inside the 66 dp circle at the center of the 108 dp layer, so circle, squircle, and rounded-square masks never cut them.
- **TV banner** (`android:banner`, [`ic_banner.xml`](../app/src/main/res/mipmap-anydpi-v26/ic_banner.xml)): the Apple TV icon's composition at 16:9. The worms sit inside the banner's safe area, and the book runs past the bottom and both sides of the layer, so the banner's mask crops it as the Apple TV's frame does. That crop goes against Google's advice not to crop a banner's logo, on purpose, to match the Apple TV icon. The app's name is printed in cream on the book's covers, "Book" on the left cover and "worms" on the right, split at the spine, with a cap height of about an eighth of the banner's so that Google TV's home row can read it.

Both icons share one background, [`launcher_background.xml`](../app/src/main/res/drawable/launcher_background.xml), a gradient that matches the paper over the visible icon. Their foregrounds are the PNGs `launcher_foreground.png` (432 × 432) and `banner_foreground.png` (960 × 540) in `res/drawable-nodpi`: whole adaptive layers at xxxhdpi, 1.5 times the visible icon in each direction.

### Regenerating

[`design/icon/bookworms.py`](../design/icon/bookworms.py) is the editable source: a Blender script that models the worms and the book and renders `launcher.png` (1296 × 1296) and `banner.png` (1920 × 1080) into `design/icon/layers/`. It is this repository's copy of the Apple TV app's model, with the Android framings and the banner's lettering added; keep the shared model of the worms and the book the same when either copy changes. Render the layers with Blender 5 from the repository root:

```sh
blender -b -P design/icon/bookworms.py
```

Then build the foregrounds from the layers with [uv](https://docs.astral.sh/uv/), which supplies Pillow:

```sh
uv run scripts/generate-icon.py
```

The script stops if any part of the launcher layer falls outside the 66 dp safe zone. Google shows the banner's safe area only as a picture, so check by eye that a new banner render keeps the worms inside it.

## Other artwork

The oak and walnut textures are by Jenelle van Heerden, distributed by Poly Haven under CC0. The app blends them at low opacity behind browsing views when **Wood background** is on:

- [White Oak Veneer](https://polyhaven.com/a/white_oak_veneer)
- [Black Walnut Veneer 01](https://polyhaven.com/a/black_walnut_veneer_01)
- [Poly Haven license](https://polyhaven.com/license)

The banner's lettering is [Inter](https://github.com/rsms/inter) Bold by The Inter Project Authors, under the SIL Open Font License 1.1 ([`OFL.txt`](../design/icon/OFL.txt)). [`design/icon/Inter-Bold.ttf`](../design/icon/Inter-Bold.ttf) is a static instance of the variable Inter that Blender bundles, at weight 700 and optical size 32, trimmed to the letters of "Bookworms". Blender sizes text by a font's bounding box, so the trimmed file keeps the whole instance's bounds in its `head` table; recalculating them makes the lettering larger. To letter other text, make a new instance with fontTools: pin the variable font's `wght` axis to 700 and `opsz` to 32 with `fontTools.varLib.instancer`, then subset it to the new letters with `pyftsubset` without recalculating bounds. The instance's internal name, "Inter Variable Display Bold", comes from the variable font; the license allows it. The font is used only to render the banner and isn't packaged in the app.

Material icons are provided by AndroidX under Apache 2.0. Platform serif and sans-serif fonts supply interface typography. Fictional sample covers are drawn locally.

The Gradle wrapper is distributed under Apache 2.0; its script headers and the JAR’s `META-INF/LICENSE` retain the upstream notices. AndroidX and other dependencies are resolved separately by Gradle and retain their upstream licenses.
