#!/usr/bin/env python3
"""Self-test of what goes to TestFlight (`scripts/testflight.py`), offline: a fake git, registry and cosign, one world that
holds and one forged per refusal. `testflight.yml`'s `check` job and `checks.yml`'s `guards` job run it."""
from __future__ import annotations

import json
import pathlib
import re
import sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import promote  # noqa: E402
import snapshot  # noqa: E402
import testflight as tf  # noqa: E402

REG, REPO, NEW, OLD = "ghcr.io/o", "o/veyq", "c" * 40, "d" * 40
AT = f"{REG}/{snapshot.APP_PACKAGE}"
FILE = "veyq-1.40-ios.ipa"
failures: list[str] = []


class World:
    def __init__(self, commit: str = NEW, title: str = FILE, signed: bool = True):
        self.commits = {"snapshot-1.9": OLD, "v1.12": OLD, "snapshot-1.100": NEW, "snapshot-2.300": OLD}
        self.major, self.ancestor, self.files, self.signed = 1, True, {"ios": FILE}, signed
        self.registry = {f"{AT}:sha-{NEW}-ios": json.dumps({
            "artifactType": snapshot.APP_ARTIFACT_TYPE, "annotations": {"org.opencontainers.image.revision": f"sha-{commit}"},
            "layers": [{"digest": "sha256:1", "annotations": {"org.opencontainers.image.title": title}}]})}

    def tags(self): return [*self.commits, "linux-v1.999", "snapshot-1.x"]
    def ref_major(self): return self.major
    def tag_commit(self, tag): return self.commits.get(tag)
    def is_ancestor(self, commit): return self.ancestor
    def store_packages(self, commit): return self.files if commit == NEW else {}
    def family_version(self, family, commit): return "1.40"
    def inspect(self, ref): return self.registry.get(ref)

    def verify_signature(self, ref, identity):
        return self.signed and bool(re.search(identity, f"https://github.com/{REPO}/.github/workflows/publish.yml@refs/heads/main"))


def run(world: World, ref: str = "main") -> dict:
    return tf.check(world, ref=ref, repository=REPO, registry=REG)


def refuses(what: str, world: World, says: str, ref: str = "main") -> None:
    try:
        failures.append(f"{what}: not refused, gave {run(world, ref)}")
    except promote.Refused as e:
        if says not in str(e):
            failures.append(f"{what}: refused with {str(e)!r}, which does not say {says!r}")


good = World()
if run(good) != {"version": "1.40", "commit": NEW, "file": FILE, "digest": promote.digest_of(good.registry[f"{AT}:sha-{NEW}-ios"])}:
    failures.append(f"the plan is {run(good)}")
w = World(); w.commits["v1.100"] = w.commits.pop("snapshot-1.100")
run(w)  # released since: its snapshot tag is gone
refuses("a release branch", World(), "not `release/1.x`'s", ref="release/1.x")
w = World(); w.major = 3
refuses("no snapshot", w, "has no snapshot")
w = World(); w.ancestor = False
refuses("another branch's snapshot", w, "not on `main`")
w = World(); del w.commits["snapshot-1.100"]
refuses("a snapshot from before the package", w, "made before")
w = World(); w.registry.clear()
refuses("no package", w, "does not exist")
refuses("another file", World(title="veyq-1.39-ios.ipa"), "carrying")
refuses("another commit's package", World(commit=OLD), "was made from")
refuses("an unsigned package", World(signed=False), "does not verify as a snapshot")

if failures:
    print("TESTFLIGHT SELF-TEST FAILED:", *failures, sep="\n  - ")
    sys.exit(1)
print("testflight self-test OK: the newest snapshot of main, each refusal named")
