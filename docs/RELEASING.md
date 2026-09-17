# Release preparation

Version name and code live in `app/build.gradle.kts`. Keep the application ID stable so updates preserve data. Increase versionCode for each upload candidate; check Play Console before choosing the next upload number.

For hardware testing through Google Play, follow [Internal testing](INTERNAL_TESTING.md). Reuse the existing Play application and upload key for subsequent candidates; a local preview update is separate from a Play release.

## Prepare a candidate

1. Run the local checks and TV instrumentation described in [testing](TESTING.md).
2. Generate the Baseline Profile, build the optimized release bundle, and run `scripts/verify-release.py` on that exact artifact.
3. Test a release-equivalent build on a physical Android/Google TV. Cover remote focus, accessibility, source login, offline recovery, authenticated covers, restore, and display lifecycle.
4. Sign with the existing upload key using the [local signing helper](INTERNAL_TESTING.md#signing) or Android Studio. Never regenerate the key for routine updates or commit a keystore, password, or token. Keep a secure backup of the signing key and record its certificate fingerprint.
5. Validate the signed Android App Bundle and its manifest with Play Console when upload is authorized. App bundles are required for TV distribution. Verify target SDK eligibility, both ARM architectures for any bundled native libraries, and 16 KB page compatibility.

## Store materials

`docs/store` contains launcher artwork, listing text, and unaltered 1080p emulator screenshots of the app using the fictional sample library. Refresh these screenshots for the signed release candidate. The [store artwork guide](store/ASSETS.md) identifies the 512×512 icon, 1024×500 feature graphic, and 1280×720 TV banner. `feature-1024x500.png` is exported from the owned brand artwork; record any store-specific asset updates separately from screenshots.

Publish public privacy-policy and support URLs, complete Data safety and content-rating forms from the actual data flows, declare TV compatibility, and provide an authorized read-only review account so reviewers can exercise social features. Confirm Hardcover/CWA and artwork usage rights for public distribution.

No Play Console application, external repository, store upload, review credentials, production service, or public policy site is created by the local build workflow.

## Remaining release gates

Use the [release-readiness checklist](RELEASE_READINESS.md) for candidate-specific evidence.

Record physical TV performance/accessibility, live read-only source integration, reviewer account provisioning, public support/privacy hosting, signing configuration, and Play Console validation for the candidate being released. A debug APK or unsigned AAB does not establish store readiness.

## Current TV requirements

Check Google's [TV app quality requirements](https://developer.android.com/docs/quality-guidelines/tv-app-quality) for each candidate, including SDK eligibility, App Bundle distribution, launcher icon/banner, ARM architectures, and native-library page compatibility. The checked-in app sets minSdk 31 and compile/target SDK 37. AndroidX supplies small native graphics/DataStore libraries, so compatibility must be verified on every dependency update.

Use Google's [bundletool](https://github.com/google/bundletool/releases) to validate the final bundle locally, then check generated APK alignment with the SDK build tools:

```sh
java -jar /path/to/bundletool-all.jar validate --bundle=app/build/outputs/bundle/release/app-release.aab
python3 scripts/verify-release.py app/build/outputs/bundle/release/app-release.aab
# For an APK generated from the bundle, or the optimized benchmark APK:
$ANDROID_HOME/build-tools/37.0.0/zipalign -c -P 16 4 /path/to/bookworms.apk
```

Local structural validation and the 16 KB emulator are separate from Play Console acceptance and a physical-TV release review.
