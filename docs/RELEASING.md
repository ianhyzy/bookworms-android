# Releasing

Bookworms for Android TV ships each release in two places: as a signed APK on the repository's [GitHub Releases](https://github.com/ianhyzy/bookworms-android/releases) page, and as a bundle in [Google Play's closed test](GOOGLE_PLAY.md). Pushing a version tag runs the [release workflow](../.github/workflows/release.yml), which builds the release APK with the example profile, signs it, checks it, and publishes a release with the APK and notes that link to the README's install prompt. Keep the application ID `gay.ian.bookworms` and the signing key stable, so that `adb install -r` updates an installed copy and keeps its data.

## One-time signing setup

The owner runs this once on his Mac, signed in to 1Password (`op`) and GitHub (`gh`):

```sh
python3 scripts/setup-release-signing.py
```

It creates a 4096-bit RSA key in a PKCS12 keystore with a random password, saves the keystore file and password to the 1Password item **Bookworms Android release key** in the Private vault (`--vault` picks another), and sets the repository secrets `BOOKWORMS_RELEASE_KEYSTORE_BASE64` and `BOOKWORMS_RELEASE_KEYSTORE_PASSWORD`. It prints only the certificate's SHA-256 fingerprint. It refuses to run when the item or either secret exists. `--replace` makes a new key and archives the old item, but copies signed with the old key then can't update in place: readers must uninstall, which deletes their saved data. If the script stops after saving the item, for example because `gh secret set` failed, run it again with `--replace`; before the first release, that loses nothing.

The release key made on 27 November 2026 has the certificate SHA-256 fingerprint `38:34:FB:DE:BD:9D:32:54:27:15:4B:52:31:DF:CA:70:6D:2C:8F:96:E9:08:B5:F8:E4:8A:63:8D:6B:5B:B2:9B`. Every GitHub release must carry this certificate, so `adb install -r` can update an installed copy.

The key belongs to GitHub releases only. It is separate from the Google Play upload key in `.local/signing` and from Google's app signing key, so copies installed from Google Play can't update to a GitHub APK in place.

Gradle signs release builds when `BOOKWORMS_RELEASE_KEYSTORE` (the keystore path) and `BOOKWORMS_RELEASE_KEYSTORE_PASSWORD` are set; otherwise, `./gradlew :app:assembleRelease` makes an unsigned `app-release-unsigned.apk`.

## Refresh the example profile

The example profile is the owner's recent reading, shown before sign-in. It is private and never enters Git: the workflow downloads it from the draft release `example-profile`, which only accounts with write access can see, and fails when `library-v1.json` is missing. Anyone can still read the profile inside a published APK.

1. In the Apple TV repository (`tvos`), export the profile from the signed-in Mac app's cache:

   ```sh
   python3 -I scripts/export-example-profile.py --out /path/to/profile
   ```

2. In this repository, create the draft release if it doesn't exist, then upload the two files the Android app reads:

   ```sh
   gh release view example-profile || gh release create example-profile --draft \
     --title 'Example profile' --notes 'Private build input. Keep this release a draft.'
   gh release upload example-profile /path/to/profile/library-v1.json \
     /path/to/profile/cover-choices-v1.json --clobber
   ```

Never publish the draft. Delete the exported folder when the upload finishes. A new profile reaches readers with the next release.

## Publish a release

Readers can download a release only from a public repository. While the repository is private, the workflow still publishes the release, with a warning, and only collaborators can download it.

1. Choose the version in [the application build](../app/build.gradle.kts): a new `versionName` and a `versionCode` above every earlier release's on GitHub and Google Play, because Android refuses to install a lower code over a higher one and Play refuses a code it has accepted before.
2. Merge the version change into `main` through a reviewed pull request, after the checks in [Testing](TESTING.md) and the [physical-TV gates](RELEASE_READINESS.md#physical-tv-gates) that the release affects.
3. Tag the merged commit with the version name and push the tag:

   ```sh
   git tag v0.3.1
   git push origin v0.3.1
   ```

   The workflow fails when the tag isn't `v` followed by `versionName`.

4. After the GitHub release, build and sign the bundle for Google Play from the same tag, and give it to the owner to upload; see [Google Play closed test](GOOGLE_PLAY.md).

## Check the release

1. Watch the run with `gh run watch` and read any failed step's log.
2. Open the [latest release](https://github.com/ianhyzy/bookworms-android/releases/latest). Confirm that it is marked latest, has one `bookworms-vX.Y.Z.apk`, and links to the README's install prompt.
3. Download the APK and compare its certificate's SHA-256 fingerprint with the release key's in [One-time signing setup](#one-time-signing-setup):

   ```sh
   "$ANDROID_HOME/build-tools/37.0.0/apksigner" verify --print-certs bookworms-vX.Y.Z.apk
   ```

4. Install it over an earlier GitHub release on a TV with `adb install -r`, and confirm that the saved sources and library remain.

The install prompt lives only in `README.md`, which is the owner's text, and each release's notes link to it. Propose changes to the prompt to him rather than editing it.
