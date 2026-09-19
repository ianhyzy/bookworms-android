#!/usr/bin/env bash
set -euo pipefail
source "$(dirname "$0")/android-env.sh"
exec python3 "$BOOKWORMS_ROOT/scripts/prepare-private-hardcover.py" "$@"
