#!/usr/bin/env python3
"""Resolve the JDK, Android SDK, and Gradle home for every repository script.

Paths that are already set are kept. Otherwise the SDK comes from `sdk.dir` in
`local.properties`, else `.local/sdk`; Gradle uses `.local/gradle`; and the JDK is the first
installed of Android Studio's bundled JDK and Eclipse Temurin 17.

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
    temurin = sorted(Path(TEMURIN_17).glob("jdk-17*")) if Path(TEMURIN_17).is_dir() else []
    return str(temurin[-1]) if temurin else None


def toolchain_env(environ=None, root: Path = ROOT) -> dict[str, str]:
    """Return a copy of `environ` with the toolchain paths filled in and on `PATH`."""
    env = dict(os.environ if environ is None else environ)
    if "ANDROID_HOME" not in env:
        env["ANDROID_HOME"] = _local_sdk(root) or str(root / ".local/sdk")
    env.setdefault("GRADLE_USER_HOME", str(root / ".local/gradle"))
    if "JAVA_HOME" not in env and (jdk := _installed_jdk()):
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
