#!/usr/bin/env python3
"""Render local Android TV test evidence without external assets or dependencies."""

from __future__ import annotations

import html
import math
import os
from pathlib import Path, PurePosixPath
import re
from typing import Any
from urllib.parse import quote, unquote


_STATUSES = {"running", "passed", "failed", "blocked", "skipped", "not run"}


def _text(value: Any, default: str = "—") -> str:
    return default if value is None else str(value)


def _escape(value: Any, default: str = "—") -> str:
    return html.escape(_text(value, default), quote=True)


def _markdown(value: Any, default: str = "—") -> str:
    value = html.escape(_text(value, default), quote=False).replace("\n", " ").replace("\r", " ")
    return re.sub(r"([\\`*_{}\[\]()#!|])", r"\\\1", value)


def safe_local_link(value: Any) -> str | None:
    """Return a URL for a relative evidence file, rejecting traversal and URLs."""
    if not isinstance(value, str) or not value:
        return None
    decoded = value
    for _ in range(4):
        decoded_again = unquote(decoded)
        if decoded_again == decoded:
            break
        decoded = decoded_again
    if any(character in decoded for character in "\\:?#"):
        return None
    if any(ord(character) < 32 or ord(character) == 127 for character in decoded):
        return None
    path = PurePosixPath(decoded)
    if path.is_absolute() or not path.parts or any(part in {".", ".."} for part in decoded.split("/")):
        return None
    return quote(value, safe="/-._~")


def _link(path: Any, label: Any) -> str:
    url = safe_local_link(path)
    escaped = _escape(label)
    return escaped if url is None else f'<a href="{html.escape(url, quote=True)}">{escaped}</a>'


def _md_link(path: Any, label: Any) -> str:
    url = safe_local_link(path)
    return _markdown(label) if url is None else f"[{_markdown(label)}]({url})"


def _status(value: Any) -> str:
    value = _text(value, "not run").lower()
    return value if value in _STATUSES else "not run"


def _badge(value: Any) -> str:
    status = _status(value)
    return f'<span class="badge {status.replace(" ", "-")}">{_escape(status.capitalize())}</span>'


def _seconds(value: Any) -> str:
    if not isinstance(value, (int, float)) or isinstance(value, bool) or not math.isfinite(value) or value < 0:
        return "—"
    return f"{value:.1f}s" if value < 60 else f"{int(value // 60)}m {value % 60:.0f}s"


def _records(value: Any) -> list[dict[str, Any]]:
    return [item for item in value if isinstance(item, dict)] if isinstance(value, list) else []


def _resolution(value: Any) -> str:
    if isinstance(value, (list, tuple)):
        return " × ".join(_text(part) for part in value)
    if isinstance(value, dict):
        return f'{_text(value.get("width"))} × {_text(value.get("height"))}'
    return _text(value)


def _runtime_artifacts(runtime: dict[str, Any]) -> str:
    artifacts = _records(runtime.get("artifacts"))
    if not artifacts:
        return ""
    links = "".join(
        f'<li>{_link(artifact.get("file"), artifact.get("label") or artifact.get("file") or "Evidence")}</li>'
        for artifact in artifacts
    )
    return f'<p class="evidence-label">Retained evidence</p><ul class="evidence-links">{links}</ul>'


def _runtime_description(runtime: dict[str, Any]) -> str:
    parts = [f'API {_text(runtime.get("api"))}', _text(runtime.get("abi"))]
    if runtime.get("pageSize") is not None:
        parts.append(f'{runtime["pageSize"]} byte pages')
    if runtime.get("resolution") is not None:
        parts.append(_resolution(runtime["resolution"]))
    return " · ".join(parts)


def _render_html(report: dict[str, Any]) -> str:
    source = report.get("source") if isinstance(report.get("source"), dict) else {}
    steps = _records(report.get("steps"))
    runtimes = _records(report.get("runtimes"))
    screenshots = sum(len(_records(runtime.get("screenshots"))) for runtime in runtimes)
    status = _status(report.get("status", "running"))
    private = report.get("dataset") == "private"
    errors = report.get("errors") if isinstance(report.get("errors"), list) else []
    error_html = ""
    if errors:
        error_html = '<section class="errors" aria-labelledby="errors-heading"><h2 id="errors-heading">Needs attention</h2><ul>'
        error_html += "".join(f"<li>{_escape(error)}</li>" for error in errors)
        error_html += "</ul></section>"
    step_rows = "".join(
        f'<tr><th scope="row">{_escape(step.get("name"))}'
        + (f'<small>{_escape(step["detail"])}</small>' if step.get("detail") else "")
        + f'</th><td>{_badge(step.get("status"))}</td><td>{_escape(step.get("tests"))}</td>'
        + f'<td>{_seconds(step.get("seconds"))}</td><td>{_link(step.get("log"), "Log") if step.get("log") else "—"}</td></tr>'
        for step in steps
    ) or '<tr><td colspan="5">No steps have been recorded.</td></tr>'
    runtime_cards = "".join(
        '<article class="runtime-card"><div class="runtime-heading">'
        + f'<h3>{_escape(runtime.get("label", runtime.get("id")))}</h3>{_badge(runtime.get("status"))}</div>'
        + f'<p>{_escape(_runtime_description(runtime))}</p>'
        + f'<p><strong>{_escape(runtime.get("tests", 0))}</strong> verified tests · '
        + f'<strong>{len(_records(runtime.get("screenshots")))}</strong> screenshots</p>'
        + _runtime_artifacts(runtime) + '</article>'
        for runtime in runtimes
    ) or '<p class="muted">No emulator runtime has been recorded.</p>'
    options = '<option value="all">All runtimes</option>'
    gallery = ""
    for index, runtime in enumerate(runtimes):
        # The filter key is generated, never interpolated from user-controlled identifiers.
        key = f"runtime-{index}"
        label = runtime.get("label", runtime.get("id", "Unknown runtime"))
        options += f'<option value="{key}">{_escape(label)}</option>'
        for screenshot in _records(runtime.get("screenshots")):
            path = screenshot.get("file")
            image_url = safe_local_link(path)
            image_label = screenshot.get("label") or (PurePosixPath(path).stem if isinstance(path, str) else "Screenshot")
            dimensions = ""
            if screenshot.get("width") is not None and screenshot.get("height") is not None:
                dimensions = f'{_text(screenshot["width"])} × {_text(screenshot["height"])}'
            gallery += f'<figure class="capture" data-runtime="{key}">'
            if image_url:
                url = html.escape(image_url, quote=True)
                gallery += f'<a class="image-link" href="{url}" aria-label="{_escape("Open full-size " + _text(image_label))}">'
                gallery += f'<img src="{url}" alt="{_escape(image_label)}" loading="lazy" decoding="async"></a>'
            else:
                gallery += '<div class="invalid-image">Screenshot path unavailable</div>'
            gallery += f'<figcaption><strong>{_escape(image_label)}</strong><span>{_escape(label)}'
            gallery += f' · {_escape(dimensions)}</span>' if dimensions else '</span>'
            gallery += f'<code>{_escape(path)}</code></figcaption></figure>'
    if not gallery:
        gallery = '<p class="muted">No screenshots are available yet. A failed or blocked run may have incomplete visual evidence.</p>'
    source_dirty = " · uncommitted changes included" if source.get("dirty") else ""
    return f'''<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta name="color-scheme" content="dark light">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; img-src 'self' file:; style-src 'unsafe-inline'; script-src 'unsafe-inline'; base-uri 'none'; form-action 'none'">
<title>Bookworms Android TV test report — {_escape(report.get("runId"))}</title>
<style>
:root{{color-scheme:dark;--bg:#181916;--panel:#24251f;--line:#3c3e35;--text:#f1f0e7;--muted:#bebfb3;--accent:#e9b96e;--good:#abd6ad;--bad:#ffaba3}}
*{{box-sizing:border-box}}body{{margin:0;background:var(--bg);color:var(--text);font:16px/1.55 system-ui,-apple-system,BlinkMacSystemFont,"Segoe UI",sans-serif}}main{{max-width:1450px;margin:auto;padding:44px clamp(20px,4vw,64px) 70px}}a{{color:var(--accent);text-underline-offset:3px}}a:focus-visible,select:focus-visible{{outline:3px solid var(--accent);outline-offset:5px;border-radius:4px}}.eyebrow{{color:var(--accent);letter-spacing:.09em;text-transform:uppercase;font-size:12px;font-weight:750}}h1{{font-size:clamp(30px,4vw,48px);line-height:1.12;letter-spacing:-.035em;margin:10px 0 18px}}h2{{font-size:23px;margin:0 0 18px;letter-spacing:-.02em}}h3{{font-size:18px;margin:0}}p{{margin:8px 0}}header{{margin-bottom:32px}}.summary{{display:flex;gap:12px;align-items:center;flex-wrap:wrap}}.muted,small{{color:var(--muted)}}.metadata{{display:grid;grid-template-columns:max-content minmax(0,1fr);gap:5px 16px;color:var(--muted);font-size:14px;margin:24px 0}}.metadata dt{{font-weight:600}}.metadata dd{{margin:0;overflow-wrap:anywhere}}code{{font-family:ui-monospace,SFMono-Regular,Consolas,monospace;font-size:.86em;overflow-wrap:anywhere}}.badge{{display:inline-block;white-space:nowrap;padding:3px 10px;border-radius:30px;background:#3b3d35;color:var(--text);font-size:13px;font-weight:650}}.passed{{background:#263d2d;color:var(--good)}}.failed{{background:#4e2928;color:var(--bad)}}.blocked,.skipped{{background:#493b22;color:#f2d18a}}.running{{background:#253c48;color:#b0d9ee}}.review-notice{{display:flex;gap:24px;flex-wrap:wrap;padding:16px 20px;border:1px solid var(--line);border-radius:12px;background:var(--panel)}}.review-notice p{{margin:0}}.review-notice strong{{display:block}}section{{margin-top:36px}}.errors{{padding:20px;border:1px solid #79403c;border-radius:12px;background:#2c211e}}.errors h2{{color:var(--bad)}}.errors li{{overflow-wrap:anywhere}}.table-wrap{{overflow-x:auto;border:1px solid var(--line);border-radius:12px}}table{{width:100%;border-collapse:collapse;text-align:left;background:var(--panel)}}th,td{{padding:14px 18px;vertical-align:top;border-bottom:1px solid var(--line)}}thead th{{font-size:13px;color:var(--muted)}}tbody th{{font-weight:600}}tr:last-child th,tr:last-child td{{border-bottom:0}}small{{display:block;font-weight:400;font-size:13px;margin-top:5px;max-width:650px}}.runtime-grid{{display:grid;grid-template-columns:repeat(auto-fit,minmax(280px,1fr));gap:16px}}.runtime-card{{border:1px solid var(--line);border-radius:12px;background:var(--panel);padding:20px}}.runtime-heading{{display:flex;justify-content:space-between;align-items:start;gap:16px}}.runtime-card p{{font-size:14px;color:var(--muted)}}.runtime-card .evidence-label{{font-weight:650;margin-top:16px}}.evidence-links{{font-size:14px;margin:5px 0 0;padding-left:20px}}.evidence-links li{{margin-top:3px;overflow-wrap:anywhere}}.gallery-heading{{display:flex;justify-content:space-between;align-items:center;gap:20px;flex-wrap:wrap}}.gallery-heading h2{{margin-bottom:6px}}.gallery-heading p{{font-size:14px;color:var(--muted)}}select{{background:var(--panel);color:var(--text);border:1px solid var(--line);border-radius:8px;font:inherit;padding:8px 12px}}label{{font-size:14px;margin-right:8px}}.gallery{{margin-top:20px;display:grid;grid-template-columns:repeat(auto-fit,minmax(min(100%,440px),1fr));gap:24px}}.capture{{margin:0;overflow:hidden;border:1px solid var(--line);border-radius:12px;background:var(--panel)}}.capture[hidden]{{display:none}}.image-link{{display:block;background:#10100e}}.image-link:focus-visible{{outline-offset:-4px}}.capture img{{display:block;width:100%;height:auto;aspect-ratio:16/9;object-fit:contain}}figcaption{{padding:14px 18px}}figcaption strong,figcaption span,figcaption code{{display:block}}figcaption span,figcaption code{{color:var(--muted);font-size:12px;margin-top:3px}}.invalid-image{{display:grid;place-items:center;min-height:220px;color:var(--bad)}}footer{{border-top:1px solid var(--line);padding-top:22px;margin-top:40px;color:var(--muted);font-size:13px}}.skip-link{{position:absolute;left:20px;top:-80px;background:var(--panel);padding:10px}}.skip-link:focus{{top:10px}}@media(max-width:600px){{main{{padding-top:30px}}.metadata{{grid-template-columns:1fr;gap:2px}}.metadata dd{{margin-bottom:8px}}th,td{{padding:10px}}.review-notice{{gap:12px}}}}
</style>
</head>
<body>
<a class="skip-link" href="#screenshots">Skip to screenshots</a>
<main>
<header>
<div class="eyebrow">Bookworms · Android / Google TV</div>
<h1>{"Private library test report" if private else "Local test report"}</h1>
{"<p><strong>Private account data — keep these screenshots and logs local.</strong></p>" if private else ""}
{("<p>Preparation warnings: " + _escape(report.get("privateFixture", {}).get("warnings", 0)) + ". Missing source data or covers may affect this review.</p>") if private and report.get("privateFixture", {}).get("warnings") else ""}
<div class="summary">{_badge(status)} <span>{_escape(report.get("mode", "full")).capitalize()} suite · {len(runtimes)} runtimes · {screenshots} screenshots</span></div>
<dl class="metadata"><dt>Run</dt><dd>{_escape(report.get("runId"))}</dd><dt>Started</dt><dd>{_escape(report.get("startedAt"))}</dd><dt>Finished</dt><dd>{_escape(report.get("finishedAt"), "Still running" if status == "running" else "Not recorded")}</dd><dt>Source</dt><dd><code>{_escape(source.get("commit"))}</code>{source_dirty}</dd><dt>Fingerprint</dt><dd><code>{_escape(source.get("fingerprint"))}</code></dd></dl>
<div class="review-notice"><p><strong>Automated result</strong>{_escape(status.capitalize())}</p><p><strong>Human visual review</strong>{_escape(report.get("visualReview", "pending")).capitalize()}</p><p><strong>Physical TV</strong>{_escape(report.get("physicalDevice", "not run")).capitalize()}</p></div>
<p class="muted">A passing test run does not approve appearance, couch-distance readability, physical remote behavior, or performance.</p>
</header>
{error_html}
<section aria-labelledby="checks-heading"><h2 id="checks-heading">Checks and logs</h2><div class="table-wrap"><table><thead><tr><th scope="col">Check</th><th scope="col">Result</th><th scope="col">Tests</th><th scope="col">Time</th><th scope="col">Evidence</th></tr></thead><tbody>{step_rows}</tbody></table></div></section>
<section aria-labelledby="runtime-heading"><h2 id="runtime-heading">Emulator runtimes</h2><div class="runtime-grid">{runtime_cards}</div></section>
<section id="screenshots" aria-labelledby="screenshots-heading"><div class="gallery-heading"><div><h2 id="screenshots-heading">Screen review</h2><p>Open any image at full size. Review clipping, focus, spacing, text, and light/dark appearance.</p></div><div><label for="runtime-filter">Show</label><select id="runtime-filter">{options}</select></div></div><div class="gallery">{gallery}</div><p id="gallery-count" aria-live="polite" class="muted">{screenshots} screenshots shown</p></section>
<footer><a href="report.json">Machine-readable results</a> · <a href="report.md">Markdown summary</a><p>Local evidence only. {"PRIVATE: screenshots contain personal library and followed-reader data. Keep this report local." if private else "Screenshots use fictional test libraries."} Emulator results and human review are separate release gates.</p></footer>
</main>
<script>
const filter = document.getElementById('runtime-filter');
filter.addEventListener('change', () => {{
  let visible = 0;
  document.querySelectorAll('.capture').forEach(capture => {{
    capture.hidden = filter.value !== 'all' && capture.dataset.runtime !== filter.value;
    if (!capture.hidden) visible += 1;
  }});
  document.getElementById('gallery-count').textContent = `${{visible}} screenshots shown`;
}});
</script>
</body>
</html>
'''


def _render_markdown(report: dict[str, Any]) -> str:
    source = report.get("source") if isinstance(report.get("source"), dict) else {}
    steps = _records(report.get("steps"))
    runtimes = _records(report.get("runtimes"))
    lines = [
        "# Bookworms Android TV local test report", "",
        f'**Automated result: {_markdown(_status(report.get("status", "running")))}**', "",
        f'- Run: {_markdown(report.get("runId"))}',
        f'- Mode: {_markdown(report.get("mode", "full"))}',
        f'- Data: {"private account snapshot; keep screenshots and logs local" if report.get("dataset") == "private" else "fictional fixtures"}',
        f'- Started: {_markdown(report.get("startedAt"))}',
        f'- Finished: {_markdown(report.get("finishedAt"), "Still running" if _status(report.get("status", "running")) == "running" else "Not recorded")}',
        f'- Commit: {_markdown(source.get("commit"))}',
        f'- Source fingerprint: {_markdown(source.get("fingerprint"))}',
        f'- Uncommitted changes included: {"yes" if source.get("dirty") else "no"}',
        f'- Human visual review: {_markdown(report.get("visualReview", "pending"))}',
        f'- Physical TV: {_markdown(report.get("physicalDevice", "not run"))}', "",
        "Passing automated checks do not approve appearance, couch-distance readability, physical remote behavior, or performance.", "",
        "[Open screenshot gallery](report.html#screenshots) · [Machine-readable results](report.json)", "",
    ]
    if report.get("dataset") == "private" and report.get("privateFixture", {}).get("warnings"):
        lines.extend([f'Preparation warnings: {_markdown(report["privateFixture"]["warnings"])}. Missing source data or covers may affect this review.', ""])
    errors = report.get("errors") if isinstance(report.get("errors"), list) else []
    if errors:
        lines.extend(["## Needs attention", ""])
        lines.extend(f"- {_markdown(error)}" for error in errors)
        lines.append("")
    lines.extend(["## Checks and logs", "", "| Check | Result | Tests | Time | Evidence |", "| --- | --- | --- | --- | --- |"])
    for step in steps:
        label = _markdown(step.get("name"))
        if step.get("detail"):
            label += f' — {_markdown(step["detail"])}'
        log = _md_link(step.get("log"), "Log") if step.get("log") else "—"
        lines.append(f'| {label} | {_markdown(_status(step.get("status")))} | {_markdown(step.get("tests"))} | {_seconds(step.get("seconds"))} | {log} |')
    if not steps:
        lines.append("| No steps recorded | — | — | — | — |")
    lines.extend(["", "## Emulator runtimes", ""])
    if not runtimes:
        lines.extend(["No emulator runtime has been recorded.", ""])
    for runtime in runtimes:
        lines.extend([
            f'### {_markdown(runtime.get("label", runtime.get("id")))}', "",
            f'{_markdown(_status(runtime.get("status")))} · {_markdown(_runtime_description(runtime))} · {_markdown(runtime.get("tests", 0))} verified tests', "",
        ])
        for screenshot in _records(runtime.get("screenshots")):
            lines.append(f'- {_md_link(screenshot.get("file"), screenshot.get("label", screenshot.get("file")))}')
        if not _records(runtime.get("screenshots")):
            lines.append("No screenshots recorded.")
        lines.append("")
        artifacts = _records(runtime.get("artifacts"))
        if artifacts:
            lines.extend(["**Retained evidence**", ""])
            for artifact in artifacts:
                label = artifact.get("label") or artifact.get("file") or "Evidence"
                lines.append(f'- {_md_link(artifact.get("file"), label)}')
            lines.append("")
    lines.append(("PRIVATE: screenshots contain personal library and followed-reader data. Keep this report local." if report.get("dataset") == "private" else "Screenshots use fictional test libraries.") + " Emulator results and human review are separate release gates.")
    return "\n".join(lines) + "\n"


def _atomic_write(path: Path, contents: str) -> None:
    temporary = path.with_name(f".{path.name}.{os.getpid()}.tmp")
    try:
        temporary.write_text(contents, encoding="utf-8")
        temporary.replace(path)
    finally:
        temporary.unlink(missing_ok=True)


def write_reports(report: dict[str, Any], output: Path) -> None:
    """Write HTML and Markdown beside the runner's machine-readable report."""
    output.mkdir(parents=True, exist_ok=True)
    _atomic_write(output / "report.html", _render_html(report))
    _atomic_write(output / "report.md", _render_markdown(report))
