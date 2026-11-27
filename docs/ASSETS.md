# Artwork and licenses

Bookworms branding is adapted from Ian Hyzy's original Bookworms vector artwork and is covered by this repository's [MIT License](../LICENSE). Android launcher resources are independent exports; they use no Apple icon stack or platform assets.

`scripts/generate-assets.cjs` exports the adaptive-icon foreground and the 1280×720 TV banner (`app/src/main/res/drawable-nodpi`) from [bookworms.svg](../design/icon/bookworms.svg). With Node.js installed, install the pinned image renderer once, then run the generator and build a new app version to ship the result:

```sh
npm install --prefix .local/artwork sharp@0.35.4
node scripts/generate-assets.cjs
```

The oak and walnut textures are by Jenelle van Heerden, distributed by Poly Haven under CC0. The app blends them at low opacity behind browsing views when **Wood background** is on:

- [White Oak Veneer](https://polyhaven.com/a/white_oak_veneer)
- [Black Walnut Veneer 01](https://polyhaven.com/a/black_walnut_veneer_01)
- [Poly Haven license](https://polyhaven.com/license)

Material icons are provided by AndroidX under Apache 2.0. Platform serif and sans-serif fonts supply interface typography. Fictional sample covers are drawn locally.

The Gradle wrapper is distributed under Apache 2.0; its script headers and the JAR’s `META-INF/LICENSE` retain the upstream notices. AndroidX and other dependencies are resolved separately by Gradle and retain their upstream licenses.
