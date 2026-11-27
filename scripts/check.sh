#!/usr/bin/env bash
set -euo pipefail
source "$(dirname "$0")/android-env.sh"
cd "$BOOKWORMS_ROOT"
./gradlew lint testDebugUnitTest assembleDebug "$@"
