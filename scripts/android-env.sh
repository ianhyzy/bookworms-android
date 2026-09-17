#!/usr/bin/env bash
# Source this file from repository scripts; preserve user-selected toolchain paths.
BOOKWORMS_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
if [[ -z "${JAVA_HOME:-}" && -d '/Applications/Android Studio.app/Contents/jbr/Contents/Home' ]]; then
  export JAVA_HOME='/Applications/Android Studio.app/Contents/jbr/Contents/Home'
fi
export ANDROID_HOME="${ANDROID_HOME:-$BOOKWORMS_ROOT/.local/sdk}"
export GRADLE_USER_HOME="${GRADLE_USER_HOME:-$BOOKWORMS_ROOT/.local/gradle}"
export PATH="${JAVA_HOME:+$JAVA_HOME/bin:}$ANDROID_HOME/platform-tools:$PATH"
