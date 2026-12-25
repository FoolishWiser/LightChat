#!/usr/bin/env python3
"""Generate the signed-APK update manifest consumed by LightChat clients."""
import argparse
import hashlib
import json
import re
import sys
from pathlib import Path

MAX_APK_BYTES = 100 * 1024 * 1024
MAX_NOTES_CHARS = 2000
VERSION_NAME = re.compile(r"^[0-9A-Za-z][0-9A-Za-z._-]{0,31}$")
APK_NAME = re.compile(r"^[A-Za-z0-9][A-Za-z0-9._-]{0,127}\.apk$")


def sha256_of(path):
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def positive_int(value):
    try:
        parsed = int(value)
    except ValueError as error:
        raise argparse.ArgumentTypeError("must be an integer") from error
    if parsed <= 0:
        raise argparse.ArgumentTypeError("must be positive")
    return parsed


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--apk", required=True, type=Path, help="signed release APK in the update directory")
    parser.add_argument("--output", required=True, type=Path, help="path to update.json")
    parser.add_argument("--version-code", required=True, type=positive_int)
    parser.add_argument("--version-name", required=True)
    parser.add_argument("--min-sdk", type=positive_int, default=26)
    parser.add_argument("--notes", default="", help="user-facing release notes")
    args = parser.parse_args()

    apk = args.apk
    if not apk.is_file():
        parser.error(f"APK not found: {apk}")
    if not APK_NAME.fullmatch(apk.name) or ".." in apk.name:
        parser.error(f"invalid APK filename: {apk.name}")
    if not VERSION_NAME.fullmatch(args.version_name):
        parser.error(f"invalid versionName: {args.version_name}")
    if args.version_code > 2**31 - 1:
        parser.error("versionCode is too large")
    if args.min_sdk > 1000:
        parser.error("min-sdk is too large")
    notes = args.notes.strip()
    if len(notes) > MAX_NOTES_CHARS:
        parser.error(f"release notes exceed {MAX_NOTES_CHARS} characters")
    size = apk.stat().st_size
    if size <= 0 or size > MAX_APK_BYTES:
        parser.error(f"APK size must be between 1 and {MAX_APK_BYTES} bytes")

    manifest = {
        "schema": 1,
        "versionCode": args.version_code,
        "versionName": args.version_name,
        "apk": apk.name,
        "sha256": sha256_of(apk),
        "size": size,
        "minSdk": args.min_sdk,
        "notes": notes,
    }
    args.output.parent.mkdir(parents=True, exist_ok=True)
    temporary = args.output.with_name(args.output.name + ".tmp")
    temporary.write_text(json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    temporary.replace(args.output)
    print(f"Manifest: {args.output}")
    print(f"APK: {apk.name} ({size} bytes)")
    print(f"SHA-256: {manifest['sha256']}")


if __name__ == "__main__":
    try:
        main()
    except OSError as error:
        print(f"error: {error}", file=sys.stderr)
        sys.exit(1)
