"""Exercise orchestration guards without an Android SDK, emulator, or network."""

from __future__ import annotations

import argparse
import contextlib
import copy
import importlib.util
import io
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import Mock, patch


SCRIPT = Path(__file__).with_name("test-local.py")
SPEC = importlib.util.spec_from_file_location("bookworms_local_runner", SCRIPT)
runner = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(runner)


def matrix() -> dict:
    return {
        "schemaVersion": 1,
        "runtimes": [
            {"id": "api31", "label": "Android TV 12", "api": 31, "image": "system-images;android-31;android-tv;{abi}", "abiOverrides": {"x86_64": "x86"}, "width": 1920, "height": 1080, "density": 320, "pageSize": 4096},
            {"id": "api36", "label": "Google TV 16", "api": 36, "image": "system-images;android-36;google-tv-ps16k;{abi}", "width": 3840, "height": 2160, "density": 640, "pageSize": 16384},
        ],
    }


class SourceIdentityTests(unittest.TestCase):
    def setUp(self) -> None:
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        self.env = os.environ | {"GIT_CONFIG_GLOBAL": os.devnull, "GIT_CONFIG_SYSTEM": os.devnull, "GIT_AUTHOR_NAME": "Runner Test", "GIT_AUTHOR_EMAIL": "runner@example.invalid", "GIT_COMMITTER_NAME": "Runner Test", "GIT_COMMITTER_EMAIL": "runner@example.invalid"}
        self.git("init", "--template=", "--quiet")
        (self.root / ".gitignore").write_text("ignored/\n", encoding="utf-8")
        (self.root / "source.kt").write_text("original source\n", encoding="utf-8")
        self.git("add", ".")
        self.git("-c", "core.hooksPath=" + os.devnull, "commit", "--quiet", "--no-gpg-sign", "-m", "Fixture")
        self.original = runner.source_identity(self.root)

    def git(self, *arguments: str) -> None:
        subprocess.run(["git", *arguments], cwd=self.root, env=self.env, check=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE)

    def test_source_change_add_and_delete_change_fingerprint(self) -> None:
        self.assertFalse(self.original["dirty"])
        source = self.root / "source.kt"
        source.write_text("changed source\n", encoding="utf-8")
        changed = runner.source_identity(self.root)
        self.assertNotEqual(self.original["fingerprint"], changed["fingerprint"])
        self.assertEqual(self.original["commit"], changed["commit"])
        self.assertTrue(changed["dirty"])
        source.write_text("original source\n", encoding="utf-8")
        self.assertEqual(self.original, runner.source_identity(self.root))
        added = self.root / "new test.kt"
        added.write_text("new test\n", encoding="utf-8")
        self.assertNotEqual(self.original["fingerprint"], runner.source_identity(self.root)["fingerprint"])
        added.unlink()
        source.unlink()
        deleted = runner.source_identity(self.root)
        self.assertNotEqual(self.original["fingerprint"], deleted["fingerprint"])
        self.assertNotEqual(changed["fingerprint"], deleted["fingerprint"])
        self.assertTrue(deleted["dirty"])

    def test_ignored_emulator_outputs_do_not_change_source_identity(self) -> None:
        ignored = self.root / "ignored"
        ignored.mkdir()
        (ignored / "screenshot.png").write_bytes(b"first run")
        self.assertEqual(self.original, runner.source_identity(self.root))
        (ignored / "screenshot.png").write_bytes(b"second run")
        self.assertEqual(self.original, runner.source_identity(self.root))


class ToolchainTests(unittest.TestCase):
    def test_sdk_comes_from_local_properties_then_the_environment_then_the_repository(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            base = {"PATH": "/usr/bin", "JAVA_HOME": "/jdk"}
            self.assertEqual(str(root / ".local/sdk"), runner.toolchain_env(base, root)["ANDROID_HOME"])
            # An empty variable, as some shell profiles export, counts as unset.
            empty = runner.toolchain_env(base | {"ANDROID_HOME": "", "GRADLE_USER_HOME": ""}, root)
            self.assertEqual(str(root / ".local/sdk"), empty["ANDROID_HOME"])
            self.assertEqual(str(root / ".local/gradle"), empty["GRADLE_USER_HOME"])
            self.assertEqual("/sdk", runner.toolchain_env(base | {"ANDROID_HOME": "/sdk"}, root)["ANDROID_HOME"])
            (root / "local.properties").write_text("sdk.dir=C\\:\\\\Android\\\\Sdk\n", encoding="utf-8")
            env = runner.toolchain_env(base, root)
            self.assertEqual("C:\\Android\\Sdk", env["ANDROID_HOME"])
            # Gradle prefers sdk.dir, so the scripts' adb and emulator come from the same SDK.
            self.assertEqual("C:\\Android\\Sdk", runner.toolchain_env(base | {"ANDROID_HOME": "/sdk"}, root)["ANDROID_HOME"])
            self.assertEqual(str(root / ".local/gradle"), env["GRADLE_USER_HOME"])
            self.assertEqual("/jdk", env["JAVA_HOME"])
            self.assertTrue(env["PATH"].startswith(os.pathsep.join([str(Path("/jdk/bin")), str(Path("C:\\Android\\Sdk/platform-tools"))])))


    def test_the_newest_temurin_17_wins_by_version_not_by_name(self) -> None:
        import android_env
        with tempfile.TemporaryDirectory() as temporary:
            for name in ("jdk-17.0.9+9", "jdk-17.0.12+7"):
                (Path(temporary) / name).mkdir()
            with patch.object(android_env, "JDK_CANDIDATES", ()), patch.object(android_env, "TEMURIN_17", temporary):
                self.assertEqual(str(Path(temporary) / "jdk-17.0.12+7"), android_env._installed_jdk())


class CleanupTests(unittest.TestCase):
    def test_a_removal_failure_retries_only_on_windows(self) -> None:
        for platform, attempts in [("darwin", 1), ("win32", 10)]:
            with self.subTest(platform=platform), tempfile.TemporaryDirectory() as temporary, \
                    patch.object(runner.sys, "platform", platform), patch.object(runner, "win_extended_path", lambda path: path), \
                    patch.object(runner.shutil, "rmtree", side_effect=OSError("locked")) as rmtree, patch.object(runner.time, "sleep") as sleep:
                with self.assertRaises(OSError):
                    runner.remove_generated(Path(temporary))
                self.assertEqual(attempts, rmtree.call_count)
                self.assertEqual(attempts - 1, sleep.call_count)


class MatrixTests(unittest.TestCase):
    def test_full_matrix_and_ui_subset_preserve_config(self) -> None:
        config = matrix()
        before = copy.deepcopy(config)
        full = runner.validate_matrix(config, "arm64-v8a", False)
        quick = runner.validate_matrix(config, "arm64-v8a", True)
        self.assertEqual(["api31", "api36"], [runtime["id"] for runtime in full])
        self.assertEqual(["api31"], [runtime["id"] for runtime in quick])
        self.assertEqual("arm64-v8a", full[0]["abi"])
        self.assertEqual("system-images;android-31;android-tv;arm64-v8a", full[0]["image"])
        self.assertEqual(before, config)
        intel = runner.validate_matrix(config, "x86_64", False)
        self.assertEqual("system-images;android-36;google-tv-ps16k;x86_64", intel[1]["image"])
        # The matrix declares API 31's x86 image for x86_64 hosts.
        self.assertEqual("x86", intel[0]["abi"])
        self.assertEqual("system-images;android-31;android-tv;x86", intel[0]["image"])

    def test_the_checked_in_matrix_uses_x86_for_api31_on_an_x86_64_host(self) -> None:
        config = json.loads((Path(__file__).resolve().parent.parent / "TestPlans/runtime-matrix.json").read_text(encoding="utf-8"))
        self.assertEqual("system-images;android-31;android-tv;x86", runner.validate_matrix(config, "x86_64", False)[0]["image"])

    def test_invalid_abi_overrides_are_blocked(self) -> None:
        for overrides in ["x86", {"x86_64": 86}, {"x86_64": "../x86"}]:
            with self.subTest(overrides=overrides):
                config = matrix()
                config["runtimes"][0]["abiOverrides"] = overrides
                with self.assertRaises(runner.Blocked):
                    runner.validate_matrix(config, "x86_64", False)

    def test_invalid_schema_and_empty_matrix_are_blocked(self) -> None:
        for config in [None, [], {}, {"schemaVersion": 2, "runtimes": []}, {"schemaVersion": True, "runtimes": matrix()["runtimes"]}, {"schemaVersion": 1, "runtimes": []}, {"schemaVersion": 1, "runtimes": "api31"}]:
            with self.subTest(config=config):
                with self.assertRaises(runner.Blocked):
                    runner.validate_matrix(config, "arm64-v8a", False)

    def test_unsafe_duplicate_or_missing_runtime_ids_are_blocked(self) -> None:
        for identifier in ["../api31", "/tmp/api31", "api 31", "", "api31/other", "api31\\other", "api31;other"]:
            with self.subTest(identifier=identifier):
                config = matrix()
                config["runtimes"][0]["id"] = identifier
                with self.assertRaises(runner.Blocked):
                    runner.validate_matrix(config, "arm64-v8a", False)
        config = matrix()
        config["runtimes"][1]["id"] = "api31"
        with self.assertRaises(runner.Blocked):
            runner.validate_matrix(config, "arm64-v8a", False)
        del config["runtimes"][0]["id"]
        with self.assertRaises(runner.Blocked):
            runner.validate_matrix(config, "arm64-v8a", False)

    def test_invalid_display_metadata_cannot_silently_change_coverage(self) -> None:
        for field, value in [("width", 0), ("height", -1), ("width", "1920"), ("height", True), ("width", 1280), ("density", 0), ("api", "31"), ("pageSize", 8192)]:
            with self.subTest(field=field, value=value):
                config = matrix()
                config["runtimes"][0][field] = value
                with self.assertRaises(runner.Blocked):
                    runner.validate_matrix(config, "arm64-v8a", False)

    def test_image_package_must_match_the_requested_api(self) -> None:
        for image in ["../../other-runtime", "system-images;android-36;android-tv;{abi}", "system-images;android-31;android-tv;{unknown}"]:
            with self.subTest(image=image):
                config = matrix()
                config["runtimes"][0]["image"] = image
                with self.assertRaises(runner.Blocked):
                    runner.validate_matrix(config, "arm64-v8a", False)

    def test_fast_mode_still_rejects_broken_full_matrix(self) -> None:
        config = matrix()
        config["runtimes"][1]["id"] = "../unsafe"
        with self.assertRaises(runner.Blocked):
            runner.validate_matrix(config, "arm64-v8a", True)


class ExitPrecedenceTests(unittest.TestCase):
    def test_failure_wins_over_blocked_and_neither_is_success(self) -> None:
        # Rows are the current code, columns the new one: 0 passed, 1 failed, 2 blocked.
        table = [[0, 1, 2], [1, 1, 1], [2, 1, 2]]
        for current, row in enumerate(table):
            for new, expected in enumerate(row):
                with self.subTest(current=current, new=new):
                    self.assertEqual(expected, runner.combined_exit_code(current, new))


class OwnershipTests(unittest.TestCase):
    def setUp(self) -> None:
        self.run = runner.Run.__new__(runner.Run)
        self.runtime = matrix()["runtimes"][0] | {"abi": "arm64-v8a"}
        self.replies = {
            ("emu", "avd", "name"): "bookworms-test-owned\nOK",
            ("shell", "getprop", "ro.kernel.qemu"): "1",
            ("shell", "getprop", "ro.build.characteristics"): "emulator",
            ("shell", "pm", "has-feature", "android.software.leanback"): "true",
            ("shell", "getprop", "ro.build.version.sdk"): "31",
            ("shell", "getprop", "ro.product.cpu.abi"): "arm64-v8a",
            ("shell", "getconf", "PAGE_SIZE"): "4096",
            ("shell", "wm", "size"): "Physical size: 1920x1080",
        }
        def adb(serial: str, *arguments: str) -> str:
            self.assertEqual("emulator-5580", serial)
            return self.replies[arguments]
        self.run.adb_text = Mock(side_effect=adb)

    def test_only_exact_owned_tv_runtime_is_accepted(self) -> None:
        props = self.run.verify_owned("emulator-5580", "bookworms-test-owned", self.runtime)
        self.assertEqual("31", props["ro.build.version.sdk"])
        self.assertEqual(8, self.run.adb_text.call_count)

    def test_wrong_name_api_abi_page_size_or_display_is_blocked(self) -> None:
        cases = [
            (("emu", "avd", "name"), "someones-personal-emulator\nOK"),
            (("shell", "getprop", "ro.kernel.qemu"), "0"),
            (("shell", "pm", "has-feature", "android.software.leanback"), "false"),
            (("shell", "getprop", "ro.build.version.sdk"), "36"),
            (("shell", "getprop", "ro.product.cpu.abi"), "x86_64"),
            (("shell", "getconf", "PAGE_SIZE"), "16384"),
            (("shell", "wm", "size"), "Physical size: 1280x720"),
            (("shell", "wm", "size"), "Physical size: 1920x1080\nOverride size: 1280x720"),
        ]
        for key, value in cases:
            with self.subTest(key=key, value=value):
                original = self.replies[key]
                self.replies[key] = value
                try:
                    with self.assertRaises(runner.Blocked):
                        self.run.verify_owned("emulator-5580", "bookworms-test-owned", self.runtime)
                finally:
                    self.replies[key] = original

    def test_missing_identity_and_invalid_page_size_are_reported_as_blocked(self) -> None:
        for key, value in [(("emu", "avd", "name"), ""), (("shell", "getconf", "PAGE_SIZE"), "permission denied"), (("shell", "wm", "size"), "")]:
            with self.subTest(key=key):
                original = self.replies[key]
                self.replies[key] = value
                try:
                    with self.assertRaises(runner.Blocked):
                        self.run.verify_owned("emulator-5580", "bookworms-test-owned", self.runtime)
                finally:
                    self.replies[key] = original


class RuntimeTests(unittest.TestCase):
    """Drive `run_runtime` with stubbed SDK tools, emulator, and Gradle."""

    def setUp(self) -> None:
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        root = Path(self.temporary.name)
        (root / "scripts").mkdir()
        (root / "scripts/ui-review-captures.json").write_text("[]", encoding="utf-8")
        self.run = runner.Run.__new__(runner.Run)
        self.run.run_id = "fixture-run"
        self.run.private = False
        self.run.output = root / "run"
        self.run.output.mkdir()
        self.run.avd_home = self.run.output / "avds"
        self.run.avd_home.mkdir()
        self.run.args = argparse.Namespace(ui=True, show_emulator=False)
        self.run.env = {}
        self.run.adb, self.run.emulator, self.run.avdmanager = "adb", "emulator", "avdmanager"
        self.run.report = {"steps": []}
        self.run.save = Mock()
        self.run.adb_text = Mock(side_effect=lambda serial, *arguments, **_: "1" if "sys.boot_completed" in arguments else "")
        self.run.verify_owned = Mock(return_value={})
        self.gradle_error: Exception | None = None
        self.run.command = Mock(side_effect=self.command)
        self.runtime = runner.validate_matrix(matrix(), "arm64-v8a", True)[0]
        self.captures = [{"file": "home.png", "width": 1920, "height": 1080}]
        self.emulator = Mock()
        self.emulator.poll.return_value = None
        patches = [
            patch.object(runner, "ROOT", root),
            patch.object(runner, "available_port_pair", return_value=5580),
            patch.object(runner, "discover_tests", return_value={"gay.ian.bookworms.ui.Fixture#works"}),
            patch.object(runner, "validate_captures", side_effect=lambda *_: copy.deepcopy(self.captures)),
            patch.object(runner, "validate_junit", return_value=1),
            patch.object(runner, "stop_process"),
            patch.object(runner.subprocess, "Popen", return_value=self.emulator),
            patch.object(runner.subprocess, "run"),
        ]
        for item in patches:
            item.start()
            self.addCleanup(item.stop)
        self.validate_junit, self.stop_process = runner.validate_junit, runner.stop_process

    def command(self, command: list, log: str, **_: object) -> None:
        if command[0] == "avdmanager":
            avd = Path(command[command.index("--path") + 1])
            avd.mkdir()
            (avd / "config.ini").touch()
        elif command[0] == "./gradlew" and self.gradle_error:
            raise self.gradle_error

    def run_runtime(self) -> None:
        with contextlib.redirect_stdout(io.StringIO()):
            self.run.run_runtime(self.runtime)

    def assert_cleaned_up(self) -> None:
        self.stop_process.assert_called_once_with(self.emulator)
        self.assertEqual([], list(self.run.avd_home.iterdir()))

    def test_passing_runtime_records_captures_and_removes_its_emulator(self) -> None:
        self.run_runtime()
        self.assertEqual("passed", self.runtime["status"])
        self.assertEqual(["api31/screenshots/home.png"], [entry["file"] for entry in self.runtime["screenshots"]])
        self.assertEqual(1, self.runtime["tests"])
        self.assertEqual(2, self.run.verify_owned.call_count)
        self.assert_cleaned_up()

    def test_capture_size_mismatch_fails_the_runtime_after_checking_results(self) -> None:
        self.captures[0].update(width=1280, height=720)
        with self.assertRaises(runner.ValidationError):
            self.run_runtime()
        self.assertEqual("failed", self.runtime["status"])
        self.validate_junit.assert_called_once()
        self.assertTrue(any(item["label"] == "logcat.txt" for item in self.runtime["artifacts"]))
        self.assert_cleaned_up()

    def test_test_command_failure_still_validates_results_and_removes_the_avd(self) -> None:
        self.gradle_error = RuntimeError("Command exited 1")
        with self.assertRaises(RuntimeError) as raised:
            self.run_runtime()
        self.assertIs(self.gradle_error, raised.exception)
        self.assertEqual("failed", self.runtime["status"])
        self.validate_junit.assert_called_once()
        self.assertEqual(self.captures[0]["width"], self.runtime["screenshots"][0]["width"])
        self.assert_cleaned_up()

    def test_unowned_device_is_blocked_without_collecting_its_logs(self) -> None:
        self.run.verify_owned.side_effect = runner.Blocked("Device identity check failed")
        with self.assertRaises(runner.Blocked):
            self.run_runtime()
        self.assertEqual("blocked", self.runtime["status"])
        runner.subprocess.run.assert_not_called()
        self.validate_junit.assert_not_called()
        self.assert_cleaned_up()


class ExecutionTests(unittest.TestCase):
    def setUp(self) -> None:
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.run = runner.Run.__new__(runner.Run)
        self.run.run_id = "fixture-run"
        self.run.private = False
        self.run.private_fixture = None
        self.run.output = Path(self.temporary.name) / "run"
        self.run.output.mkdir()
        self.run.args = argparse.Namespace(ui=False, open=False)
        self.run.env = {}
        self.identity = {"commit": "fixture", "fingerprint": "unchanged", "dirty": False}
        self.run.report = {"source": self.identity, "steps": [], "errors": [], "status": "running"}
        self.run.save = Mock()
        self.run.preflight = Mock(return_value=matrix()["runtimes"])
        self.run.check_host = Mock()
        self.run.run_runtime = Mock()

    def execute(self, identity: dict | None = None) -> int:
        with patch.object(runner, "source_identity", return_value=identity or self.identity), contextlib.redirect_stdout(io.StringIO()), contextlib.redirect_stderr(io.StringIO()):
            return self.run.execute()

    def test_success_requires_all_requested_runtimes(self) -> None:
        self.assertEqual(0, self.execute())
        self.assertEqual("passed", self.run.report["status"])
        self.assertEqual(2, self.run.run_runtime.call_count)
        self.assertIsNotNone(self.run.report["finishedAt"])
        self.assertEqual(str(self.run.output), (self.run.output.parent / "latest.txt").read_text(encoding="utf-8").strip())

    def test_failed_runtime_stays_failed_when_another_runtime_is_blocked(self) -> None:
        for outcomes in [[RuntimeError("test assertion failed"), runner.Blocked("image unavailable")], [runner.Blocked("image unavailable"), RuntimeError("test assertion failed")]]:
            with self.subTest(outcomes=outcomes):
                self.run.report["errors"] = []
                self.run.run_runtime = Mock(side_effect=outcomes)
                self.assertEqual(1, self.execute())
                self.assertEqual("failed", self.run.report["status"])
                self.assertEqual(2, len(self.run.report["errors"]))
                self.assertEqual(2, self.run.run_runtime.call_count)

    def test_missing_tools_are_blocked_without_starting_tests(self) -> None:
        self.run.preflight.side_effect = runner.Blocked("missing emulator")
        self.assertEqual(2, self.execute())
        self.assertEqual("blocked", self.run.report["status"])
        self.run.check_host.assert_not_called()
        self.run.run_runtime.assert_not_called()

    def test_interrupt_retains_failed_report_and_stops_remaining_runtimes(self) -> None:
        self.run.run_runtime.side_effect = KeyboardInterrupt()
        self.assertEqual(1, self.execute())
        self.assertEqual("failed", self.run.report["status"])
        self.assertEqual(["KeyboardInterrupt"], self.run.report["errors"])
        self.assertEqual(1, self.run.run_runtime.call_count)
        self.assertIsNotNone(self.run.report["finishedAt"])
        self.run.save.assert_called()

    def test_source_changes_invalidate_otherwise_passing_results(self) -> None:
        self.assertEqual(1, self.execute(self.identity | {"fingerprint": "changed"}))
        self.assertEqual("failed", self.run.report["status"])
        self.assertTrue(any("Source files changed" in error for error in self.run.report["errors"]))

    def test_interrupted_command_stops_only_its_owned_process(self) -> None:
        process = Mock()
        process.communicate.side_effect = KeyboardInterrupt()
        with patch.object(runner.subprocess, "Popen", return_value=process) as popen, patch.object(runner, "stop_process") as stop:
            with self.assertRaises(KeyboardInterrupt):
                self.run.command(["fake-gradle"], "logs/command.log")
        stop.assert_called_once_with(process)
        self.assertTrue(popen.call_args.kwargs["start_new_session"])


if __name__ == "__main__":
    unittest.main()
