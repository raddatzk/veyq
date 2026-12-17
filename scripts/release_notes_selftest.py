#!/usr/bin/env python3
"""Self-test of `scripts/release_notes.py`, offline: a pull request's note (read, refused, Dependabot exempt), the
draft's body (merged in order, Dependabot in one line, a missing note named, the operator default), its marker (an
edit is seen), what happens to the drafts (create, update, leave, none), the range since the last release on a
throwaway git history, and which pull request a commit maps to on recorded API shapes. `checks.yml`'s `guards` job runs
it.

    python3 scripts/release_notes_selftest.py

What it cannot see: GitHub. Whether `commits/<sha>/pulls` returns a squash-merged pull request for its merge commit, and
whether a draft's body comes back byte for byte, a run shows (the script's docstring).
"""
from __future__ import annotations

import json
import pathlib
import subprocess
import sys
import tempfile

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import app_family  # noqa: E402
import release_notes as rn  # noqa: E402

failures: list[str] = []


def check(condition: bool, message: str) -> None:
    if not condition:
        failures.append(message)


NOTE = """## Why

Engineering prose that never reaches the notes.

## Release note

<!-- Write it in the release's words. -->

**What is new**
- **A start screen.** While veyq starts,
  it shows its start screen.
- **It reloads itself once.**

**What an operator must act on**
- Set `VEYQ_X` before upgrading.

## What changed

- a class name
"""

# ---- the note in a pull request ---------------------------------------------------------------------------------------
got = rn.parse(rn.section(NOTE) or "")
check(got == {rn.NEW: ["- **A start screen.** While veyq starts,\n  it shows its start screen.",
                       "- **It reloads itself once.**"],
              rn.OPERATOR: ["- Set `VEYQ_X` before upgrading."]},
      f"a note is not read as its items under their headings, the next section and the comment left out: {got}")
check(rn.verdict(NOTE, "someone") == "", "a usable note is refused")
check(rn.verdict(NOTE.replace("\n", "\r\n"), "someone") == "", "a note with CRLF line ends (a browser's edit) is refused")
check(rn.verdict("## Release notes\n\nnone\n", "someone") == "" and rn.parse("None.") == {},
      "`none` is not a note, or `## Release notes` is not its heading")
check("no `## Release note`" in rn.verdict("## Why\n\nstuff\n", "someone"), "a body without the section passes")
check(rn.verdict(None, "someone") != "", "an empty body passes")
check(rn.verdict("## Release note\n\n<!-- guidance only -->\n", "someone") != "", "a section holding only the template's comment passes")
check(rn.verdict("## Release note\n\n**What is new**\n\n**Fixed**\n", "someone") != "", "headings without an item pass")
check(rn.verdict("## Release note\n\n- an item before any heading\n", "someone") != "", "an item before any heading passes")
check(rn.verdict("## Release note\n\n**Changed**\n- x\n", "someone") != "", "an unknown heading passes")
check(rn.verdict("## Release note\n\n**Fixed**\nprose, no item\n", "someone") != "", "prose under a heading passes")
check(rn.verdict("## Release note\n\n**fixed:**\n- x\n", "someone") == "", "a heading's case or a colon refuses the note")
check(rn.verdict("", "dependabot[bot]") == "", "Dependabot's pull request needs a note")
check(rn.verdict("", "veyq-renovate[bot]") == "", "Renovate's pull request needs a note")
check(rn.verdict("", "renovate[bot]") != "", "the hosted Renovate's App, which is not ours, is exempt")
ATTRIBUTION = "\n---\n\n🤖 Generated with [Claude Code](https://claude.com/claude-code)\n"
check(rn.verdict("## Release note\n\nnone\n" + ATTRIBUTION, "someone") == "",
      "a `none` note above a thematic break and the attribution line is refused")
check(rn.parse(rn.section(NOTE.replace("## What changed", ATTRIBUTION + "## What changed")) or "")
      == rn.parse(rn.section(NOTE) or ""), "a thematic break does not end the section")
check(rn.verdict("## Release note\n\nnone\n\n🤖 Generated with x\n", "someone") != "",
      "prose after the note without a break is taken as part of `none`")
check(rn.verdict("", "dependabot-impostor") != "", "an author that only looks like Dependabot is exempt")

with tempfile.TemporaryDirectory(prefix="release_notes_event_") as tmp:
    event = pathlib.Path(tmp) / "event.json"
    event.write_text(json.dumps({"pull_request": {"number": 7, "body": "no note", "user": {"login": "someone"}}}))
    proc = subprocess.run([sys.executable, str(pathlib.Path(__file__).resolve().parent / "release_notes.py"), "check",
                           "--event", str(event)], capture_output=True, text=True)
    check(proc.returncode == 1 and "::error::#7" in proc.stdout, f"`check` on a body without a note is not red: {proc}")
    event.write_text(json.dumps({"pull_request": {"number": 8, "body": NOTE, "user": {"login": "someone"}}}))
    proc = subprocess.run([sys.executable, str(pathlib.Path(__file__).resolve().parent / "release_notes.py"), "check",
                           "--event", str(event)], capture_output=True, text=True)
    check(proc.returncode == 0, f"`check` on a usable note is red: {proc}")

# ---- the draft's body -------------------------------------------------------------------------------------------------
pulls = [
    {"number": 40, "title": "fix(web): a", "author": "someone",
     "body": "## Release note\n\n**Fixed**\n- A Memory is not numbered (2).\n"},
    {"number": 22, "title": "chore(deps): b", "author": "dependabot[bot]", "body": "Bumps …"},
    {"number": 41, "title": "ci: c", "author": "someone", "body": "## Release note\n\nnone\n"},
    {"number": 42, "title": "feat: d", "author": "someone", "body": NOTE},
    {"number": 43, "title": "fix: e", "author": "someone", "body": "no section"},
    {"number": 36, "title": "chore(deps): f", "author": "dependabot[bot]", "body": ""},
    {"number": 44, "title": "chore(deps): g", "author": "veyq-renovate[bot]", "body": "This PR contains …"},
]
body = rn.assemble(pulls)
want_order = ["**What is new**", "- **A start screen.**", "**Fixed**", "- A Memory is not numbered (2).",
              "**Under the hood**", "- Dependencies updated: #22, #36, #44.", "**Needs a note**", "- #43 fix: e —",
              "**What an operator must act on**", "- Set `VEYQ_X` before upgrading.", rn.FOOTER, "<!-- veyq-release-draft"]
at = [body.find(s) for s in want_order]
check(all(i >= 0 for i in at) and at == sorted(at), f"the draft's body is not in the house order: {body}")
check("#41" not in body and "class name" not in body and "Engineering prose" not in body,
      f"a `none` pull request or the engineering sections reach the notes: {body}")
plain = rn.assemble([pulls[0]])
check("**What an operator must act on**\n\n- Nothing." in plain and "**What is new**" not in plain
      and "**Under the hood**" not in plain and "**Needs a note**" not in plain,
      f"an operator section is not `Nothing.` by default, or an empty heading is written: {plain}")
check(rn.untouched(body), "the script's own body reads as edited")
check(rn.untouched(body.replace("\n", "\r\n")), "the script's own body with CRLF line ends reads as edited")
check(not rn.untouched(body.replace("A Memory", "One Memory")), "an edited body reads as untouched")
check(not rn.untouched(body + "\n\n<!-- veyq-promote-refused -->\n> **Promotion refused**: x\n"),
      "a draft carrying release.yml's refusal reads as untouched")
check(not rn.untouched("a draft a person wrote"), "a draft without the marker reads as untouched")
check(not rn.untouched(None), "an empty draft reads as untouched")

# ---- what happens to the drafts ---------------------------------------------------------------------------------------
TAG = "snapshot-1.250"
got = rn.plan([], TAG, "veyq 1.250", body)
check(got["action"] == "create" and got["payload"] == {"tag_name": TAG, "name": "veyq 1.250", "body": body, "draft": True},
      f"no draft does not create one on the snapshot's tag: {got}")
mine = {"id": 5, "tag_name": "snapshot-1.249", "body": rn.assemble([pulls[0]])}
got = rn.plan([mine], TAG, "veyq 1.250", body)
check(got["action"] == "update" and got["draft_id"] == "5" and got["payload"]["tag_name"] == TAG,
      f"an untouched draft is not moved onto the new snapshot: {got}")
got = rn.plan([{"id": 5, "tag_name": TAG, "body": body}], TAG, "veyq 1.250", body)
check(got["action"] == "none", f"a draft that already holds these notes is written again: {got}")
got = rn.plan([{"id": 5, "tag_name": "snapshot-1.249", "body": "the owner's own words"}], TAG, "veyq 1.250", body)
check(got["action"] == "leave" and got["draft_id"] == "5", f"an edited draft is overwritten: {got}")
got = rn.plan([mine, dict(mine, id=6)], TAG, "veyq 1.250", body)
check(got["action"] == "leave", f"two drafts are not left alone: {got}")
check(all(rn.plan(d, TAG, "n", body)["payload"].get("draft") is True for d in ([], [mine])),
      "a payload publishes the release")

# ---- which pull request a commit is -----------------------------------------------------------------------------------
SHA, OTHER = "a" * 40, "b" * 40
shapes = {f"repos/o/veyq/commits/{SHA}/pulls": [
    {"number": 3, "merged_at": None, "base": {"ref": "main"}, "merge_commit_sha": SHA, "title": "open", "user": {"login": "x"}},
    {"number": 4, "merged_at": "2026-11-20T10:00:00Z", "base": {"ref": "release/1.x"}, "merge_commit_sha": SHA,
     "title": "other branch", "user": {"login": "x"}},
    {"number": 5, "merged_at": "2026-11-20T10:00:00Z", "base": {"ref": "main"}, "merge_commit_sha": OTHER,
     "title": "merged as another commit", "user": {"login": "x"}},
    {"number": 6, "merged_at": "2026-11-20T10:00:00Z", "base": {"ref": "main"}, "merge_commit_sha": SHA,
     "title": "the one", "user": {"login": "someone"}, "body": "b"}]}
got = rn.pull_of("o/veyq", SHA, "main", lambda url: shapes.get(url, []))
check(got == {"number": 6, "title": "the one", "author": "someone", "body": "b"},
      f"a commit maps to an open, another branch's or another commit's pull request: {got}")
check(rn.pull_of("o/veyq", OTHER, "main", lambda url: shapes.get(url, [])) is None, "a commit without one maps to one")


# ---- the range, on a throwaway history --------------------------------------------------------------------------------
def git(cwd: pathlib.Path, *args: str) -> str:
    return subprocess.run(["git", "-c", "user.name=selftest", "-c", "user.email=selftest@invalid", "-c",
                           "commit.gpgsign=false", "-c", "tag.gpgsign=false", *args], cwd=cwd, check=True,
                          capture_output=True, text=True).stdout.strip()


with tempfile.TemporaryDirectory(prefix="release_notes_range_") as tmp:
    repo = pathlib.Path(tmp)
    git(repo, "init", "-q", "-b", "main")
    shas = []
    # the tree's own families' file, as every commit a draft is written for has one
    (repo / app_family.FILE).parent.mkdir(parents=True)
    (repo / app_family.FILE).write_text((app_family.ROOT / app_family.FILE).read_text(encoding="utf-8"), encoding="utf-8")
    (repo / "VERSION").write_text("1\n")
    for n in range(6):
        (repo / "f").write_text(f"{n}\n")
        git(repo, "add", "-A")
        git(repo, "commit", "-q", "-m", f"c{n}")
        shas.append(git(repo, "rev-parse", "HEAD"))
    git(repo, "tag", "v1.9", shas[0])
    git(repo, "tag", "v1.10", shas[2])  # newer by number, though "v1.9" sorts after it as text
    git(repo, "tag", "v2.0", shas[3])   # another major
    git(repo, "tag", "v1.10-rc", shas[4])
    check(rn.last_release(repo, shas[5], 1) == "v1.10", f"the last release is not the newest v1.* ancestor: "
                                                         f"{rn.last_release(repo, shas[5], 1)}")
    check(rn.last_release(repo, shas[1], 1) == "v1.9", "a release after the commit is taken as its last")
    check(rn.last_release(repo, shas[5], 3) is None, "a major without a release finds one")
    check(rn.commits_since(repo, "v1.10", shas[5]) == shas[3:6], "the range is not the commits after the release, oldest first")

    pulls_by_sha = {shas[3]: 11, shas[5]: 12}
    world = {f"repos/o/veyq/commits/{s}/pulls": [{"number": n, "merged_at": "x", "base": {"ref": "main"},
                                                  "merge_commit_sha": s, "title": f"t{n}", "user": {"login": "someone"},
                                                  "body": f"## Release note\n\n**Fixed**\n- fix {n}.\n"}]
             for s, n in pulls_by_sha.items()}
    world["repos/o/veyq/releases?per_page=100&page=1"] = [{"id": 1, "draft": False, "tag_name": "v1.10", "body": ""}]
    for bad, why in ((None, "does not exist"), (shas[4], "names another commit")):
        if bad:
            git(repo, "tag", "snapshot-1.11", bad)
        try:
            rn.draft("o/veyq", "1.11", shas[5], "main", repo, lambda url: world.get(url, []))
            failures.append(f"a draft is planned while its snapshot tag {why}")
        except rn.Refused:
            pass
        if bad:
            git(repo, "tag", "-d", "snapshot-1.11")
    git(repo, "tag", "snapshot-1.11", shas[5])
    plans, summary = rn.draft("o/veyq", "1.11", shas[5], "main", repo, lambda url: world.get(url, []))
    got = plans[0]
    body = got["payload"]["body"]
    check(got["action"] == "create" and body.find("- fix 11.") < body.find("- fix 12.") and body.find("- fix 11.") >= 0,
          f"the draft does not gather the range's notes in merge order: {got}")
    check(any(shas[4][:12] in line for line in summary) and shas[4][:12] not in body,
          f"a commit without a pull request is not named in the summary alone: {summary}")
    git(repo, "tag", "snapshot-3.0", shas[5])
    plans, _ = rn.draft("o/veyq", "3.0", shas[5], "main", repo, lambda url: world.get(url, []))
    got = plans[0]
    check(got["line"] == "server" and got["action"] == "leave", f"the first release of a major is drafted: {got}")
    for bad in (("1.11", shas[5], "release/1.x"), ("1.11-SNAPSHOT", shas[5], "main"), ("1.11", "HEAD", "main")):
        try:
            rn.draft("o/veyq", bad[0], bad[1], bad[2], repo, lambda url: world.get(url, []))
            failures.append(f"a draft for {bad} is planned")
        except rn.Refused:
            pass

# ---- the apps' drafts (ADR 0165 decision 5) ----------------------------------------------------------------------------
check(rn.parse("**The apps**\n- a\n\n**linux**\n- b\n") == {rn.THE_APPS: ["- a"], "Linux": ["- b"]},
      "an app's headings are not read")
mixed = "## Release note\n\n**Fixed**\n- the server's.\n\n**The apps**\n- every app's.\n\n**Linux**\n- Linux's.\n\n**Windows**\n- Windows'.\n"
P = [{"number": 1, "title": "a", "author": "someone", "body": mixed},
     {"number": 2, "title": "bump", "author": "veyq-renovate[bot]", "body": ""},
     {"number": 3, "title": "bump elsewhere", "author": "veyq-renovate[bot]", "body": ""},
     {"number": 4, "title": "no note", "author": "someone", "body": ""},
     {"number": 5, "title": "refactor", "author": "someone", "body": "## Release note\n\nnone\n"}]
body = rn.assemble_app("Linux", P[:3] + P[4:], {1, 2, 5})
check("- every app's.\n- Linux's." in body and "Windows'" not in body and "server's" not in body.split(rn.APP_FOOTER)[0]
      and "#2." in body and "#3" not in body and "Needs a note" not in body and rn.untouched(body),
      f"an app's draft does not hold its own items and the bumps that touched it alone: {body}")
check("every app's" not in rn.assemble(P) and "- the server's." in rn.assemble(P), "an app's item reaches the server's notes")
check("- #4 no note —" in rn.assemble_app("Linux", P, {1, 4}) and "#4" not in rn.assemble_app("Linux", P, {1}),
      "a missing note is not asked for where, and only where, it touched the app")
silent = rn.assemble_app("Linux", [P[4]], {5})
check("**Needs a note**" in silent and "- #5 refactor" in silent, f"an app's draft without a word is ready to release: {silent}")
check("Needs a note" not in rn.assemble_app("Linux", [P[1]], {2}), "a draft of dependency bumps alone asks for a note")
check([rn.line_of(t) for t in ("snapshot-1.9", "linux-v1.8", "v1.9", "")] == ["server", "linux", "server", "server"],
      "a draft is not told to its line")

with tempfile.TemporaryDirectory(prefix="release_notes_apps_") as tmp:
    repo = pathlib.Path(tmp)
    git(repo, "init", "-q", "-b", "main")
    (repo / app_family.FILE).parent.mkdir(parents=True)
    (repo / app_family.FILE).write_text((app_family.ROOT / app_family.FILE).read_text(encoding="utf-8"), encoding="utf-8")
    (repo / "VERSION").write_text("1\n")

    def change(*files: str) -> str:
        for f in files:
            (repo / f).parent.mkdir(parents=True, exist_ok=True)
            with (repo / f).open("a") as out:
                out.write("x\n")
        git(repo, "add", "-A")
        git(repo, "commit", "-q", "-m", "c")
        return git(repo, "rev-parse", "HEAD")

    change("src/backend/a.kt")
    git(repo, "tag", "v1.0")
    first = change("src/mobile/core/a.kt")  # 1.1 of every family
    git(repo, "tag", "linux-v1.1")
    windows = change("src/mobile/windows/a.cs")  # 1.2 of Windows alone
    git(repo, "tag", "snapshot-1.2")
    world = {f"repos/o/veyq/commits/{windows}/pulls": [
        {"number": 9, "merged_at": "x", "base": {"ref": "main"}, "merge_commit_sha": windows, "title": "t",
         "user": {"login": "someone"}, "body": mixed}]}

    def plans_at(commit: str, version: str, drafts: list[dict]) -> dict[str, dict]:
        pages = {"repos/o/veyq/releases?per_page=100&page=1": [{"id": 0, "draft": False}] * 100,
                 "repos/o/veyq/releases?per_page=100&page=2": drafts}
        got, _ = rn.draft("o/veyq", version, commit, "main", repo, lambda url: pages.get(url, world.get(url, [])))
        return {p["line"]: p for p in got}

    got = plans_at(windows, "1.2", [])
    check(set(got) == {"server", "windows", "apple"},
          f"drafts are planned for {sorted(got)}: Linux has nothing new since its release, Android no package")
    check(got["windows"]["payload"] == {"tag_name": "windows-v1.2", "name": "veyq for Windows 1.2", "draft": True,
                                        "target_commitish": windows, "body": rn.first_app_release("Windows")},
          f"the first Windows draft is {got['windows']}")
    git(repo, "tag", "windows-v1.1", first)
    got = plans_at(windows, "1.2", [])
    check("- Windows'." in got["windows"]["payload"]["body"] and "Linux's" not in got["windows"]["payload"]["body"],
          f"the Windows draft does not gather its notes since its own release: {got['windows']}")
    mine = {"id": 5, "draft": True, "tag_name": "windows-v1.2", "target_commitish": windows, "body": got["windows"]["payload"]["body"]}
    server = {"id": 6, "draft": True, "tag_name": "snapshot-1.1", "body": got["server"]["payload"]["body"]}
    got = plans_at(windows, "1.2", [mine, server])
    check(got["windows"]["action"] == "none" and got["server"]["action"] == "update" and got["server"]["draft_id"] == "6",
          f"two lines' drafts are taken for two of one, or one behind the list's first page is missed: {got}")
    later = change("docs/a.md")
    git(repo, "tag", "snapshot-1.3")
    got = plans_at(later, "1.3", [mine])
    check(got["windows"]["action"] == "update" and got["windows"]["payload"]["target_commitish"] == later
          and got["windows"]["payload"]["tag_name"] == "windows-v1.2", f"an app's draft does not move to the newer snapshot: {got['windows']}")
    got = plans_at(later, "1.3", [{**mine, "body": "the owner's words"}])
    check(got["windows"]["action"] == "leave", f"an edited app's draft is overwritten: {got['windows']}")

if failures:
    print("RELEASE NOTES SELFTEST FAILED:")
    for f in failures:
        print(f"  - {f}")
    sys.exit(1)
print("release notes selftest OK: a pull request's note is read, refused or exempt as it should; the draft gathers the "
      "range's notes in the house order and sees an edit; the drafts are created, moved or left as release.yml needs")
