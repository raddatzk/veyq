#!/usr/bin/env python3
"""Offline self-test of `scripts/homebrew_cask.py`: what it writes and every refusal. `checks.yml`'s `guards` job runs it."""
from __future__ import annotations

import pathlib
import sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import homebrew_cask as hc  # noqa: E402

SHA, REPO = "a" * 64, "o/veyq"
failures: list[str] = []


def manifest(version: str = "1.40", family: str = "apple", **files) -> dict:
    return {"family": family, "release": version, "files": files or {f"veyq-{version}.dmg": SHA}}


def refused(what: str, call, says: str) -> None:
    try:
        failures.append(f"{what}: not refused, gave {call()!r}")
    except hc.Refused as e:
        if says not in str(e):
            failures.append(f"{what}: refused with {str(e)!r}, which does not say {says!r}")


first = hc.render(manifest(), REPO, None)
for line in ('  version "1.40"', f'  sha256 "{SHA}"', '  url "https://github.com/o/veyq/releases/download/apple-v#{version}/veyq-#{version}.dmg"'):
    if line not in first.splitlines():
        failures.append(f"the cask lacks `{line}`")
if hc.render(manifest(), REPO, first) != first:
    failures.append("the same release again changes the cask")
if '  version "1.100"' not in hc.render(manifest("1.100"), REPO, first):
    failures.append("1.100 does not follow 1.40")
refused("an older major's fix", lambda: hc.render(manifest("1.99"), REPO, hc.render(manifest("2.3"), REPO, None)), "newer than 1.99")
refused("another family", lambda: hc.render(manifest(family="linux"), REPO, None), "not an Apple release")
refused("a release without its DMG", lambda: hc.render(manifest(**{"veyq-1.39.dmg": SHA}), REPO, None), "not an Apple release")
refused("a sum that is none", lambda: hc.render(manifest(**{"veyq-1.40.dmg": '" ; evil'}), REPO, None), "not an Apple release")
refused("a version that is none", lambda: hc.render(manifest('1.4"'), REPO, None), "is no `<major>.<minor>`")
refused("a repository that is none", lambda: hc.render(manifest(), 'o/v"', None), "is not an `<owner>/<repository>`")
refused("a tap's cask nobody can read", lambda: hc.render(manifest(), REPO, "cask"), "names 0 versions")

if failures:
    print("HOMEBREW CASK SELF-TEST FAILED:", *failures, sep="\n  - ")
    sys.exit(1)
print("homebrew cask self-test OK")
