#!/usr/bin/env python3
"""Compile supported host rules from EasyList-family sources.

This intentionally generates a host-only list for Android WebView. It does not
claim to implement the full Adblock Plus rule language: resource types, party
conditions, URL paths, and other qualifiers are reported as lossy conversions.
"""

from __future__ import annotations

import argparse
import base64
import hashlib
import json
import os
import re
import sys
import urllib.error
import urllib.parse
import urllib.request
from dataclasses import dataclass
from datetime import datetime, timezone
from pathlib import Path
from typing import Iterable

ROOT = Path(__file__).resolve().parents[1]
DEFAULT_CONFIG = ROOT / "tools" / "blocklist_sources.json"
DEFAULT_MANUAL = ROOT / "tools" / "manual_blocked_hosts.txt"
DEFAULT_OUTPUT = ROOT / "app" / "src" / "main" / "assets" / "blocked_hosts.txt"
DEFAULT_MANIFEST = ROOT / "build" / "blocklist" / "current.json"
MAX_SOURCE_BYTES = 8 * 1024 * 1024
MAX_RULES = 100_000
GENERATOR_VERSION = 1

# A small guard against accidental rules for common multi-label public suffixes.
# This is not a complete Public Suffix List; rule review remains required.
PUBLIC_SUFFIXES = {
    "ac.uk", "co.in", "co.jp", "co.nz", "co.uk", "com.au", "com.br",
    "com.cn", "com.mx", "com.sg", "com.tr", "com.tw", "gov.uk",
    "net.au", "org.au", "org.uk",
}

HOST_RULE_RE = re.compile(r"^\|\|(?P<host>[^/^$|*]+)\^(?P<tail>\$[^\s]*)?$")
EXCEPTION_PREFIX_RE = re.compile(
    r"^@@\|\|(?P<host>(?:\*\.)?[A-Za-z0-9.-]+)(?:\^|/|\$|\||$)"
)
LABEL_RE = re.compile(r"^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$")
@dataclass(frozen=True)
class Source:
    name: str
    path: str
    sha: str
    text: str
    repository_commit: str | None = None


@dataclass(frozen=True)
class CompileResult:
    hosts: tuple[str, ...]
    stats: dict[str, int]


def normalize_host(raw: str) -> str | None:
    host = raw.strip().lower().rstrip(".")
    if not host or len(host) > 253 or ":" in host:
        return None
    labels = host.split(".")
    if any(not LABEL_RE.fullmatch(label) for label in labels):
        return None
    if host in PUBLIC_SUFFIXES:
        return None
    # Avoid turning a bare TLD into a global block. Single-label intranet hosts
    # are also intentionally excluded from external filter-list conversion.
    if len(labels) < 2:
        return None
    return host


def _manual_hosts(text: str) -> set[str]:
    hosts: set[str] = set()
    for line_number, line in enumerate(text.splitlines(), start=1):
        value = line.strip()
        if not value or value.startswith("#"):
            continue
        host = normalize_host(value)
        if host is None:
            raise ValueError(f"Invalid manual hostname on line {line_number}: {value!r}")
        hosts.add(host)
    return hosts


def compile_hosts(sources: Iterable[Source], manual_text: str) -> CompileResult:
    candidates: set[str] = set()
    exceptions: set[str] = set()
    stats = {
        "sourceLines": 0,
        "hostRules": 0,
        "conditionalRulesCollapsed": 0,
        "exceptions": 0,
        "unsupportedRules": 0,
        "invalidHosts": 0,
        "manualHosts": 0,
        "exceptionSuppressedCandidates": 0,
    }

    for source in sources:
        for raw_line in source.text.splitlines():
            stats["sourceLines"] += 1
            line = raw_line.strip()
            if not line or line.startswith(("!", "[")):
                continue
            exception_match = EXCEPTION_PREFIX_RE.match(line)
            if exception_match is not None:
                raw_exception_host = exception_match.group("host").removeprefix("*.")
                exception_host = normalize_host(raw_exception_host)
                if exception_host is None:
                    stats["invalidHosts"] += 1
                else:
                    exceptions.add(exception_host)
                    stats["exceptions"] += 1
                continue

            match = HOST_RULE_RE.fullmatch(line)
            if match is None:
                stats["unsupportedRules"] += 1
                continue
            host = normalize_host(match.group("host"))
            if host is None:
                stats["invalidHosts"] += 1
                continue
            candidates.add(host)
            stats["hostRules"] += 1
            if match.group("tail"):
                # Host-only output cannot preserve options such as third-party,
                # script, or document. The conversion is deliberately broad.
                stats["conditionalRulesCollapsed"] += 1

    manual = _manual_hosts(manual_text)
    stats["manualHosts"] = len(manual)

    # If a source has any exception for a host or one of its ancestors or
    # descendants, omit the overlapping candidate. This sacrifices some
    # coverage rather than silently defeating an exception and breaking a site.
    suppressed: set[str] = set()
    # An exception on a candidate or one of its parent domains makes that
    # candidate unsafe to collapse into a host-only block.
    for candidate in candidates:
        current = candidate
        while current:
            if current in exceptions:
                suppressed.add(candidate)
                break
            dot = current.find(".")
            if dot < 0:
                break
            current = current[dot + 1 :]

    # An exception for a subdomain must also suppress any parent candidate,
    # because the parent's host rule would otherwise swallow that exception.
    for exception in exceptions:
        current = exception
        while current:
            if current in candidates:
                suppressed.add(current)
            dot = current.find(".")
            if dot < 0:
                break
            current = current[dot + 1 :]
    stats["exceptionSuppressedCandidates"] = len(suppressed)
    hosts = (candidates - suppressed) | manual
    if not hosts:
        raise ValueError("Compilation produced an empty host list")
    if len(hosts) > MAX_RULES:
        raise ValueError(f"Generated {len(hosts)} rules; limit is {MAX_RULES}")
    return CompileResult(tuple(sorted(hosts)), stats)


def _github_api_url(repository: str, path: str, ref: str) -> str:
    escaped_path = urllib.parse.quote(path, safe="/")
    query = urllib.parse.urlencode({"ref": ref})
    return f"https://api.github.com/repos/{repository}/contents/{escaped_path}?{query}"


def _github_json(url: str, name: str) -> dict:
    headers = {
        "Accept": "application/vnd.github+json",
        "User-Agent": "videoman-blocklist-generator/1",
    }
    token = os.environ.get("GITHUB_TOKEN")
    if token:
        headers["Authorization"] = f"Bearer {token}"
    request = urllib.request.Request(url, headers=headers)
    try:
        with urllib.request.urlopen(request, timeout=30) as response:
            payload = response.read(MAX_SOURCE_BYTES * 2 + 256 * 1024 + 1)
    except (urllib.error.URLError, TimeoutError) as exc:
        raise RuntimeError(f"Could not fetch {name}: {exc}") from exc
    if len(payload) > MAX_SOURCE_BYTES * 2 + 256 * 1024:
        raise RuntimeError(f"GitHub response for {name} exceeded the size limit")
    try:
        value = json.loads(payload)
    except (UnicodeDecodeError, json.JSONDecodeError) as exc:
        raise RuntimeError(f"GitHub returned invalid JSON for {name}: {exc}") from exc
    if not isinstance(value, dict):
        raise RuntimeError(f"GitHub returned an unexpected response for {name}")
    return value


def resolve_ref(repository: str, ref: str) -> str:
    escaped_ref = urllib.parse.quote(ref, safe="")
    url = f"https://api.github.com/repos/{repository}/commits/{escaped_ref}"
    metadata = _github_json(url, f"{repository}@{ref}")
    commit_sha = str(metadata.get("sha", ""))
    if not re.fullmatch(r"[0-9a-f]{40}", commit_sha):
        raise RuntimeError(f"GitHub returned an invalid commit for {repository}@{ref}")
    return commit_sha


def fetch_source(repository: str, path: str, ref: str, name: str) -> Source:
    metadata = _github_json(_github_api_url(repository, path, ref), name)
    source_sha = str(metadata.get("sha", ""))
    if not re.fullmatch(r"[0-9a-f]{40}", source_sha):
        raise RuntimeError(f"Invalid Git blob SHA for {name}")

    # GitHub's Contents API stops embedding base64 for larger files. Fall back
    # to the blob endpoint so future upstream list growth does not silently
    # break the generator at the 1 MB Contents API threshold.
    content_metadata = metadata
    if metadata.get("encoding") != "base64" or not isinstance(metadata.get("content"), str):
        blob_url = f"https://api.github.com/repos/{repository}/git/blobs/{source_sha}"
        content_metadata = _github_json(blob_url, name)
    try:
        if content_metadata.get("encoding") != "base64":
            raise ValueError("GitHub did not return base64 content")
        encoded_content = content_metadata.get("content")
        if not isinstance(encoded_content, str):
            raise ValueError("GitHub response has no content field")
        content = base64.b64decode(encoded_content, validate=False)
        expected_size = metadata.get("size")
        if isinstance(expected_size, bool) or not isinstance(expected_size, int) or len(content) != expected_size:
            raise ValueError("source content size does not match GitHub metadata")
        if len(content) > MAX_SOURCE_BYTES:
            raise ValueError("source exceeds the size limit")
        text = content.decode("utf-8-sig")
    except (TypeError, ValueError, UnicodeDecodeError) as exc:
        raise RuntimeError(f"Invalid GitHub response for {name} ({path}): {exc}") from exc
    return Source(name=name, path=path, sha=source_sha, text=text, repository_commit=ref)


def load_sources(config_path: Path) -> tuple[str, list[Source]]:
    config = json.loads(config_path.read_text(encoding="utf-8"))
    if not isinstance(config, dict):
        raise ValueError("Source configuration must be a JSON object")
    if config.get("schemaVersion") != 1:
        raise ValueError("Unsupported source configuration schemaVersion")
    repository = config.get("repository")
    ref = config.get("ref")
    entries = config.get("sources")
    if not isinstance(repository, str) or not re.fullmatch(r"[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+", repository):
        raise ValueError("Invalid GitHub repository in source configuration")
    if not isinstance(ref, str) or not ref.strip() or not isinstance(entries, list) or not entries:
        raise ValueError("Source configuration must include a ref and at least one source")
    resolved_ref = resolve_ref(repository, ref)
    sources: list[Source] = []
    for entry in entries:
        if not isinstance(entry, dict) or not isinstance(entry.get("path"), str):
            raise ValueError("Each source requires a path")
        name = entry.get("name", entry["path"])
        if not isinstance(name, str) or not name.strip():
            raise ValueError("Each source name must be a non-empty string")
        sources.append(fetch_source(repository, entry["path"], resolved_ref, name))
    return resolved_ref, sources


def render_blocklist(result: CompileResult) -> bytes:
    header = (
        "# GENERATED FILE. Do not edit by hand.\n"
        "# Generated from EasyList/EasyPrivacy host rules plus tools/manual_blocked_hosts.txt.\n"
        "# ABP options are intentionally collapsed to host blocks; see README for limitations.\n"
    )
    return (header + "\n".join(result.hosts) + "\n").encode("utf-8")


def make_manifest(
    data: bytes,
    result: CompileResult,
    sources: Iterable[Source],
    generated_at: str | None = None,
) -> dict:
    source_list = list(sources)
    source_commits = {source.repository_commit for source in source_list if source.repository_commit}
    if len(source_commits) > 1:
        raise ValueError("All filter sources must come from the same upstream commit")
    digest = hashlib.sha256(data).hexdigest()
    if generated_at is None:
        generated_at = datetime.now(timezone.utc).replace(microsecond=0).isoformat().replace("+00:00", "Z")
    return {
        "schemaVersion": 1,
        "generatorVersion": GENERATOR_VERSION,
        "generatedAt": generated_at,
        "sha256": digest,
        "sizeBytes": len(data),
        "ruleCount": len(result.hosts),
        "filePath": f"blocklist/versions/{digest}.txt",
        "sourceCommit": next(iter(source_commits), None),
        "sources": [
            {"name": source.name, "path": source.path, "gitBlobSha": source.sha}
            for source in source_list
        ],
        "conversionStats": result.stats,
    }


def _write_atomic(path: Path, payload: bytes) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    temporary = path.with_name(path.name + ".tmp")
    temporary.write_bytes(payload)
    temporary.replace(path)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--config", type=Path, default=DEFAULT_CONFIG)
    parser.add_argument("--manual", type=Path, default=DEFAULT_MANUAL)
    parser.add_argument("--output", type=Path, default=DEFAULT_OUTPUT)
    parser.add_argument("--manifest", type=Path, default=DEFAULT_MANIFEST)
    args = parser.parse_args(argv)

    try:
        _, sources = load_sources(args.config)
        manual_text = args.manual.read_text(encoding="utf-8")
        result = compile_hosts(sources, manual_text)
        data = render_blocklist(result)
        manifest = make_manifest(data, result, sources)
        _write_atomic(args.output, data)
        _write_atomic(
            args.manifest,
            (json.dumps(manifest, ensure_ascii=False, indent=2, sort_keys=True) + "\n").encode("utf-8"),
        )
    except (OSError, ValueError, RuntimeError, json.JSONDecodeError) as exc:
        print(f"blocklist generation failed: {exc}", file=sys.stderr)
        return 1

    print(
        f"Generated {manifest['ruleCount']} hosts ({manifest['sizeBytes']} bytes), "
        f"sha256={manifest['sha256']}"
    )
    print(json.dumps(result.stats, sort_keys=True))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
