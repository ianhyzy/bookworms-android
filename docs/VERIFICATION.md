# Verification

Run the checks in [Testing](TESTING.md) against the exact candidate being delivered. A passing emulator run is separate from physical-TV verification and a published GitHub release.

## Local evidence

Run `scripts/test-local.sh --open` for fresh automated evidence and every-screen captures. Each run writes `report.html`, `report.md`, `report.json`, JUnit XML, logs and screenshots under `.local/test-runs/<run-id>/`; `.local/test-runs/latest.txt` points to the latest report directory. The report identifies the tested source and keeps automated results, pending visual review and physical-device checks separate. See [Testing](TESTING.md) for the complete workflow.

Regenerate evidence after a material change. Do not infer current performance from earlier measurements.

## Local installation

For authorized local tests of a release-equivalent build, run `./gradlew :app:assembleRelease`. Without the release key's environment variables, it writes the unsigned `app/build/outputs/apk/release/app-release-unsigned.apk`, and with them, the signed `app-release.apk`; sign a local copy with the key of the installed app. Use `adb install -r` only when its signing certificate matches the installed app; do not uninstall to work around a mismatch, because uninstalling removes local data.

GitHub releases come only from the [release workflow](RELEASING.md), and Play releases only from the owner's upload in [Google Play closed test](GOOGLE_PLAY.md). A local install doesn't publish anything.

## Physical-TV and release gates

The [release-readiness checklist](RELEASE_READINESS.md#physical-tv-gates) lists the physical-TV and distribution gates and the details to record for each one.

Physical checks must preserve accounts and saved data. Automated tests use isolated emulators and fictional fixtures by default; they do not retrieve live credentials. Explicitly authorized private review uses a separately prepared, credential-free local snapshot.
