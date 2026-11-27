# Verification

Run the checks in [Testing](TESTING.md) against the exact candidate being delivered. A passing emulator run is separate from physical-TV verification and Play Console acceptance.

## Local evidence

Run `scripts/test-local.sh --open` for fresh automated evidence and every-screen captures. Each run writes `report.html`, `report.md`, `report.json`, JUnit XML, logs and screenshots under `.local/test-runs/<run-id>/`; `.local/test-runs/latest.txt` points to the latest report directory. The report identifies the tested source and keeps automated results, pending visual review and physical-device checks separate. See [Testing](TESTING.md) for the complete workflow.

Regenerate evidence after a material change. Do not infer current performance from earlier measurements.

## Local installation

For authorized local tests of a release-equivalent build, generate a universal APK set from the release bundle with bundletool's `build-apks --mode=universal`, signed with the development key of the installed app. Use `adb install -r` only when its signing certificate matches the installed app; do not uninstall to work around a mismatch, because uninstalling removes local data.

The unsigned build output is `app/build/outputs/bundle/release/app-release.aab`. A Play update requires a new version code and the existing upload key; follow [Internal testing](INTERNAL_TESTING.md) and [Release preparation](RELEASING.md). Local preview installation does not upload or publish a Play release.

## Physical-TV and release gates

The [release-readiness checklist](RELEASE_READINESS.md#physical-tv-gates) lists the physical-TV and store gates and the details to record for each one.

Physical checks must preserve accounts and saved data. Automated tests use isolated emulators and fictional fixtures by default; they do not retrieve live credentials. Explicitly authorized private review uses a separately prepared, credential-free local snapshot.
