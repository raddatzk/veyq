#!/usr/bin/env python3
"""Offline self-test of `scripts/app_family.py`: what moves which family's version, over a throwaway git history
(ADR 0165 decision 3). `checks.yml`'s `guards` job runs it.

    python3 scripts/app_family_selftest.py
"""
from __future__ import annotations

import json
import os
import pathlib
import subprocess
import sys
import tempfile

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import app_family as af  # noqa: E402

failures: list[str] = []
ALL = ("android", "apple", "linux", "windows")


def expect(what: str, got: object, want: object) -> None:
    if got != want:
        failures.append(f"{what}: {got!r}, expected {want!r}")


def refused(what: str, call, says: str) -> None:
    try:
        got = call()
    except af.FamilyError as e:
        if says not in str(e):
            failures.append(f"{what}: refused with {str(e)!r}, which does not say {says!r}")
        return
    failures.append(f"{what}: not refused, gave {got!r}")


def git(root: pathlib.Path, *args: str) -> str:
    env = {**os.environ, "GIT_CONFIG_GLOBAL": os.devnull, "GIT_CONFIG_SYSTEM": os.devnull}
    return subprocess.run(["git", "-c", "user.name=t", "-c", "user.email=t@example.invalid", "-c", "commit.gpgsign=false", *args],
                          cwd=root, check=True, capture_output=True, text=True, env=env).stdout.strip()


def commit(root: pathlib.Path, *files: str) -> str:
    for f in files:
        (root / f).parent.mkdir(parents=True, exist_ok=True)
        with (root / f).open("a", encoding="utf-8") as out:
            out.write("x\n")
    git(root, "add", "-A")
    git(root, "commit", "-q", "-m", "c")
    return git(root, "rev-parse", "HEAD")


def counts(root: pathlib.Path, at: str = "HEAD") -> dict[str, int]:
    return {f: int(af.version(f, root, at).split(".")[1]) for f in ALL}


with tempfile.TemporaryDirectory() as tmp:
    root = pathlib.Path(tmp) / "repo"
    root.mkdir()
    git(root, "init", "-q", "-b", "main")
    (root / af.FILE).parent.mkdir(parents=True)
    # the tree's own file: what is proven is its paths, not a copy's
    (root / af.FILE).write_text((af.ROOT / af.FILE).read_text(encoding="utf-8"), encoding="utf-8")
    commit(root, "src/mobile/core/src/commonMain/a.kt")
    refused("no VERSION in the tree", lambda: af.version("linux", root), "failed")
    (root / "VERSION").write_text("1\n")
    first = commit(root, "README.md")
    expect("at the commit of VERSION", af.version("linux", root), "1.0")

    was = counts(root)
    for what, files, moved in (
        ("one family's directory", ["src/mobile/linux/src/main.rs"], {"linux"}),
        ("Android's", ["src/mobile/android/src/main/kotlin/a.kt"], {"android"}),
        ("the core", ["src/mobile/core/src/commonMain/a.kt"], set(ALL)),
        ("an application's module", ["src/mobile/apps/depot/src/commonMain/a.kt"], set(ALL)),
        ("the words", ["src/mobile/words/words.json"], set(ALL)),
        ("a spec the apps call", ["contracts/api/content.openapi.yaml"], set(ALL)),
        ("the web's colour roles", ["src/web/src/styles/base.css"], set(ALL)),
        ("the bridge", ["src/mobile/bridge/bridge.h"], {"linux", "windows"}),
        ("a spec no app calls", ["contracts/api/operator.openapi.yaml"], set()),
        ("the backend", ["src/backend/a.kt"], set()),
        ("prose beside an app", ["src/mobile/linux/README.md", "src/mobile/CLAUDE.md"], set()),
        ("a core test", ["src/mobile/core/src/commonTest/kotlin/aTest.kt"], set()),
        ("the test support", ["src/mobile/testing/src/commonMain/a.kt"], set()),
        ("prose and code together", ["docs/a.md", "src/mobile/windows/a.cs"], {"windows"}),
    ):
        commit(root, *files)
        now = counts(root)
        expect(f"a commit in {what}", {f for f in ALL if now[f] == was[f] + 1}, moved)
        expect(f"a commit in {what} moves nothing else", {f for f in ALL if now[f] not in (was[f], was[f] + 1)}, set())
        was = now
    tip = git(root, "rev-parse", "HEAD")
    expect("an older commit's version", af.version("linux", root, first), "1.0")

    # a merge whose result equals one side: git's default walk leaves the other side out, and the count would fall
    git(root, "checkout", "-q", "-b", "side", first)
    commit(root, "src/mobile/linux/side.rs")
    git(root, "checkout", "-q", "main")
    git(root, "merge", "-q", "--no-commit", "--no-ff", "side")
    git(root, "rm", "-q", "-f", "src/mobile/linux/side.rs")
    git(root, "commit", "-q", "-m", "merge, the side's change dropped")
    if counts(root)["linux"] < was["linux"] or counts(root)["linux"] < counts(root, "side")["linux"]:
        failures.append(f"a merge lowered the count: {counts(root)['linux']}, {was['linux']} before it")

    # a path that leaves the file takes its commits with it, and a release refuses the lower number
    before = af.version("linux", root)
    doc = json.loads((root / af.FILE).read_text(encoding="utf-8"))
    doc["shared"].remove("src/mobile/core")
    (root / af.FILE).write_text(json.dumps(doc), encoding="utf-8")
    commit(root)
    after = af.version("linux", root)
    if int(after.split(".")[1]) >= int(before.split(".")[1]):
        failures.append(f"dropping a path did not lower the count ({before} → {after}), so this case proves nothing")
    refused("a fallen count", lambda: af.newer("linux", after, [f"linux-v{before}"]), "not newer")
    expect("a past commit keeps its own paths", af.version("linux", root, tip), f"1.{was['linux']}")

    git(root, "clone", "-q", "--depth", "1", f"file://{root}", str(pathlib.Path(tmp) / "shallow"))
    refused("a shallow checkout", lambda: af.version("linux", pathlib.Path(tmp) / "shallow"), "shallow")
    refused("an unknown family", lambda: af.version("bsd", root), "no app family")

    # a new major starts every family anew
    (root / "VERSION").write_text("2\n")
    commit(root)
    expect("a new major", af.version("windows", root), "2.0")

    for suffix, says in ((".kt", 'const val RELEASE = "dev"'), (".swift", 'static let release = "dev"'),
                         (".rs", 'pub const RELEASE: &str = "dev";'), (".cs", 'internal const string Release = "dev";')):
        dev, built = af.stamp("linux", suffix, False, root), af.stamp("linux", suffix, True, root)
        if says not in dev or built != dev.replace('"dev"', '"2.0"') or git(root, "rev-parse", "HEAD")[:12] not in dev:
            failures.append(f"the {suffix} stamp is {dev!r} and {built!r}")
    refused("a stamp in an unknown language", lambda: af.stamp("linux", ".py", False, root), "no language")

    files = {p: f for p, (f, _) in af.packages("linux", root).items()}
    expect("the packages' names", files, {"flatpak-x86_64": "veyq-2.0-x86_64.flatpak", "flatpak-aarch64": "veyq-2.0-aarch64.flatpak"})
    doc = json.loads((root / af.FILE).read_text(encoding="utf-8"))
    doc["families"]["apple"]["packages"] = {}
    (root / af.FILE).write_text(json.dumps(doc), encoding="utf-8")
    commit(root)
    expect("a family without packages", af.packages("apple", root), {})

TAGS = ["v1.500", "linux-v1.87", "linux-v1.9", "linux-v2.1", "android-v1.300", "snapshot-1.400", "linux-v1.087"]
expect("the last release", af.last_release("linux", 1, TAGS), "linux-v1.87")
expect("no release yet", af.last_release("windows", 1, TAGS), None)
af.newer("linux", "1.88", TAGS)
af.newer("windows", "1.1", TAGS)
refused("the same version again", lambda: af.newer("linux", "1.87", TAGS), "linux-v1.87")
refused("an older one, by number and not by text", lambda: af.newer("linux", "1.10", TAGS), "linux-v1.87")

expect("a build number", af.build_number("1.87"), 1_000_087)
expect("a new major's build number is above the old one's", af.build_number("2.0") > af.build_number("1.999999"), True)
refused("a minor of a million", lambda: af.build_number("1.1000000"), "next major")

if failures:
    print("APP FAMILY SELF-TEST FAILED:")
    for f in failures:
        print("  -", f)
    sys.exit(1)
print("app family self-test OK")
