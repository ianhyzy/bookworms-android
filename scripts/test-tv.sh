#!/usr/bin/env bash
set -euo pipefail
source "$(dirname "$0")/android-env.sh"
cd "$BOOKWORMS_ROOT"
if [[ $# -ne 1 || "$1" != emulator-* ]]; then
  echo 'Usage: scripts/test-tv.sh emulator-SERIAL (use an isolated test emulator)' >&2
  exit 2
fi
export ANDROID_SERIAL="$1"
adb -s "$ANDROID_SERIAL" wait-for-device
if [[ "$(adb -s "$ANDROID_SERIAL" shell pm has-feature android.software.leanback | tr -d '\r')" != true ]]; then
  echo 'The selected device is not a TV emulator.' >&2
  exit 2
fi
./gradlew connectedDebugAndroidTest
