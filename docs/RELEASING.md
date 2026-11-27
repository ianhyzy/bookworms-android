# Release preparation

Keep the application ID stable so updates preserve data. [Release readiness](RELEASE_READINESS.md#candidate-build-and-automated-checks) explains how to choose the version name and code.

For hardware testing through Google Play, follow [Internal testing](INTERNAL_TESTING.md). Reuse the existing Play application and upload key for subsequent candidates; a local preview update is separate from a Play release.

## Prepare a candidate

1. Run the local checks and TV instrumentation described in [testing](TESTING.md).
2. Generate the Baseline Profile, build the optimized release bundle, and run `scripts/verify-release.py` on that exact artifact.
3. Test a release-equivalent build on a physical Android/Google TV against the [physical-TV gates](RELEASE_READINESS.md#physical-tv-gates).
4. Sign with the existing upload key using the [local signing helper](INTERNAL_TESTING.md#signing) or Android Studio. Never regenerate the key for routine updates or commit a keystore, password, or token. Keep a secure backup of the signing key and record its certificate fingerprint.
5. Validate the signed Android App Bundle and its manifest with Play Console when upload is authorized. App bundles are required for TV distribution. Verify target SDK eligibility, both ARM architectures for any bundled native libraries, and 16 KB page compatibility.

## Store materials

`docs/store` contains the store artwork and the [listing draft](store/LISTING.md); no app screenshots are checked in. The [store artwork guide](store/ASSETS.md) identifies the 512×512 icon, 1024×500 feature graphic, and 1280×720 TV banner, and describes how to capture screenshots. The [store gates](RELEASE_READINESS.md#store-and-distribution-gates) list the policy, declarations, reviewer access, and rights to confirm.

No Play Console application, external repository, store upload, review credentials, production service, or public policy site is created by the local build workflow.

## Remaining release gates

Use the [release-readiness checklist](RELEASE_READINESS.md) for candidate-specific evidence. A debug APK or unsigned AAB does not establish store readiness.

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
