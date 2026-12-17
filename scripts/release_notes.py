#!/usr/bin/env python3
"""A release's notes, written where the work is fresh — in each pull request — and the weekly draft that gathers them
(cr-release-draft-from-publish; ADR 0091 decision 5).

    python3 scripts/release_notes.py check --event "$GITHUB_EVENT_PATH"
    python3 scripts/release_notes.py draft --repository <owner>/<repo> --version <major>.<minor> --commit <sha> \\
        --branch main --out <dir>

**The note.** Every pull request's body carries a section `## Release note`, in the release's own words (the Use
area's tone: what a person sees, never a class name), under any of these bold headings, each followed by list items.
The first three are the server's release (the server, the web client, what comes with them); the others are the apps',
each family's a release of its own (ADR 0165 decision 5), **The apps** for a change in every one of them:

    ## Release note

    **What is new**
    - **A start screen instead of a white page.** While veyq starts, …

    **Fixed**
    - …

    **What an operator must act on**
    - …

    **The apps** / **Android** / **Apple** / **Linux** / **Windows**
    - …

or the single word `none` when nobody using or running veyq would notice the change (CI, docs, a refactor). HTML
comments are ignored, so the pull request template's guidance may stay in place; the section ends at the next `#`/`##`
heading or at a thematic break (`---`), below which a body may close with lines that are no note (an attribution).
An updater's pull requests need none: Dependabot's, and Renovate's App's (`UPDATERS`).

**check** — `release-note.yml` runs it on every pull request event: red, naming what is wrong, unless the body has a
usable note or the author is an updater. It reads the body from the event file only (never from a `${{ }}` expression
in a run line, where a body would be shell).

**draft** — `publish.yml`'s `release-draft` job runs it after the snapshot is tagged, and on a run that publishes
nothing because the commit already carries its unreleased snapshot (a dispatch after a note was corrected in its pull
request, ADR 0091 decision 5, refined 2026-11-23); on `main` only. It refuses unless the tag `snapshot-<version>` exists in the
checkout and names the commit, so a draft never names a snapshot that is not there. It decides and writes no release
itself: the job's own lines do the one `gh api` write (create or edit a draft), where
`scripts/validate_release_identity.py` sees it. It reads:

  1. **The range**: from the newest `v<major>.<m>` tag that is an ancestor of the snapshot's commit to that commit,
     first-parent, oldest first. No such tag: no draft (the first release of a major gets its notes by hand).
  2. **Each commit's pull request** (`commits/<sha>/pulls`, the one merged into the branch as that commit). Its note's
     items go under their heading in merge order; `none` adds nothing; an updater's become one line under **Under the
     hood**; one without a usable note is named under **Needs a note**, visible to the owner who reads the draft; a
     commit without a pull request is named in the job summary only.
  3. **The drafts**: a release workflow takes exactly one draft of its line (promote.py and app_release.py, check 1), so
     this keeps it at one per line. None → `create`. One whose body still carries this script's marker with a matching hash — untouched since
     it was written — → `update`: moved onto the new snapshot with notes from the same last release, so nothing it
     named is lost. One a person edited, or that carries `release.yml`'s refusal (either breaks the hash) → `leave`;
     so does more than one draft. Nothing is ever deleted here.

**One draft per line that has something new** (ADR 0165 decision 5). The server's is as above. An app family with a
package gets one when its version at the commit is above its last release's: on the tag that release will get
(`linux-v1.87`), its target the snapshot's commit, its range from the family's own last tag. It holds the items under
**The apps** and the family's heading, and one line for the dependency bumps that touched the family. A pull request
whose note is unusable and that touched the family stands under **Needs a note**; so does the whole draft, naming the
pull requests that touched it, when nobody wrote an item for it: either there is nothing to release yet, or a note is
missing, and only a person knows which. A family never released gets one sentence instead of its whole history.

It writes, per line, `<out>/<line>/plan.json` (`line`, `action`: create | update | leave | none, `draft_id`, `reason`)
and `<out>/<line>/payload.json` (the release's `tag_name`, `name`, `body`, `draft: true`, an app's `target_commitish` —
never `draft: false`: publishing stays the release workflows').

**No lede.** Past notes opened with one sentence summing the release up. Summing several pull requests up is a
judgement; the owner adds it while reading the draft when wanted (ADR 0091 decision 5; v1.312 and v1.318 went out
without one).

**What a green selftest does not prove** (`scripts/release_notes_selftest.py`): that GitHub's `commits/<sha>/pulls`
returns a squash-merged pull request for its merge commit, and that a draft's body comes back from the API unchanged.
Both were measured once on GitHub, not here: Publish run 45076081333 (2026-11-22) found the two squash-merged pull
requests since `v1.260`, and the draft it created read back through `gh api repos/raddatzk/veyq/releases/454786982`
still counted as untouched (`untouched(body)` true, `plan` → `none`). A body that came back changed would read as
edited and be left, never overwritten.
"""
from __future__ import annotations  # `X | None` — the repo's scripts run on Python 3.9

import argparse
import functools
import hashlib
import json
import pathlib
import re
import subprocess
import sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import app_family  # noqa: E402 - the families, their versions and their tags

NOTE_HEADING = re.compile(r"^##\s+release\s+notes?\s*$", re.IGNORECASE)
NEXT_SECTION = re.compile(r"^(?:#{1,2}\s|\s{0,3}(?:-\s*){3,}$|\s{0,3}(?:\*\s*){3,}$|\s{0,3}(?:_\s*){3,}$)")
COMMENT = re.compile(r"<!--.*?-->", re.DOTALL)
SUBHEADING = re.compile(r"^\*\*(.+?)\*\*\s*$")
HEADINGS = ("What is new", "Fixed", "What an operator must act on")
NEW, FIXED, OPERATOR = HEADINGS
THE_APPS = "The apps"
# A family's heading is its name for a person, as the families' file gives it.
FAMILY_NAMES = {family: entry["name"] for family, entry in
                json.loads((app_family.ROOT / app_family.FILE).read_text(encoding="utf-8"))["families"].items()}
ALL_HEADINGS = (*HEADINGS, THE_APPS, *FAMILY_NAMES.values())
UNDER_THE_HOOD, NEEDS_A_NOTE = "Under the hood", "Needs a note"
FOOTER = ("As every release, it is signed by `release.yml`; [Verify a release](https://veyq.app/run/verify-a-release/) "
          "says how to check that yourself.")
APP_FOOTER = ("Signed by `app-release.yml`; [Verify it yourself](https://veyq.app/security/verify-it-yourself/"
              "#the-desktop-apps-packages) says how to check a file before you install it.")
MARKER = re.compile(r"\n*<!-- veyq-release-draft sha256:([0-9a-f]{64}) -->\s*$")
RELEASE_TAG = re.compile(r"^v([0-9]+)\.([0-9]+)$")
VERSION = re.compile(r"^([0-9]+)\.([0-9]+)$")
COMMIT = re.compile(r"^[0-9a-f]{40}$")


class Refused(Exception):
    pass


# ---- the note in a pull request ---------------------------------------------------------------------------------------

def section(body: str | None) -> str | None:
    """The text under `## Release note`, up to the next `#`/`##` heading or thematic break (`---`), comments removed;
    None without the heading. The break lets a body end in a line that is no note — the attribution line every pull
    request a Claude session opens must end with sits below one."""
    lines = COMMENT.sub("", (body or "").replace("\r\n", "\n")).split("\n")
    for i, line in enumerate(lines):
        if NOTE_HEADING.match(line.strip()):
            rest = []
            for following in lines[i + 1:]:
                if NEXT_SECTION.match(following):
                    break
                rest.append(following)
            return "\n".join(rest).strip()
    return None


def parse(text: str) -> dict[str, list[str]] | str:
    """A note's items per heading, `{}` for `none`; a string is why it is not a note."""
    if text.strip().rstrip(".").lower() == "none":
        return {}
    items: dict[str, list[str]] = {}
    heading: str | None = None
    for line in text.split("\n"):
        if not line.strip():
            continue
        sub = SUBHEADING.match(line.strip())
        if sub and not line.startswith((" ", "\t", "-", "*  ")):
            name = sub.group(1).strip().rstrip(":")
            match = [h for h in ALL_HEADINGS if h.lower() == name.lower()]
            if not match:
                return f"`**{name}**` is no heading of a note (one of {', '.join(ALL_HEADINGS)})"
            heading = match[0]
            items.setdefault(heading, [])
            continue
        if heading is None:
            return f"`{line.strip()[:60]}` stands before any heading ({', '.join(ALL_HEADINGS)})"
        if re.match(r"^[-*]\s+\S", line):
            items[heading].append("- " + re.sub(r"^[-*]\s+", "", line).rstrip())
        elif re.match(r"^\s+\S", line) and items[heading]:
            items[heading][-1] += "\n" + line.rstrip()
        else:
            return f"`{line.strip()[:60]}` under **{heading}** is no list item (`- …`)"
    if not any(items.values()):
        return "the section names no item (write `none` when nobody would notice the change)"
    return {h: v for h, v in items.items() if v}


# The authors whose pull requests are dependency bumps: they carry upstream release notes, never veyq's, and are listed as
# one line under the dependencies. Renovate's is its GitHub App's bot account, `<app slug>[bot]` (ADR 0158 decision 3;
# the account read with `gh api /users/veyq-renovate%5Bbot%5D` 2026-11-23: a Bot, id 359998714). An author is matched
# exactly: a person or another App named like one is not exempt.
UPDATERS = ("dependabot[bot]", "dependabot-preview[bot]", "veyq-renovate[bot]")


def is_updater(author: str) -> bool:
    return author in UPDATERS


def verdict(body: str | None, author: str) -> str:
    """'' when the pull request may merge as far as its note goes, else why not."""
    if is_updater(author):
        return ""
    text = section(body)
    if text is None:
        return ("the body has no `## Release note` section — add one in the release's own words, or `none` when nobody "
                "using or running veyq would notice (scripts/release_notes.py says the form)")
    got = parse(text)
    return got if isinstance(got, str) else ""


# ---- the draft --------------------------------------------------------------------------------------------------------

def normalized(text: str) -> str:
    return "\n".join(line.rstrip() for line in text.replace("\r\n", "\n").strip().split("\n"))


def marker(text: str) -> str:
    return f"<!-- veyq-release-draft sha256:{hashlib.sha256(normalized(text).encode()).hexdigest()} -->"


def untouched(body: str | None) -> bool:
    """Whether a draft's body is exactly what this script wrote: its marker's hash matches the text above it."""
    found = MARKER.search((body or "").replace("\r\n", "\n"))
    if not found:
        return False
    return marker(body.replace("\r\n", "\n")[:found.start()]) == f"<!-- veyq-release-draft sha256:{found.group(1)} -->"


def assemble(pulls: list[dict]) -> str:
    """The draft's body from the range's pull requests (`number`, `title`, `author`, `body`), in merge order."""
    merged: dict[str, list[str]] = {h: [] for h in ALL_HEADINGS}
    dependencies: list[int] = []
    missing: list[str] = []
    for pull in pulls:
        if is_updater(str(pull.get("author") or "")):
            dependencies.append(int(pull["number"]))
            continue
        text = section(pull.get("body"))
        got = parse(text) if text is not None else "no `## Release note` section"
        if isinstance(got, str):
            missing.append(f"- #{pull['number']} {pull.get('title') or ''}".rstrip() + f" — {got}")
            continue
        for heading, items in got.items():
            merged[heading].extend(items)
    parts: list[tuple[str, list[str]]] = [(NEW, merged[NEW]), (FIXED, merged[FIXED])]
    if dependencies:
        parts.append((UNDER_THE_HOOD, ["- Dependencies updated: " + ", ".join(f"#{n}" for n in dependencies) + "."]))
    if missing:
        parts.append((NEEDS_A_NOTE, missing))
    parts.append((OPERATOR, merged[OPERATOR] or ["- Nothing."]))
    text = "\n\n".join(f"**{heading}**\n\n" + "\n".join(items) for heading, items in parts if items)
    text = f"{text}\n\n{FOOTER}"
    return f"{text}\n\n{marker(text)}\n"


def assemble_app(name: str, pulls: list[dict], touching: set[int]) -> str:
    """An app family's draft from the range's pull requests, in merge order; `touching` are the numbers of those that
    changed what the family is built from."""
    items: list[str] = []
    dependencies: list[int] = []
    missing: list[str] = []
    silent: list[str] = []
    for pull in pulls:
        number = int(pull["number"])
        if is_updater(str(pull.get("author") or "")):
            dependencies += [number] if number in touching else []
            continue
        text = section(pull.get("body"))
        got = parse(text) if text is not None else "no `## Release note` section"
        line = f"- #{number} {pull.get('title') or ''}".rstrip()
        if isinstance(got, str):
            missing += [f"{line} — {got}"] if number in touching else []
            continue
        own = got.get(THE_APPS, []) + got.get(name, [])
        items += own
        if number in touching and not own:
            silent.append(line)
    parts: list[tuple[str, list[str]]] = [(NEW, items)]
    if dependencies:
        parts.append((UNDER_THE_HOOD, ["- Dependencies updated: " + ", ".join(f"#{n}" for n in dependencies) + "."]))
    if not items and (silent or not dependencies):
        missing += [f"- No note says what changed in veyq for {name}. What touched it:"] + silent
    if missing:
        parts.append((NEEDS_A_NOTE, missing))
    text = "\n\n".join(f"**{heading}**\n\n" + "\n".join(lines) for heading, lines in parts if lines)
    text = f"{text}\n\n{APP_FOOTER}"
    return f"{text}\n\n{marker(text)}\n"


def first_app_release(name: str) -> str:
    text = f"The first release of veyq for {name}.\n\n{APP_FOOTER}"
    return f"{text}\n\n{marker(text)}\n"


def plan(drafts: list[dict], tag: str, name: str, body: str, target: str | None = None) -> dict:
    """What to do with one line's drafts (each `id`, `tag_name`, `body`) so that exactly one names this snapshot.
    `target` is an app's: its draft's tag does not exist yet, so the draft names the commit."""
    payload = {"tag_name": tag, "name": name, "body": body, "draft": True, **({"target_commitish": target} if target else {})}
    if not drafts:
        return {"action": "create", "draft_id": "", "reason": f"no draft exists: one is created on {tag}",
                "payload": payload}
    if len(drafts) > 1:
        ids = ", ".join(str(d.get("id")) for d in drafts)
        return {"action": "leave", "draft_id": "", "payload": payload,
                "reason": f"{len(drafts)} drafts exist ({ids}); a release takes exactly one — none is touched"}
    draft = drafts[0]
    if not untouched(draft.get("body")):
        return {"action": "leave", "draft_id": str(draft.get("id")), "payload": payload,
                "reason": f"the draft on {draft.get('tag_name')} was edited (by a person, or a release's refusal) — "
                          f"it waits for the owner and is not overwritten"}
    if draft.get("tag_name") == tag and normalized(draft.get("body") or "") == normalized(body) \
            and target in (None, draft.get("target_commitish")):
        return {"action": "none", "draft_id": str(draft.get("id")), "payload": payload,
                "reason": f"the draft on {tag} already holds these notes"}
    return {"action": "update", "draft_id": str(draft.get("id")), "payload": payload,
            "reason": f"the untouched draft on {draft.get('tag_name')} moves to {tag} with the notes since the last release"}


# ---- the world: git and the API ---------------------------------------------------------------------------------------

def _git(root: pathlib.Path, *args: str) -> str:
    return subprocess.run(["git", *args], cwd=root, check=True, capture_output=True, text=True).stdout.strip()


def _gh_json(*args: str):
    proc = subprocess.run(["gh", "api", *args], capture_output=True, text=True)
    if proc.returncode != 0:
        raise Refused(f"`gh api {' '.join(args)}` failed: {(proc.stderr or proc.stdout).strip()[-300:]}")
    return json.loads(proc.stdout)


def last_release(root: pathlib.Path, commit: str, major: int) -> str | None:
    """The newest `v<major>.<m>` tag that is an ancestor of `commit` (or names it)."""
    found = []
    for tag in _git(root, "tag", "--list", f"v{major}.*", "--merged", commit).split():
        m = RELEASE_TAG.match(tag)
        if m and int(m.group(1)) == major:
            found.append((int(m.group(2)), tag))
    return max(found)[1] if found else None


def commits_since(root: pathlib.Path, since: str, commit: str) -> list[str]:
    return list(reversed(_git(root, "rev-list", "--first-parent", f"{since}..{commit}").split()))


def pull_of(repository: str, sha: str, branch: str, gh=_gh_json) -> dict | None:
    """The pull request merged into `branch` as `sha`, or None."""
    for pull in gh(f"repos/{repository}/commits/{sha}/pulls") or []:
        if not pull.get("merged_at") or ((pull.get("base") or {}).get("ref")) != branch:
            continue
        if pull.get("merge_commit_sha") not in (None, sha):
            continue
        return {"number": pull.get("number"), "title": pull.get("title") or "",
                "author": ((pull.get("user") or {}).get("login")) or "", "body": pull.get("body") or ""}
    return None


def drafts_of(repository: str, gh=_gh_json) -> list[dict]:
    """Every draft, over every page: with a release line per app the list outgrows one."""
    found: list[dict] = []
    for page in range(1, 100):
        got = gh(f"repos/{repository}/releases?per_page=100&page={page}") or []
        found += [r for r in got if r.get("draft")]
        if len(got) < 100:
            return found
    raise Refused("GitHub's release list does not end after 99 pages")


def line_of(tag: str) -> str:
    """The release line a draft's tag names: an app family, else the server."""
    m = app_family.TAG.match(tag)
    return m.group(1) if m else "server"


def last_app_release(root: pathlib.Path, family: str, commit: str) -> str | None:
    """The family's newest release, of any major, that is an ancestor of `commit`."""
    found = [(int(m.group(2)), int(m.group(3)), t) for t in _git(root, "tag", "--list", f"{family}-v*", "--merged", commit).split()
             if (m := app_family.TAG.match(t)) and m.group(1) == family]
    return max(found)[2] if found else None


def app_drafts(commit: str, root: pathlib.Path, drafts: list[dict], pull) -> tuple[list[dict], list[str]]:
    """A plan per app family with a package whose version is above its last release; the summary names the others."""
    plans, summary = [], []
    doc = app_family.families(root, commit)
    for family, entry in doc["families"].items():
        if not entry["packages"]:
            continue
        version, name = app_family.version(family, root, commit), entry["name"]
        since = last_app_release(root, family, commit)
        if since is None:
            body, why = first_app_release(name), "its first release"
        else:
            if since == f"{family}-v{version}":
                summary.append(f"{family}: nothing new since {since}")
                continue
            app_family.newer(family, version, [since])
            spec = [f":(top,literal){p}" for p in app_family.paths(doc, family)] + [f":(top,exclude,glob){p}" for p in doc["exclude"]]
            touched = set(_git(root, "rev-list", "--first-parent", f"{since}..{commit}", "--", *spec).split())
            pulls = [(sha, got) for sha in commits_since(root, since, commit) if (got := pull(sha)) is not None]
            body = assemble_app(name, [got for _, got in pulls], {int(got["number"]) for sha, got in pulls if sha in touched})
            why = f"since {since}"
        got = plan([d for d in drafts if line_of(str(d.get("tag_name") or "")) == family], f"{family}-v{version}",
                   f"veyq for {name} {version}", body, commit)
        plans.append({"line": family, **got})
        summary.append(f"{family} {version} ({why}): {got['reason']}")
    return plans, summary


def draft(repository: str, version: str, commit: str, branch: str, root: pathlib.Path, gh=_gh_json) -> tuple[list[dict], list[str]]:
    """A plan per release line, the server's first, and the summary lines (a commit without a pull request is named
    there)."""
    m = VERSION.match(version)
    if not m:
        raise Refused(f"`{version}` is no <major>.<minor> version")
    if not COMMIT.match(commit):
        raise Refused(f"`{commit}` is not a full commit hash")
    if branch != "main":
        raise Refused(f"`{branch}`: a draft is written for `main` only; a fix release on a release branch is drafted by hand")
    tag = f"snapshot-{version}"
    named = subprocess.run(["git", "rev-parse", "--verify", "--quiet", f"refs/tags/{tag}^{{commit}}"], cwd=root,
                           capture_output=True, text=True).stdout.strip()
    if named != commit:
        raise Refused(f"`{tag}` {'names ' + named if named else 'does not exist'}, not {commit}: a draft names a "
                      f"tagged snapshot, so it is written only once that tag names the snapshot's commit")
    drafts = drafts_of(repository, gh)
    pull_at = functools.lru_cache(maxsize=None)(lambda sha: pull_of(repository, sha, branch, gh))
    try:
        apps, app_lines = app_drafts(commit, root, drafts, pull_at)
    except app_family.FamilyError as e:
        raise Refused(str(e))
    since = last_release(root, commit, int(m.group(1)))
    if since is None:
        return ([{"line": "server", "action": "leave", "draft_id": "", "payload": {},
                  "reason": f"no v{m.group(1)}.* release precedes {commit}: the first release of a major is drafted by hand"},
                 *apps], app_lines)
    pulls, summary = [], []
    for sha in commits_since(root, since, commit):
        pull = pull_at(sha)
        if pull is None:
            summary.append(f"{sha[:12]} has no pull request merged into {branch}: it is in the release, not in its notes")
        else:
            pulls.append(pull)
    body = assemble(pulls)
    got = plan([d for d in drafts if line_of(str(d.get("tag_name") or "")) == "server"], f"snapshot-{version}",
               f"veyq {version}", body)
    summary.insert(0, f"notes from {len(pulls)} pull request(s) since {since}: {got['reason']}")
    return [{"line": "server", **got}, *apps], summary + app_lines


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    sub = parser.add_subparsers(dest="cmd", required=True)
    c = sub.add_parser("check", help="a pull request's body carries a usable release note")
    c.add_argument("--event", required=True, type=pathlib.Path)
    d = sub.add_parser("draft", help="the weekly draft's plan and payload")
    d.add_argument("--repository", required=True)
    d.add_argument("--version", required=True)
    d.add_argument("--commit", required=True)
    d.add_argument("--branch", required=True)
    d.add_argument("--out", required=True, type=pathlib.Path)
    args = parser.parse_args(argv)
    if args.cmd == "check":
        event = json.loads(args.event.read_text())
        pull = event.get("pull_request") or {}
        why = verdict(pull.get("body"), ((pull.get("user") or {}).get("login")) or "")
        if why:
            print(f"::error::#{pull.get('number')}: {why}")
            return 1
        print(f"#{pull.get('number')}: the release note is usable")
        return 0
    try:
        plans, summary = draft(args.repository, args.version, args.commit, args.branch,
                             pathlib.Path(__file__).resolve().parent.parent)
    except Refused as e:
        print(f"::error::{e}")
        return 1
    for got in plans:
        out = args.out / got["line"]
        out.mkdir(parents=True, exist_ok=True)
        (out / "payload.json").write_text(json.dumps(got.pop("payload")))
        (out / "plan.json").write_text(json.dumps(got))
    for line in summary:
        print(line)
    for got in plans:
        if got["action"] == "leave":
            print(f"::notice::{got['line']}: {got['reason']}")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
