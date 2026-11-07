#!/usr/bin/env python3
"""Checks for safe, useful local test evidence rendering."""

import copy
from html.parser import HTMLParser
from pathlib import Path
import tempfile
import unittest

from local_test_report import safe_local_link, write_reports


class DocumentLinks(HTMLParser):
    def __init__(self, source):
        super().__init__()
        self.links = []
        self.images = []
        self.scripts = 0
        self.feed(source)

    def handle_starttag(self, tag, attributes):
        attributes = dict(attributes)
        if tag == "a":
            self.links.append(attributes.get("href"))
        if tag == "img":
            self.images.append(attributes)
        if tag == "script":
            self.scripts += 1


class LocalTestReportTest(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        self.output = Path(self.directory.name)
        self.report = {
            "schemaVersion": 1,
            "runId": "20260917-120000-local",
            "mode": "full",
            "status": "passed",
            "startedAt": "2026-09-17T12:00:00Z",
            "finishedAt": "2026-09-17T12:03:05Z",
            "source": {"commit": "abc123", "fingerprint": "sha256:123", "dirty": True},
            "steps": [{"name": "JVM tests", "status": "passed", "seconds": 7.5, "tests": 58, "log": "logs/build checks.log"}],
            "runtimes": [{
                "id": "api31", "label": "Android TV 12", "api": 31, "abi": "arm64-v8a", "pageSize": 4096,
                "resolution": [1920, 1080], "status": "passed", "tests": 50,
                "screenshots": [{"file": "api31/screenshots/my shelf.png", "label": "My Shelf", "width": 1920, "height": 1080}],
            }],
            "errors": [], "visualReview": "pending", "physicalDevice": "not run",
        }

    def render(self, report=None):
        write_reports(self.report if report is None else report, self.output)
        return ((self.output / "report.html").read_text(encoding="utf-8"), (self.output / "report.md").read_text(encoding="utf-8"))

    def test_passed_report_keeps_visual_and_physical_checks_separate(self):
        html, markdown = self.render()
        self.assertIn("Human visual review</strong>Pending", html)
        self.assertIn("Physical TV</strong>Not run", html)
        self.assertIn("Automated result: passed", markdown)
        self.assertIn("50 verified tests", markdown)
        self.assertIn("4096 byte pages", html)
        self.assertIn("1920 × 1080", html)
        self.assertIn("uncommitted changes included", html)
        parsed = DocumentLinks(html)
        self.assertIn("logs/build%20checks.log", parsed.links)
        self.assertIn("api31/screenshots/my%20shelf.png", parsed.links)
        self.assertEqual(parsed.images[0]["alt"], "My Shelf")
        self.assertIn("report.json", parsed.links)
        self.assertIn("report.md", parsed.links)
        self.assertEqual(parsed.scripts, 1)

    def test_runtime_artifacts_link_evidence_without_embedding_file_contents(self):
        self.report["runtimes"][0]["status"] = "failed"
        self.report["runtimes"][0]["artifacts"] = [
            {"file": "api31/failure-screen.png", "label": "Failure screen"},
            {"file": "api31/logcat.txt", "label": "Device log"},
            {"file": "api31/test-results/", "label": "JUnit results"},
        ]
        html, markdown = self.render()
        parsed = DocumentLinks(html)
        for artifact in self.report["runtimes"][0]["artifacts"]:
            self.assertIn(artifact["file"], parsed.links)
            self.assertIn(f'[{artifact["label"]}]({artifact["file"]})', markdown)
        self.assertIn("Retained evidence", html)
        self.assertEqual(len(parsed.images), 1)
        self.assertEqual(parsed.images[0]["alt"], "My Shelf")

    def test_runtime_artifacts_escape_labels_and_reject_unsafe_paths(self):
        self.report["runtimes"][0]["artifacts"] = [
            {"file": "../secrets", "label": "<script>bad</script>"},
            {"file": "https://example.com/log", "label": "External log"},
            {"file": "api31/no-label.txt"},
            {}, None,
        ]
        html, markdown = self.render()
        parsed = DocumentLinks(html)
        self.assertNotIn("../secrets", parsed.links)
        self.assertNotIn("https://example.com/log", parsed.links)
        self.assertIn("api31/no-label.txt", parsed.links)
        self.assertIn("&lt;script&gt;bad&lt;/script&gt;", html)
        self.assertNotIn("<script>bad</script>", markdown)
        self.assertEqual(parsed.scripts, 1)
        for artifacts in (None, [None], "invalid"):
            self.report["runtimes"][0]["artifacts"] = artifacts
            html, markdown = self.render()
            self.assertNotIn("Retained evidence", markdown)

    def test_filter_has_distinct_generated_keys_even_for_duplicate_runtime_ids(self):
        duplicate = copy.deepcopy(self.report["runtimes"][0])
        duplicate["label"] = "Google TV 16"
        self.report["runtimes"].append(duplicate)
        html, _ = self.render()
        self.assertIn('data-runtime="runtime-0"', html)
        self.assertIn('data-runtime="runtime-1"', html)
        self.assertIn('value="runtime-0"', html)
        self.assertIn('value="runtime-1"', html)
        self.assertIn('aria-live="polite"', html)
        self.assertIn("2 screenshots shown", html)

    def test_untrusted_text_is_escaped_in_html_attributes_and_markdown(self):
        payload = '<script>alert("bad")</script>[click](javascript:alert(1))'
        self.report["runId"] = payload
        self.report["steps"][0]["name"] = payload
        self.report["steps"][0]["detail"] = payload
        self.report["runtimes"][0]["label"] = payload
        self.report["runtimes"][0]["screenshots"][0]["label"] = payload
        self.report["errors"] = [payload]
        html, markdown = self.render()
        self.assertNotIn(payload, html)
        self.assertIn("&lt;script&gt;alert(&quot;bad&quot;)", html)
        self.assertNotIn('<script>alert', markdown)
        self.assertIn(r'\[click\]\(javascript:alert\(1\)\)', markdown)
        self.assertEqual(DocumentLinks(html).scripts, 1)

    def test_untrusted_evidence_paths_are_not_rendered_as_links_or_images(self):
        self.report["steps"][0]["log"] = "https://example.com/steal"
        self.report["runtimes"][0]["screenshots"][0]["file"] = "../private.png"
        html, markdown = self.render()
        parsed = DocumentLinks(html)
        self.assertNotIn("https://example.com/steal", parsed.links)
        self.assertNotIn("../private.png", parsed.links)
        self.assertEqual(parsed.images, [])
        self.assertIn("Screenshot path unavailable", html)
        self.assertNotIn("](../private.png)", markdown)
        self.assertNotIn("](https://example.com", markdown)

    def test_missing_and_malformed_optional_fields_still_produce_a_report(self):
        for report in ({}, {"source": None, "steps": [None], "runtimes": [None], "errors": None}, {"steps": None, "runtimes": None}):
            with self.subTest(report=report):
                html, markdown = self.render(report)
                self.assertIn("No steps", html)
                self.assertIn("No emulator runtime", markdown)
                self.assertIn("Still running", html)
                self.assertIn("Pending", html)
                self.assertIn("Not run", html)

    def test_failed_blocked_and_running_reports_do_not_claim_success(self):
        for status in ("failed", "blocked", "running"):
            with self.subTest(status=status):
                self.report["status"] = status
                self.report["steps"][0]["status"] = status
                self.report["runtimes"][0]["status"] = status
                self.report["finishedAt"] = None
                self.report["errors"] = ["No compatible image is installed."]
                html, markdown = self.render()
                self.assertIn(f'Automated result</strong>{status.capitalize()}', html)
                self.assertIn("Needs attention", html)
                self.assertIn("No compatible image is installed.", markdown)
                self.assertIn("Still running" if status == "running" else "Not recorded", markdown)

    def test_rewriting_reports_does_not_leave_temporary_files(self):
        self.render()
        self.report["status"] = "failed"
        self.render()
        self.assertEqual({path.name for path in self.output.iterdir()}, {"report.html", "report.md"})
        self.assertIn("Automated result: failed", (self.output / "report.md").read_text(encoding="utf-8"))

    def test_duration_and_resolution_variants(self):
        self.report["steps"][0]["seconds"] = 125
        self.report["runtimes"][0]["resolution"] = {"width": 3840, "height": 2160}
        html, markdown = self.render()
        self.assertIn("2m 5s", html)
        self.assertIn("3840 × 2160", markdown)
        for value in ("bad", float("nan"), float("inf"), -1, True):
            with self.subTest(value=value):
                self.report["steps"][0]["seconds"] = value
                self.render()

    def test_paths_cannot_escape_output_or_load_external_content(self):
        for path in ("../private.png", "a/../../private.png", "/private.png", "//host/image.png", "https://example.com/a", "file:///a", "javascript:alert(1)", r"a\b.png", "a/./b.png", "a?b", "a#b", "a\x00b", "%2e%2e/private.png", "%252e%252e/private.png", "https%3a//host/image.png", "", None):
            with self.subTest(path=path):
                self.assertIsNone(safe_local_link(path))
        self.assertEqual(safe_local_link("api31/my shelf.png"), "api31/my%20shelf.png")
        self.assertEqual(safe_local_link("captures/Édition.png"), "captures/%C3%89dition.png")
        self.assertEqual(safe_local_link('captures/"quoted".png'), "captures/%22quoted%22.png")


if __name__ == "__main__":
    unittest.main()
