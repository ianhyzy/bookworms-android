#!/usr/bin/env python3
"""Resolve the JDK, Android SDK, and Gradle home for every repository script.

The SDK is `sdk.dir` in `local.properties`, which the Android Gradle plugin also prefers, else
`ANDROID_HOME`, else `.local/sdk`. A `JAVA_HOME` or `GRADLE_USER_HOME` that is already set is
kept; otherwise Gradle uses `.local/gradle`, and the JDK is the first installed of Android
Studio's bundled JDK and the newest Eclipse Temurin 17. An empty variable counts as unset.

Run `android_env.py COMMAND...` to run a command from the repository root with these paths, or
`android_env.py --exports` to print them as POSIX shell exports for `android-env.sh`.
"""
from __future__ import annotations

import os
from pathlib import Path
import re
import shlex
import subprocess
import sys

ROOT = Path(__file__).resolve().parent.parent
JDK_CANDIDATES = (
    "/Applications/Android Studio.app/Contents/jbr/Contents/Home",
    "C:/Program Files/Android/Android Studio/jbr",
)
TEMURIN_17 = "C:/Program Files/Eclipse Adoptium"


def _local_sdk(root: Path) -> str | None:
    properties = root / "local.properties"
    if not properties.is_file():
        return None
    for line in properties.read_text(encoding="utf-8").splitlines():
        if line.startswith("sdk.dir="):
            # Java properties escape `:` and `\`, as Android Studio writes Windows paths.
            return re.sub(r"\\(.)", r"\1", line.split("=", 1)[1].strip())
    return None


def _installed_jdk() -> str | None:
    for candidate in JDK_CANDIDATES:
        if Path(candidate).is_dir():
            return candidate
    # By version numbers, so jdk-17.0.12 is newer than jdk-17.0.9.
    temurin = sorted(Path(TEMURIN_17).glob("jdk-17*"), key=lambda path: [int(part) for part in re.findall(r"\d+", path.name)]) \
        if Path(TEMURIN_17).is_dir() else []
    return str(temurin[-1]) if temurin else None


def toolchain_env(environ=None, root: Path = ROOT) -> dict[str, str]:
    """Return a copy of `environ` with the toolchain paths filled in and on `PATH`."""
    env = dict(os.environ if environ is None else environ)
    env["ANDROID_HOME"] = _local_sdk(root) or env.get("ANDROID_HOME") or str(root / ".local/sdk")
    if not env.get("GRADLE_USER_HOME"):
        env["GRADLE_USER_HOME"] = str(root / ".local/gradle")
    if not env.get("JAVA_HOME") and (jdk := _installed_jdk()):
        env["JAVA_HOME"] = jdk
    tools = [str(Path(env["JAVA_HOME"]) / "bin")] if env.get("JAVA_HOME") else []
    tools.append(str(Path(env["ANDROID_HOME"]) / "platform-tools"))
    env["PATH"] = os.pathsep.join([*tools, env.get("PATH", "")])
    return env


def main(arguments: list[str]) -> int:
    env = toolchain_env()
    if arguments == ["--exports"]:
        for key in ("JAVA_HOME", "ANDROID_HOME", "GRADLE_USER_HOME", "PATH"):
            if key in env:
                print(f"export {key}={shlex.quote(env[key])}")
        return 0
    if not arguments:
        print(__doc__, file=sys.stderr)
        return 2
    return subprocess.run(arguments, cwd=ROOT, env=env).returncode


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
