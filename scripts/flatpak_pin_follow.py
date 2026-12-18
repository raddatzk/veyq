#!/usr/bin/env python3
"""The Flatpak runtimes' pins follow Flathub (ADR 0158 decision 1, ADR 0139 decision 2): their one updater.

`src/mobile/linux/flatpak/runtime.pins` names a Flathub commit per ref and architecture. Renovate proposes a newer
version, and a commit has no order to be newer in (ADR 0158 decision 1 says why no custom datasource stands in), so
`.github/workflows/flatpak-runtime-follow.yml` runs this on Saturday after Renovate, and
`scripts/pin_inventory.py` counts a line of the file as reached because a scheduled workflow runs `follow` and `follow`
reads that file (`PINS` below). Standard library only; no language model anywhere.

  1. **follow** — runs `src/mobile/linux/run.py runtime-heads` (Flathub's current commit of every ref the file names,
     read by `flatpak remote-info --show-commit` in the builder image) and writes each commit that moved into the file,
     with the header's read date (`# Read with … on <YYYY-MM-DD>`); a pin Flathub still serves is left byte for byte,
     and with nothing moved the file is not written at all. Only the commit moves: the branch (`51`, `26.08`) is the
     manifest's `runtime-version` and a person's bump (ADR 0139 decision 2). Prints `moved=true|false` alone on stdout,
     for `$GITHUB_OUTPUT`; everything else (run.py's, Docker's, what moved) goes to stderr.
  2. **accept --pins FILE** — the writing jobs' check of what the read-only job uploaded (the workflow's `copy` and
     `propose`): FILE must be the tree's file with only commits and the read date moved — the same lines in the same
     order, each pin line naming the same ref at a 64-hex commit, every comment otherwise unchanged. Then it is written
     over the tree's file. With `--message OUT` it writes the commit message, which is also the pull request's body:
     one line per moved ref. Prints `moved=true|false` as `follow` does.

**What makes it refuse** (exit 1, nothing written), each a case in `flatpak_pin_follow_selftest.py`: run.py's read
failing (Flathub unreachable, a ref it does not serve: run.py exits 1 and writes nothing); an answer that names a ref
twice, misses a ref the file pins or names one it does not, or carries anything but one 64-hex commit; a pin line that
is no `<id>/<arch>/<branch> <64 hex>`, or a ref pinned twice; a header with no read-date line or two; and in `accept`,
a file whose lines differ from the tree's in anything but a commit or the read date.

**Its limits — what a green run does NOT prove.** The commit is Flathub's word, read from a summary that the key in
`flathub.flatpakrepo` verifies — flatpak's check, not one of ours; a compromised Flathub signing key would hand us its
commit (a person's machine trusts the same key). A build verifies a ref's whole content against the commit
(`run.py`'s `install_runtime`), so a wrong commit can only fail a build, never change what one contains. `accept`
cannot ask Flathub again: it holds the upload's shape, not its truth, and trusts the read-only job of the same run,
which ran this file from the default branch. A new branch (GNOME 52, Freedesktop 27.08) is not looked for: moving to
it is a person's decision, when 51 nears its end of life.

    python3 scripts/flatpak_pin_follow.py [--root DIR] follow [--heads FILE]
    python3 scripts/flatpak_pin_follow.py [--root DIR] accept --pins FILE [--message OUT]

`--root` (default: this repository) is the tree to read and write. `--heads` takes run.py's answer from a file instead
of running it.
"""
from __future__ import annotations  # the repo's scripts run on Python 3.9

import argparse
import datetime
import pathlib
import re
import subprocess
import sys
import tempfile

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import repo_layout  # noqa: E402

# The one file this follow moves; scripts/pin_inventory.py asks for it.
PINS = repo_layout.rel(repo_layout.MOBILE_LINUX / "flatpak/runtime.pins")
RUN_PY = repo_layout.MOBILE_LINUX / "run.py"

PIN_LINE = re.compile(r"(?P<ref>[A-Za-z0-9_.-]+/[a-z0-9_]+/[A-Za-z0-9_.-]+) (?P<commit>[0-9a-f]{64})")
READ_LINE = re.compile(r"(?P<head># Read with .* on )(?P<date>\d{4}-\d{2}-\d{2})(?P<tail>\b.*)")
HEX64 = re.compile(r"[0-9a-f]{64}")


class Refusal(Exception):
    pass


def pin_lines(text: str) -> dict[int, tuple[str, str]]:
    """Line index → (ref, commit) of every pin line; refuses a line that is neither a comment, blank nor a pin."""
    pins: dict[int, tuple[str, str]] = {}
    seen: set[str] = set()
    for index, line in enumerate(text.splitlines()):
        if not line.strip() or line.startswith("#"):
            continue
        m = PIN_LINE.fullmatch(line)
        if not m:
            raise Refusal(f"{PINS}:{index + 1}: `{line}` is not `<id>/<arch>/<branch> <64-hex commit>`")
        if m["ref"] in seen:
            raise Refusal(f"{PINS}:{index + 1}: {m['ref']} is pinned twice")
        seen.add(m["ref"])
        pins[index] = (m["ref"], m["commit"])
    if not pins:
        raise Refusal(f"{PINS} pins nothing")
    return pins


def read_line(lines: list[str]) -> int:
    found = [i for i, line in enumerate(lines) if READ_LINE.fullmatch(line)]
    if len(found) != 1:
        raise Refusal(f"{PINS}: expected one `# Read with … on <YYYY-MM-DD>…` line, found {len(found)}")
    return found[0]


def parse_heads(text: str) -> dict[str, str]:
    heads: dict[str, str] = {}
    for line in text.splitlines():
        ref, _, commit = line.partition(" ")
        if ref in heads:
            raise Refusal(f"Flathub's answer names {ref} twice")
        if not HEX64.fullmatch(commit):
            raise Refusal(f"Flathub's answer `{line}` is no `<ref> <64-hex commit>`")
        heads[ref] = commit
    return heads


def followed(text: str, heads: dict[str, str], today: str) -> tuple[str, list[tuple[str, str, str]]]:
    """[text] with every pin moved to [heads]' commit, and the moves. A [text] whose pins all match comes back as it is."""
    pins = pin_lines(text)
    lines = text.splitlines()
    dated = read_line(lines)
    pinned = {ref for ref, _ in pins.values()}
    if set(heads) != pinned:
        missing, extra = sorted(pinned - set(heads)), sorted(set(heads) - pinned)
        raise Refusal(f"Flathub's answer misses {missing} and names {extra}: the read is not the file's refs")
    moves = []
    for index, (ref, commit) in pins.items():
        if heads[ref] != commit:
            moves.append((ref, commit, heads[ref]))
            lines[index] = f"{ref} {heads[ref]}"
    if not moves:
        return text, []
    m = READ_LINE.fullmatch(lines[dated])
    lines[dated] = f"{m['head']}{today}{m['tail']}"
    return "\n".join(lines) + ("\n" if text.endswith("\n") else ""), moves


def accepted(base: str, proposed: str) -> list[tuple[str, str, str]]:
    """The moves [proposed] makes over [base]; refuses any other difference."""
    pin_lines(proposed)  # its own form first
    old, new = base.splitlines(), proposed.splitlines()
    if len(old) != len(new) or base.endswith("\n") != proposed.endswith("\n"):
        raise Refusal("the proposed pins add or drop a line")
    read_line(new)
    moves = []
    for number, (a, b) in enumerate(zip(old, new), 1):
        if a == b:
            continue
        pa, pb = PIN_LINE.fullmatch(a), PIN_LINE.fullmatch(b)
        if pa and pb and pa["ref"] == pb["ref"]:
            moves.append((pa["ref"], pa["commit"], pb["commit"]))
            continue
        ra, rb = READ_LINE.fullmatch(a), READ_LINE.fullmatch(b)
        if ra and rb and (ra["head"], ra["tail"]) == (rb["head"], rb["tail"]):
            try:
                datetime.date.fromisoformat(rb["date"])
            except ValueError:
                raise Refusal(f"line {number}: `{rb['date']}` is no date") from None
            continue
        raise Refusal(f"line {number}: `{b}` differs from `{a}` in more than a commit or the read date")
    return moves


def message(moves: list[tuple[str, str, str]]) -> str:
    lines = [
        "chore(deps): move the Flatpak runtimes to Flathub's current commits",
        "",
        f"{PINS}, read by scripts/flatpak_pin_follow.py (flatpak-runtime-follow.yml); the moved commits are",
        "already in our copy (flatpak-runtime.yml), so this pull request's `flatpak` jobs build from it.",
        "",
    ]
    lines += [f"- {ref}: {old[:12]} -> {new[:12]}" for ref, old, new in moves]
    return "\n".join(lines) + "\n"


def run_heads(root: pathlib.Path) -> str:
    with tempfile.TemporaryDirectory() as tmp:
        out = pathlib.Path(tmp, "heads")
        # run.py's own output (Docker's build) goes to stderr: stdout is `moved=` alone
        code = subprocess.run([sys.executable, str(RUN_PY), "runtime-heads", "--pins", str(root / PINS), "--out", str(out)],
                              stdout=sys.stderr).returncode
        if code or not out.is_file():
            raise Refusal(f"run.py runtime-heads failed (exit {code}): Flathub's commits were not read, nothing written")
        return out.read_text()


def say(moves: list[tuple[str, str, str]]) -> None:
    for ref, old, new in moves:
        print(f"flatpak_pin_follow: {ref} {old} -> {new}", file=sys.stderr)
    if not moves:
        print(f"flatpak_pin_follow: every pin of {PINS} is Flathub's current commit", file=sys.stderr)
    print(f"moved={'true' if moves else 'false'}")


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__.split("\n", 1)[0])
    parser.add_argument("--root", type=pathlib.Path, default=repo_layout.ROOT)
    verbs = parser.add_subparsers(dest="verb", required=True)
    f = verbs.add_parser("follow", help="move each pin to Flathub's current commit")
    f.add_argument("--heads", type=pathlib.Path, help="run.py runtime-heads' answer, instead of running it")
    a = verbs.add_parser("accept", help="check an uploaded pin file against the tree's and write it")
    a.add_argument("--pins", type=pathlib.Path, required=True)
    a.add_argument("--message", type=pathlib.Path, help="write the commit message here")
    args = parser.parse_args(argv)
    target = args.root / PINS
    try:
        base = target.read_text()
        if args.verb == "follow":
            heads = parse_heads(args.heads.read_text() if args.heads else run_heads(args.root))
            text, moves = followed(base, heads, datetime.datetime.now(datetime.timezone.utc).date().isoformat())
        else:
            text = args.pins.read_text()
            moves = accepted(base, text)
            if args.message:
                args.message.write_text(message(moves))
    except (Refusal, OSError) as refusal:
        print(f"flatpak_pin_follow: refused: {refusal}", file=sys.stderr)
        return 1
    if moves:
        target.write_text(text)
    say(moves)
    return 0


if __name__ == "__main__":
    sys.exit(main())
