# Google Play closed test

Each release that GitHub publishes also goes to Google Play's closed test for Android TV, with the same version. Testers join the Google group [`bookworms-beta`](https://groups.google.com/g/bookworms-beta), whose members are the test's tester list. Google approves an app from a new personal developer account for production only after at least 12 testers have been opted in to its closed test continuously for 14 days; see [Google's testing requirements](https://support.google.com/googleplay/android-developer/answer/14151465). An internal test doesn't count toward them.

Google signs Play's copies with its app signing key, and GitHub's carry the release key in [Releasing](RELEASING.md). Neither can update the other, so a TV that switches between them must uninstall first, which deletes its saved login and library. Don't uninstall a populated installation to work around a mismatch.

## Build the bundle

Build the bundle from the release's tag, after the GitHub release, so that both channels ship the same source and the same example profile:

1. Check out the tag in the main `android` checkout, whose `.local/signing` holds the upload key (the signing script reads the key from its own checkout, so a worktree can't sign), and download the example profile into the Git-ignored `ExampleProfile/` folder, as the release workflow does:

   ```sh
   gh release download example-profile --pattern '*.json' --dir ExampleProfile --clobber
   ```

2. Build the unsigned bundle and sign it with the upload key. If [bundletool](https://github.com/google/bundletool) is installed, validate the signed bundle with it too; Play Console validates every upload either way.

   ```sh
   source scripts/android-env.sh
   ./gradlew :app:bundleRelease
   python3 scripts/sign-play-bundle.py \
     app/build/outputs/bundle/release/app-release.aab \
     releases/Bookworms-VERSION.aab
   java -jar /path/to/bundletool-all.jar validate --bundle=releases/Bookworms-VERSION.aab  # if installed
   python3 scripts/verify-release.py releases/Bookworms-VERSION.aab
   ```

   Replace `VERSION` and the bundletool path. Beside the bundle, the script writes the upload certificate, `Bookworms-VERSION.upload-certificate.pem`. The signing helper requires macOS and the existing key and password pair. It refuses to overwrite output, replace a key, or sign an already signed bundle. `--initialize` is only for a new, never-uploaded application; never use it for Bookworms.

3. Delete the downloaded profile. Record the source commit, version and code, the bundle's checksum, and Console's outcome in a note beside the bundle in the ignored `releases/` folder.

## Upload it

The owner uploads the signed bundle in [Play Console](https://play.google.com/console/):

1. Open the existing Bookworms app, `gay.ian.bookworms`. Never create a duplicate app or replace the upload key.
2. Under **Test and release → Testing → Closed testing**, choose the Android TV track. Confirm that its testers are the Google group.
3. Create a release, upload the signed `.aab` from `releases/`, and check that Console shows the release's version. If the bundle was already uploaded, use **Add from library**; an accepted bundle uses up its version code even if its draft is deleted.
4. Add release notes, review the release, and roll it out. Google reviews closed-test releases before testers can install them.

## Install on a TV

Join the Google group with the Google account that the TV uses, then open the [opt-in link](https://play.google.com/apps/testing/gay.ian.bookworms) with the same account, and join the test. Follow its Google Play link, choose **Install**, and select the TV. Later releases arrive as Play updates.

## Android TV form factor

Keep `android.software.leanback` required and the touchscreen optional in the manifest. Use the dedicated Android TV track; a default or mobile track doesn't become a TV release. If Play reports that the Leanback feature can't be required, the release is on the wrong track: return to the Android TV track and add the uploaded bundle from the library. Never broaden the manifest to phones to get past a track problem; Google's [track documentation](https://developers.google.com/android-publisher/tracks) describes form-factor tracks.

The TV quality guidelines ask for the app's name in the launch banner (TV-BN), and Bookworms' banner has none, to match the Apple TV icon; if Play's TV review rejects it for that, the banner needs the owner's decision before the next upload. The store listing's text and artwork live in Play Console. The launcher icon's layers in `design/icon/layers` are the source for new listing art in the 3D style.

## Native debug symbols

AndroidX DataStore and Graphics Path ship native libraries in the app. The R8 mapping in the bundle is separate from native debug symbols. Upload only symbols that match the bundle's native libraries, following [Google's native-symbol instructions](https://developer.android.com/build/include-native-symbols); a missing-symbols warning doesn't block a release.

## Signing key

The signing helper uses `.local/signing/bookworms-upload.p12` and the macOS login Keychain item with the service **`gay.ian.bookworms.play-upload`** and the account **`bookworms-upload`**. Neither is in Git; `.local/signing` is never disposable build cache. On a new machine, restore both securely before signing. The helper passes the password to the signing tools without putting it in arguments, output, or logs.

## Official references

- [Set up an open, closed, or internal test](https://support.google.com/googleplay/android-developer/answer/9845334)
- [Prepare and roll out a release](https://support.google.com/googleplay/android-developer/answer/9859348)
- [TV form-factor tracks](https://support.google.com/googleplay/android-developer/answer/13295490)
- [App signing](https://developer.android.com/studio/publish/app-signing)
