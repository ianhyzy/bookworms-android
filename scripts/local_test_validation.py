"""Fail-closed evidence checks for the local Android TV test runner.

Discovery intentionally supports direct JUnit4 Kotlin methods in top-level classes.
Nested/inherited tests, parameterized tests, Java sources, and aliased annotations
need explicit discovery support before this runner can claim complete coverage.
"""

from __future__ import annotations

import json
from pathlib import Path
import re
import struct
import xml.etree.ElementTree as ET
import zlib


class ValidationError(RuntimeError):
    """Test evidence is missing, incomplete, or belongs to a different run."""


def _skip_comment(source: str, start: int) -> int:
    if source.startswith("//", start):
        end = source.find("\n", start + 2)
        return len(source) if end < 0 else end
    depth, index = 1, start + 2
    while index < len(source):
        if source.startswith("/*", index):
            depth += 1
            index += 2
        elif source.startswith("*/", index):
            depth -= 1
            index += 2
            if not depth:
                return index
        else:
            index += 1
    raise ValidationError("Unterminated Kotlin block comment")


def _skip_literal(source: str, start: int) -> int:
    delimiter = '"""' if source.startswith('"""', start) else source[start]
    index = start + len(delimiter)
    while index < len(source):
        if source.startswith(delimiter, index):
            return index + len(delimiter)
        if delimiter != '"""' and source[index] == "\\":
            index += 2
        elif delimiter != "'" and source.startswith("${", index):
            index = _skip_template(source, index + 2)
        else:
            index += 1
    raise ValidationError("Unterminated Kotlin literal")


def _skip_template(source: str, index: int) -> int:
    depth = 1
    while index < len(source):
        if source.startswith(("//", "/*"), index):
            index = _skip_comment(source, index)
        elif source[index] in "\"'":
            index = _skip_literal(source, index)
        elif source[index] == "`":
            end = source.find("`", index + 1)
            if end < 0:
                raise ValidationError("Unterminated Kotlin identifier")
            index = end + 1
        else:
            if source[index] == "{":
                depth += 1
            elif source[index] == "}":
                depth -= 1
                if not depth:
                    return index + 1
            index += 1
    raise ValidationError("Unterminated Kotlin string template")


def _tokens(source: str) -> list[str]:
    """Remove comments and all literals without exposing their fake annotations."""
    output, index = [], 0
    while index < len(source):
        start = index
        if source.startswith(("//", "/*"), index):
            index = _skip_comment(source, index)
        elif source[index] in "\"'":
            index = _skip_literal(source, index)
        elif source[index] == "`":
            end = source.find("`", index + 1)
            if end < 0 or "\n" in source[index:end]:
                raise ValidationError("Unterminated Kotlin identifier")
            output.append(source[index:end + 1])
            index = end + 1
            continue
        else:
            output.append(source[index])
            index += 1
            continue
        output.append(" " * (index - start))
    return re.findall(r"`[^`\r\n]+`|[A-Za-z_]\w*|[^\s]", "".join(output))


def discover_tests(source_dir: Path) -> set[str]:
    """Return exact Class#method IDs; reject discovery forms we cannot verify."""
    if not source_dir.is_dir():
        raise ValidationError(f"Missing test source directory: {source_dir}")
    if any(source_dir.rglob("*.java")):
        raise ValidationError("Java test discovery is not supported")
    discovered: set[str] = set()
    for path in sorted(source_dir.rglob("*.kt")):
        tokens = _tokens(path.read_text(encoding="utf-8"))
        # Aliases could hide tests from the annotation scan entirely.
        for index, token in enumerate(tokens):
            if token == "import":
                cursor = index + 1
                parts = []
                while cursor < len(tokens) and (re.fullmatch(r"[A-Za-z_]\w*", tokens[cursor]) or tokens[cursor] == "."):
                    if tokens[cursor] == "as":
                        if "junit" in parts or "Test" in parts:
                            raise ValidationError(f"Aliased test import is unsupported: {path}")
                        break
                    if tokens[cursor] in {"import", "class", "private", "public", "package"}:
                        break
                    parts.append(tokens[cursor])
                    cursor += 1
        package = []
        if "package" in tokens:
            cursor = tokens.index("package") + 1
            if cursor < len(tokens):
                package.append(tokens[cursor])
                cursor += 1
                while cursor + 1 < len(tokens) and tokens[cursor] == ".":
                    package.append(tokens[cursor + 1])
                    cursor += 2
        stack: list[int] = []
        owners: dict[int, str] = {}
        for index, token in enumerate(tokens):
            if token == "{":
                if index >= 2 and tokens[index - 2] == "class":
                    owners[index] = tokens[index - 1]
                stack.append(index)
            elif token == "}":
                if not stack:
                    raise ValidationError(f"Unbalanced Kotlin braces: {path}")
                stack.pop()
            elif token == "@":
                cursor = index + 1
                annotation = []
                if cursor < len(tokens):
                    annotation.append(tokens[cursor])
                    cursor += 1
                    while cursor + 1 < len(tokens) and tokens[cursor] == ".":
                        annotation.append(tokens[cursor + 1])
                        cursor += 2
                name = ".".join(annotation)
                if name.rsplit(".", 1)[-1] in {"ParameterizedTest", "RepeatedTest", "TestFactory", "TestTemplate"}:
                    raise ValidationError(f"Unsupported test annotation {name}: {path}")
                if name.rsplit(".", 1)[-1] != "Test":
                    continue
                if name not in {"Test", "org.junit.Test"}:
                    raise ValidationError(f"Unsupported test annotation {name}: {path}")
                if len(stack) != 1 or stack[-1] not in owners or not package:
                    raise ValidationError(f"Tests must be direct members of a top-level class: {path}")
                if cursor < len(tokens) and tokens[cursor] == "(":
                    depth = 1
                    cursor += 1
                    while cursor < len(tokens) and depth:
                        depth += (tokens[cursor] == "(") - (tokens[cursor] == ")")
                        cursor += 1
                    if depth:
                        raise ValidationError(f"Unterminated test annotation: {path}")
                if cursor < len(tokens) and tokens[cursor] == "public":
                    cursor += 1
                if cursor + 3 >= len(tokens) or tokens[cursor] != "fun" or tokens[cursor + 2:cursor + 4] != ["(", ")"]:
                    raise ValidationError(f"Unsupported test method declaration: {path}")
                method = tokens[cursor + 1].strip("`")
                if not method or tokens[cursor + 1] in {"<", ".", "("}:
                    raise ValidationError(f"Unsupported test method name: {path}")
                identifier = f"{'.'.join(package)}.{owners[stack[-1]]}#{method}"
                if identifier in discovered:
                    raise ValidationError(f"Duplicate discovered test: {identifier}")
                discovered.add(identifier)
        if stack:
            raise ValidationError(f"Unbalanced Kotlin braces: {path}")
    if not discovered:
        raise ValidationError(f"No test methods discovered: {source_dir}")
    return discovered


def validate_junit(result_dir: Path, expected: set[str], serial: str | None = None) -> int:
    """Require every expected test to pass once, on the requested emulator."""
    if not expected:
        raise ValidationError("Expected test set is empty")
    files = sorted(result_dir.rglob("TEST*.xml")) if result_dir.is_dir() else []
    if not files:
        raise ValidationError(f"No JUnit reports found: {result_dir}")
    seen: set[str] = set()
    for path in files:
        try:
            data = path.read_bytes()
            if b"<!DOCTYPE" in data.upper() or b"<!ENTITY" in data.upper():
                raise ValidationError(f"JUnit report contains a DTD/entity: {path}")
            root = ET.fromstring(data)
        except (OSError, ET.ParseError) as error:
            raise ValidationError(f"Unreadable JUnit report {path}: {error}") from error
        if root.tag not in {"testsuite", "testsuites"}:
            raise ValidationError(f"Unexpected JUnit report root: {path}")
        for node in root.iter():
            if node.tag in {"failure", "error", "skipped"}:
                raise ValidationError(f"JUnit {node.tag}: {path}")
            if node.tag not in {"testsuite", "testsuites"}:
                continue
            for field in ("failures", "errors", "skipped", "disabled"):
                try:
                    count = int(node.get(field, "0"))
                except ValueError as error:
                    raise ValidationError(f"Invalid JUnit {field} count: {path}") from error
                if count != 0:
                    raise ValidationError(f"JUnit reports {field}={count}: {path}")
            cases = list(node.iter("testcase"))
            if "tests" in node.attrib:
                try:
                    reported = int(node.attrib["tests"])
                except ValueError as error:
                    raise ValidationError(f"Invalid JUnit test count: {path}") from error
                if reported != len(cases):
                    raise ValidationError(f"JUnit test count differs from result entries: {path}")
            direct_cases = node.findall("testcase")
            if direct_cases and serial is not None:
                devices = [p.get("value") for p in node.findall("./properties/property") if p.get("name") == "device"]
                if devices != [serial]:
                    raise ValidationError(f"JUnit device {devices!r} does not match {serial}: {path}")
        for case in root.iter("testcase"):
            class_name, name = case.get("classname"), case.get("name")
            if not class_name or not name:
                raise ValidationError(f"Unnamed JUnit testcase: {path}")
            if case.get("status", "run") not in {"run", "passed"}:
                raise ValidationError(f"JUnit testcase did not run: {class_name}#{name}")
            identifier = f"{class_name}#{name}"
            if identifier in seen:
                raise ValidationError(f"Duplicate JUnit testcase: {identifier}")
            seen.add(identifier)
    missing, unexpected = expected - seen, seen - expected
    if missing or unexpected:
        raise ValidationError(f"JUnit test set mismatch; missing={sorted(missing)}, unexpected={sorted(unexpected)}")
    return len(seen)


def _png_dimensions(path: Path) -> tuple[int, int]:
    try:
        data = path.read_bytes()
    except OSError as error:
        raise ValidationError(f"Missing screenshot: {path.name}") from error
    if not data.startswith(b"\x89PNG\r\n\x1a\n"):
        raise ValidationError(f"Invalid PNG signature: {path.name}")
    cursor, dimensions, image_data, ended = 8, None, False, False
    while cursor < len(data):
        if cursor + 12 > len(data):
            raise ValidationError(f"Truncated PNG chunk: {path.name}")
        length = struct.unpack_from(">I", data, cursor)[0]
        end = cursor + 12 + length
        if end > len(data):
            raise ValidationError(f"Truncated PNG data: {path.name}")
        kind = data[cursor + 4:cursor + 8]
        payload = data[cursor + 8:cursor + 8 + length]
        crc = struct.unpack_from(">I", data, cursor + 8 + length)[0]
        if zlib.crc32(kind + payload) & 0xFFFFFFFF != crc:
            raise ValidationError(f"Corrupt PNG chunk: {path.name}")
        if dimensions is None:
            if kind != b"IHDR" or length != 13:
                raise ValidationError(f"Missing PNG header: {path.name}")
            dimensions = struct.unpack_from(">II", payload)
        elif kind == b"IHDR":
            raise ValidationError(f"Duplicate PNG header: {path.name}")
        if kind == b"IDAT" and payload:
            image_data = True
        if kind == b"IEND":
            if length != 0 or end != len(data):
                raise ValidationError(f"Invalid PNG end: {path.name}")
            ended = True
            break
        cursor = end
    if not ended or not image_data or dimensions is None:
        raise ValidationError(f"Incomplete PNG screenshot: {path.name}")
    return dimensions


def validate_captures(folder: Path, run_id: str, api: int, expected_names: list[str]) -> list[dict]:
    """Require a complete manifest for this run and full-resolution TV images."""
    if not expected_names or len(set(expected_names)) != len(expected_names):
        raise ValidationError("Expected screenshots must be nonempty and unique")
    try:
        manifest = json.loads((folder / "manifest.json").read_text(encoding="utf-8"))
    except (OSError, ValueError) as error:
        raise ValidationError(f"Missing or invalid capture manifest: {folder}") from error
    if not isinstance(manifest, dict) or type(manifest.get("schemaVersion")) is not int or manifest.get("schemaVersion") != 1:
        raise ValidationError("Unsupported capture manifest schema")
    if manifest.get("runId") != run_id or type(manifest.get("apiLevel")) is not int or manifest.get("apiLevel") != api:
        raise ValidationError("Capture manifest belongs to a different run or Android API")
    captures = manifest.get("captures")
    if not isinstance(captures, list):
        raise ValidationError("Capture manifest has no capture list")
    seen: set[str] = set()
    entries: list[dict] = []
    for capture in captures:
        if not isinstance(capture, dict):
            raise ValidationError("Invalid screenshot entry")
        name = capture.get("file")
        if not isinstance(name, str) or not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9_.-]*\.png", name) or ".." in name:
            raise ValidationError("Unsafe screenshot filename")
        path = folder / name
        if path.is_symlink() or path.resolve().parent != folder.resolve():
            raise ValidationError("Screenshot escapes its capture directory")
        if name in seen:
            raise ValidationError(f"Duplicate screenshot: {name}")
        seen.add(name)
        label, width, height = capture.get("label"), capture.get("width"), capture.get("height")
        if not isinstance(label, str) or not label.strip() or type(width) is not int or type(height) is not int:
            raise ValidationError(f"Invalid screenshot metadata: {name}")
        if (width, height) not in {(1920, 1080), (3840, 2160)} or _png_dimensions(path) != (width, height):
            raise ValidationError(f"Screenshot dimensions do not match supported TV output: {name}")
        entries.append(dict(capture))
    if seen != set(expected_names):
        raise ValidationError(f"Screenshot set mismatch; missing={sorted(set(expected_names) - seen)}, unexpected={sorted(seen - set(expected_names))}")
    actual = {path.name for path in folder.glob("*.png")}
    if actual != seen:
        raise ValidationError("Capture directory contains unlisted screenshots")
    ordered = {entry["file"]: entry for entry in entries}
    return [ordered[name] for name in expected_names]
