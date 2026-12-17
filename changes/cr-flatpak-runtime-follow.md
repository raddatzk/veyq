---
id: cr-flatpak-runtime-follow
title: The Flatpak runtimes' pins get an updater — a weekly follow reads Flathub's commits, copies them and proposes them
status: in-progress
adrs: ["0139", "0158"]
invariants:
  - every pin has an updater, and a pin no updater reaches is red in `pins` (ADR 0158 decision 1)
  - a pinned commit is copied into our private package before Flathub can drop it (ADR 0139 decision 2)
  - the job that runs flatpak over Flathub's answers holds no secret; the jobs that hold one run only the default branch's code and take the read as data, checked
  - nothing merges by itself: the follow proposes, a person merges
---

## Goal

Inbox #1448. `src/mobile/linux/flatpak/runtime.pins` pins ten Flathub commits and nothing moves them: Renovate has no
datasource for an OSTree commit, and `scripts/pin_inventory.py` does not see the file, so `pins` is green over ten
pins no updater reaches. The SDK we compile and test with ages while a person's machine runs Flathub's current
runtime. Measured 2026-12-17: `org.flatpak.Builder/x86_64/stable` had already moved on Flathub (`1ae5ea18…` against
the pinned `b9c7850b…`).

## Decisions (within ADR 0139 decision 2 and ADR 0158 decisions 1 and 4)

1. **The read.** `run.py runtime-heads` asks Flathub, in the builder image `linux/flatpak/Containerfile` names
   (unprivileged, no volume), for the commit of every ref `runtime.pins` names: `flatpak remote-info --show-commit`
   over the remote added from `flathub.flatpakrepo`, whose key verifies the signed summary the answer comes from.
   Measured 2026-12-17: about two seconds for four refs from one host for both architectures; an unreachable Flathub
   (`--network none`) and an unknown ref each exit 1.
2. **The follow.** `scripts/flatpak_pin_follow.py follow` runs that read and writes each moved commit into
   `runtime.pins`, and the header's read date with it; a current pin is left, byte for byte. It refuses, writing
   nothing, when the read fails, answers for fewer or other refs than the file pins, or answers anything but 64 hex.
   Only the commit moves, never the branch: 51 → 52 stays a person's bump (ADR 0139 decision 2).
3. **The workflow** `flatpak-runtime-follow.yml`, Saturday after Renovate: a read-only job runs the follow and uploads
   the file; when a commit moved, `flatpak-runtime.yml` (now also `workflow_call`) copies the moved commits into the
   private package at once — so the copy no longer waits for the merge, which may come later than Flathub's ten days;
   then a job in the environment `renovate` checks the upload against the default branch's file (`accept`: the same
   refs in the same order, only commits and the read date moved), commits it as the App's bot onto
   `flatpak-runtime/follow` and opens or updates one pull request. The App's token is minted for contents and pull
   requests alone. A pull request from it is an updater's: no release note (`release_notes.py`'s `UPDATERS`).
4. **The inventory sees the file.** A new shape, `flatpak-commit`: every line of a tracked `runtime.pins`. It is a
   **followed pin**: reached when a scheduled workflow runs `scripts/flatpak_pin_follow.py follow`, and the follow
   reads that file — the follow's own constant, the way Renovate's extraction is the authority for the rest.

## Phases

One phase. Done when:
- `flatpak_pin_follow_selftest.py` green, with its bites: a stale pin moved and only it, a current one left byte for
  byte, an unreachable Flathub (the read run with a `docker` that fails) red with nothing written, a partial or
  malformed answer red, `accept` refusing a moved branch, an added, dropped or reordered ref and a changed comment;
  `pin_inventory_selftest.py` green with a followed pin reached, and unreached without the workflow, without its
  schedule, or with a follow that names another file;
- every `scripts/validate_*.py` and `scripts/*_selftest.py` green, `actionlint` clean;
- ADR 0139 decision 2 and ADR 0158 say it, the site's testing page names the workflow, inbox #1448 deleted, this CR
  deleted.
