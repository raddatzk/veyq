---
id: cr-gallery-marks-filter-counts
title: The gallery's marks filter says how many photos each choice shows
status: planned
satisfies: ["uc.memory.gallery"]
adrs: ["0068", "0149", "0155"]
invariants:
  - the numbers are computed on the client from the marks and the listing already open; no request, contract or stored field is added
  - the numbers count media, never people - nothing on the screen says who marked what (ADR 0068 decision 6)
  - a gallery opens on All, and the filter is stored nowhere
---

## Goal

The marks filter (*All / Everyone's / Only mine*) gives no hint that a Memory has a selection: a member finds out by
trying each choice. Each choice now carries the number of media it shows, e.g. **All 500 · Everyone's 32 · Only mine 12**
(inbox #1452).

## Decisions

1. **The gallery still opens on All** (owner 2026-12-25). Rejected: opening on *Only mine* or *Everyone's* as soon as
   marks exist. One heart would hide the rest of the Memory, another member's heart would change what you see, and a fresh
   upload would be invisible because nobody has marked it yet.
2. **A number is what choosing that option shows.** It counts the listed photos and videos that pass the option's mark
   test AND the chips and the text in force. So the chosen option's number always equals the tiles in the grid. A mark on
   a trashed or purged medium does not count; an upload in flight does not either.
3. **All three choices stay, also at 0.** The filter's presence is one of the two carriers that tell a member a mark is
   shared, and the one that covers the first mark (`uc.memory.gallery` § the two carriers, ADR 0068 Consequences). Dropping
   a choice at 0 would remove it in exactly that case, and would move the buttons while someone marks.
4. **No number before the marks are read.** *Everyone's* and *Only mine* then stand without one, as they do where the read
   failed: a 0 there would be a false statement. *All* does not depend on the marks and has its number with the listing.
5. **The numbers follow at once** what changes them: a mark set or put back, a poll, a trash, a chip, the text.
6. **No new words.** The number stands beside the existing label, written in the UI's language (12.284 / 12,284), and a
   screen reader reads label and number as one name.
7. **Where the filter is hidden, so are the numbers:** a personal scope (E4) and a guest.

## Inventory

`git grep -lE 'GalleryFilter|marksModeOffered|FilterShown|MarksModeMenu|markFilter' -- src tests`

| Surface | What changes |
|---|---|
| Web, `MemoryDetail.vue` | the numbers on the three buttons. The marks are still the web's own (`itemFavoritesStore.ts`, inbox #1340), so the count is made here, over `items` and `galleryPredicate`'s parts; `loaded` answers decision 4 |
| Core, `GalleryFilter.kt` and `GalleryModel.kt` | one function for the three counts beside `predicate`, sharing its tests; the result on `State`, made in `refiltered()`; `marksLoaded` answers decision 4 |
| Android, `GalleryFilterBar.kt` | the number on the chip and on each menu entry, and in the chip's `contentDescription` |
| Apple, `GalleryFilterViews.swift` | the number on each entry of `MarksModeMenu`; its button is an icon and stays one |
| Bridge, `Wire.kt` and `Bridge.kt` | the counts on `FilterShown`, nullable for decision 4; `SecretFreeSchemaTest` pins the field list |
| Linux `gallery_filter.rs`, Windows `GalleryFilterBar.cs` | the number on each entry and on the closed control; Linux builds its entries once in `new()`, so they must be updated |
| Site | `site/src/content/docs/memories/marked-photos.mdx` and its German twin: step 3 and the app section; the screenshot `memories-marked-photos` |

The unfiltered gallery builds no facts today, on purpose. Keep that: with no chip and no text, the counts need only the
mark sets and the listed ids.

## Phases

One branch, one pull request; the release note names the web and the apps.

1. **Web.** Unit tests in `MemoryDetail.filter.test.ts`: the numbers with and without a chip, a mark toggled and put back,
   a marked medium that was trashed, marks not read, 0 for each choice, a personal scope.
   *Done when:* `pnpm run check` in `src/web` is green apart from a red measured on `main` first (inbox #1442), and a
   browser pass showed the header at phone and desktop width, in German, with four-digit numbers.
2. **Core and bridge.** The same cases in `GalleryFilterTest` and `GalleryModelTest`, plus the wire's.
   *Done when:* the core's and the bridge's tests are green (`src/mobile/CLAUDE.md` names the commands).
3. **Apps.** Android, Apple, Linux, Windows.
   *Done when:* each builds, and each was looked at on its platform; one that could not be is named in the report.
4. **Docs.** The criterion in `docs/coverage/features/memory/use-cases/uc.memory.gallery.yaml`
   (`gallery-filters-by-marks-and-shows-an-aggregate`) says the numbers and names their tests; the two site pages; the
   inbox row and this file are deleted.
   *Done when:* every `scripts/validate_*.py` is green.

## Bite tests

- Count the marks instead of the listed media: the trashed-medium case goes red.
- Leave the chips out of the count: the chip case goes red.
- Answer 0 while the marks are not read: the not-read case goes red.
