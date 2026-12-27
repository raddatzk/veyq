#!/usr/bin/env python3
"""Which snapshot's iPhone and iPad app goes to TestFlight (ADR 0164 decision 6). `.github/workflows/testflight.yml` runs it.

    python3 scripts/testflight.py check --ref main --repository <owner/repo> --registry ghcr.io/<owner>

It takes the newest snapshot of `main`: the highest `snapshot-<major>.<minor>` or `v<major>.<minor>` tag of VERSION's major
(a release removes its snapshot's tag). Refused unless the run is on `main` (a store takes no older major's fix, ADR 0164
decision 3), that commit is on it, its families' file has the store package, and the package is the snapshot's as an app
release's is (`app_release.snapshot_package`: the file, the commit, the snapshot's signature, so what Checks tested). It
writes the job's outputs: version, commit, digest, file.

A build number App Store Connect already has is refused there. `scripts/testflight_selftest.py` drives the refusals.
"""
from __future__ import annotations

import argparse
import pathlib
import re
import sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import app_family  # noqa: E402 - the count, the packages
import app_release  # noqa: E402 - the host, the check of a snapshot's package
import promote  # noqa: E402 - the refusal, the job's outputs
import snapshot  # noqa: E402 - the package's name

FAMILY, PLATFORM = "apple", "ios"
TAG = re.compile(r"^(?:snapshot-|v)(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$")
Refused = promote.Refused


def newest(tags: list[str], major: int) -> str:
    found = [(int(m.group(2)), t) for t in tags if (m := TAG.match(t)) and int(m.group(1)) == major]
    if not found:
        raise Refused(f"major {major} has no snapshot: run Publish first")
    return max(found)[1]


def check(host, *, ref: str, repository: str, registry: str) -> dict[str, str]:
    if ref != "main":
        raise Refused(f"TestFlight takes `main`'s builds, not `{ref}`'s (ADR 0164 decision 3)")
    tag = newest(host.tags(), host.ref_major())
    commit = host.tag_commit(tag)
    if commit is None or not host.is_ancestor(commit):
        raise Refused(f"`{tag}` names {commit}, which is not on `{ref}`")
    file = host.store_packages(commit).get(PLATFORM)
    if file is None:
        raise Refused(f"the newest snapshot, `{tag}`, was made before the iPhone and iPad app was staged: run Publish first")
    at = f"{registry}/{snapshot.APP_PACKAGE}"
    digest, _ = app_release.snapshot_package(host, at=at, commit=commit, platform=PLATFORM, want=file, repository=repository)
    return {"version": host.family_version(FAMILY, commit), "commit": commit, "digest": digest, "file": file}


class Host(app_release.Host):
    def store_packages(self, commit: str) -> dict[str, str]:
        return {p: file for p, (file, _) in app_family.packages(FAMILY, app_release.ROOT, commit, store=True).items()}


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    c = parser.add_subparsers(dest="command", required=True).add_parser("check")
    for name in ("--ref", "--repository", "--registry"):
        c.add_argument(name, required=True)
    args = parser.parse_args()
    host = Host(args.registry)
    try:
        plan = check(host, ref=args.ref, repository=args.repository, registry=args.registry)
    except (Refused, app_family.FamilyError) as e:
        print(f"testflight: REFUSED — {e}", file=sys.stderr)
        return 1
    finally:
        host.close()
    print(f"testflight: {plan['file']} of {plan['commit']} ({plan['digest']})")
    promote.write_output(**plan)
    return 0


if __name__ == "__main__":
    sys.exit(main())
