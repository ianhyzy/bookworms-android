#!/usr/bin/env bash
set -euo pipefail
source "$(dirname "$0")/android-env.sh"
cd "$BOOKWORMS_ROOT"
# gay.ian.bookworms.ui.Text replaces tv-material3's Text, which adds an offscreen layer to every label.
if grep -rn --include='*.kt' '^import androidx\.tv\.material3\.Text$' app/src; then
  echo "Use gay.ian.bookworms.ui.Text instead of androidx.tv.material3.Text." >&2
  exit 1
fi
./gradlew lint testDebugUnitTest assembleDebug "$@"
