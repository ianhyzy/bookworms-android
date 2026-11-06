#!/usr/bin/env python3
"""Prepare an opt-in, credential-free Hardcover snapshot for local UI review."""
from __future__ import annotations

import argparse
import datetime as dt
try:
    import fcntl
except ImportError:
    fcntl = None
import json
import os
from pathlib import Path
import re
import signal
import tempfile
import subprocess
import sys
import uuid

from private_fixture import PrivateFixtureError, assert_private_git_paths, load_private_fixture

ROOT = Path(__file__).resolve().parent.parent
PRIVATE = ROOT / ".local/private-hardcover"


def atomic_private_write(path, contents):
    descriptor, temporary = tempfile.mkstemp(prefix=".prepare-", dir=PRIVATE)
    temporary = Path(temporary)
    try:
        with os.fdopen(descriptor, "w") as output:
            output.write(contents)
            output.flush()
            os.fsync(output.fileno())
        temporary.replace(path)
    finally:
        temporary.unlink(missing_ok=True)


def setup_environment(environment: dict) -> None:
    studio_java = Path("/Applications/Android Studio.app/Contents/jbr/Contents/Home")
    if studio_java.exists():
        environment.setdefault("JAVA_HOME", str(studio_java))
    if sys.platform == "win32":
        win_studio_jbr = Path("C:/Program Files/Android/Android Studio/jbr")
        if win_studio_jbr.exists():
            environment.setdefault("JAVA_HOME", str(win_studio_jbr))
        temurin = Path("C:/Program Files/Eclipse Adoptium/jdk-17.0.20.101-hotspot")
        if temurin.exists():
            environment.setdefault("JAVA_HOME", str(temurin))
    if environment.get("JAVA_HOME"):
        path_sep = ";" if sys.platform == "win32" else ":"
        environment["PATH"] = str(Path(environment["JAVA_HOME"]) / "bin") + path_sep + environment.get("PATH", "")


def run_exporter(environment):
    cmd = [str(ROOT / "gradlew.bat") if sys.platform == "win32" else "./gradlew", "--console=plain", ":app:preparePrivateHardcoverFixture"]
    if sys.platform == "win32":
        cmd = ["cmd.exe", "/c", *cmd]
    process = subprocess.Popen(cmd, cwd=ROOT, env=environment, start_new_session=True)
    try:
        return process.wait(timeout=1200)
    finally:
        if process.poll() is None:
            if sys.platform == "win32":
                subprocess.run(["taskkill", "/F", "/T", "/PID", str(process.pid)],
                               stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
            else:
                os.killpg(process.pid, signal.SIGTERM)
                try:
                    process.wait(timeout=15)
                except subprocess.TimeoutExpired:
                    os.killpg(process.pid, signal.SIGKILL)
                    process.wait(timeout=10)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--secret-reference", help="1Password op:// reference; saved only in ignored local configuration")
    parser.add_argument("--reader-id", type=int, help="One verified followed reader to prepare for comparison")
    args = parser.parse_args()
    os.umask(0o077)
    if PRIVATE.is_symlink() or (ROOT / ".local").is_symlink():
        raise PrivateFixtureError("Private storage must not be a symbolic link")
    PRIVATE.mkdir(parents=True, exist_ok=True, mode=0o700)
    if subprocess.run(["git", "check-ignore", "--quiet", ".local/private-hardcover/config.json"], cwd=ROOT).returncode:
        raise PrivateFixtureError("Private configuration must be ignored by Git")
    config_path = PRIVATE / "config.json"
    if config_path.is_symlink():
        raise PrivateFixtureError("Private configuration must not be a symbolic link")
    config = json.loads(config_path.read_text(encoding="utf-8")) if config_path.exists() else {}

    token_path = PRIVATE / "token.txt"
    token = None
    if token_path.is_file():
        token = token_path.read_text(encoding="utf-8").strip()
    if not token and os.environ.get("BOOKWORMS_HARDCOVER_TOKEN"):
        token = os.environ.get("BOOKWORMS_HARDCOVER_TOKEN", "").strip()

    reference = args.secret_reference or config.get("secretReference")
    if not token:
        if not isinstance(reference, str) or not reference.startswith("op://") or len(reference) > 2048 or any(ord(c) < 32 for c in reference):
            raise PrivateFixtureError("Configure --secret-reference with an op:// reference or place a token in .local/private-hardcover/token.txt")
    reader = args.reader_id if args.reader_id is not None else config.get("readerId")
    if reader is not None and (type(reader) is not int or not 0 < reader < 2**63):
        raise PrivateFixtureError("Comparison reader ID must be a positive 64-bit integer")
    identifier = dt.datetime.now().strftime("%Y%m%d-%H%M%S-") + uuid.uuid4().hex[:8]
    staging = PRIVATE / ("pending-" + identifier)
    staging.mkdir(mode=0o700)
    assert_private_git_paths(ROOT, staging)
    flags = os.O_CREAT | os.O_RDWR | getattr(os, "O_NOFOLLOW", 0)
    descriptor = os.open(PRIVATE / ".prepare.lock", flags, 0o600)
    with os.fdopen(descriptor, "w") as lock:
        try:
            if fcntl:
                fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
            else:
                import msvcrt
                msvcrt.locking(lock.fileno(), msvcrt.LK_NBLCK, 1)
        except (BlockingIOError, OSError):
            raise PrivateFixtureError("Another private fixture preparation is running") from None
        environment = dict(os.environ)
        setup_environment(environment)
        environment["BOOKWORMS_PRIVATE_FIXTURE_OUTPUT"] = str(staging)
        if token:
            environment["BOOKWORMS_HARDCOVER_TOKEN"] = token
        if reference:
            environment["BOOKWORMS_HARDCOVER_SECRET_REF"] = reference
        if reader is not None:
            environment["BOOKWORMS_HARDCOVER_READER_ID"] = str(reader)
        else:
            environment.pop("BOOKWORMS_HARDCOVER_READER_ID", None)
        if token:
            print("Preparing private Hardcover data using local token. Downloading library and covers...", flush=True)
        else:
            print("Preparing private Hardcover data. Approve 1Password access if prompted. The token is never written to disk.", flush=True)
        if run_exporter(environment):
            raise PrivateFixtureError("Preparation failed; the previous private snapshot remains selected")
        summary = load_private_fixture(staging, ROOT)
        destination = PRIVATE / ("snapshot-" + identifier)
        staging.rename(destination)
        safe_config = {}
        if reference:
            safe_config["secretReference"] = reference
        if reader is not None:
            safe_config["readerId"] = reader
        if safe_config:
            atomic_private_write(config_path, json.dumps(safe_config, indent=2) + "\n")
        # Publish last, after all writes and validation. Failure preserves the prior selection.
        atomic_private_write(PRIVATE / "current.txt", destination.name + "\n")
        print(f"Private snapshot ready: {summary['books']} books, {summary['following']} followed readers, {summary['artworkCount']} cached covers.")
        print("Review offline: scripts/test-local.sh --ui --private --open")
        return 0


if __name__ == "__main__":
    def interrupted(signum, frame):
        raise KeyboardInterrupt()
    signal.signal(signal.SIGTERM, interrupted)
    try:
        sys.exit(main())
    except (PrivateFixtureError, OSError, ValueError, subprocess.SubprocessError, KeyboardInterrupt) as error:
        # Do not echo parser/service inputs or child output that might contain a secret.
        print(str(error) if isinstance(error, PrivateFixtureError) else "Private preparation could not finish; the prior snapshot is preserved.", file=sys.stderr)
        sys.exit(1)
