#!/usr/bin/env python3
"""The Homebrew cask of a released Mac app (ADR 0166 decision 7), run by `app-release.yml`'s `cask` job.

    python3 scripts/homebrew_cask.py --manifest <manifest.json> --repository <owner/repo> --cask <tap>/Casks/veyq.rb

It fills `src/mobile/apple/homebrew/veyq.rb.tmpl` with the version and the DMG's sha256 the release's manifest lists, and
writes it as the tap's cask. Refused for a manifest that is no Apple release with one DMG, and for a version below the
one the tap has: a fix on an older major's branch must not take newer installs back. The same version again writes the
same file, so a job run twice changes nothing.

`scripts/homebrew_cask_selftest.py` drives the refusals.
"""
from __future__ import annotations  # `X | None` — the repo's scripts run on Python 3.9

import argparse
import json
import pathlib
import re
import sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import repo_layout  # noqa: E402 - where the template lives

TEMPLATE = repo_layout.MOBILE_APPLE / "homebrew" / "veyq.rb.tmpl"
VERSION = re.compile(r"(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)")
HAS = re.compile(r'^  version "([^"]*)"$', re.M)


class Refused(Exception):
    """A cask that may not be written; the message says why."""


def number(version: str) -> tuple[int, int]:
    if not VERSION.fullmatch(version):
        raise Refused(f"`{version}` is no `<major>.<minor>`")
    major, minor = version.split(".")
    return int(major), int(minor)


def render(manifest: dict, repository: str, current: str | None) -> str:
    version = str(manifest.get("release"))
    new = number(version)
    sha256 = (manifest.get("files") or {}).get(f"veyq-{version}.dmg")
    if manifest.get("family") != "apple" or not re.fullmatch(r"[0-9a-f]{64}", str(sha256)):
        raise Refused(f"the manifest is {manifest.get('family')} {version} with {sorted(manifest.get('files') or {})}, "
                      f"not an Apple release with its veyq-{version}.dmg")
    if not re.fullmatch(r"[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+", repository):
        raise Refused(f"`{repository}` is not an `<owner>/<repository>`")
    if current is not None:
        found = HAS.findall(current)
        if len(found) != 1:
            raise Refused(f"the tap's cask names {len(found)} versions, not one")
        if number(found[0]) > new:
            raise Refused(f"the tap has {found[0]}, newer than {version}")
    text = TEMPLATE.read_text(encoding="utf-8")
    for key, value in (("HOMEPAGE", f"https://github.com/{repository}"), ("VERSION", version), ("SHA256", str(sha256))):
        text = text.replace("{{" + key + "}}", value)
    if "{{" in text:
        raise Refused(f"{TEMPLATE.name} holds a placeholder nobody fills")
    return text


def main() -> int:
    parser = argparse.ArgumentParser(description="Write the Mac app's Homebrew cask (ADR 0166 decision 7).")
    parser.add_argument("--manifest", type=pathlib.Path, required=True)
    parser.add_argument("--repository", required=True)
    parser.add_argument("--cask", type=pathlib.Path, required=True)
    args = parser.parse_args()
    try:
        current = args.cask.read_text(encoding="utf-8") if args.cask.is_file() else None
        text = render(json.loads(args.manifest.read_text(encoding="utf-8")), args.repository, current)
    except Refused as e:
        print(f"homebrew cask: {e}", file=sys.stderr)
        return 1
    args.cask.parent.mkdir(parents=True, exist_ok=True)
    args.cask.write_text(text, encoding="utf-8")
    print(f"homebrew cask: {args.cask.name} {HAS.findall(text)[0]}{' (as it was)' if text == current else ''}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
