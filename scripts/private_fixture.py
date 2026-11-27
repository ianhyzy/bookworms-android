"""Validate ignored, credential-free Hardcover fixtures before emulator use."""
from __future__ import annotations

import hashlib
import json
import os
from pathlib import Path
import re
import stat
import subprocess
from urllib.parse import urlsplit

# The snapshot limits. PrivateHardcoverFixtureTool.kt writes within them and
# PrivateLibraryReview.kt enforces them again on the emulator; change all three together.
MAX_FIXTURE_BYTES = 32 * 1024 * 1024
MAX_COVER_BYTES = 8 * 1024 * 1024
MAX_ARTWORK_BYTES = 160 * 1024 * 1024
MAX_COVERS = 200
LONG_MAX = 2**63 - 1
SECRET_KEYS = frozenset({
    "secret", "secrets", "credential", "credentials", "password", "accesstoken",
    "refreshtoken", "token", "apikey", "authorization", "pat",
})
COVER_NAME = re.compile(r"[0-9a-f]{64}\.(?:image|png|jpg|jpeg)")


class PrivateFixtureError(ValueError):
    """The private fixture is unsafe, incomplete, or incompatible."""


def _private_folder(root: Path, folder: Path) -> tuple[Path, Path]:
    root = Path(root).resolve(strict=True)
    folder = Path(os.path.abspath(folder))
    try:
        relative = folder.relative_to(root / ".local" / "private-hardcover")
    except ValueError:
        raise PrivateFixtureError("Fixture must be inside this repository's .local/private-hardcover directory") from None
    if relative == Path("."):
        raise PrivateFixtureError("Select one fixture folder inside .local/private-hardcover")
    current = root
    for component in folder.relative_to(root).parts:
        current /= component
        if current.is_symlink():
            raise PrivateFixtureError("Private fixture paths must not contain symbolic links")
    if not folder.is_dir():
        raise PrivateFixtureError("Private fixture folder is missing")
    return root, folder


def _inventory(folder: Path) -> list[Path]:
    paths, pending = [], [folder]
    while pending:
        directory = pending.pop()
        for path in sorted(directory.iterdir()):
            mode = path.lstat().st_mode
            if stat.S_ISLNK(mode):
                raise PrivateFixtureError("Private fixtures must not contain symbolic links")
            if stat.S_ISDIR(mode):
                pending.append(path)
            elif not stat.S_ISREG(mode):
                raise PrivateFixtureError("Private fixtures must contain only regular files and directories")
            paths.append(path)
    return paths


def _git(root: Path, args: list[str], *, input_bytes: bytes | None = None) -> bytes:
    try:
        result = subprocess.run(
            ["git", *args], cwd=root, input=input_bytes, stdout=subprocess.PIPE,
            stderr=subprocess.PIPE, timeout=30, check=False,
        )
    except (OSError, subprocess.TimeoutExpired):
        raise PrivateFixtureError("Could not verify private fixture Git exclusion") from None
    if result.returncode != 0:
        raise PrivateFixtureError("Could not verify private fixture Git exclusion")
    return result.stdout


def assert_private_git_paths(root: Path, folder: Path) -> None:
    """Fail unless all fixture paths are ignored and none are already tracked."""
    root, folder = _private_folder(root, folder)
    repository = _git(root, ["rev-parse", "--show-toplevel"]).decode().strip()
    if Path(repository).resolve() != root:
        raise PrivateFixtureError("Fixture root must be the independent Android Git repository")
    relative = folder.relative_to(root).as_posix()
    # Ignoring a path never removes an already tracked secret from Git's index.
    if _git(root, ["--literal-pathspecs", "ls-files", "-z", "--", relative]):
        raise PrivateFixtureError("Private fixture files are tracked by Git; remove them from the index before use")
    paths = [folder, *_inventory(folder)]
    names = {
        os.fsencode(path.relative_to(root).as_posix() + ("/" if path.is_dir() else ""))
        for path in paths
    }
    ignored = _git(root, ["check-ignore", "--no-index", "-z", "--stdin"],
                   input_bytes=b"\0".join(sorted(names)) + b"\0")
    if set(filter(None, ignored.split(b"\0"))) != names:
        raise PrivateFixtureError("Every private fixture path must be ignored by Git")


def _pairs(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise PrivateFixtureError("Private fixture JSON contains duplicate object keys")
        result[key] = value
    return result


def _no_constant(_):
    raise PrivateFixtureError("Private fixture JSON contains a non-finite number")


def _check_secrets(value) -> None:
    pending = [value]
    while pending:
        item = pending.pop()
        if isinstance(item, dict):
            for key, child in item.items():
                normalized = re.sub(r"[^a-z0-9]", "", key.lower())
                if normalized in SECRET_KEYS or "hc_pat_" in key.lower():
                    raise PrivateFixtureError("Private fixture contains a credential field or token")
                pending.append(child)
        elif isinstance(item, list):
            pending.extend(item)
        elif isinstance(item, str) and "hc_pat_" in item.lower():
            raise PrivateFixtureError("Private fixture contains a Hardcover token")


def _object(value, label: str) -> dict:
    if not isinstance(value, dict):
        raise PrivateFixtureError(f"Private fixture {label} must be an object")
    return value


def _array(value, label: str) -> list:
    if not isinstance(value, list) or any(not isinstance(item, dict) for item in value):
        raise PrivateFixtureError(f"Private fixture {label} must be an array of objects")
    return value


def _positive_long(value, label: str) -> int:
    if type(value) is not int or not 0 < value <= LONG_MAX:
        raise PrivateFixtureError(f"Private fixture {label} must be a positive 64-bit identifier")
    return value


def _book(value) -> None:
    book = _object(value, "book")
    _positive_long(book.get("id"), "book ID")
    if not isinstance(book.get("title"), str) or not book["title"].strip():
        raise PrivateFixtureError("Private fixture books must have titles")


def _load_document(folder: Path) -> tuple[bytes, dict]:
    file = folder / "fixture.json"
    if not file.is_file() or file.stat().st_size > MAX_FIXTURE_BYTES:
        raise PrivateFixtureError("Private fixture JSON is missing or exceeds 32 MiB")
    try:
        raw = file.read_bytes()
        if len(raw) > MAX_FIXTURE_BYTES:
            raise PrivateFixtureError("Private fixture JSON exceeds 32 MiB")
        fixture = json.loads(raw, object_pairs_hook=_pairs, parse_constant=_no_constant)
    except (UnicodeError, json.JSONDecodeError, RecursionError, OSError):
        raise PrivateFixtureError("Private fixture JSON is malformed or incomplete") from None
    return raw, _object(fixture, "document")


def load_private_fixture(folder: Path, root: Path) -> dict:
    """Return sanitized counts and a fingerprint; never return reader data or keys."""
    try:
        return _validate_private_fixture(folder, root)
    except PrivateFixtureError:
        raise
    except (OSError, ValueError, RecursionError):
        raise PrivateFixtureError("Private fixture could not be safely read") from None


def _validate_private_fixture(folder: Path, root: Path) -> dict:
    root, folder = _private_folder(root, folder)
    assert_private_git_paths(root, folder)
    raw, fixture = _load_document(folder)
    _check_secrets(fixture)
    if type(fixture.get("schemaVersion")) is not int or fixture["schemaVersion"] != 1:
        raise PrivateFixtureError("Unsupported private fixture schema")
    prepared_at = _positive_long(fixture.get("preparedAt"), "preparation timestamp")
    warnings = fixture.get("warnings", [])
    if not isinstance(warnings, list) or any(not isinstance(item, str) for item in warnings):
        raise PrivateFixtureError("Private fixture warnings must be an array of strings")
    owner = _object(fixture.get("owner"), "owner")
    owner_id = _positive_long(owner.get("id"), "owner ID")
    _object(fixture.get("preferences"), "preferences")
    books = _array(fixture.get("books"), "books")
    for book in books:
        _book(book)
    series = _array(fixture.get("series"), "series")
    for item in series:
        _positive_long(item.get("id"), "series ID")
        if not isinstance(item.get("name"), str) or not item["name"].strip():
            raise PrivateFixtureError("Private fixture series must have names")
        for book in _array(item.get("books"), "series books"):
            _book(book)
    social = _object(fixture.get("social"), "social")
    if social.get("ownerId") != str(owner_id):
        raise PrivateFixtureError("Private fixture social data belongs to a different account")
    following = _array(social.get("following", []), "following")
    activities = _array(social.get("activities", []), "activities")
    own_rated = _array(social.get("ownBooks", []), "own rated books")
    readers = _object(social.get("readerBooks", {}), "comparison libraries")
    for reader in following:
        _positive_long(reader.get("id"), "reader ID")
    for activity in activities:
        if activity.get("book") is not None:
            _book(activity["book"])
    comparison = []
    for reader_id, rated in readers.items():
        if not re.fullmatch(r"[1-9][0-9]*", reader_id) or int(reader_id) > LONG_MAX:
            raise PrivateFixtureError("Private fixture comparison library has an invalid reader ID")
        comparison.extend(_array(rated, "reader rated books"))
    for rated in own_rated + comparison:
        _book(rated.get("book"))

    artwork = _object(fixture.get("artwork"), "artwork")
    if len(artwork) > MAX_COVERS:
        raise PrivateFixtureError(f"Private fixture has more than {MAX_COVERS} covers")
    files = set()
    for url, filename in artwork.items():
        parsed = urlsplit(url)
        if (parsed.scheme != "https" or not parsed.hostname
                or parsed.username is not None or parsed.password is not None):
            raise PrivateFixtureError("Private fixture artwork must use HTTPS URLs without embedded credentials")
        if not isinstance(filename, str) or COVER_NAME.fullmatch(filename) is None:
            raise PrivateFixtureError("Private fixture artwork filenames must be SHA-256 basenames")
        files.add(folder / "covers" / filename)
    inventory = _inventory(folder)
    expected = {folder / "fixture.json", *files}
    for path in inventory:
        if path.is_dir():
            if path != folder / "covers":
                raise PrivateFixtureError("Private fixture contains an unexpected directory")
        elif path not in expected:
            raise PrivateFixtureError("Private fixture contains an unexpected file")
    if {path for path in inventory if path.is_file()} != expected:
        raise PrivateFixtureError("Private fixture artwork is missing or incomplete")
    digest = hashlib.sha256(b"fixture.json\0" + raw + b"\0")
    total_bytes = 0
    for path in sorted(files):
        size = path.stat().st_size
        if not 0 < size <= MAX_COVER_BYTES:
            raise PrivateFixtureError("Private fixture cover is empty or exceeds 8 MiB")
        total_bytes += size
        if total_bytes > MAX_ARTWORK_BYTES:
            raise PrivateFixtureError("Private fixture artwork exceeds 160 MiB")
        content = path.read_bytes()
        if len(content) != size:
            raise PrivateFixtureError("Private fixture changed while being read")
        digest.update(path.relative_to(folder).as_posix().encode() + b"\0")
        digest.update(content + b"\0")
    return {
        "preparedAt": prepared_at, "books": len(books), "series": len(series), "following": len(following),
        "activities": len(activities), "ownRated": len(own_rated),
        "comparisonBooks": len(comparison), "artworkCount": len(files), "warnings": len(warnings),
        "fingerprint": digest.hexdigest(),
    }
