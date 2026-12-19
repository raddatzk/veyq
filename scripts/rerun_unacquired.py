#!/usr/bin/env python3
"""Rerun the jobs of a `Checks` run that GitHub never gave a runner, and only when nothing else in it is red.

**What it decides.** `.github/workflows/rerun-unacquired.yml` runs it when a `Checks` run completes. It reruns the run's
failed jobs (GitHub's *re-run failed jobs*: those jobs and what needs them, the gate among them) when all of these hold:

  1. the run concluded `failure`;
  2. it is no later than attempt `MAX_ATTEMPT - 1`, so the automatic reruns stop after `MAX_ATTEMPT - 1` of them;
  3. its head is this repository's own branch, not a fork's;
  4. that branch still points at the run's commit, because a newer push has its own run;
  5. every job of its latest attempt that ended `failure`, `cancelled` or `timed_out` is a job GitHub never gave a
     runner. Such a job is cancelled, has no runner, and carries GitHub's annotation "The job was not acquired by
     Runner of type hosted even after multiple attempts". The gate (`Pipeline green`) is not counted: it fails BECAUSE
     a stage did (checks.yml, never skipped since 2026-12-19), so it is red with them and rerun with them, and red
     alone it reruns nothing.

Anything else red (a test, a timeout, a cancel by a newer push) leaves the run as it is, because a rerun would hide it.
Run without `--dry-run`, it calls the API; with it, it only prints the verdict.

**Why.** On 2026-12-17 and 18, GitHub's hosted macOS arm64 pool dropped 25 of `Checks`' macOS jobs unrun, about one in
four (counted over the runs since 2026-12-15 by that annotation; ADR 0091's amendment of 2026-12-18). Every one of them
was rerun by hand, and every rerun went through. A person's rerun was the whole fix, so this does that rerun.

**Its limits — what a green run does NOT prove.** It reads GitHub's annotation text; if GitHub rewords it, nothing is
rerun again (the safe side: a person reruns as before). It does not wait for capacity: each attempt waits GitHub's own
~15 minutes before giving up on a runner.

    python3 scripts/rerun_unacquired.py --repo raddatzk/veyq --run-id 123 [--dry-run]
"""
from __future__ import annotations  # `str | None` below — the repo's scripts run on Python 3.9

import argparse
import json
import subprocess
import sys
import urllib.parse
from typing import Callable

UNACQUIRED = "was not acquired by Runner"
RED = {"failure", "cancelled", "timed_out"}
# checks.yml's gate, red whenever a stage is (rerun_unacquired_selftest holds it to scripts/snapshot.py's name).
GATE_JOB_NAME = "Pipeline green"
# A run's first attempt is 1, so 3 allows two automatic reruns. On 2026-12-18 one was always enough.
MAX_ATTEMPT = 3


class Refusal(Exception):
    pass


def unacquired(job: dict, annotations: list[str]) -> bool:
    """A job GitHub gave up on before any runner took it: cancelled, no runner, GitHub's annotation saying so."""
    return (job.get("conclusion") == "cancelled" and not job.get("runner_name")
            and any(UNACQUIRED in message for message in annotations))


def verdict(repo: str, run: dict, jobs: list[dict], annotations_of: Callable[[int], list[str]],
            branch_head: str | None) -> tuple[bool, str]:
    """Whether to rerun `run`'s failed jobs, and why (or why not). `branch_head` is what the run's branch points at now,
    None for a branch that is gone."""
    if run.get("conclusion") != "failure":
        return False, f"the run concluded `{run.get('conclusion')}`, not `failure`"
    attempt = int(run.get("run_attempt") or 1)
    if attempt >= MAX_ATTEMPT:
        return False, f"attempt {attempt} is the last one rerun here (MAX_ATTEMPT {MAX_ATTEMPT})"
    if (run.get("head_repository") or {}).get("full_name") != repo:
        return False, "the run's head is not a branch of this repository"
    if branch_head != run.get("head_sha"):
        return False, "the branch has moved on (or is gone) since the run's commit"
    red = [j for j in jobs if j.get("conclusion") in RED and j.get("name") != GATE_JOB_NAME]
    if not red:
        return False, "no job of the latest attempt is red"
    other = [str(j.get("name")) for j in red if not unacquired(j, annotations_of(int(j["id"])))]
    if other:
        return False, f"red for another reason: {', '.join(sorted(other))}"
    return True, f"no runner was given to: {', '.join(sorted(str(j.get('name')) for j in red))}"


# --- GitHub -------------------------------------------------------------------------------------------------------------


def gh(*args: str) -> object:
    out = subprocess.run(["gh", "api", *args], capture_output=True, text=True)
    if out.returncode != 0:
        raise Refusal(f"`gh api {' '.join(args)}` failed: {out.stderr.strip()}")
    return json.loads(out.stdout) if out.stdout.strip() else None


def latest_jobs(repo: str, run_id: int) -> list[dict]:
    pages = gh("--paginate", "--slurp", f"repos/{repo}/actions/runs/{run_id}/jobs?filter=latest&per_page=100")
    return [job for page in pages or [] for job in page.get("jobs", [])]


def annotations(repo: str, job_id: int) -> list[str]:
    found = gh("--paginate", "--slurp", f"repos/{repo}/check-runs/{job_id}/annotations?per_page=100")
    return [str(a.get("message", "")) for page in found or [] for a in page]


def branch_head(repo: str, branch: str) -> str | None:
    try:
        found = gh(f"repos/{repo}/branches/{urllib.parse.quote(branch, safe='')}")
    except Refusal:
        return None  # gone, e.g. merged and deleted
    return ((found or {}).get("commit") or {}).get("sha")


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("--repo", required=True)
    parser.add_argument("--run-id", required=True, type=int)
    parser.add_argument("--dry-run", action="store_true")
    args = parser.parse_args(argv)
    try:
        run = gh(f"repos/{args.repo}/actions/runs/{args.run_id}")
        if not isinstance(run, dict):
            raise Refusal("the run could not be read")
        head = branch_head(args.repo, str(run.get("head_branch") or ""))
        rerun, reason = verdict(args.repo, run, latest_jobs(args.repo, args.run_id),
                                lambda job_id: annotations(args.repo, job_id), head)
        print(f"{'rerun' if rerun else 'left as it is'}: {reason}")
        if rerun and not args.dry_run:
            gh("-X", "POST", f"repos/{args.repo}/actions/runs/{args.run_id}/rerun-failed-jobs")
            print(f"rerun of attempt {run.get('run_attempt')}'s failed jobs requested")
    except Refusal as exc:
        print(f"::error::{exc}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
