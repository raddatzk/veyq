---
id: cr-object-trash
title: One trash per object on every UI — a Memory's media and a Pot's deleted entries behind a door named Trash
status: planned
satisfies: ["uc.memory.delete-media", "uc.expenses.entry-history", "uc.expenses.record-entries"]
adrs: ["0163", "0061", "0108", "0113", "0161", "0110", "0155"]
invariants:
  - "a trash row carries when it is erased as the server counts it; no client words hold a number of days (ADR 0163 decision 5)"
  - "a Pot's trash erases nothing: no Delete forever, a READ guest sees it without Restore (ADR 0108 decision 6, ADR 0163 decision 4)"
  - "the logic is the Kotlin core's; each app draws only its own UI (ADR 0161)"
  - "operator-blind unchanged: purgeAfter is derived from deletedAt and the configured window, never stored, never content"
---

## Goal

Build [ADR 0163](../docs/decisions/0163-an-object-restores-what-it-deleted-from-a-trash-of-its-own-behind-one-door-on-every-ui.md):
a Memory's media trash in all four apps with the web's offer (grid, selection, Restore, Delete forever), and a Pot's
deleted entries moved out of its live list into a trash of their own with Restore on the row — a tab on the web, the
object's header action opening a sheet in the apps. Every trash says its window from the server (inbox #1438).

## Context & constraints

Measured 2026-12-07 on `claude/windows-cr-f6c73c` (`f18338150`), a read-only sweep (`grep -rn` over the named trees):

- **Web, media trash:** `MemoryDetail.vue:988,1213-1272` (the tab), `useMediaTrash.ts` (listing `listNodeMedia` with
  `state=trashed` in `media.ts:882-890`; one `restoreMedia` / `purgeMedia` per id, `useMediaTrash.ts:73,201`; a refusal
  named and the tab re-listed; blocked media never restored, `:167`). Its words hard-code "30 days"
  (`features/memories/i18n.ts:250` and `:660`).
- **Web, Pot:** `PotDetail.vue:125-134` has tabs *Entries / Overview / Settings*; `EntriesPanel.vue:79-88` lists the
  deleted entries under the live ones; a row opens `EntryEditor.vue`, whose *Restore* is at `:581`.
- **Contract:** a `trashed` row of `listNodeMedia` carries `deletedAt` + `deletedBy`
  (`contracts/api/memories/media.openapi.yaml:157-160`), no `purgeAfter`; a trashed node's row derives one
  (`contracts/api/content.openapi.yaml:1629-1633`). The window is `veyq.node.trash.retention`
  (`src/backend/core/src/main/resources/application.properties:150`).
- **Core:** the generated `MediaApi` has `listNodeMedia(…, state)`, `restoreMedia`, `purgeMedia`; only
  `MemoryMedia.restore` is used (`MemoryMedia.kt:357`, Undo). `MemoryRights.mediaTrash` (`MemoryRights.kt:72,111`) is
  read by no platform. `GalleryModel.restored()` (`:1267`) exists for a trash view, called only by the web
  (`GalleryWeb.kt:156`). `restoreMedia` / `purgeMedia` never queue offline (`QueuedTest.kt:283`). The space's trash
  is `navigation/TrashSheet.kt` with its bridge calls `Trash.*` (`Wire.kt:1092-1104`) — the pattern to follow.
- **Core, Pot:** `PotView.deletedEntries` (`:165`, no time filter), `restorable` (`:183`), `PotModel.Op.Restore` (`:97`),
  bridge `Pot.Restore` (`Wire.kt:544`).
- **Apps today:** media — Undo only. Pot deleted entries — Android `PotScreen.kt:176` / `EntryHistory.kt:57-80`;
  Apple `PotScreen.swift:160` / `EntryHistory.swift:45-61`; Linux `pot.rs:386-391` / `entry_history.rs:128-137`;
  Windows `PotPage.cs:516` / `EntryHistoryDialog.cs:76-95`. The space trash's sheets: Android `SpaceTrash.kt`, Apple
  `SpaceTrash.swift`, Linux `core_ui/trash.rs`, Windows `TrashDialog.cs` (whose header comments still say "from the
  switcher's menu" — fix in passing).
- **Unverified, check in phase 1:** whether a trashed GPX track or music track shows in the web's Trash tab (they are
  media); whether the server refuses a Pot entry's restore past the window or only the client does
  (`receiptRules.ts:71`). If the server does not, say so in the CR's retrospective and file it; this CR keeps the
  client's rule.

## Decisions (technical, settled here)

1. **`purgeAfter` on a trashed medium** — `listNodeMedia`'s row gets `purgeAfter` (date-time), present on a `trashed`
   row and absent on an `active` one, described as the node's is (derived, never stored). The web's and the core's
   trash words say "until {date}" from it.
2. **One core model for a Memory's trash, `memories/MediaTrash`** — opened over a node (its rights from
   `MemoryRights.mediaTrash`), it reads the trashed listing newest deleted first, holds the selection, restores or
   purges one medium or the selection (one call each, refusals named per reason as uc.memory.delete-media E7), re-lists
   after a refusal, and tells the open gallery through `GalleryModel.restored()`. Thumbnails come from the gallery's
   existing tier reads. The web keeps `useMediaTrash` unless moving it onto the core is a one-file change (ADR 0155: the
   web draws from the core application by application — not this CR's slice).
3. **The door is a header action** — the core's header plan (ADR 0110) offers `HeaderAction.TRASH` on a Memory where
   `mediaTrash` holds and on a Pot to every reader; each app draws it as it draws the space trash's level tool.
4. **A Pot's trash is a view over `PotView.deletedEntries`** — each row with its deletion time and `restorable` /
   until-when; *Restore* on the row through `Pot.Restore` (a `409 stale_revision` reloads, uc E3); the live list drops
   its deleted section on every surface.

## Inventory (locators — run, read as lists)

- `grep -rn "deletedEntries\|entries_deleted_title\|deletedTitle" src/web/src src/mobile --include=*.{vue,ts,kt,swift,rs,cs}`
- `grep -rn "SpaceTrash\|TrashSheet\|TrashDialog\|core_ui/trash" src/mobile --include=*.{kt,swift,rs,cs}`
- `grep -rn "mediaTrash\|useMediaTrash\|memory.trash" src/web/src src/mobile`
- The words: `src/mobile/words/words.json` (`trash_*`, `entries_deleted_*`, `memory_trash*`) and the web's
  `features/memories/i18n.ts`, `features/expenses/i18n.ts`.

## Phases

1. **Contracts + backend** — `purgeAfter` on a trashed medium's row; the resource derives it from `deletedAt` and the
   retention. Done when: `./gradlew check` green in `src/backend`; the generated TypeScript and Kotlin models carry it
   (one use in each, per changes/README).
2. **Core + bridge** — `MediaTrash`, the header's `TRASH` for a Memory and a Pot, the Pot trash's view and row restore;
   bridge calls `MediaTrash.*` and `PotTrash.*` with their watches, mirroring `Trash.*`. Done when: the core's JVM tests
   and `compileKotlinJs` green, a live test lists, restores and purges a trashed medium on a throwaway.
3. **Web** — the Pot's *Trash* tab (moved out of `EntriesPanel`, Restore on the row), both trashes' words from
   `purgeAfter` / until-when. Done when: `pnpm run check` green and both clicked in a browser.
4. **Android**, 5. **Apple**, 6. **Linux**, 7. **Windows** — the header's Trash opening the platform's sheet: the media
   grid with selection, Restore, Delete forever (confirmed); the Pot's list with Restore on the row; the live list
   without its deleted section. Each done when: the platform's check green (src/mobile/CLAUDE.md) and a pass as a
   throwaway: delete a photo, close its toast, restore it from the trash, purge another; delete an entry, restore it
   from the Pot's trash; as a `READ` guest see no Restore.
8. **Docs** — the Use pages EN+DE (`site/src/content/docs/memories/photo-trash.mdx`, the Pot's
   `expenses/record-an-expense.mdx` and their `de/` twins), `docs/crosscutting/native-apps.md` § Built, ADR 0163's
   `Built:` line; inbox #1438 deleted.

## Definition of done

Every phase's Done-when holds; `scripts/validate_*.py` green; ADR 0163 says `Built: yes`; no client word names a number
of days for a trash.

## Retrospective

(written at the end)
