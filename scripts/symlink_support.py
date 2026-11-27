"""A symbolic-link helper shared by the local runner's tests."""
from __future__ import annotations

from pathlib import Path
import sys
import unittest


def symlink_or_skip(test: unittest.TestCase, link: Path, target: Path, target_is_directory: bool = False) -> None:
    """Creates `link` to `target`. Only on Windows, which refuses symbolic links without extra
    privilege, a failure skips `test`; elsewhere it fails the test, so a symlink-rejection check
    never turns into a silent skip."""
    try:
        link.symlink_to(target, target_is_directory=target_is_directory)
    except OSError:
        if sys.platform != "win32":
            raise
        test.skipTest("Windows refuses symbolic links without extra privilege")
