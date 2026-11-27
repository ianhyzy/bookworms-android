"""Exercise opt-in private runner behavior with fictional, ignored local fixtures."""
from __future__ import annotations

import argparse
import contextlib
import importlib.util
import io
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest
from unittest.mock import Mock, patch

from private_fixture import load_private_fixture

SPEC = importlib.util.spec_from_file_location("bookworms_private_mode_runner", Path(__file__).with_name("test-local.py"))
runner = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(runner)


class PrivateModeTests(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name).resolve()
        subprocess.run(["git", "init", "--quiet", "--template="], cwd=self.root, check=True,
                       stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        (self.root / ".gitignore").write_text(".local/\n")
        self.storage = self.root / ".local/private-hardcover"
        self.original = self.storage / "snapshot-fictional"
        self.original.mkdir(parents=True)
        self.document = {
            "schemaVersion": 1, "preparedAt": 1700000000000,
            "owner": {"id": 42, "username": "fictional-reader-not-for-reports"},
            "preferences": {"count": 20}, "books": [{"id": 100, "title": "Fictional Book"}], "series": [],
            "social": {"ownerId": "42"}, "artwork": {},
        }
        (self.original / "fixture.json").write_text(json.dumps(self.document))
        self.pointer = self.storage / "current.txt"
        self.pointer.write_text(self.original.name + "\n")
        sdk = self.root / ".local/sdk"
        for relative in ("platform-tools/adb", "emulator/emulator", "cmdline-tools/latest/bin/avdmanager",
                         "system-images/android-31/android-tv/arm64-v8a/package.xml"):
            tool = sdk / relative
            tool.parent.mkdir(parents=True, exist_ok=True)
            tool.touch()
        plans = self.root / "TestPlans"
        plans.mkdir()
        (plans / "runtime-matrix.json").write_text(json.dumps({
            "schemaVersion": 1, "runtimes": [{
                "id": "api31", "label": "Fictional TV", "api": 31,
                "image": "system-images;android-31;android-tv;{abi}",
                "width": 1920, "height": 1080, "density": 320, "pageSize": 4096,
            }],
        }))
        previous_mask = os.umask(0o077)
        os.umask(previous_mask)
        self.addCleanup(os.umask, previous_mask)
        patches = [
            patch.object(runner, "ROOT", self.root),
            patch.object(runner, "source_identity", return_value={"commit": "fictional", "fingerprint": "unchanged", "dirty": False}),
            patch.object(runner.platform, "machine", return_value="arm64"),
            patch.dict(os.environ, {"ANDROID_HOME": str(sdk)}),
        ]
        for item in patches:
            item.start()
            self.addCleanup(item.stop)

    def new_run(self, private=True):
        run = runner.Run(argparse.Namespace(ui=True, private=private, show_emulator=False, open=False))
        run.check_host = Mock()
        run.run_runtime = Mock(side_effect=lambda runtime: runtime.update(status="passed"))
        return run

    def execute(self, run):
        with contextlib.redirect_stdout(io.StringIO()), contextlib.redirect_stderr(io.StringIO()):
            return run.execute()

    def test_default_mode_never_opens_a_private_snapshot(self):
        run = self.new_run(private=False)
        self.pointer.unlink()
        with patch.object(runner, "load_private_fixture", side_effect=AssertionError("Private fixture was accessed")):
            self.assertEqual(0, self.execute(run))
        self.assertFalse(run.private)
        self.assertIsNone(run.private_fixture)
        self.assertEqual("fictional", run.report["dataset"])
        self.assertNotIn("privateFixture", run.report)
        report = (run.output / "report.html").read_text()
        self.assertIn("Screenshots use fictional test libraries.", report)
        self.assertNotIn("Private library test report", report)

    def test_private_preflight_copies_and_validates_snapshot(self):
        run = self.new_run()
        runtimes = run.preflight()
        self.assertEqual(1, len(runtimes))
        self.assertEqual(self.storage / ("run-" + run.run_id), run.private_fixture)
        self.assertNotEqual(self.original, run.private_fixture)
        self.assertEqual(load_private_fixture(self.original, self.root), run.report["privateFixture"])
        self.assertEqual(load_private_fixture(run.private_fixture, self.root), run.report["privateFixture"])
        self.assertEqual(self.original.name, self.pointer.read_text().strip())

    def test_private_reports_have_explicit_labels_and_no_account_metadata(self):
        run = self.new_run()
        self.assertEqual(0, self.execute(run))
        self.assertEqual("private", run.report["dataset"])
        self.assertEqual(1, run.report["privateFixture"]["books"])
        for filename in ("report.html", "report.md"):
            report = (run.output / filename).read_text()
            self.assertIn("PRIVATE: screenshots contain personal library and followed-reader data.", report)
            self.assertNotIn("Screenshots use fictional test libraries.", report)
            self.assertNotIn("fictional-reader-not-for-reports", report)
        self.assertIn("Private library test report", (run.output / "report.html").read_text())
        self.assertNotIn("fictional-reader-not-for-reports", (run.output / "report.json").read_text())

    def test_missing_pointer_blocks_without_running_host_or_emulator_checks(self):
        self.pointer.unlink()
        run = self.new_run()
        self.assertEqual(2, self.execute(run))
        self.assertEqual("blocked", run.report["status"])
        run.check_host.assert_not_called()
        run.run_runtime.assert_not_called()
        self.assertIsNone(run.private_fixture)

    def test_path_traversal_or_invalid_pointer_is_rejected(self):
        for name in ("../snapshot-fictional", "/tmp/snapshot-fictional", "snapshot-a/other", "pending-fictional", ""):
            with self.subTest(name=name):
                self.pointer.write_text(name)
                run = self.new_run()
                self.assertEqual(2, self.execute(run))
                self.assertIsNone(run.private_fixture)
                self.assertTrue(any("Invalid private snapshot pointer" in error for error in run.report["errors"]))

    def test_symlinked_pointer_is_rejected(self):
        target = self.storage / "pointer-target"
        self.pointer.rename(target)
        try:
            self.pointer.symlink_to(target)
        except OSError:
            self.skipTest("Symlinks not supported without privilege on this OS")
        run = self.new_run()
        self.assertEqual(2, self.execute(run))
        self.assertIsNone(run.private_fixture)
        self.assertTrue(any("symbolic link" in error for error in run.report["errors"]))

    def test_tracked_private_data_is_rejected_before_copy(self):
        subprocess.run(["git", "add", "-f", str(self.original / "fixture.json")], cwd=self.root,
                       check=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        run = self.new_run()
        self.assertEqual(2, self.execute(run))
        self.assertIsNone(run.private_fixture)
        self.assertTrue(any("tracked" in error for error in run.report["errors"]))

    def test_mutation_while_copying_invalidates_run_and_removes_copy(self):
        run = self.new_run()
        copytree = shutil.copytree

        def changed_copy(source, destination, *args, **kwargs):
            result = copytree(source, destination, *args, **kwargs)
            document = dict(self.document, preparedAt=1700000000001)
            (Path(destination) / "fixture.json").write_text(json.dumps(document))
            return result

        with patch.object(runner.shutil, "copytree", side_effect=changed_copy):
            self.assertEqual(2, self.execute(run))
        self.assertTrue(any("changed while copying" in error for error in run.report["errors"]))
        self.assertFalse((self.storage / ("run-" + run.run_id)).exists())
        self.assertEqual(1700000000000, load_private_fixture(self.original, self.root)["preparedAt"])
        run.check_host.assert_not_called()

    def test_interrupted_copy_cleans_only_temporary_copy(self):
        run = self.new_run()

        def interrupted_copy(source, destination, *args, **kwargs):
            destination = Path(destination)
            destination.mkdir(exist_ok=True)
            (destination / "partial.json").write_text("unfinished")
            raise OSError("Simulated interrupted copy")

        with patch.object(runner.shutil, "copytree", side_effect=interrupted_copy):
            self.assertEqual(2, self.execute(run))
        self.assertFalse((self.storage / ("run-" + run.run_id)).exists())
        self.assertTrue((self.original / "fixture.json").is_file())
        self.assertEqual(self.original.name, self.pointer.read_text().strip())

    def test_preexisting_run_directory_is_preserved_on_copy_collision(self):
        run = self.new_run()
        destination = self.storage / ("run-" + run.run_id)
        destination.mkdir()
        sentinel = destination / "preexisting.txt"
        sentinel.write_text("Owned by an earlier operation")
        self.assertEqual(2, self.execute(run))
        self.assertEqual("Owned by an earlier operation", sentinel.read_text())
        run.check_host.assert_not_called()

    def test_success_removes_temporary_copy_and_preserves_selected_snapshot(self):
        run = self.new_run()
        self.assertEqual(0, self.execute(run))
        self.assertFalse((self.storage / ("run-" + run.run_id)).exists())
        self.assertTrue((self.original / "fixture.json").is_file())
        self.assertEqual(self.original.name, self.pointer.read_text().strip())

    def test_failed_runtime_still_removes_temporary_copy(self):
        run = self.new_run()
        run.run_runtime.side_effect = RuntimeError("Simulated UI test failure")
        self.assertEqual(1, self.execute(run))
        self.assertEqual("failed", run.report["status"])
        self.assertFalse((self.storage / ("run-" + run.run_id)).exists())
        self.assertTrue((self.original / "fixture.json").is_file())

    def test_missing_sdk_tool_cleans_copy_and_keeps_blocked_status(self):
        run = self.new_run()
        Path(run.emulator).unlink()
        self.assertEqual(2, self.execute(run))
        self.assertFalse((self.storage / ("run-" + run.run_id)).exists())
        run.check_host.assert_not_called()
        run.run_runtime.assert_not_called()

    def test_cleanup_failure_cannot_report_a_successful_run(self):
        run = self.new_run()
        with patch.object(runner, "remove_generated", side_effect=OSError("Simulated cleanup failure")):
            self.assertEqual(1, self.execute(run))
        self.assertEqual("failed", run.report["status"])
        self.assertTrue(any("temporary private fixture copy" in error for error in run.report["errors"]))
        self.assertTrue((self.original / "fixture.json").is_file())

    def test_pre_push_verification_rejects_a_changed_private_copy(self):
        run = self.new_run()
        run.preflight()
        run.verify_private_fixture()
        document = dict(self.document, preparedAt=1700000000001)
        (run.private_fixture / "fixture.json").write_text(json.dumps(document))
        with self.assertRaisesRegex(runner.PrivateFixtureError, "changed after validation"):
            run.verify_private_fixture()
        self.assertEqual(1700000000000, run.report["privateFixture"]["preparedAt"])

    def test_default_pre_push_check_does_not_read_private_data(self):
        run = self.new_run(private=False)
        with patch.object(runner, "load_private_fixture", side_effect=AssertionError("Private fixture was accessed")):
            run.verify_private_fixture()

    def test_prepared_snapshot_updates_do_not_change_isolated_copy(self):
        run = self.new_run()
        run.preflight()
        initial = run.report["privateFixture"]
        self.document["preparedAt"] += 1
        (self.original / "fixture.json").write_text(json.dumps(self.document))
        self.assertEqual(initial, load_private_fixture(run.private_fixture, self.root))
        self.assertNotEqual(initial, load_private_fixture(self.original, self.root))


if __name__ == "__main__":
    unittest.main()
