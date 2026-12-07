# ADR 0163 — An object restores what it deleted from a trash of its own, behind one door on every UI

- Status: Accepted
- Built: yes — the contract's `purgeAfter`, the backend, the core's `MediaTrash` and `PotTrash` with the header's
  `TRASH`, the web, Android, Apple (iOS, macOS, tvOS's Pot without a trash), Linux and Windows, 2026-12-07; passed as
  throwaways on the web, an API 37 Android emulator, an iOS 27.2 simulator, Linux (Broadway) and the Windows VM. The
  Mac was built, not clicked (inbox #1445).
- Date: 2026-12-07

## Context

Two applications delete something inside an object and keep it restorable for the node trash's retention
(`veyq.node.trash.retention`, [ADR 0061](0061-node-deletion-reversible-node-trash.md)): a Memory its media
([ADR 0113](0113-memories-media-are-blobs-of-cores-blob-service.md) decision 5,
[uc.memory.delete-media](../features/memory/use-cases/uc.memory.delete-media.md)) and a Pot its entries
([ADR 0108](0108-expenses-a-pot-is-a-node-its-entries-are-sealed-revisions.md) decision 6,
[uc.expenses.entry-history](../features/expenses/use-cases/uc.expenses.entry-history.md)). Each surface drew them
differently, measured 2026-12-07 on the branch of that day:

- A Memory's media trash was the web's alone (its *Trash* tab). The four apps offered a deleted photo back only
  through the toast's *Undo*; after that, nothing in an app brought it back. The core held the generated calls
  (`listNodeMedia` with `state=trashed`, `restoreMedia`, `purgeMedia`) and `MemoryRights.mediaTrash`, but no model
  listed the trash.
- A Pot's deleted entries stood as a section under its live list on every surface. On the web a row opened the entry
  editor, which offered *Restore*. In the apps it opened the entry's history, which offered it there.
- The web's Trash tab said "30 days" in its words, while the window is the operator's to configure.

The owner, testing the Linux app, deleted a photo and found no way back to it. They then asked for one trash per
object, alike in every UI (2026-12-07).

## Decision

1. **Each object that deletes something inside itself keeps a trash of its own**: a Memory for its media (photos,
   videos, tracks, music), and a Pot for its entries. This holds on the web and in every app. The space's trash stays
   the trash of nodes (ADR 0061 decision 3). A medium or an entry never shows there, and a node never shows in an
   object's trash.
2. **The door is named *Trash***, and it sits where the platform keeps the object's own views or actions:
   - **On the web, a tab.** A Memory keeps its *Trash* tab. A Pot gets one beside *Entries*, *Overview* and
     *Settings*.
   - **In the apps, the trash among the object's header actions**, an entry of the header's ⋯ menu (the core's
     `HeaderAction.TRASH` in the plan's menu slot, [ADR 0110](0110-a-node-header-shows-its-actions-by-priority-as-many-as-fit.md);
     a link's Pot offers it among the guest's actions). It opens a sheet, as the space's trash already does on every app:
     Android's bottom sheet, Apple's sheet, Linux's `AdwDialog`, Windows' `ContentDialog`. A Memory's trash is offered
     online only (its listing is never kept); a Pot's opens offline too, with *Restore* off. A TV's Pot offers none.

   The door is offered wherever the reader may read the trash (decision 4). An empty trash says so.
3. **A Memory's trash offers in every app what the web's offers:**
   - the trashed media as a grid of thumbnails, newest deleted first;
   - a selection over them;
   - *Restore* and *Delete forever* for one medium or for the selection, *Delete forever* behind a confirmation.

   Each medium is one call, and a refusal does not stop the rest. Every refused medium, a restore's or a purge's, is
   named with its reason and the trash read anew, as
   [uc.memory.delete-media](../features/memory/use-cases/uc.memory.delete-media.md) E7 holds, on the web too. A
   medium with no picture of its own (a GPX track, a music track) shows its kind's glyph and its sealed name, never
   a placeholder. The logic is
   one model in the Kotlin core, and each app draws only its own UI
   ([ADR 0161](0161-an-apps-logic-is-the-kotlin-cores-each-platform-draws-only-its-own-ui.md)). The web keeps its own
   TypeScript for both trashes (`useMediaTrash`, `potTrash.ts` twinning the core's `PotTrash`) until it draws Memories'
   media and the Pot from the core ([ADR 0155](0155-the-web-draws-over-the-kotlin-core-application-by-application-after-a-measured-pilot.md)).
4. **A Pot's trash lists its deleted entries**, newest deleted first, each with the day it was deleted and the day it
   can be restored until (days, not moments).
   - **Restore sits on the row**, for a writer (a member, or a `READ_WRITE` guest) while the window lasts. Tapping
     the row still opens the entry's history.
   - **The Pot's trash has no *Delete forever*:** no guest action erases anything at once (ADR 0108 decision 6).
     Past the window a row stays and says it can no longer be restored, and its receipts are erased.
   - **A `READ` guest sees the trash without *Restore*.** A reader who may not restore reads no restore sentence in
     the trash's hint (owner 2026-12-07), and a deleted entry opened from its row says one only where it offers
     *Restore* (not to a reader, not past the window).
   - **A row's restore refused as stale** (`409 stale_revision`) says the entry changed meanwhile and the trash was
     read again.
   - **The live list no longer carries a *Deleted entries* section.**
5. **A trash says its window as the server counts it**, never as a number in its words. Each row carries when it will
   be erased:
   - a trashed medium's `purgeAfter`, derived at the resource boundary from the configured retention, as a trashed
     node's already is;
   - a deleted entry's end of restore, which its read already carries.

## Consequences

- **Each object's trash reaches the same place on every surface.** A photo deleted in an app comes back in that app
  after its toast is gone, just as on the web.
- **The media contract grows by one field.** A row of `listNodeMedia`'s `trashed` listing gets `purgeAfter`, so the
  phases run contracts → backend → core → clients. The Pot's trash needs no contract change.
- **Rejected:**
  - **A tab everywhere.** The apps' Pot has no view switcher on Linux and Windows. The space's trash already set the
    sheet as the apps' form.
  - **A list first, with the grid and the selection later.** The model is the core's, so parity costs each app only
    its drawing.
  - **Restore only through the history.** It hid the one action the trash exists for one screen deeper.
  - **One trash across objects.** ADR 0061 rejected that (b) on purpose. A trash is read where its object is opened.
- **Left out on purpose:**
  - A group's restore on Apple, Linux and Windows is its own gap, not part of this decision.
  - Journal's snapshot history is not built yet
    ([ADR 0133](0133-a-memorys-journal-is-a-sealed-crdt-log-whose-snapshots-only-members-write.md)).
