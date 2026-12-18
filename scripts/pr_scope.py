#!/usr/bin/env python3
"""Which job groups of Checks a pull request's change can reach (ADR 0091 decision 2, amended 2026-12-18).

A pull request runs the native apps' jobs (the jobs that `need` checks.yml's `changes`, and those after them: the Kotlin core's tests on every platform, the
desktop inputs and icons, the Flatpak, MSIX, DMG and APK) only when a changed path can reach them. A push to `main` or
`release/<major>.x` runs them always: the workflow does not call this script on a push, and the gate accepts them
skipped on a pull request alone, so a snapshot never skips one.

**The rule, and why it is a deny-list.** A path reaches the apps unless it lies in `NOT_APPS` and in none of
`APPS_WITHIN`. An unknown path — a new top-level directory, a file at the root this list does not name — therefore
runs the apps: a list that is too short costs runner time, never an escape. Each entry of `NOT_APPS` is a place no
app job reads, measured 2026-12-18 by reading every app job's steps in checks.yml and every path `src/mobile` names
outside itself (`rootDir.resolve("../…")`, `repo_layout`, `veyq.repoRoot`): the apps read `contracts/`, `scripts/`,
`VERSION`, `src/web/` (the theme's `base.css` and brand, the kit and pairing fixtures, `webp-encoder/libwebp.pin`, the
terms template and the sources the parity tests compare), `src/packages/core-js/` and `tests/e2e/fixtures/` — none of
which is listed. A new read of a listed place from `src/mobile` is the one way this rule goes wrong; the push run of
`main`, which skips nothing, then shows it after the merge.

Output, for `$GITHUB_OUTPUT`: `apps=true` or `apps=false`. Any failure (no merge parent, an unparsable diff) prints
`apps=true`: a scope that cannot be read runs everything.

Usage: pr_scope.py [--base REV] [--head REV]  (default `HEAD^1` and `HEAD`: a pull request's merge commit and its base)
"""
from __future__ import annotations  # the repo's scripts run on Python 3.9

import argparse
import subprocess
import sys

# Places no app job reads (see the docstring for how this was measured). A prefix ends in `/` for a directory.
NOT_APPS = (
    "src/backend/",
    "src/admin-web/",
    "src/tools/",
    "src/packages/crypto/",  # the TypeScript suite; the apps' own suite answers to contracts/crypto/vectors
    "infra/",
    "tests/e2e/",
    "tests/fuzz/",
    "docs/",
    "site/",
    "changes/",
    ".github/",
    "package.json",  # the workspace root's; no app job runs pnpm or node
    "pnpm-lock.yaml",
    "pnpm-workspace.yaml",
    "src/web/package.json",
    "src/packages/core-js/package.json",  # the apps read core-js's `dist/`, which their own Gradle build writes
    "renovate.json5",  # what Renovate proposes, not what any job builds
)
# Inside a NOT_APPS place, what the apps do read.
APPS_WITHIN = (
    ".github/workflows/checks.yml",  # the app jobs themselves
    "tests/e2e/fixtures/",  # read by the core's parity tests
)


def _under(path: str, prefixes: tuple[str, ...]) -> bool:
    return any(path == p or (p.endswith("/") and path.startswith(p)) for p in prefixes)


def reaches_apps(path: str) -> bool:
    if _under(path, APPS_WITHIN):
        return True
    name = path.rsplit("/", 1)[-1]
    if ("/" not in path and path.endswith(".md")) or name in ("CLAUDE.md", "README.md"):
        return False  # the root's docs, and every directory's working notes: no build reads them
    return not _under(path, NOT_APPS)


def changed(base: str, head: str) -> list[str]:
    out = subprocess.run(["git", "diff", "--name-only", "--no-renames", base, head],
                         check=True, capture_output=True, text=True).stdout
    return [line for line in out.splitlines() if line.strip()]


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("--base", default="HEAD^1")
    parser.add_argument("--head", default="HEAD")
    args = parser.parse_args()
    try:
        paths = changed(args.base, args.head)
    except (subprocess.CalledProcessError, OSError) as e:
        print(f"pr_scope: the change could not be read ({e}); every group runs", file=sys.stderr)
        print("apps=true")
        return 0
    reaching = [p for p in paths if reaches_apps(p)]
    print(f"pr_scope: {len(paths)} changed paths, {len(reaching)} reach the apps"
          + (f" (first: {reaching[0]})" if reaching else ""), file=sys.stderr)
    # An empty diff is no evidence of an empty change: run everything.
    print(f"apps={'true' if reaching or not paths else 'false'}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
