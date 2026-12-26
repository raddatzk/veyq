// @vitest-environment happy-dom
import { describe, it, expect, vi } from 'vitest'
// Memories' real hooks, each watched: what reaches the registry through Memories' registrar is what the registry runs.
vi.mock('./features/memories/lifecycle', async (importOriginal) => {
  const actual = await importOriginal<typeof import('./features/memories/lifecycle')>()
  const real = actual.memoriesLifecycle
  return { ...actual, memoriesLifecycle: { ...real, onScopeReset: vi.fn(() => real.onScopeReset?.()) } }
})
import { registerApplications } from './applications'
import { memoriesLifecycle } from './features/memories/lifecycle'
import { registry } from './core/applications/registry'
import { MEMORY_KIND, CHAPTER_KIND } from './features/memories/kinds'
import { DROPBOX_KIND, FILE_KIND } from './features/depot/kinds'
import { fileNameSlug } from './shared/naming'
import { memoryRows } from './features/memories/levelRows'
import { depotRows } from './features/depot/levelRows'
import { potRows } from './features/expenses/levelRows'
import { POT_KIND } from './features/expenses/kinds'
import FileDetail from './features/depot/components/FileDetail.vue'
import FileShareDialog from './features/depot/components/FileShareDialog.vue'
import MemoryNodeDialog from './features/memories/components/MemoryNodeDialog.vue'
import ShareDialog from './features/memories/components/ShareDialog.vue'
import { FOLDER_KIND, SHARE_BOOKMARK_KIND } from './core/node/kind'
import { bookmarkRows } from './core/bookmark/bookmarkRows'
import { loaded, loadedKind } from './test/lazyApplications'

// `src/test/setup.ts` has already called registerApplications() once for this file, exactly as main.ts does.
describe('composition root', () => {
  // Both Memories kinds are share roots (ADR 0080 Decision 13, the backend's `MemoryShareRoots`): a chapter is shareable
  // on its own and its public page is the same Memories body as a Memory's. A kind is shareable by bringing its share dialog.
  it('registers the Memories kinds into the real registry, both shareable', async () => {
    expect(await loadedKind(registry, MEMORY_KIND)).toMatchObject({ supported: true, shareDialog: ShareDialog })
    expect(await loadedKind(registry, CHAPTER_KIND)).toMatchObject({ supported: true, shareDialog: ShareDialog })
  })

  // Depot, the second application (cr-files-application F0): its file kind, a READ / READ_WRITE share root with its own
  // page and link dialog (inbox #378), its names folded as file names.
  it('registers the Depot kind into the same registry, shareable, with the file-name folding', async () => {
    expect(await loadedKind(registry, FILE_KIND)).toMatchObject({ supported: true, slug: fileNameSlug, detail: FileDetail, shareDialog: FileShareDialog })
    expect(registry.shareBodyFor(FILE_KIND)).toBeNull()
  })

  // The dialogs are per kind (P4c): Memories' one create dialog and one share dialog serve both its kinds; FOLDER keeps
  // core's pre-registered share dialog; FILE brings its own share dialog and no create dialog (a file is created by uploading it).
  it('gives both Memories kinds the Memories create and share dialogs, and leaves FOLDER and FILE alone', async () => {
    for (const kind of [MEMORY_KIND, CHAPTER_KIND]) {
      expect(await loadedKind(registry, kind)).toMatchObject({ createDialog: MemoryNodeDialog, shareDialog: ShareDialog })
    }
    // Core's delete dialog names no application (inbox #375): Memories brings each kind's own title with it.
    expect(registry.kind(MEMORY_KIND)).toMatchObject({ deleteTitle: 'memory.deleteMemoryTitle' })
    expect(registry.kind(CHAPTER_KIND)).toMatchObject({ deleteTitle: 'memory.deleteChapterTitle' })
    const folder = registry.kind(FOLDER_KIND)
    expect(folder.supported && folder.shareDialog).toBeTruthy()
    expect(await loaded(folder.supported && folder.shareDialog)).not.toBe(ShareDialog)
    expect(registry.kind(FILE_KIND)).not.toHaveProperty('createDialog')
    expect(await loadedKind(registry, FILE_KIND)).toMatchObject({ shareDialog: FileShareDialog })
    expect(await loadedKind(registry, FILE_KIND)).not.toMatchObject({ shareDialog: ShareDialog })
  })

  it('claims the one Memories share body for both root kinds', () => {
    expect(registry.shareBodyFor(MEMORY_KIND)).not.toBeNull()
    expect(registry.shareBodyFor(CHAPTER_KIND)).toBe(registry.shareBodyFor(MEMORY_KIND))
  })

  // The level view is core's (P4b) and draws every row itself (inbox #407): Memories' row factory serves both its kinds, Depot's serves
  // FILE and the drop box; each kind has its tab, in registration order (Memories first).
  it('gives the level view four row sources: core\'s bookmark, Memories\' for MEMORY and CHAPTER, Depot\'s for FILE and the drop box, Expenses\' for the Pot', () => {
    // Memories names the grid, the list and its map as its presentations (inbox #370): core's level toolbar offers them.
    expect(registry.lists().map((l) => ({ ...l, views: l.views.map((v) => v.mode) }))).toEqual([
      { rows: bookmarkRows, views: [], kinds: [SHARE_BOOKMARK_KIND] },
      { rows: memoryRows, views: ['grid', 'list', 'map'], kinds: [MEMORY_KIND, CHAPTER_KIND] },
      { rows: depotRows, views: [], kinds: [FILE_KIND, DROPBOX_KIND] },
      { rows: potRows, views: [], kinds: [POT_KIND] },
    ])
  })

  it('gives the level view its tabs: Memories, Depot (files and drop boxes), Expenses - a filter over the level', () => {
    expect(registry.tabs().map((t) => ({ id: t.id, label: t.label, kinds: t.kinds }))).toEqual([
      { id: MEMORY_KIND, label: 'memory.memories', kinds: [MEMORY_KIND, CHAPTER_KIND] },
      { id: FILE_KIND, label: 'depot.title', kinds: [FILE_KIND, DROPBOX_KIND] },
      { id: POT_KIND, label: 'expenses.title', kinds: [POT_KIND] },
    ])
  })

  it('lets Depot alone fill the folder\'s upload-only link, with its drop box (owner 2026-11-04)', () => {
    expect(registry.folderUploadShare()?.kind).toBe(DROPBOX_KIND)
    expect(registry.applicationOf(registry.folderUploadShare()!.kind)).toBe('depot')
  })

  it('lets Depot\'s uploads take what is dropped (files, a directory), and nothing else', () => {
    expect(registry.levelMenu().filter((e) => e.acceptsDrop).map((e) => e.id)).toEqual(['depot.upload', 'depot.uploadFolder'])
  })

  // Memories seals its item marks under the Master Key, so its hooks (with the required `onMasterKeyRotated`) must reach
  // the registry: this is the test that goes red when the composition root (or Memories' registration) stops registering
  // them, which rotateKeys.test.ts cannot see (it registers its own). A second registration of a registered id throws.
  it('registers the Memories lifecycle under the Memories application', () => {
    expect(registry.applications().map((a) => a.id)).toContain('memories')
    // each says what it is for, or the welcome would leave it out silently (uc.account.welcome)
    expect(registry.applications().filter((a) => !a.about).map((a) => a.id)).toEqual([])
    vi.mocked(memoriesLifecycle.onScopeReset!).mockClear()
    registry.scopeReset()
    expect(memoriesLifecycle.onScopeReset, 'the registry runs the hooks Memories registered').toHaveBeenCalledTimes(1)
    expect(() => registry.registerApplication({ id: 'memories', name: 'memory.memories' }), 'the id is taken: no second registrar').toThrow(/already registered/)
  })


  // The composition is whole: every kind an application registered belongs to exactly one registered application (its
  // switch, uc.platform.switch-application-off) and has its route decided by it - a slug claimed or "no segment" declared
  // (ADR 0015). A kind left out of either would be never switched off, or numbered among another application's plain names.
  // Two owners or two route claims of one kind throw at registration (`registry.test.ts`), so "at least one" here is
  // "exactly one".
  it('gives every registered kind but core\'s exactly one application and one route decision', () => {
    const kinds = registry.kinds().filter((k) => k !== FOLDER_KIND && k !== SHARE_BOOKMARK_KIND)
    expect(kinds).toEqual(expect.arrayContaining([MEMORY_KIND, CHAPTER_KIND, FILE_KIND, DROPBOX_KIND, POT_KIND])) // the anchor
    const ids = registry.applications().map((a) => a.id)
    for (const kind of kinds) {
      const owner = registry.applicationOf(kind)
      expect(owner, `${kind}'s application`).not.toBeNull()
      expect(ids.filter((id) => id === owner), `${kind}'s application is registered once`).toHaveLength(1)
      expect(registry.routeDecided(kind), `${kind}'s route`).toBe(true)
    }
    // core's own kinds: no application, no claim (ADR 0079 decision 3, ADR 0120 decision 1)
    for (const kind of [FOLDER_KIND, SHARE_BOOKMARK_KIND]) {
      expect(registry.kind(kind).supported, kind).toBe(true)
      expect(registry.applicationOf(kind), kind).toBeNull()
      expect(registry.routeDecided(kind), kind).toBe(false)
    }
  })

  // Core's search (ADR 0125 decision 6): a kind's word is its kind chip, so a kind without one is never reached by a chip.
  // Every registered kind has one: each application's, and core's folder and bookmark.
  it('gives every registered kind - each application\'s, the folder and the bookmark - a kind word for the search\'s kind chip', () => {
    const kinds = registry.kinds()
    expect(kinds).toEqual(expect.arrayContaining([FOLDER_KIND, SHARE_BOOKMARK_KIND, MEMORY_KIND, CHAPTER_KIND, FILE_KIND, DROPBOX_KIND, POT_KIND])) // the anchor
    for (const kind of kinds) {
      const d = registry.kind(kind)
      expect(d.supported && d.search?.label, `${kind}'s word`).toMatch(/\S/)
    }
  })

  it('is write-once end to end: registering the applications a second time throws', () => {
    expect(() => registerApplications()).toThrow(/already registered/)
  })
})
