"""Negative-path tests for the evidence that can make a local run pass."""

from __future__ import annotations

import json
from pathlib import Path
import struct
import tempfile
import unittest
import zlib

from local_test_validation import ValidationError, discover_tests, validate_captures, validate_junit


def png(width: int = 1920, height: int = 1080) -> bytes:
    def chunk(kind: bytes, content: bytes) -> bytes:
        return struct.pack(">I", len(content)) + kind + content + struct.pack(">I", zlib.crc32(kind + content))
    header = struct.pack(">IIBBBBB", width, height, 8, 0, 0, 0, 0)
    pixels = zlib.compress((b"\x00" + b"\x80" * width) * height)
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", header) + chunk(b"IDAT", pixels) + chunk(b"IEND", b"")


class ValidationTests(unittest.TestCase):
    def setUp(self) -> None:
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.folder = Path(self.temporary.name)

    def source(self, content: str, name: str = "Checks.kt") -> None:
        (self.folder / name).write_text(content, encoding="utf-8")

    def report(self, content: str, name: str = "TEST-checks.xml") -> None:
        (self.folder / name).write_text(content, encoding="utf-8")

    def junit(self, body: str = '<testcase classname="tv.Checks" name="works"/>', *, device: str = "emulator-5580", counts: str = 'tests="1" failures="0" errors="0" skipped="0"') -> str:
        return f'<testsuites {counts}><testsuite {counts}><properties><property name="device" value="{device}"/></properties>{body}</testsuite></testsuites>'

    def capture(self, **changes: object) -> dict:
        manifest = {"schemaVersion": 1, "runId": "fresh-run", "apiLevel": 31, "captures": [{"file": "01-shelf.png", "label": "My Shelf", "width": 1920, "height": 1080}]}
        manifest.update(changes)
        (self.folder / "manifest.json").write_text(json.dumps(manifest), encoding="utf-8")
        (self.folder / "01-shelf.png").write_bytes(png())
        return manifest

    def check_capture(self) -> list[dict]:
        return validate_captures(self.folder, "fresh-run", 31, ["01-shelf.png"])

    def test_discovers_backtick_and_regular_methods_in_multiple_files(self) -> None:
        self.source('package tv.app\nimport org.junit.Test\nclass Checks { @Test fun `read only source`() {} @org.junit.Test(timeout = 100) public fun second() = work() }')
        self.source('package tv.app\nclass More { @Test fun third() {} }', "More.kt")
        self.assertEqual({"tv.app.Checks#read only source", "tv.app.Checks#second", "tv.app.More#third"}, discover_tests(self.folder))

    def test_comments_literals_and_nested_templates_cannot_invent_tests(self) -> None:
        self.source('''package tv
// @Test fun imaginary() {}
/* /* nested */ @Test fun imaginary() {} */
class Checks {
 val text = "@Test fun imaginary() {"
 val template = "${call("@Test fun imaginary() {}")}"
 val raw = """@Test fun imaginary() {}"""
 val char = '{'
 @Test fun real() { val fake = "}" }
}
''')
        self.assertEqual({"tv.Checks#real"}, discover_tests(self.folder))

    def test_nested_top_level_parameterized_and_aliased_tests_fail_closed(self) -> None:
        forms = [
            'package tv\nclass Checks { class Nested { @Test fun hidden() {} } }',
            'package tv\n@Test fun outside() {}',
            'package tv\nclass Checks { @Test fun parameter(value: Int) {} }',
            'package tv\nclass Checks { @ParameterizedTest fun parameter() {} }',
            'package tv\nimport org.junit.Test as Verify\nclass Checks { @Verify fun hidden() {} }',
            'package tv\nclass Checks : Base() { @Test fun inherited() {} }',
        ]
        for source in forms:
            with self.subTest(source=source):
                self.source(source)
                with self.assertRaises(ValidationError):
                    discover_tests(self.folder)

    def test_empty_broken_duplicate_and_java_sources_fail_closed(self) -> None:
        with self.assertRaises(ValidationError):
            discover_tests(self.folder)
        for source in ['package tv\nclass Checks { @Test fun real() {}', 'package tv\n/* unfinished', 'package tv\nclass Checks { val broken = "unfinished }']:
            with self.subTest(source=source):
                self.source(source)
                with self.assertRaises(ValidationError):
                    discover_tests(self.folder)
        self.source('package tv\nclass Checks { @Test fun real() {} }')
        self.source('package tv\nclass Checks { @Test fun real() {} }', "Duplicate.kt")
        with self.assertRaisesRegex(ValidationError, "Duplicate"):
            discover_tests(self.folder)
        (self.folder / "Duplicate.kt").unlink()
        (self.folder / "Future.java").write_text("class Future {}", encoding="utf-8")
        with self.assertRaisesRegex(ValidationError, "Java"):
            discover_tests(self.folder)

    def test_complete_junit_and_exact_emulator_succeed(self) -> None:
        self.report(self.junit())
        self.assertEqual(1, validate_junit(self.folder, {"tv.Checks#works"}, "emulator-5580"))
        self.report('<testsuite tests="1"><testcase classname="tv.Checks" name="works"/></testsuite>')
        self.assertEqual(1, validate_junit(self.folder, {"tv.Checks#works"}))

    def test_missing_unexpected_and_duplicate_junit_never_pass(self) -> None:
        self.report(self.junit())
        with self.assertRaisesRegex(ValidationError, "missing"):
            validate_junit(self.folder, {"tv.Checks#works", "tv.Checks#omitted"})
        with self.assertRaisesRegex(ValidationError, "unexpected"):
            validate_junit(self.folder, {"tv.Checks#other"})
        self.report(self.junit(), "TEST-duplicate.xml")
        with self.assertRaisesRegex(ValidationError, "Duplicate"):
            validate_junit(self.folder, {"tv.Checks#works"})

    def test_empty_unreadable_or_inconsistent_junit_never_pass(self) -> None:
        with self.assertRaises(ValidationError):
            validate_junit(self.folder, {"tv.Checks#works"})
        for report in ['<testsuite', '<wrong/>', self.junit(counts='tests="2"'), self.junit(counts='tests="1" failures="1"'), self.junit(counts='tests="banana"')]:
            with self.subTest(report=report):
                self.report(report)
                with self.assertRaises(ValidationError):
                    validate_junit(self.folder, {"tv.Checks#works"})
        with self.assertRaises(ValidationError):
            validate_junit(self.folder, set())

    def test_failures_errors_skips_and_not_run_testcases_never_pass(self) -> None:
        for outcome in ["failure", "error", "skipped"]:
            with self.subTest(outcome=outcome):
                self.report(self.junit(f'<testcase classname="tv.Checks" name="works"><{outcome}/></testcase>'))
                with self.assertRaises(ValidationError):
                    validate_junit(self.folder, {"tv.Checks#works"})
        self.report(self.junit('<testcase classname="tv.Checks" name="works" status="notrun"/>'))
        with self.assertRaises(ValidationError):
            validate_junit(self.folder, {"tv.Checks#works"})

    def test_missing_or_wrong_device_does_not_satisfy_instrumentation(self) -> None:
        for report in [self.junit(device="emulator-5554"), '<testsuite tests="1"><testcase classname="tv.Checks" name="works"/></testsuite>']:
            with self.subTest(report=report):
                self.report(report)
                with self.assertRaisesRegex(ValidationError, "device"):
                    validate_junit(self.folder, {"tv.Checks#works"}, "emulator-5580")

    def test_xml_entities_are_rejected(self) -> None:
        self.report('<!DOCTYPE testsuite [<!ENTITY fake "works">]><testsuite tests="1"><testcase classname="tv.Checks" name="&fake;"/></testsuite>')
        with self.assertRaisesRegex(ValidationError, "DTD/entity"):
            validate_junit(self.folder, {"tv.Checks#works"})

    def test_complete_fresh_tv_captures_succeed(self) -> None:
        self.capture()
        self.assertEqual([{"file": "01-shelf.png", "label": "My Shelf", "width": 1920, "height": 1080}], self.check_capture())

    def test_old_wrong_api_or_unsupported_capture_manifest_never_passes(self) -> None:
        for changes in [{"runId": "old-run"}, {"apiLevel": 36}, {"schemaVersion": 2}, {"schemaVersion": True}, {"apiLevel": "31"}]:
            with self.subTest(changes=changes):
                self.capture(**changes)
                with self.assertRaises(ValidationError):
                    self.check_capture()

    def test_missing_or_partial_capture_manifest_never_passes(self) -> None:
        with self.assertRaises(ValidationError):
            self.check_capture()
        self.capture(captures=[])
        with self.assertRaisesRegex(ValidationError, "missing"):
            self.check_capture()
        (self.folder / "manifest.json").write_text('{"schemaVersion":1,', encoding="utf-8")
        with self.assertRaises(ValidationError):
            self.check_capture()

    def test_duplicate_unlisted_or_missing_images_never_pass(self) -> None:
        manifest = self.capture()
        manifest["captures"] *= 2
        (self.folder / "manifest.json").write_text(json.dumps(manifest), encoding="utf-8")
        with self.assertRaisesRegex(ValidationError, "Duplicate"):
            self.check_capture()
        self.capture()
        (self.folder / "stale.png").write_bytes(png())
        with self.assertRaisesRegex(ValidationError, "unlisted"):
            self.check_capture()
        (self.folder / "stale.png").unlink()
        (self.folder / "01-shelf.png").unlink()
        with self.assertRaisesRegex(ValidationError, "Missing"):
            self.check_capture()

    def test_unsafe_paths_and_symlinks_are_rejected(self) -> None:
        for name in ["../outside.png", "/outside.png", "sub/fake.png", r"sub\fake.png", "a..png"]:
            with self.subTest(name=name):
                manifest = self.capture()
                manifest["captures"][0]["file"] = name
                (self.folder / "manifest.json").write_text(json.dumps(manifest), encoding="utf-8")
                with self.assertRaisesRegex(ValidationError, "Unsafe"):
                    self.check_capture()
        self.capture()
        (self.folder / "outside.png").write_bytes(png())
        (self.folder / "01-shelf.png").unlink()
        try:
            (self.folder / "01-shelf.png").symlink_to(self.folder / "outside.png")
        except OSError:
            self.skipTest("Symlinks not supported without privilege on this OS")
        with self.assertRaisesRegex(ValidationError, "escapes"):
            self.check_capture()

    def test_corrupt_truncated_and_wrong_sized_pngs_never_pass(self) -> None:
        for image in [b"JPEG", png()[:-12], png()[:-20], png(1280, 720), png(3840, 2160), png() + b"extra"]:
            with self.subTest(size=len(image)):
                self.capture()
                (self.folder / "01-shelf.png").write_bytes(image)
                with self.assertRaises(ValidationError):
                    self.check_capture()
        self.capture()
        image = bytearray(png())
        image[45] ^= 1
        (self.folder / "01-shelf.png").write_bytes(image)
        with self.assertRaisesRegex(ValidationError, "Corrupt"):
            self.check_capture()

    def test_native_4k_capture_dimensions_are_supported(self) -> None:
        manifest = self.capture()
        manifest["captures"][0].update(width=3840, height=2160)
        (self.folder / "manifest.json").write_text(json.dumps(manifest), encoding="utf-8")
        (self.folder / "01-shelf.png").write_bytes(png(3840, 2160))
        self.assertEqual(3840, self.check_capture()[0]["width"])


if __name__ == "__main__":
    unittest.main()
