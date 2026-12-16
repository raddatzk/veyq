#!/usr/bin/env python3
"""The app families' file says where each app comes from, and says it completely (ADR 0165 decision 3).

A family's version counts the commits that touch its paths in `src/mobile/families.json`, so a path that is missing
there is a change that ships under an old number, and one that no longer exists is a number that stands still.

**What it asserts:**

  1. Every path of `shared`, `desktops` and each family names a tracked file or a directory with tracked files; every
     `exclude` without a wildcard is a tracked file inside them (a pattern may match nothing today: it is a rule).
  2. Everything directly under `src/mobile/` that git tracks is named by exactly one of: those paths, or `none`, with a
     reason. A leading dot (`.gitignore`) needs no entry.
  3. `none` names only what is there.
  4. The families are the four of ADR 0165, each with a name for a person; a package's file name carries `{version}`,
     and no two packages share a staging platform.

**What it does not:** that a build reads nothing else. A file outside `src/mobile/` that an app starts to read (as the
theme reads the web's colour roles) has to be added by the person who adds the read. Nor that the count is right —
`scripts/app_family_selftest.py` drives that over a throwaway history.
"""
from __future__ import annotations

import json
import pathlib
import subprocess
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "scripts"))
import app_family  # noqa: E402 - the file's one reader names it

FAMILIES = {"android", "apple", "linux", "windows"}
errors: list[str] = []

tracked = subprocess.run(["git", "ls-files", "-z"], cwd=ROOT, capture_output=True, text=True, check=True).stdout.split("\0")[:-1]
file = ROOT / app_family.FILE
if not file.is_file():
    print(f"APP FAMILIES VALIDATION FAILED:\n  - {app_family.FILE} is gone — no app's version can be counted")
    sys.exit(1)
doc = json.loads(file.read_text(encoding="utf-8"))


def under(path: str) -> list[str]:
    return [t for t in tracked if t == path or t.startswith(path + "/")]


if set(doc["families"]) != FAMILIES:
    errors.append(f"the families are {sorted(doc['families'])}, not ADR 0165's {sorted(FAMILIES)}")
named = doc["shared"] + doc["desktops"] + [p for f in doc["families"].values() for p in f["paths"]]
for path in named:
    if not under(path):
        errors.append(f"`{path}` names nothing git tracks — its commits left the count; name where it went")
for path in {p for p in named if named.count(p) > 1}:
    errors.append(f"`{path}` is named twice")
covered = [t for p in named for t in under(p)]
for pattern in doc["exclude"]:
    if "*" not in pattern and pattern not in covered:
        errors.append(f"the exclusion `{pattern}` names no file the families count")
top = {"src/mobile/" + t.split("/")[2] for t in tracked if t.startswith("src/mobile/")}
for entry in sorted(top):
    if entry.split("/")[-1].startswith("."):
        continue
    if (entry in named) == (entry in doc["none"]):
        errors.append(f"`{entry}` is named {'both by a family and in `none`' if entry in named else 'nowhere'} — a change "
                      f"there would ship under an unchanged version; give it to the families it is built into, or to "
                      f"`none` with the reason")
for entry, reason in doc["none"].items():
    if entry not in top:
        errors.append(f"`none` names `{entry}`, which is not there")
    if not str(reason).strip():
        errors.append(f"`none` gives no reason for `{entry}`")
platforms: list[str] = []
for family, entry in doc["families"].items():
    if not entry.get("name"):
        errors.append(f"`{family}` has no name for a person")
    for platform, package in entry["packages"].items():
        platforms.append(platform)
        if "{version}" not in package["file"]:
            errors.append(f"`{family}`'s package `{package['file']}` does not carry its version")
for platform in {p for p in platforms if platforms.count(p) > 1}:
    errors.append(f"two packages are staged as `{platform}`")

if errors:
    print("APP FAMILIES VALIDATION FAILED:")
    for e in errors:
        print("  -", e)
    sys.exit(1)
print(f"app families OK: {len(doc['families'])} families over {len(named)} paths, {len(platforms)} package(s), every entry of "
      f"src/mobile/ placed ({len(doc['none'])} in no family)")
