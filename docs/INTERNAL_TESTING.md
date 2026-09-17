# Google Play internal testing

Use the dedicated Android TV internal-testing track to install and update Bookworms through Google Play on Android/Google TV running Android 12/API 31 or later. A public production release is not needed.

## Prepare an update

1. Open the existing Bookworms application in [Play Console](https://play.google.com/console/). Reuse its package name, `gay.ian.bookworms`, and existing upload key. Do not create a duplicate app or replace the key for an update.
2. Check the highest version code already used in Console, including discarded drafts. Choose a higher `versionCode` in `app/build.gradle.kts`; change `versionName` only as intended for this release. Deleting a draft does not free its uploaded version code.
3. Follow [Testing](TESTING.md), [Release preparation](RELEASING.md), and [Release readiness](RELEASE_READINESS.md). Generate profiles when needed, build the optimized AAB, sign it with the existing upload key, and validate that exact candidate. Store results, hashes, mapping/symbols, and release notes beside the ignored candidate artifacts.
4. Under **Test and release → Testing → Internal testing**, select **Android TV** in the form-factor selector. Confirm the track before creating the release. Under **Testers**, select the intended list of Google accounts and save the feedback contact and list.
5. Upload the validated, signed `.aab` from `releases/`. If the desired version has already been uploaded successfully, use **Add from library** instead of uploading it again. Verify the bundle's version in Console, provide release notes, and resolve actual validation errors.
6. Review and roll out to the Android TV internal track only when publication is authorized. Local preparation or a local Git commit does not publish a release.

A first-ever app registration uses **Create app** and Play App Signing setup before this flow. Do not repeat that setup for the existing Bookworms app. Google holds the distribution signing key; the local upload key signs AAB submissions. A development-signed preview APK is not a Play upload candidate.

## Install on a TV

Copy the tester opt-in link from **Internal testing → Testers**. Open it using the same Google account as the TV and join the test. Follow the Google Play link, choose **Install**, and select the TV from the device list. The TV must be online, associated with that account, and compatible with the release.

Internal-only apps might not appear in Play search. Share the actual opt-in link instead of inventing a store URL. Subsequent published internal builds arrive through Play updates. For a first release, test-link availability and temporary listing information can take time; follow the actual processing/review status in Console.

A locally installed development build and the Play-distributed build can have different certificates. Do not uninstall a populated TV installation merely to work around a signature mismatch; preserve its data and agree on the intended distribution path first.

## Android TV form factor

Keep `android.software.leanback` required and touchscreen optional in the Android manifest. Use the dedicated **Android TV** track for TV-only releases; a default/mobile draft does not automatically become a TV release.

If Android TV is not configured, inspect **Test and release → Advanced settings → Form factors → Android TV**. Supply the TV assets and complete the applicable opt-in/review requirements. Google's dedicated-track choice is irreversible; check the app's existing setting before changing it. Internal testing is not evidence that TV review requirements have been waived.

The checked-in fictional screenshots and branding live in `docs/store`. Use [Store artwork](store/ASSETS.md) for field-to-file mapping, including the Play TV banner. Before each upload, check the current Console form and Google's linked guidance rather than relying on a remembered screen layout.

## Troubleshoot release validation

### Required Leanback feature rejected

If Play reports that `android.software.leanback` cannot be required in the selected track, verify the release's form factor. Return to the dedicated Android TV internal track and select the uploaded version with **Add from library**. If the failed draft is in the default/mobile track, discard only that unpublished draft when authorized.

If the error persists on an explicitly selected TV track, capture its header and complete error for diagnosis. Do not broaden the manifest to phones to bypass a track problem. Google's [track documentation](https://developers.google.com/android-publisher/tracks) describes form-factor-specific tracks.

### Version code already used

An accepted bundle consumes its version code even if its draft release is deleted. Reuse that uploaded bundle from the library when its content is correct. A changed bundle needs a higher unused code and a new verified candidate.

### Native debug-symbol warning

AndroidX DataStore and Graphics Path provide native libraries in the app. The R8 Kotlin/Java mapping packaged in the bundle is separate from native debug symbols. Inspect the exact candidate's libraries before preparing symbols; upstream AARs may already be stripped, and a dependency update can change symbol availability.

Upload only symbols that match the candidate's native libraries. Do not fabricate placeholders or reuse files from another build. Follow [Google's native-symbol instructions](https://developer.android.com/build/include-native-symbols) and distinguish warnings from blocking validation errors.

## Signing

The signing helper uses `.local/signing/bookworms-upload.p12` and the macOS login Keychain service **`gay.ian.bookworms.play-upload`**, account **`bookworms-upload`**. These are local credential locations, not files included in Git. On a fresh machine, securely restore the existing keystore and Keychain password before signing. Never treat `.local/signing` as disposable build cache.

Back up the keystore and password in a secure vault. Do not paste passwords into chat, source, arguments, logs, or release notes. The helper supplies them to signing tools without adding them to command arguments. Other platforms can use Android Studio with the securely restored upload key.

After selecting the intended version/code and running the required checks:

```sh
source scripts/android-env.sh
./gradlew :app:bundleRelease
python3 scripts/sign-play-bundle.py \
  app/build/outputs/bundle/release/app-release.aab \
  releases/Bookworms-VERSION.aab
java -jar /path/to/bundletool-all.jar validate \
  --bundle=releases/Bookworms-VERSION.aab
python3 scripts/verify-release.py releases/Bookworms-VERSION.aab
```

Replace `VERSION` and the bundletool path with the actual candidate and installed tool. The helper requires macOS and an existing key/password pair; it refuses to overwrite output, replace a key, or sign an already signed bundle. `--initialize` is only for a genuinely new, never-uploaded application and must not be used for routine Bookworms updates.

Record the source commit, version/code, artifact checksum, public certificate fingerprint, exact test results, and Console outcome in ignored release artifacts. See [Verification](VERIFICATION.md) for evidence locations; historical candidate results do not validate a new upload.

## Official references

- [Create an app](https://support.google.com/googleplay/android-developer/answer/9859152?hl=en)
- [Internal testing](https://support.google.com/googleplay/android-developer/answer/9845334?hl=en)
- [App signing](https://developer.android.com/studio/publish/app-signing)
- [Prepare and roll out a release](https://support.google.com/googleplay/android-developer/answer/9859348?hl=en)
- [TV form-factor tracks](https://support.google.com/googleplay/android-developer/answer/13295490?hl=en)
- [Install on a TV from a computer](https://support.google.com/googleplay/answer/16671014?co=GENIE.Platform%3DDesktop&hl=en)
