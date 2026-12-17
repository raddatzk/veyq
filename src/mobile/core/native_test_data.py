"""The repository files the core's native test binaries read, for a host that is handed the binaries and not the tree:
`linux/run.py test` mounts them into its container, `windows/run.py test` copies them to the Windows host.

A test reads them through `readRepoFile` (`:testing`) at their repository path, so the paths are in the tests' own
sources: every string literal of a source set Linux or Windows compiles that names a tracked file, or the directory a
literal's `$name` is filled in below. The lists the two scripts kept by hand missed ten of them when the tests first ran
on GitHub (2026-12-16); Gradle's own runs read the whole tree and showed nothing.

Does not prove: a path a test puts together from more than one literal is not found. That test is red on "cannot read".
"""
from __future__ import annotations

import re
import subprocess
from pathlib import Path, PurePosixPath

# The test source sets, and `:testing`'s main ones, that no Linux or Windows binary holds.
_OTHERS = ("jvm", "js", "apple", "macos", "ios", "tvos", "android")
_SOURCE = re.compile(r"src/mobile/(?:.+/src/(\w+)Test|testing/src/(\w+)Main)/.+\.kt")
_LITERAL = re.compile(r'"((?:[^"\\\n]|\\.)*)"')


def paths(root: Path) -> list[str]:
    """Each file or directory, repository-relative with forward slashes, sorted."""
    listed = subprocess.run(["git", "ls-files", "-z"], cwd=root, check=True, capture_output=True).stdout.decode()
    tracked = {f for f in listed.split("\0") if f}
    directories = {str(p) for f in tracked for p in PurePosixPath(f).parents} - {"."}
    found = set()
    for file in tracked:
        source = _SOURCE.fullmatch(file)
        if not source or (source[1] or source[2]).startswith(_OTHERS):
            continue
        for literal in _LITERAL.findall((root / file).read_text(encoding="utf-8")):
            path, template, _ = literal.partition("$")
            if template:
                path = path.rpartition("/")[0]
            if "/" in path and (path in tracked or (template and path in directories)):
                found.add(path)
    if not found:
        raise SystemExit("native_test_data: the tests name no repository file, so the sources moved")
    return sorted(found)


def files(root: Path) -> list[Path]:
    """[paths] with each directory as the files in it."""
    return [f for p in paths(root) for f in (sorted(x for x in (root / p).iterdir() if x.is_file())
                                             if (root / p).is_dir() else [root / p])]
