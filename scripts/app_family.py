#!/usr/bin/env python3
"""Each app family's version, counted from the tree (ADR 0165 decision 3).

    python3 scripts/app_family.py version <family> [--commit <ref>]     # prints `<major>.<minor>`
    python3 scripts/app_family.py build-number <family> [--commit <ref>] # prints `major × 1 000 000 + minor`
    python3 scripts/app_family.py packages <family> [--commit <ref>]    # per line: platform, file name, media type
    python3 scripts/app_family.py stage [--commit <ref>]                # every family's: platform, version, file, media type
    python3 scripts/app_family.py stamp <family> [--release] <file> …       # what *About veyq* says of this build

**stamp** writes the family's name, its version and the commit as constants, in the language the file's suffix names
(`.kt`, `.swift`, `.rs`, `.cs`), for the one line of *About veyq* that says which build this is. Only a package's build
passes `--release`; a developer's says `dev`. The file is written only when it changes, so a build is redone for a new
commit and for nothing else, and only in the app's own sources: the core never holds it. No version reaches the wire
(ADR 0057 § 4).

**build-number** is the one integer a store orders builds by: Android's `versionCode`, Apple's build number (ADR 0164
decision 3). It rises with every release of `main`, and a minor of a million or more is refused rather than let it run
into the next major's numbers.

`src/mobile/families.json` names the families (android, apple, linux, windows), the paths each one is built from and
the packages it ships. The major is `VERSION`'s, the platform's one. The minor is the number of commits since the one
that last changed `VERSION` that touch one of the family's paths; prose and tests count for none.

**Counted with `--full-history`.** Git otherwise leaves out the side of a merge whose result equals the other side, so
a merge could lower the count. With it, a commit counts by what it changed alone, so a descendant never counts less
than its ancestor while the paths stay the same. When the paths change it may: [newer] is what a release is held to.

Refused, as `release_assets.tree_release` refuses it: a shallow checkout (it would count a few commits and look right)
and a `VERSION` no commit touches. The paths are read from the commit counted, not from the checkout, so a snapshot's
version is the same whoever asks for it later.
"""
from __future__ import annotations  # `X | None` — the repo's scripts run on Python 3.9

import argparse
import json
import pathlib
import re
import subprocess
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
FILE = "src/mobile/families.json"
TAG = re.compile(r"^([a-z]+)-v(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$")


class FamilyError(Exception):
    """A version that cannot be counted, or may not be released; the message says why."""


def _git(root: pathlib.Path, *args: str) -> str:
    done = subprocess.run(["git", *args], cwd=root, capture_output=True, text=True)
    if done.returncode != 0:
        raise FamilyError(f"`git {' '.join(args[:3])} …` failed: {done.stderr.strip()[-300:]}")
    return done.stdout.strip()


def families(root: pathlib.Path = ROOT, commit: str = "HEAD") -> dict:
    """The families' file as `commit` holds it."""
    return json.loads(_git(root, "show", f"{commit}:{FILE}"))


def platforms(doc: dict) -> dict[str, str]:
    """Every staging platform and the family whose package it is."""
    return {platform: family for family, entry in doc["families"].items() for platform in entry["packages"]}


def paths(doc: dict, family: str) -> list[str]:
    """What `family` is built from: the shared paths, the desktops' where it is one, its own."""
    entry = doc["families"].get(family)
    if entry is None:
        raise FamilyError(f"`{family}` is no app family; {FILE} names {', '.join(sorted(doc['families']))}")
    return doc["shared"] + (doc["desktops"] if entry.get("desktop") else []) + entry["paths"]


def version(family: str, root: pathlib.Path = ROOT, commit: str = "HEAD") -> str:
    doc = families(root, commit)
    counted = paths(doc, family)
    major = _git(root, "show", f"{commit}:VERSION").strip()
    if not re.fullmatch(r"[0-9]+", major):
        raise FamilyError(f"VERSION must contain the major alone, got: {major!r}")
    if _git(root, "rev-parse", "--is-shallow-repository") != "false":
        raise FamilyError("shallow checkout: the minor counts commits since VERSION last changed and needs the full history")
    base = _git(root, "log", "-1", "--format=%H", commit, "--", "VERSION")
    if not base:
        raise FamilyError("no commit touches VERSION, so there is no point to count the minor from")
    spec = [f":(top,literal){p}" for p in counted] + [f":(top,exclude,glob){p}" for p in doc["exclude"]]
    return f"{major}.{_git(root, 'rev-list', '--count', '--full-history', f'{base}..{commit}', '--', *spec)}"


MAJOR_STEP = 1_000_000


def build_number(version_: str) -> int:
    """`<major>.<minor>` as one rising integer, `major × 1 000 000 + minor` (ADR 0164 decision 3)."""
    major, minor = (int(x) for x in version_.split("."))
    if minor >= MAJOR_STEP:
        raise FamilyError(f"the minor {minor} reaches {MAJOR_STEP:,}: its build number would be the next major's")
    return major * MAJOR_STEP + minor


def last_release(family: str, major: int, tags: list[str]) -> str | None:
    """The newest `<family>-v<major>.<minor>` among `tags`."""
    found = [(int(m.group(3)), t) for t in tags if (m := TAG.match(t)) and m.group(1) == family and int(m.group(2)) == major]
    return max(found)[1] if found else None


def newer(family: str, candidate: str, tags: list[str]) -> None:
    """Refused unless `candidate` is above every release of its family and major."""
    major, minor = (int(x) for x in candidate.split("."))
    last = last_release(family, major, tags)
    if last is not None and int(last.rsplit(".", 1)[1]) >= minor:
        raise FamilyError(f"{family} {candidate} is not newer than its last release `{last}`: nothing of it changed "
                          f"since, or a path moved or left {FILE} and took its commits out of the count")


def packages(family: str, root: pathlib.Path = ROOT, commit: str = "HEAD", store: bool | None = None) -> dict[str, tuple[str, str]]:
    """Per staging platform, the file's name at this version and its media type: every package, only those a store alone
    gets (`store=True`), or only those a release carries (`store=False`)."""
    entry = families(root, commit)["families"].get(family)
    if entry is None:
        raise FamilyError(f"`{family}` is no app family of {FILE}")
    wanted = {k: p for k, p in entry["packages"].items() if store is None or bool(p.get("store")) == store}
    if not wanted:
        return {}
    v = version(family, root, commit)
    return {platform: (p["file"].replace("{version}", v), p["media"]) for platform, p in wanted.items()}


# One constant per line and language; the values hold nothing a string literal would have to escape (checked below).
STAMPS = {
    ".kt": ("package me.raddatz.veyq.mobile.android\n\ninternal object BuildStamp {{\n{0}}}\n", '    const val {0} = "{1}"\n'),
    ".swift": ("enum BuildStamp {{\n{0}}}\n", '    static let {0} = "{1}"\n'),
    ".rs": ("{0}", 'pub const {0}: &str = "{1}";\n'),
    ".cs": ("namespace Veyq;\n\ninternal static class BuildStamp\n{{\n{0}}}\n", '    internal const string {0} = "{1}";\n'),
}


def stamp(family: str, suffix: str, release: bool, root: pathlib.Path = ROOT) -> str:
    if suffix not in STAMPS:
        raise FamilyError(f"`{suffix}` is no language a stamp is written in ({', '.join(STAMPS)})")
    name = families(root)["families"].get(family, {}).get("name")
    if name is None:
        raise FamilyError(f"`{family}` is no app family of {FILE}")
    values = {"family": name, "release": version(family, root) if release else "dev",
              "commit": _git(root, "rev-parse", "HEAD")[:12]}
    whole, line = STAMPS[suffix]
    cased = {".swift": str.lower, ".cs": str.capitalize}.get(suffix, str.upper)
    for value in values.values():
        if not re.fullmatch(r"[A-Za-z0-9. ]+", value):
            raise FamilyError(f"`{value}` cannot stand in a constant")
    head = f"// Generated by scripts/app_family.py (ADR 0165): the build *About veyq* names. Never edit.\n"
    return head + whole.format("".join(line.format(cased(key), value) for key, value in values.items()))


def main() -> int:
    parser = argparse.ArgumentParser(description="An app family's version and packages, from the tree (ADR 0165).")
    sub = parser.add_subparsers(dest="verb", required=True)
    for verb in ("version", "build-number", "packages"):
        p = sub.add_parser(verb)
        p.add_argument("family")
        p.add_argument("--commit", default="HEAD")
    sub.add_parser("stage").add_argument("--commit", default="HEAD")
    s = sub.add_parser("stamp")
    s.add_argument("family")
    s.add_argument("--release", action="store_true")
    s.add_argument("files", nargs="+", type=pathlib.Path)
    args = parser.parse_args()
    try:
        if args.verb == "stamp":
            for file in args.files:
                text = stamp(args.family, file.suffix, args.release)
                if not file.is_file() or file.read_text(encoding="utf-8") != text:
                    file.parent.mkdir(parents=True, exist_ok=True)
                    file.write_text(text, encoding="utf-8")
        elif args.verb == "version":
            print(version(args.family, commit=args.commit))
        elif args.verb == "build-number":
            print(build_number(version(args.family, commit=args.commit)))
        else:
            stage = args.verb == "stage"
            for family in sorted(families(commit=args.commit)["families"]) if stage else [args.family]:
                for platform, (file, media) in packages(family, commit=args.commit).items():
                    print(*([platform, version(family, commit=args.commit)] if stage else [platform]), file, media)
    except FamilyError as e:
        print(f"app family: {e}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
