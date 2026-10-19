#!/usr/bin/env bash
# Source this file from bash or zsh, such as from repository scripts; preserve user-selected
# toolchain paths.
# Bash names the sourced file in BASH_SOURCE. Zsh leaves that empty and names it in the `%x`
# prompt escape; bash never expands that branch.
if [[ -n "${BASH_SOURCE[0]:-}" ]]; then
  bookworms_env_file="${BASH_SOURCE[0]}"
elif [[ -n "${ZSH_VERSION:-}" ]]; then
  bookworms_env_file="${(%):-%x}"
fi
BOOKWORMS_ROOT="$(cd "$(dirname "${bookworms_env_file:-}")/.." && pwd)"
unset bookworms_env_file
# Without the repository root, the SDK and Gradle paths below would land outside the repository.
# The root must hold the repository's own files, not just a copy of this helper.
if [[ ! -f "$BOOKWORMS_ROOT/scripts/android-env.sh" || ! -f "$BOOKWORMS_ROOT/gradlew" ||
  ! -f "$BOOKWORMS_ROOT/settings.gradle.kts" || ! -f "$BOOKWORMS_ROOT/scripts/test-local.sh" ]]; then
  echo "android-env.sh: source the copy in the Bookworms Android repository from bash or zsh, such as: source scripts/android-env.sh" >&2
  unset BOOKWORMS_ROOT
  return 1 2>/dev/null || exit 1
fi
if [[ -z "${JAVA_HOME:-}" && -d '/Applications/Android Studio.app/Contents/jbr/Contents/Home' ]]; then
  export JAVA_HOME='/Applications/Android Studio.app/Contents/jbr/Contents/Home'
fi
export ANDROID_HOME="${ANDROID_HOME:-$BOOKWORMS_ROOT/.local/sdk}"
export GRADLE_USER_HOME="${GRADLE_USER_HOME:-$BOOKWORMS_ROOT/.local/gradle}"
export PATH="${JAVA_HOME:+$JAVA_HOME/bin:}$ANDROID_HOME/platform-tools:$PATH"
