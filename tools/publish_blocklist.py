#!/usr/bin/env python3
"""Publish an immutable blocklist snapshot and then atomically advance its manifest."""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import sys
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

if __package__:
    from .generate_blocklist import normalize_host
else:
    from generate_blocklist import normalize_host

ROOT = Path(__file__).resolve().parents[1]
DEFAULT_LIST = ROOT / "app" / "src" / "main" / "assets" / "blocked_hosts.txt"
DEFAULT_MANIFEST = ROOT / "build" / "blocklist" / "current.json"
SHA256_RE = re.compile(r"^[0-9a-f]{64}$")
FILE_PATH_RE = re.compile(r"^blocklist/versions/([0-9a-f]{64})\.txt$")
MAX_LIST_BYTES = 5 * 1024 * 1024


def validate_artifact(data: bytes, manifest: dict) -> str:
    if not isinstance(manifest, dict):
        raise ValueError("Manifest must be a JSON object")
    if manifest.get("schemaVersion") != 1:
        raise ValueError("Unsupported manifest schemaVersion")
    digest = manifest.get("sha256")
    if not isinstance(digest, str) or not SHA256_RE.fullmatch(digest):
        raise ValueError("Manifest has an invalid sha256")
    declared_size = manifest.get("sizeBytes")
    if (
        isinstance(declared_size, bool)
        or not isinstance(declared_size, int)
        or len(data) > MAX_LIST_BYTES
        or len(data) != declared_size
    ):
        raise ValueError("Blocklist size does not match manifest or exceeds limit")
    if hashlib.sha256(data).hexdigest() != digest:
        raise ValueError("Blocklist SHA-256 does not match manifest")
    match = FILE_PATH_RE.fullmatch(str(manifest.get("filePath", "")))
    if not match or match.group(1) != digest:
        raise ValueError("Manifest filePath is invalid or does not match sha256")
    rule_count = manifest.get("ruleCount")
    if isinstance(rule_count, bool) or not isinstance(rule_count, int) or rule_count <= 0:
        raise ValueError("Manifest ruleCount must be a positive integer")
    try:
        text = data.decode("utf-8")
    except UnicodeDecodeError as exc:
        raise ValueError("Blocklist is not valid UTF-8") from exc
    rules = [line.strip() for line in text.splitlines() if line.strip() and not line.lstrip().startswith("#")]
    if len(rules) != rule_count or any(normalize_host(rule) != rule for rule in rules):
        raise ValueError("Blocklist rules do not match the manifest or contain invalid hosts")
    return digest


def _url(base_url: str, bucket: str, object_path: str) -> str:
    encoded_bucket = urllib.parse.quote(bucket, safe="")
    encoded_path = "/".join(urllib.parse.quote(part, safe="") for part in object_path.split("/"))
    return f"{base_url.rstrip('/')}/storage/v1/object/{encoded_bucket}/{encoded_path}"


def _request(url: str, method: str, body: bytes | None, api_key: str) -> bytes:
    is_manifest = url.endswith("current.json")
    request = urllib.request.Request(
        url,
        data=body,
        method=method,
        headers={
            "apikey": api_key,
            "Authorization": f"Bearer {api_key}",
            "Content-Type": "application/json" if is_manifest else "text/plain; charset=utf-8",
            "Cache-Control": "no-cache, no-store, max-age=0" if is_manifest else "public, max-age=31536000, immutable",
            "x-upsert": "true",
            "User-Agent": "videoman-blocklist-publisher/1",
        },
    )
    with urllib.request.urlopen(request, timeout=30) as response:
        return response.read(64 * 1024)


def _get_public_manifest(base_url: str, bucket: str) -> dict | None:
    url = _url(base_url, bucket, "blocklist/current.json").replace(
        "/storage/v1/object/", "/storage/v1/object/public/", 1
    )
    request = urllib.request.Request(url, headers={"Accept": "application/json", "User-Agent": "videoman-blocklist-publisher/1"})
    try:
        with urllib.request.urlopen(request, timeout=15) as response:
            payload = response.read(64 * 1024)
    except urllib.error.HTTPError as exc:
        if exc.code == 404:
            return None
        raise RuntimeError(f"Could not read current public manifest (HTTP {exc.code})") from exc
    except urllib.error.URLError as exc:
        raise RuntimeError(f"Could not read current public manifest: {exc.reason}") from exc
    try:
        value = json.loads(payload)
    except (UnicodeDecodeError, json.JSONDecodeError) as exc:
        raise RuntimeError("Current public manifest is invalid JSON") from exc
    return value if isinstance(value, dict) else None


def publish(list_path: Path, manifest_path: Path, base_url: str, bucket: str, api_key: str) -> bool:
    data = list_path.read_bytes()
    manifest_bytes = manifest_path.read_bytes()
    manifest = json.loads(manifest_bytes)
    digest = validate_artifact(data, manifest)

    current = _get_public_manifest(base_url, bucket)
    if current and current.get("sha256") == digest:
        print(f"Blocklist unchanged ({digest}); nothing to upload")
        return False

    version_url = _url(base_url, bucket, manifest["filePath"])
    _request(version_url, "POST", data, api_key)

    # Publish the pointer only after the immutable object is available. If this
    # second upload fails, clients continue to see the previous valid manifest.
    manifest_url = _url(base_url, bucket, "blocklist/current.json")
    _request(manifest_url, "POST", manifest_bytes, api_key)
    print(f"Published {manifest['ruleCount']} hosts ({digest})")
    return True


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--list", type=Path, default=DEFAULT_LIST)
    parser.add_argument("--manifest", type=Path, default=DEFAULT_MANIFEST)
    parser.add_argument("--url", default=os.environ.get("SUPABASE_URL"))
    parser.add_argument("--bucket", default=os.environ.get("SUPABASE_BUCKET", "videoman"))
    args = parser.parse_args(argv)
    api_key = os.environ.get("SUPABASE_SERVICE_ROLE_KEY")
    if not args.url or not api_key:
        print("Set SUPABASE_URL and SUPABASE_SERVICE_ROLE_KEY in the publishing environment", file=sys.stderr)
        return 2
    try:
        publish(args.list, args.manifest, args.url, args.bucket, api_key)
    except (OSError, ValueError, RuntimeError, urllib.error.URLError, json.JSONDecodeError) as exc:
        print(f"blocklist publish failed: {exc}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
