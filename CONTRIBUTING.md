# Contributing

Start with [development setup](docs/DEVELOPMENT.md) and [contributor rules](AGENTS.md). This repository builds independently of the tvOS app. Keep Android navigation, focus, lifecycle, and accessibility native to Android TV.

## Before opening a pull request

1. Explain the concrete problem and expected behavior. Keep the change focused.
2. Run `scripts/check.sh` for lint, JVM tests, and a debug build, and `python3 -m unittest discover -s scripts -p 'test_local*.py'` for local tooling.
3. For UI or data-flow changes, run `scripts/test-local.sh --open` with the TV images described in [Testing](docs/TESTING.md). Inspect the resulting screenshots. State which emulator and physical-device checks actually ran.
4. Update affected documentation and include relevant tests for behavior changes. Preserve complete snapshots, read-only source access, and account isolation.
5. Review the diff and staged files. Never submit real library snapshots, personal screenshots, credentials, signing material, SDKs, or build outputs.

GitHub Actions runs build checks and fictional host tests. The local TV matrix and physical-TV gates remain separate; CI does not claim remote, TalkBack, or optimized performance validation.

Use fictional data in bug reports and screenshots. Include the app version, Android version, device/emulator model, and reproduction steps. Remove account identifiers and server addresses from logs. Report security issues through [the security policy](SECURITY.md), not a public issue.

The optional private-library workflow is for explicitly authorized local review only. Never run it in CI or upload its artifacts.
