# Verification

Run the checks in [Testing](TESTING.md) against the exact candidate being delivered. A passing emulator run is separate from physical-TV verification and Play Console acceptance.

## Local evidence

Run `scripts/test-local.sh --open` for fresh automated evidence and every-screen captures. Each run writes `report.html`, `report.md`, `report.json`, JUnit XML, logs and screenshots under `.local/test-runs/<run-id>/`; `.local/test-runs/latest.txt` points to the latest report directory. The report identifies the tested source and keeps automated results, pending visual review and physical-device checks separate. See [Testing](TESTING.md) for the complete workflow.

Earlier UI review evidence is under ignored `.local/verification/ui-pass/`:

| Artifact | Evidence |
| --- | --- |
| `final-results.json` | Exact APK/AAB hashes, JVM results, emulator results, and verification limits |
| `checks-final.log` | Android lint, JVM tests, and debug APK build |
| `api31-remote-final-results.xml` | Android 12 real D-pad, focus, accessibility-layout, and lifecycle regressions |
| `api31-storage-final-results.xml` | Android 12 storage, account isolation, refresh, and recovery regressions |
| `api36-final-results.xml` | Complete Google TV instrumentation suite and every-screen capture fixture |
| `baseline-profile-final-results.xml` | Startup and remote-browsing profile generation |
| `release-final.log`, `package-final.log` | Optimized bundle build, bundletool validation, native ELF checks, signing certificate, and APK alignment |
| `api36-release-ui.xml` | Exact optimized preview launched on the 16 KB Google TV emulator |
| `screens-api36/`, `sony-final-*.png`, `sony-final-*.xml` | Fictional emulator captures and visible physical-TV UI evidence |
| `sony-final-smoke.log`, `sony-findings.md` | Physical remote checks and account/source diagnosis |

Regenerate evidence after a material change. Do not infer current performance from earlier measurements. Historical foundation measurements are retained only as local result artifacts.

## Local installation

The UI preview is `.local/artifacts/Bookworms-ui-preview.apk`, generated from the optimized bundle and signed with the existing development key. It is intended for authorized local testing. Use `adb install -r` only when its signing certificate matches the installed app; do not uninstall to work around a mismatch, because uninstalling removes local data.

The unsigned build output is `app/build/outputs/bundle/release/app-release.aab`. A Play update requires a new version code and the existing upload key; follow [Internal testing](INTERNAL_TESTING.md) and [Release preparation](RELEASING.md). Local preview installation does not upload or publish a Play release.

## Physical-TV and release gates

Record the device, Android version, ABI, artifact hash, input method, and result for each gate:

- Real remote and TalkBack spoken feedback; couch-distance readability; enlarged text; native 4K cover presentation.
- Optimized startup, scrolling frame times, retained memory, and sustained 30/60/120-minute display sessions with Energy Saver.
- Authorized read-only Hardcover/CWA integration, real permission denial, authenticated covers, account replacement, and offline recovery.
- Compatible document-provider export/import roundtrip. Missing/canceled pickers and interrupted storage operations are also covered by automated fixtures.
- Applicable Android local-network permissions, bundled native-library ABI/page compatibility, signing, and current Google Play TV requirements.
- Candidate-specific Play Console acceptance, declarations, reviewer access, privacy/support URLs, and store-listing review.

Physical checks must preserve accounts and saved data. Automated tests use isolated emulators and fictional fixtures by default; they do not retrieve live credentials. Explicitly authorized private review uses a separately prepared, credential-free local snapshot.
