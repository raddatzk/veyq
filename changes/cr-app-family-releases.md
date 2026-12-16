---
id: cr-app-family-releases
title: Each app family has its own version and release — the count, the workflow, the drafts; Linux and Windows first
status: planned
adrs: ["0165", "0139", "0091", "0057", "0097", "0164"]
invariants:
  - "a release carries the bytes a Checks run tested; nothing is built again at a promotion (ADR 0091 decision 5)"
  - "the tags `v<major>.<minor>` and GitHub's `latest` stay the server's alone (ADR 0165 decision 4)"
  - "an app release is signed by `app-release.yml`, and `veyqctl` accepts `release.yml`'s signature alone (ADR 0165 decision 4)"
  - "no version of an app reaches the wire (ADR 0057 § 4)"
---

# Each app family has its own version and release

## Why

ADR 0139 hangs the Flatpak and the MSIX on the server's release, under the server's number.
[ADR 0165](../docs/decisions/0165-each-app-family-has-its-own-version-and-release-under-the-platforms-one-major.md)
gives each app family its own. The old way is written and has never run on GitHub (inbox #913, #914), so it is rebuilt
before its first run instead of after.

**In scope:** the mechanism for all four families, and Linux and Windows through it. **Not in scope:** the APK, the DMG,
TestFlight and the stores (ADR 0164, CRs of their own). They join by a row in the families' file, their build jobs and
their signing job.

## Design

1. **The families' file**, `src/mobile/families.json`: per family its paths (shared and own) and its packages (file name
   pattern, media type, staging platform). It replaces `snapshot.APP_PLATFORMS` as the one list. `android` and `apple`
   stand in it with their paths and no packages yet.
2. **The count**, `scripts/app_family.py`: `version(family, commit)` is `VERSION`'s major and
   `git rev-list --count <base>..<commit> -- <paths>`, with the base and the refusals of
   `release_assets.tree_release` (shallow checkout, no commit on `VERSION`). `newer(family, version, tags)` refuses a
   version that is not above every `<family>-v<major>.*` tag. Markdown is excluded by pathspec.
3. **Who uses it:** `linux/run.py` and `windows/run.py` in place of `tree_release`; `checks.yml`'s `apps-stage` for the
   file names; the Flatpak's metainfo; the MSIX's `<major>.<minor>.0.0`. The snapshot's own tags keep the tree's version
   (`<version>-SNAPSHOT-<platform>`, `sha-<commit>-<platform>`): a snapshot is the tree's.
4. **`app-release.yml`**, dispatched on `main` with one input, the family. Its jobs, each with only what it writes:
   `check` (the rules below), `pull`, `msix-sign` (Windows alone, moved from `release.yml` with its environment),
   `sign` (the release names and signatures on `veyq-apps`, the manifest, a `sign-blob` bundle per file), `publish` (the
   tag, the files, the draft published last, `make_latest=false`), `refused`.
   `scripts/app_release.py check` refuses unless: exactly one draft of this family exists; its target commit is on `main`
   and carries a signed snapshot of this family's packages; the draft's version is the commit's count and newer than the
   family's last release; nothing stands under **Needs a note**; for Windows, the signer's certificate is committed.
5. **The server's release gets simpler:** `release.yml` loses `apps` and `msix-sign`, `promote.py` its check 9,
   `release_assets.py` the `apps` key. `promote.py` and `release_notes.py` count only the server's drafts, so an app's
   draft beside it is no "second draft".
6. **The drafts.** `publish.yml`'s `release-draft` writes one per line that has something new, the family's on the tag it
   will get (`linux-v1.87`), its target the snapshot's commit. A pull request's `## Release note` takes five more
   headings: **The apps** (an item for every family), **Android**, **Apple**, **Linux**, **Windows**. An item under them
   goes to those drafts alone. A family with commits and no item gets a draft that says so under **Needs a note**.
7. **About veyq** shows family, version and commit, handed in by each platform's build. A developer's build says
   `dev` and the commit. The core builds no version in, so a commit does not invalidate its build.

## Inventory (locators — run, read as lists)

| What | Command |
|---|---|
| Readers of the tree's version among the apps | `git grep -n tree_release -- src/mobile scripts` |
| The packages' one list and its readers | `git grep -n -e APP_PLATFORMS -e app_digests -e app_layers -- scripts .github` |
| The jobs that move | `git grep -n -e 'msix-sign' -e 'veyq-apps' -- .github scripts infra docs site` |
| The manifest's `apps` key | `git grep -n -e '"apps"' -e '`apps`' -- scripts docs site infra` |
| What lists releases or drafts | `git grep -n -e 'choose_draft' -e 'RELEASE_TAG' -e 'releases?per_page' -- scripts src .github` |
| *About veyq* on every app | `git grep -l -i -e about_title -e abouttitle -- src/mobile` |

## Phases

**Phase 1 — the count.** Design 1 to 3 without the workflow. `scripts/app_family_selftest.py` over a throwaway
repository: a commit in one family moves that one alone, one in the core moves all four, one in the backend or in
Markdown none; a moved path that lowers the count is refused; a shallow clone is refused. A guard holds that every path
in the file exists and that every directory under `src/mobile/` belongs to a family or is named as belonging to none;
bite-proved. Done when: the selftest, the guard and `run.py package`/`flatpak`'s version step green on both desktops.

**Phase 2 — the workflow.** Design 4 and 5, with `validate_release_identity.py` taught the second release identity: who
may sign, tag and publish what, and that `release.yml` touches no app package any more.
`scripts/app_release_selftest.py` drives every refusal through a fake registry and git, as `promote_selftest.py` does.
Done when: both selftests and all guards green, each new assertion bite-proved.

**Phase 3 — the drafts.** Design 6. `release_notes_selftest.py`'s cases for each heading, for two drafts side by side,
and for a family without a note. `CONTRIBUTING.md` says which heading to use. Done when: green.

**Phase 4 — About veyq.** Design 7 on the four apps, the words in `words.json`. Done when: each app's own check green,
and seen once on each platform.

**Phase 5 — docs and site.** ADR 0139's decisions 8 to 11 pointed at what stands; ADR 0165's `Built` line;
release-and-deployment; `infra/README.md` § Cutting a release; *Install the app* (EN and DE) and *Verify it yourself*
with `app-release.yml`'s identity. Done when: the trust chain and the site's check green.

## What this cannot prove here

No workflow runs before the branch reaches GitHub: the first Checks run builds the packages (#914), the first Publish
writes the drafts, and the first Windows release needs the owner's certificate (#913). ADR 0165's `Built` line names
those as owed until they ran. The first app release also waits for a server release that reads GitHub's list in pages
(ADR 0097).

## Definition of done

The five phases' done-whens; the CR's lessons moved to where they bind and this file deleted.

## Retrospective

_(filled by the implementer)_
