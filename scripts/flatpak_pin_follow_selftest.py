#!/usr/bin/env python3
"""Offline self-test of flatpak_pin_follow.py: synthetic pin files, and Flathub played by a fake `docker` on PATH.

    python3 scripts/flatpak_pin_follow_selftest.py

What it holds, each a case below:
  - `follow` through the real `run.py runtime-heads`, Flathub played by a fake `docker` that answers as `flatpak
    remote-info` does: a stale pin is moved, and only it, with the read date; a file whose every pin is current is left
    byte for byte (not even written) and says `moved=false`;
  - an unreachable Flathub (the fake's `docker run` failing as flatpak does without a network), a ref Flathub does not
    serve, and an answer that is no 64-hex commit are each RED with the file untouched and no `moved=` line — run.py
    refuses first, and the follow refuses a run.py that failed;
  - an answer read from a file that misses a ref, names one too many, names one twice or carries no commit is RED;
  - a pin file with a malformed line, a ref pinned twice, no read-date line or two is RED;
  - `accept`: the follow's own output is taken, with its moves and the message; a moved branch, an added, dropped or
    reordered line, a changed comment, a commit that is no 64 hex and a read date that is no date are each RED with the
    tree's file untouched;
  - this repository's own `runtime.pins` parses as the follow reads it, so a header edit cannot leave the follow dead.
"""
from __future__ import annotations  # the repo's scripts run on Python 3.9

import datetime
import os
import pathlib
import subprocess
import sys
import tempfile

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import flatpak_pin_follow as follow  # noqa: E402

FOLLOW = pathlib.Path(follow.__file__).resolve()
A, B, C, D, E = ("a" * 64, "b" * 64, "c" * 64, "d" * 64, "e" * 64)
TODAY = datetime.datetime.now(datetime.timezone.utc).date().isoformat()

PINS = f"""\
# The Flathub commits (a comment the follow never touches).
# Read with `flatpak remote-info --show-commit` on 2026-12-16. More words.
org.gnome.Platform/aarch64/51 {A}
org.flatpak.Builder/aarch64/stable {B}

org.gnome.Platform/x86_64/51 {C}
"""
CURRENT = {"org.gnome.Platform/aarch64/51": A, "org.flatpak.Builder/aarch64/stable": B, "org.gnome.Platform/x86_64/51": C}

# A `docker` that plays the builder image: `build` succeeds; `run … bash -c <script>` answers each `flatpak remote-info`
# the script asks from FAKE_HEADS (`<ref> <answer>` lines), stopping with flatpak's error at a ref it lacks, or fails
# at once as flatpak does without a network when FAKE_OFFLINE is set.
FAKE_DOCKER = r'''#!/usr/bin/env python3
import os, re, sys
args = sys.argv[1:]
if args[:1] == ["build"]:
    sys.exit(0)
if args[:1] != ["run"]:
    sys.exit(f"fake docker: unexpected {args}")
script = args[-1]
if os.environ.get("FAKE_OFFLINE"):
    print("Error: Can't load uri https://dl.flathub.org/repo/flathub.flatpakrepo: [6] Could not resolve hostname", file=sys.stderr)
    sys.exit(1)
heads = dict(line.split(" ", 1) for line in open(os.environ["FAKE_HEADS"]).read().splitlines() if line)
for arch, ident, branch in re.findall(r"--arch=(\S+) flathub (\S+)//([^)\s]+)\)", script):
    ref = f"{ident}/{arch}/{branch}"
    if ref not in heads:
        print(f"error: Can't find ref {ref}", file=sys.stderr)
        sys.exit(1)
    print(f"{ref} {heads[ref]}")
'''

failures: list[str] = []


def check(label: str, ok: bool, detail: str = "") -> None:
    if not ok:
        failures.append(f"{label}\n{detail}".rstrip())


def tree(tmp: pathlib.Path, text: str = PINS) -> pathlib.Path:
    root = tmp / "tree"
    target = root / follow.PINS
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_text(text)
    return root


def run(root: pathlib.Path, *args: str, env: dict[str, str] | None = None) -> subprocess.CompletedProcess:
    return subprocess.run([sys.executable, str(FOLLOW), "--root", str(root), *args], capture_output=True, text=True,
                          env={**os.environ, **(env or {})})


def played(tmp: pathlib.Path, heads: dict[str, str], offline: bool = False) -> dict[str, str]:
    """The environment that puts the fake docker first on PATH, answering [heads]."""
    bin_dir = tmp / "bin"
    bin_dir.mkdir(exist_ok=True)
    docker = bin_dir / "docker"
    docker.write_text(FAKE_DOCKER)
    docker.chmod(0o755)
    answers = tmp / "answers"
    answers.write_text("".join(f"{ref} {commit}\n" for ref, commit in heads.items()))
    env = {"PATH": f"{bin_dir}{os.pathsep}{os.environ['PATH']}", "FAKE_HEADS": str(answers)}
    if offline:
        env["FAKE_OFFLINE"] = "1"
    return env


def refused(label: str, result: subprocess.CompletedProcess, root: pathlib.Path, before: str, needle: str) -> None:
    after = (root / follow.PINS).read_text()
    check(f"{label}: exit {result.returncode}, expected 1", result.returncode == 1, result.stderr)
    check(f"{label}: the file was written", after == before, after)
    check(f"{label}: a `moved=` line was printed", "moved=" not in result.stdout, result.stdout)
    check(f"{label}: the refusal does not say {needle!r}", needle in result.stderr, result.stderr)


def main() -> int:
    # follow, end to end through run.py and the played Flathub.
    with tempfile.TemporaryDirectory() as tmp:
        tmp = pathlib.Path(tmp)
        root = tree(tmp)
        result = run(root, "follow", env=played(tmp, {**CURRENT, "org.flatpak.Builder/aarch64/stable": D}))
        text = (root / follow.PINS).read_text()
        expected = PINS.replace(B, D).replace("on 2026-12-16.", f"on {TODAY}.")
        check("a stale pin is moved, alone, with the read date", result.returncode == 0 and text == expected,
              f"exit {result.returncode}\n{result.stderr}\n{text}")
        check("a move says moved=true", result.stdout == "moved=true\n", result.stdout)

    with tempfile.TemporaryDirectory() as tmp:
        tmp = pathlib.Path(tmp)
        root = tree(tmp)
        target = root / follow.PINS
        os.utime(target, (0, 0))
        result = run(root, "follow", env=played(tmp, CURRENT))
        check("current pins are left byte for byte, unwritten",
              result.returncode == 0 and target.read_text() == PINS and target.stat().st_mtime == 0,
              f"exit {result.returncode}\n{result.stderr}")
        check("no move says moved=false", result.stdout == "moved=false\n", result.stdout)

    # An unreachable or partial Flathub fails loudly: nothing written.
    for label, heads, offline, needle in (
            ("an unreachable Flathub", CURRENT, True, "runtime-heads failed"),
            ("a ref Flathub does not serve", {k: v for k, v in CURRENT.items() if "Builder" not in k}, False,
             "runtime-heads failed"),
            ("an answer that is no 64-hex commit", {**CURRENT, "org.gnome.Platform/x86_64/51": "c" * 63}, False,
             "runtime-heads failed")):
        with tempfile.TemporaryDirectory() as tmp:
            tmp = pathlib.Path(tmp)
            root = tree(tmp)
            refused(f"{label} is red", run(root, "follow", env=played(tmp, heads, offline)), root, PINS, needle)

    # An answer from a file: every pinned ref, once, with one commit each.
    answers = {
        "an answer missing a ref": [f"org.gnome.Platform/aarch64/51 {A}", f"org.gnome.Platform/x86_64/51 {C}"],
        "an answer naming one ref too many": [*(f"{r} {c}" for r, c in CURRENT.items()), f"org.gnome.Sdk/x86_64/51 {E}"],
        "an answer naming a ref twice": [*(f"{r} {c}" for r, c in CURRENT.items()), f"org.gnome.Platform/x86_64/51 {E}"],
        "an answer with no commit": [f"org.gnome.Platform/aarch64/51 {A}", "org.flatpak.Builder/aarch64/stable",
                                     f"org.gnome.Platform/x86_64/51 {C}"],
        "an empty answer": [],
    }
    for label, lines in answers.items():
        with tempfile.TemporaryDirectory() as tmp:
            tmp = pathlib.Path(tmp)
            root = tree(tmp)
            heads = tmp / "heads"
            heads.write_text("".join(line + "\n" for line in lines))
            refused(f"{label} is red", run(root, "follow", "--heads", str(heads)), root, PINS, "refused")

    # A pin file the follow cannot read as one.
    broken = {
        "a malformed pin line": PINS.replace(f"org.gnome.Platform/x86_64/51 {C}", "org.gnome.Platform/x86_64/51 latest"),
        "a ref pinned twice": PINS + f"org.gnome.Platform/x86_64/51 {E}\n",
        "no read-date line": PINS.replace("# Read with", "# Taken with"),
        "two read-date lines": PINS.replace("# The Flathub", "# Read with it on 2026-01-01.\n# The Flathub"),
    }
    for label, text in broken.items():
        with tempfile.TemporaryDirectory() as tmp:
            tmp = pathlib.Path(tmp)
            root = tree(tmp, text)
            heads = tmp / "heads"
            heads.write_text("".join(f"{r} {E}\n" for r in CURRENT))
            refused(f"{label} is red", run(root, "follow", "--heads", str(heads)), root, text, "refused")

    # accept: the follow's output is taken; anything else it refuses.
    proposed, moves = follow.followed(PINS, {**CURRENT, "org.gnome.Platform/x86_64/51": E}, "2026-12-19")
    with tempfile.TemporaryDirectory() as tmp:
        tmp = pathlib.Path(tmp)
        root = tree(tmp)
        upload, msg = tmp / "upload", tmp / "message"
        upload.write_text(proposed)
        result = run(root, "accept", "--pins", str(upload), "--message", str(msg))
        check("accept takes the follow's own output", result.returncode == 0 and (root / follow.PINS).read_text() == proposed
              and result.stdout == "moved=true\n", f"exit {result.returncode}\n{result.stderr}")
        check("accept's message names each move", msg.is_file() and f"org.gnome.Platform/x86_64/51: {C[:12]} -> {E[:12]}"
              in msg.read_text(), msg.read_text() if msg.is_file() else "no message")
    forged = {
        "a moved branch": proposed.replace("org.gnome.Platform/x86_64/51", "org.gnome.Platform/x86_64/52"),
        "an added line": proposed + f"org.gnome.Sdk/x86_64/51 {E}\n",
        "a dropped line": proposed.replace(f"org.flatpak.Builder/aarch64/stable {B}\n", ""),
        "reordered lines": proposed.replace(f"org.gnome.Platform/aarch64/51 {A}\norg.flatpak.Builder/aarch64/stable {B}",
                                            f"org.flatpak.Builder/aarch64/stable {B}\norg.gnome.Platform/aarch64/51 {A}"),
        "a changed comment": proposed.replace("a comment the follow never touches", "a comment it touched"),
        "a commit that is no 64 hex": proposed.replace(E, "E" * 64),
        "a read date that is no date": proposed.replace("on 2026-12-19.", "on 2026-13-45."),
        "a changed read line beyond its date": proposed.replace("More words.", "Other words."),
    }
    for label, text in forged.items():
        with tempfile.TemporaryDirectory() as tmp:
            tmp = pathlib.Path(tmp)
            root = tree(tmp)
            upload = tmp / "upload"
            upload.write_text(text)
            refused(f"accept refuses {label}", run(root, "accept", "--pins", str(upload)), root, PINS, "refused")

    # This repository's file is one the follow reads.
    real = (follow.repo_layout.ROOT / follow.PINS).read_text()
    try:
        pins = follow.pin_lines(real)
        follow.read_line(real.splitlines())
        same, none = follow.followed(real, dict(pins.values()), TODAY)
        check(f"{follow.PINS} reads back unchanged with its own commits", same == real and not none)
    except follow.Refusal as refusal:
        failures.append(f"{follow.PINS} is no file the follow reads: {refusal}")

    if failures:
        for failure in failures:
            print(f"FAIL {failure}")
        return 1
    print("flatpak_pin_follow_selftest: all cases green")
    return 0


if __name__ == "__main__":
    sys.exit(main())
