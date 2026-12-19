#!/usr/bin/env python3
"""Offline self-test of `rerun_unacquired.py`'s verdict. It runs on the shapes GitHub's API returned on 2026-12-18:
run 50279976774 (main; only `macOS DMG` got no runner) and run 50239004776 (main; a JVM test failed and the Linux job
timed out). It also covers the refusals the verdict must keep: a later attempt, a fork, a branch that moved, and a red
job beside an unacquired one. No network. `checks.yml`'s `guards` job runs it.

    python3 scripts/rerun_unacquired_selftest.py
"""
from __future__ import annotations

import pathlib
import sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import rerun_unacquired as ru  # noqa: E402

failures: list[str] = []
checks = 0

REPO = "raddatzk/veyq"
SHA = "938f45eb3" + "0" * 31
NOT_ACQUIRED = ["The job was not acquired by Runner of type hosted even after multiple attempts",
                "Due to capacity constraints, jobs targeting macOS arm64 runners may experience longer queue times."]


def check(label: str, ok: bool, detail: str = "") -> None:
    global checks
    checks += 1
    if not ok:
        failures.append(f"{label}{': ' + detail if detail else ''}")


def run(**over: object) -> dict:
    base = {"conclusion": "failure", "run_attempt": 1, "head_sha": SHA, "head_branch": "main",
            "head_repository": {"full_name": REPO}}
    return base | over


def job(job_id: int, name: str, conclusion: str, runner: str | None = None) -> dict:
    return {"id": job_id, "name": name, "conclusion": conclusion, "runner_name": runner}


GREEN = [job(1, "Backend checks", "success", "GitHub Actions 12"), job(2, "Pipeline green", "skipped")]
DMG = job(3, "macOS DMG", "cancelled")
NOTES = {3: NOT_ACQUIRED, 4: NOT_ACQUIRED}


def notes(job_id: int) -> list[str]:
    return NOTES.get(job_id, [])


def expect(label: str, want: bool, got: tuple[bool, str], why: str = "") -> None:
    check(label, got[0] is want and why in got[1], f"got {got}")


# --- reruns -------------------------------------------------------------------------------------------------------------
expect("one job GitHub gave no runner is rerun (run 50279976774's shape)", True,
       ru.verdict(REPO, run(), GREEN + [DMG], notes, SHA), "macOS DMG")
GATE_RED = [job(1, "Backend checks", "success", "GitHub Actions 12"), job(2, "Pipeline green", "failure", "GitHub Actions 7")]
expect("the gate, red because a job had no runner, does not stop the rerun (checks.yml since 2026-12-19)", True,
       ru.verdict(REPO, run(), GATE_RED + [DMG], notes, SHA), "macOS DMG")
expect("the gate red alone reruns nothing", False, ru.verdict(REPO, run(), GATE_RED, notes, SHA), "no job")
expect("the gate red beside a red test reruns nothing", False,
       ru.verdict(REPO, run(), GATE_RED + [DMG, job(5, "Backend checks", "failure", "GitHub Actions 3")], notes, SHA),
       "another reason")
sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import snapshot  # noqa: E402 — the gate's name, as the publish reads it
check("the gate's name is the one scripts/snapshot.py reads", ru.GATE_JOB_NAME == snapshot.GATE_JOB_NAME,
      f"{ru.GATE_JOB_NAME!r} != {snapshot.GATE_JOB_NAME!r}")
expect("two of them are rerun together", True,
       ru.verdict(REPO, run(), GREEN + [DMG, job(4, "Windows app icons (macOS)", "cancelled")], notes, SHA),
       "Windows app icons (macOS)")
expect("attempt 2 is still rerun", True, ru.verdict(REPO, run(run_attempt=2), GREEN + [DMG], notes, SHA))

# --- left as it is ------------------------------------------------------------------------------------------------------
expect("a test that failed is never rerun (run 50239004776's shape)", False,
       ru.verdict(REPO, run(), GREEN + [job(5, "Kotlin core tests on the JVM (src/mobile)", "failure", "GitHub Actions 3"),
                                        job(6, "Kotlin core tests on Linux (x86_64)", "cancelled", "GitHub Actions 7")],
                  notes, SHA), "another reason")
expect("an unacquired job beside a failed one: nothing is rerun", False,
       ru.verdict(REPO, run(), GREEN + [DMG, job(5, "Backend checks", "failure", "GitHub Actions 3")], notes, SHA),
       "Backend checks")
expect("a cancel with a runner (a newer push, a timeout) is no capacity cancel", False,
       ru.verdict(REPO, run(), GREEN + [job(3, "macOS DMG", "cancelled", "GitHub Actions 1001")], notes, SHA),
       "another reason")
expect("a cancel without GitHub's annotation is no capacity cancel", False,
       ru.verdict(REPO, run(), GREEN + [job(7, "macOS DMG", "cancelled")], notes, SHA), "another reason")
expect("a timed-out job is never rerun", False,
       ru.verdict(REPO, run(), GREEN + [job(8, "Android APK", "timed_out", "GitHub Actions 2")], notes, SHA),
       "another reason")
expect("the last attempt is not rerun again", False,
       ru.verdict(REPO, run(run_attempt=ru.MAX_ATTEMPT), GREEN + [DMG], notes, SHA), "last one")
expect("a fork's run is not rerun", False,
       ru.verdict(REPO, run(head_repository={"full_name": "someone/veyq"}), GREEN + [DMG], notes, SHA), "not a branch")
expect("a branch that moved on is not rerun", False,
       ru.verdict(REPO, run(), GREEN + [DMG], notes, "f" * 40), "moved on")
expect("a branch that is gone is not rerun", False, ru.verdict(REPO, run(), GREEN + [DMG], notes, None), "moved on")
expect("a cancelled run (a newer push) is not rerun", False,
       ru.verdict(REPO, run(conclusion="cancelled"), GREEN + [DMG], notes, SHA), "`cancelled`")
expect("a green run is not rerun", False, ru.verdict(REPO, run(conclusion="success"), GREEN, notes, SHA), "`success`")
expect("a failed run with no red job is not rerun", False, ru.verdict(REPO, run(), GREEN, notes, SHA), "no job")

if failures:
    print(f"RERUN UNACQUIRED SELF-TEST FAILED ({len(failures)} of {checks}):")
    for f in failures:
        print("  -", f)
    sys.exit(1)
print(f"rerun unacquired self-test OK: {checks} checks")
