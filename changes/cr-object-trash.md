---
id: cr-object-trash
title: One trash per object on every UI — a Memory's media and a Pot's deleted entries behind a door named Trash
status: in-progress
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
- **A trashed GPX track or music track shows in the web's Trash tab** (measured 2026-12-07, phase 1): the server cannot
  tell them apart (their type is sealed in the blob meta; `MediaStore.listNodeTrashed` filters nothing), and
  `useMediaTrash` lists every trashed medium. A throwaway probe beside `MemoryDetail.tracks.test.ts` (the member's
  detail over `galleryFakeStore`, the `trashed` listing answering the track with `deletedAt`; `pnpm exec vitest run`)
  drew one `.memory-trash-tile` each for a GPX and an `audio/mpeg` track, not the empty state: a generic `file` icon
  named only "Open item 1", selectable, with Restore and Delete forever. So the media trash already holds tracks and
  music (ADR 0163 decision 1); how a track's tile looks is phase 2's question (Retrospective).
- **The server does not refuse a Pot entry's restore past the window; only the clients do** (measured 2026-12-07,
  phase 1): a throwaway `@QuarkusTest` in `:apps:expenses` (`./gradlew :apps:expenses:test --tests …`) appended an
  entry, its tombstone, backdated the tombstone's `createdAt` 31 days under `P30D` (one row moved), then revision 3,
  a restore: `204`, listed after. `PotRevisionStore.append` has no time check; uc.expenses.entry-history E2 is held by
  `receiptRules.ts` `restoreOffered` and the core's `PotView.restorable`. Filed as inbox #1440; this CR keeps the
  clients' rule.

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
   **A medium with no picture** (a GPX track, a music track — the server cannot tell them apart, their type is sealed)
   shows its sealed name and a glyph of its kind (track, music) instead of a thumbnail, never "Open item N" (the
   owner, 2026-12-07); the web's Trash tab takes the same in phase 3. A server-side refusal of a Pot entry's restore
   past its window stays out of this CR (inbox #1440, the owner).
3. **The door is a header action** — the core's header plan (ADR 0110) offers `HeaderAction.TRASH` on a Memory where
   `mediaTrash` holds and on a Pot to every reader; each app draws it as it draws the space trash's level tool.
4. **A Pot's trash is a view over `PotView.deletedEntries`** — each row with its deletion time and `restorable` /
   until-when; *Restore* on the row through `Pot.Restore` (a `409 stale_revision` reloads, uc E3); the live list drops
   its deleted section on every surface.
5. **Phase 2's open points, settled** (the owner 2026-12-07 for a and c, the coordinator for the rest, each as phase
   2's retrospective recommended): (a) TRASH stays in the header's MENU slot, an entry of its ⋯ menu; (b) a Memory's
   trash is offered online only, a Pot's offline too with Restore off; (c) a Pot's trash lists **newest deleted
   first**, as a Memory's — a change to `PotTrash` in phase 3, with its test; (d) a refused purge is named per reason
   on every surface, the web included (phase 3); (e) a Pot's trash shows days, not moments; (f) each app's phase
   drops its deleted section, the last app phase removes `PotView.Shown.deleted`; (g) the no-op TRASH entry each
   platform carries until its phase is replaced there, and each desktop app sends `HeaderFacts.pot` in its phase.
6. **Phase 3's open points, settled** (2026-12-07): (a) the Pot on the web keeps its own TypeScript, `potTrash.ts`
   twinning the core's `PotTrash` rule, as decision 2 reasons for the media (the Pot is not on the core, ADR 0155);
   (b) the core names a trashed GPX track as the web does — its listed name, else the file name without `.gpx` —,
   in phase 4's first commit; (c) the owner: a reader's Pot trash hint carries no restore sentence, and a refused
   row restore (`409 stale_revision`) says the entry changed meanwhile and the trash was reloaded — new words, web
   and apps, in phase 4's first commit; (d) phase 8 adds Delete forever's refusals to uc.memory.delete-media E7 and
   drops its "30 days" in User impact; (e) two findings outside this CR go to the inbox in phase 8: the web's
   `formatVectors.test.ts` fails under Node 26.14 (ICU 79.1, the file says 26 ships 78.3), and an optimistic upload
   tile stays in the gallery after the photo is trashed in the same session.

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

- **Phase 1 (2026-12-07):** the plan held — one optional response field, no red anywhere, both generated models
  diffed clean against a regenerated baseline (only `purgeAfter` and the `state` description moved). What the refine
  left open came out of the "Unverified" items, not the code: a trashed track draws as an anonymous file tile in the
  web's trash (so `MediaTrash` in phase 2 has a tile to decide), and the server holds no window for a Pot restore
  (#1440). Root cause: the refine named both as questions rather than answering them with a probe, which cost
  minutes. **Next time:** an "Unverified" bullet that a throwaway test can answer is answered at refine, so the phases
  plan against the answer.
- A throwaway probe's `rm` met the interactive `rm -i` alias again (changes/README already names it) and left the file
  until `rm -f`; `git status --short` before the commit caught it.
- **Phase 2 (2026-12-07):** the core held to the plan: `MediaTrash` (the listing paged with `state=trashed`, newest
  deleted first, the selection, Restore and a confirmed Delete forever with a refusal named per reason, re-listed after
  one), `PotTrash` over `PotView.deletedEntries` through `PotModel.restore`, `HeaderAction.TRASH` and the bridge's
  `MediaTrash.*` / `PotTrash.*`; a live throwaway listed, restored and purged two photos (`LiveMediaTrashTest`). What
  bit was outside the model: (1) the bridge's generated names. Two new nested `Row` classes renamed the space trash's
  generated `Row` to `TrashShownRow` (`Bindings.rustNames`: the last part, or the last two where it is taken twice),
  and only Windows' `TrashDialog.cs` named it — every JVM test, the Linux build and the guards stayed green; the
  Windows build alone caught it. They are `TrashedMedium` / `TrashedEntry` now. (2) A new `Call` field the C# makes
  `required` (`HeaderFacts.pot`) is red only in the Windows build, too. (3) `validate_mobile_ui_direction.py` failed
  closed on the two new wire prefixes, as designed (`MediaTrash` → memories, `PotTrash` → expenses). Root cause of (1)
  and (2): a wire change's blast radius reaches a platform's hand-written code by generated name, which only that
  platform's compile sees. **Next time:** a phase that adds wire types runs `windows/run.py build` early, not last,
  and names a new nested wire class by what it is, never `Row`. The Linux build's Fedora step was SIGKILLed twice by
  the Docker VM's 7.7 GiB (rustc of the lib test) and passed on a third run unchanged — a host limit, not the change.
- **Phase 3 (2026-12-07):** the web held to the plan with its own TypeScript, as decision 2 has it: `useMediaTrash`
  gained what each tile says (its day from `purgeAfter`, a GPX track or music track as its kind's glyph with its sealed
  name — the Map and Music tabs' naming, so a file name loses `.gpx` — never "Open item N") and a refused purge named per
  reason; the Pot's *Trash* tab is `PotTrashPanel` over `domain/potTrash.ts` (the core's `PotTrash` rule twinned, not
  drawn from it: the web's Pot is not on the core yet, ADR 0155), the live list lost its deleted section, and `PotTrash`
  in the core lists newest deleted first. The words are twins of the apps' (`web.json`), and `entry_stale` is read from
  the catalog for a stale row restore. A throwaway pass clicked it all (two photos, a track and a music track trashed;
  each tile "Bis 6.1.2027"; one restored, the track purged; two Pot entries deleted, listed newest deleted first,
  one restored from its row; a `READ` link's trash without Restore). What bit: nothing in the change — `pnpm run check`'s
  one red is `formatVectors.test.ts`, the format vectors written under ICU 78 while this machine's Node 26.14 carries
  ICU 79.1, red on any tree here. **Next time:** a phase whose check is red for the machine says so before the first
  edit (a baseline run), so the red is not mistaken for the change's.
- **Phase 4 (2026-12-07):** Android held to the plan. Its first commit was decision 6's: the core names an unnamed GPX
  track by its file without `.gpx` (`Gpx.trackName`), a Pot's trash tells a reader no restore sentence
  (`pot_trash_hint_reader`, `PotTrash.State.hint`, on the bridge's `PotTrashShown`) and a stale row restore says the
  entry changed and the trash was read again (`pot_trash_stale`), both twinned on the web. Then the header's ⋯ *Trash*
  opens `MediaTrashSheet` (square tiles, a tap selects, a long press offers Restore and Delete forever for one, the bar
  under the grid acts on the selection, Delete forever asked first) and `PotTrashSheet` (newest deleted first, days,
  Restore on a writer's row; a link's Pot offers it on the link's bar, a `READ` guest without Restore); the Pot's live
  list lost its deleted section, and a trash row opens the deleted entry, which now says its window by the window, not by
  the reader's right (a `READ` guest had read "can no longer be restored" within it). A throwaway pass clicked it all on
  an API 37 emulator. What bit was the machine, not the change: **the debug app reached no dev instance at all** — on
  Android 17 an app targeting 37 is kept off a private address (10.0.2.2) without `ACCESS_LOCAL_NETWORK`, a runtime
  permission the manifest does not declare (`run-as app.veyq` timed out where the shell's `nc` answered); the pass ran with
  the permission declared in an uncommitted debug manifest and granted by `pm grant`. Root cause: every earlier Android
  pass ran on API 36, and the new Mac has only an API 37 phone image. **Next time:** a pass on a new emulator image
  first proves the app reaches the dev instance (`run-as app.veyq toybox nc -z 10.0.2.2 8080` does not prove it; the
  sign-in does) before anything is built on it; whether the app declares the permission (a LAN-mode server is a private
  address too) is handed back.
- **Phase 5 (2026-12-07):** Apple held to the plan, on `SpaceTrash.swift`'s shape: the header's ⋯ *Trash* (an own
  action now, where phase 2 left none) opens `MediaTrashSheet` (a `LazyVGrid` of square tiles, a tap selects, the
  context menu offers Restore and Delete forever for one, the bar under the grid wraps to two rows where German does not
  fit one, Delete forever asked with the ids handed in) and `PotTrashSheet` (Restore on a writer's row; a link's Pot
  offers it beside Bookmark and Report through the guest actions, a `READ` guest's rows without Restore), each held by
  its application's holding; the Pot page draws `PotModel.headerActions` now, lost its deleted section, and its trash
  sheet is shown only by the front tab's page (a `TabView` keeps every tab's page alive, so a page behind would present
  it twice). `DeletedEntrySheet` says the window by `expired`, as Android's. A throwaway pass clicked it all on an iOS 27
  iPhone 17 simulator. What bit was the tooling, not the change: the project has no `Veyq` scheme (`-target Veyq`
  builds), and the simulator tool refuses to type or paste, so every field was filled by tapping the on-screen keys and
  the link through *Open a link*'s `PasteButton` over `simctl`'s pasteboard. The Mac was built, not clicked: a background
  subagent gets no full-screen control. **Next time:** a pass that types plans for tapped keys (or `devlogin.py`'s
  fills) from the start, and the Mac's click-through goes to a session that holds the screen.
- **Phase 6 (2026-12-07):** Linux held to the plan, on `core_ui/trash.rs`'s shape: the header's ⋯ *Trash* is a page's
  window action now (`memory-trash`, `pot-trash`; a row's plan never holds it) opening `media_trash.rs` (an `AdwDialog`:
  square tiles on the core's `TileGrid` through `tiles::framed`, the level tiles' width-following factored out; a tile
  is the toggle, its check under it beside "Until {day}"; a right click or long press offers Restore and Delete forever
  for one; an `ActionBar` acts on the selection; Delete forever asked in an `AdwAlertDialog`) and `pot_trash.rs` (a boxed
  list newest deleted first, days, Restore on a writer's row, the reader's hint); a link's Pot offers *Trash* in the
  guest's ⋯ menu beside Report (`hidden-when` its action is disabled), a `READ` guest's rows without Restore. The header
  learns the page whose own entries join its plan through one `header::Own` (file, gallery, kept link or Pot) instead of
  three positional ids, so `HeaderFacts.pot` is sent. The Pot's live list lost its deleted section, and
  `entry_history` had the `READ`-guest bug too (`restorable` chose the window's sentence): it says the window by the
  trash row's `expired` now. A throwaway pass clicked it all in the Broadway harness. What bit: (1)
  `validate_mobile_platform_guidelines` refused the tile's check laid over the picture (`linux-floating-button`), and (2)
  a portrait picture's natural height stretched the first grid's tiles — both answered by what `tiles.rs` already did
  (the check beside the line, the tile the toggle, the core's frame), plus a picture cut to its middle square. (3) The
  Fedora step's rustc was SIGKILLed on the baseline and the first build, green on the next run unchanged (the host's
  7.7 GiB, as phase 2 met). (4) Broadway: a header menu's item clicked in a new page's batch, after the popover opened in
  the batch before, did nothing — open and click in one batch. Root cause of (1) and (2): the tile was drawn from
  Android's sheet before reading how Linux draws a selectable tile. **Next time:** a new Linux grid starts from
  `tiles.rs`, not from another platform's look. Found for phase 8: `entry_delete_confirm` still says an entry "can be
  restored from the deleted entries" (the place is the trash now), and `entry_deleted_hint` tells a `READ` reader
  "Restoring it counts it again" in the deleted entry's dialog — decision 6c's question again (all four apps and the web's `EntryEditor.vue` name it, by `grep`).
- **Phase 7 (2026-12-07):** Windows held to the plan, on `TrashDialog`'s shape: the header's More → *Trash* runs the
  page's `PageHooks.Trash` (a Memory's `MediaTrashDialog`, a Pot's `PotTrashDialog`, both `ContentDialog`s through
  `Dialogs.Show`); `NodeHeader.Facts` takes the Pot's id, so `HeaderFacts.pot` is sent. The media trash lays its tiles
  on a `Canvas` at the core's `View.Tiles` frames (as `LevelTiles`), a tile the toggle with its `CheckBox` in the corner
  and "Until {day}" under it, a context flyout for one, a `CommandBar` for the selection, Delete forever asked in place
  (one `ContentDialog` at a time). The Pot's trash is a list of cards newest deleted first; a card's History steps the
  trash aside for `EntryHistoryDialog` and reopens it after. A link's Pot offers *Trash* in the guest's bar's More beside
  Report (`KindBody.GuestTrash`, once the Pot read). The live list lost its deleted section; `EntryHistoryDialog` says
  the window by the trash row's `expired` (`PotTrashText.Expired`) — the `READ`-guest bug Linux had. Core: `Shown.deleted`
  removed (Windows was its last reader, by `grep`), and `PotModel.headerActions` offers no `TRASH` on a TV
  (`Opened.viewOnly`), each with its test. A throwaway pass clicked it all on the VM through `Veyq.Drive`. What bit: (1)
  the purge question's buttons fell below a 720 px window — the grid's height is now the window's less the dialog's
  chrome, clamped; (2) `Veyq.Tests` compiles only linked files, so the two testable rules moved into files of their own
  (`MediaTrashText`, `PotTrashText`); (3) the tooling: `run.py drive` takes each step as one argument (a bare
  `select x sleep 1500` ran nothing and printed nothing), a second `run --devlogin` meets the unlock (`--unlock`), and
  Linux's rustc was SIGKILLed once again, green rerun unchanged. Root cause of (1): the grid's height was sized for a
  big window and the pass's window is 720 px. **Next time:** a dialog's content is sized from the window it opens in
  from the start, and the first pass runs at the harness's default size.
- Left open for the owner by phase 2 (each built one way, a recommendation beside it in the hand-back): the header
  slot of `TRASH` (the menu); the media trash offered online only (its listing is never kept) while the Pot's opens
  offline too; the Pot trash's order (`deletedEntries`' by entry date, not newest deleted first); purge refusals named
  as restore refusals are (the web only re-lists); `PotView.Shown.deleted` and each app's deleted section kept until
  that app's phase; the header's Trash entry a no-op on Android, Linux and Windows until their phases (Apple draws
  none), and a Pot's `HeaderFacts.pot` sent by no desktop yet.
