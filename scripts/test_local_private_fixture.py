"""Private fixture guards use fictional data and temporary Git repositories only."""
from __future__ import annotations

import copy
import json
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

from private_fixture import PrivateFixtureError, assert_private_git_paths, load_private_fixture


class PrivateFixtureTests(unittest.TestCase):
    def symlink(self, link, target, target_is_directory=False):
        """Creates `link`, or skips the test where the OS refuses symlinks without extra privilege, as Windows does."""
        try:
            link.symlink_to(target, target_is_directory=target_is_directory)
        except OSError:
            self.skipTest("Symlinks not supported without privilege on this OS")

    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name).resolve()
        self.git("init", "-q")
        (self.root / ".gitignore").write_text(".local/\n")
        self.folder = self.root / ".local/private-hardcover/example"
        (self.folder / "covers").mkdir(parents=True)
        self.cover = self.folder / "covers" / ("a" * 64 + ".image")
        self.cover.write_bytes(b"fictional-image-bytes")
        book = {"id": 100, "title": "The Token of Friendship"}
        self.fixture = {
            "schemaVersion": 1, "preparedAt": 1700000000000,
            "owner": {"id": 10, "username": "fictional"}, "preferences": {"count": 20},
            "books": [book],
            "series": [{"id": 30, "name": "A Fictional Cycle", "books": [{"id": 100, "title": "The Token of Friendship", "position": 1}]}],
            "social": {
                "ownerId": "10", "following": [{"id": 20}],
                "activities": [{"id": 1, "book": book}],
                "ownBooks": [{"book": book, "rating": 4}],
                "readerBooks": {"20": [{"book": book, "rating": 3}]},
            },
            "artwork": {"https://example.invalid/cover.png": self.cover.name},
        }
        self.write()

    def git(self, *args):
        return subprocess.run(["git", *args], cwd=self.root, check=True, capture_output=True).stdout

    def write(self):
        (self.folder / "fixture.json").write_text(json.dumps(self.fixture))

    def load(self):
        return load_private_fixture(self.folder, self.root)

    def test_valid_fixture_returns_only_summary_and_fingerprint(self):
        result = self.load()
        self.assertEqual({k: v for k, v in result.items() if k != "fingerprint"}, {
            "preparedAt": 1700000000000, "books": 1, "series": 1, "following": 1, "activities": 1,
            "ownRated": 1, "comparisonBooks": 1, "artworkCount": 1, "warnings": 0,
        })
        self.assertRegex(result["fingerprint"], r"^[0-9a-f]{64}$")
        self.assertNotIn("fictional", json.dumps(result))

    def test_empty_library_and_artwork_are_valid(self):
        self.fixture["books"] = []
        self.fixture["social"] = {"ownerId": "10"}
        self.fixture["artwork"] = {}
        self.cover.unlink()
        self.write()
        self.assertEqual(self.load()["artworkCount"], 0)

    def test_rejects_invalid_series(self):
        for change in ({"id": 0}, {"id": True}, {"name": " "}, {"name": None}, {"books": None},
                       {"books": [{"id": -1, "title": "Invalid"}]}, {"books": [{"id": 101, "title": ""}]}):
            with self.subTest(change=change):
                before = copy.deepcopy(self.fixture["series"])
                self.fixture["series"][0].update(change)
                self.write()
                with self.assertRaises(PrivateFixtureError):
                    self.load()
                self.fixture["series"] = before

    def test_ordinary_book_text_about_tokens_is_allowed(self):
        self.fixture["books"][0]["description"] = "The character loses a token and password in the story."
        self.write()
        self.assertEqual(self.load()["books"], 1)

    def test_rejects_nested_secret_fields_without_echoing_value(self):
        for key in ("credentials", "SeCrEt", "password", "access_token", "token", "api-key", "Authorization"):
            with self.subTest(key=key):
                self.fixture["books"][0]["extra"] = {key: "this-value-must-not-appear"}
                self.write()
                with self.assertRaises(PrivateFixtureError) as error:
                    self.load()
                self.assertNotIn("this-value-must-not-appear", str(error.exception))

    def test_rejects_hardcover_token_in_any_string(self):
        for text in ("hc_pat_fake", "Bearer hc_pat_fake", "https://example.invalid/?a=hc_pat_fake", "HC_PAT_FAKE"):
            with self.subTest(text=text):
                self.fixture["books"][0]["description"] = text
                self.write()
                with self.assertRaisesRegex(PrivateFixtureError, "token"):
                    self.load()

    def test_rejects_token_as_json_key(self):
        self.fixture["books"][0]["hc_pat_fake"] = None
        self.write()
        with self.assertRaisesRegex(PrivateFixtureError, "token"):
            self.load()

    def test_rejects_unignored_fixture(self):
        (self.root / ".gitignore").write_text("")
        with self.assertRaises(PrivateFixtureError):
            assert_private_git_paths(self.root, self.folder)

    def test_rejects_force_added_file_even_though_ignored(self):
        self.git("add", "-f", str(self.folder / "fixture.json"))
        with self.assertRaisesRegex(PrivateFixtureError, "tracked"):
            self.load()

    def test_git_tracking_guard_treats_folder_as_literal_path(self):
        renamed = self.folder.parent / "example[private]"
        self.folder.rename(renamed)
        self.folder = renamed
        self.git("--literal-pathspecs", "add", "-f", str(self.folder / "fixture.json"))
        with self.assertRaisesRegex(PrivateFixtureError, "tracked"):
            self.load()

    def test_rejects_tracked_cover(self):
        self.git("add", "-f", str(self.cover))
        with self.assertRaisesRegex(PrivateFixtureError, "tracked"):
            self.load()

    def test_rejects_tracked_file_missing_from_worktree(self):
        self.git("add", "-f", str(self.cover))
        self.cover.unlink()
        with self.assertRaisesRegex(PrivateFixtureError, "tracked"):
            self.load()

    def test_rejects_folder_outside_private_directory(self):
        with self.assertRaisesRegex(PrivateFixtureError, "inside"):
            load_private_fixture(self.root, self.root)

    def test_rejects_private_directory_itself(self):
        with self.assertRaisesRegex(PrivateFixtureError, "Select one"):
            load_private_fixture(self.folder.parent, self.root)

    def test_rejects_missing_folder(self):
        with self.assertRaisesRegex(PrivateFixtureError, "missing"):
            load_private_fixture(self.folder.parent / "missing", self.root)

    def test_rejects_symlinked_fixture_folder(self):
        alias = self.folder.parent / "alias"
        self.symlink(alias, self.folder, target_is_directory=True)
        with self.assertRaisesRegex(PrivateFixtureError, "symbolic"):
            load_private_fixture(alias, self.root)

    def test_rejects_symlinked_cover(self):
        original = self.folder.parent / "external.image"
        self.cover.rename(original)
        self.symlink(self.cover, original)
        with self.assertRaisesRegex(PrivateFixtureError, "symbolic"):
            self.load()

    def test_rejects_symlinked_manifest(self):
        manifest = self.folder / "fixture.json"
        external = self.folder.parent / "external.json"
        manifest.rename(external)
        self.symlink(manifest, external)
        with self.assertRaisesRegex(PrivateFixtureError, "symbolic"):
            self.load()

    def test_rejects_symlinked_parent_directory(self):
        private = self.root / ".local/private-hardcover"
        renamed = self.root / ".local/actual-private"
        private.rename(renamed)
        self.symlink(private, renamed, target_is_directory=True)
        with self.assertRaisesRegex(PrivateFixtureError, "symbolic"):
            self.load()

    def test_rejects_cover_path_traversal(self):
        self.fixture["artwork"]["https://example.invalid/cover.png"] = "../outside.image"
        self.write()
        with self.assertRaisesRegex(PrivateFixtureError, "basenames"):
            self.load()

    def test_rejects_missing_series(self):
        del self.fixture["series"]
        self.write()
        with self.assertRaisesRegex(PrivateFixtureError, "series"):
            self.load()

    def test_rejects_more_covers_than_the_emulator_loads(self):
        self.fixture["artwork"] = {f"https://example.invalid/{index}.png": self.cover.name for index in range(201)}
        self.write()
        with self.assertRaisesRegex(PrivateFixtureError, "more than 200 covers"):
            self.load()

    def test_rejects_missing_cover(self):
        self.cover.unlink()
        with self.assertRaisesRegex(PrivateFixtureError, "missing or incomplete"):
            self.load()

    def test_rejects_extra_files_and_directories(self):
        extra = self.folder / "extra.txt"
        extra.write_text("private leftover")
        with self.assertRaisesRegex(PrivateFixtureError, "unexpected file"):
            self.load()
        extra.unlink()
        extra.mkdir()
        with self.assertRaisesRegex(PrivateFixtureError, "unexpected directory"):
            self.load()

    def test_rejects_missing_or_interrupted_manifest(self):
        manifest = self.folder / "fixture.json"
        manifest.unlink()
        with self.assertRaisesRegex(PrivateFixtureError, "missing"):
            self.load()
        manifest.write_text('{"schemaVersion": 1,')
        with self.assertRaisesRegex(PrivateFixtureError, "malformed or incomplete"):
            self.load()

    def test_rejects_duplicate_json_keys(self):
        (self.folder / "fixture.json").write_text('{"schemaVersion":1,"schemaVersion":1}')
        with self.assertRaisesRegex(PrivateFixtureError, "duplicate"):
            self.load()

    def test_rejects_nonfinite_numbers(self):
        (self.folder / "fixture.json").write_text('{"invalid":NaN}')
        with self.assertRaisesRegex(PrivateFixtureError, "non-finite"):
            self.load()

    def test_rejects_unknown_or_wrong_schema(self):
        for version in (2, True, "1", None):
            with self.subTest(version=version):
                self.fixture["schemaVersion"] = version
                self.write()
                with self.assertRaisesRegex(PrivateFixtureError, "schema"):
                    self.load()

    def test_rejects_invalid_account_and_timestamp(self):
        for key in ("id", "preparedAt"):
            for value in (0, -1, True, 2**63, "1"):
                with self.subTest(key=key, value=value):
                    target = self.fixture["owner"] if key == "id" else self.fixture
                    original = target[key]
                    target[key] = value
                    self.write()
                    with self.assertRaises(PrivateFixtureError):
                        self.load()
                    target[key] = original

    def test_rejects_account_mismatch(self):
        self.fixture["social"]["ownerId"] = "11"
        self.write()
        with self.assertRaisesRegex(PrivateFixtureError, "different account"):
            self.load()

    def test_rejects_incomplete_collections(self):
        for key in ("following", "activities", "ownBooks", "readerBooks"):
            with self.subTest(key=key):
                before = copy.deepcopy(self.fixture["social"])
                self.fixture["social"][key] = None
                self.write()
                with self.assertRaises(PrivateFixtureError):
                    self.load()
                self.fixture["social"] = before

    def test_rejects_invalid_books_in_any_library(self):
        self.fixture["social"]["readerBooks"]["20"] = [{"book": {"id": -10, "title": "Invalid"}}]
        self.write()
        with self.assertRaisesRegex(PrivateFixtureError, "book ID"):
            self.load()

    def test_rejects_invalid_reader_library_keys(self):
        for reader_id in ("../20", "0", "-20", "020", str(2**63)):
            with self.subTest(reader_id=reader_id):
                self.fixture["social"]["readerBooks"] = {reader_id: []}
                self.write()
                with self.assertRaisesRegex(PrivateFixtureError, "reader ID"):
                    self.load()

    def test_rejects_http_artwork(self):
        self.fixture["artwork"] = {"http://example.invalid/cover.png": self.cover.name}
        self.write()
        with self.assertRaisesRegex(PrivateFixtureError, "HTTPS"):
            self.load()

    def test_rejects_invalid_or_authenticated_artwork_urls(self):
        for url in ("https://", "https:///image.png", "https://reader:password@example.invalid/image.png"):
            with self.subTest(url=url):
                self.fixture["artwork"] = {url: self.cover.name}
                self.write()
                with self.assertRaisesRegex(PrivateFixtureError, "HTTPS"):
                    self.load()

    def test_rejects_oversized_manifest(self):
        with patch("private_fixture.MAX_FIXTURE_BYTES", 8):
            with self.assertRaisesRegex(PrivateFixtureError, "32 MiB"):
                self.load()

    def test_rejects_empty_or_oversized_cover(self):
        self.cover.write_bytes(b"")
        with self.assertRaisesRegex(PrivateFixtureError, "empty"):
            self.load()
        self.cover.write_bytes(b"12")
        with patch("private_fixture.MAX_COVER_BYTES", 1):
            with self.assertRaisesRegex(PrivateFixtureError, "8 MiB"):
                self.load()

    def test_rejects_excessive_combined_artwork(self):
        with patch("private_fixture.MAX_ARTWORK_BYTES", 1):
            with self.assertRaisesRegex(PrivateFixtureError, "160 MiB"):
                self.load()

    def test_fingerprint_changes_when_metadata_changes(self):
        before = self.load()["fingerprint"]
        self.fixture["books"][0]["title"] = "A Different Fictional Book"
        self.write()
        self.assertNotEqual(self.load()["fingerprint"], before)

    def test_fingerprint_changes_when_cover_changes(self):
        before = self.load()["fingerprint"]
        self.cover.write_bytes(b"different-artwork")
        self.assertNotEqual(self.load()["fingerprint"], before)

    def test_warnings_return_only_a_count(self):
        self.fixture["warnings"] = ["following:PERMISSION", "artwork:UNAVAILABLE:2"]
        self.write()
        result = self.load()
        self.assertEqual(2, result["warnings"])
        self.assertNotIn("following:PERMISSION", json.dumps(result))

    def test_rejects_malformed_warnings(self):
        for value in ("following:PERMISSION", None, [False], [{"reason": "unavailable"}]):
            with self.subTest(value=value):
                self.fixture["warnings"] = value
                self.write()
                with self.assertRaisesRegex(PrivateFixtureError, "warnings"):
                    self.load()

    def test_shared_cover_is_counted_once(self):
        self.fixture["artwork"]["https://example.invalid/another.png"] = self.cover.name
        self.write()
        self.assertEqual(self.load()["artworkCount"], 1)


if __name__ == "__main__":
    unittest.main()
