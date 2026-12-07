// @vitest-environment happy-dom
import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest'

// Mock the media data layer so the composable is tested in isolation from crypto/API/object-store.
vi.mock('./media', async (orig) => ({
  ...(await orig<typeof import('./media')>()),
  listTrash: vi.fn(),
  restoreMedia: vi.fn(),
  purgeMedia: vi.fn(),
  openGrid: vi.fn(),
  hasDerivatives: vi.fn(),
  unsealMeta: vi.fn(),
  originalBlobMeta: vi.fn(),
}))
// A refused restore is named in an error toast (inbox #432): stub the toast so the isolated composable runs and the
// test reads what it said.
const { toastError } = vi.hoisted(() => ({ toastError: vi.fn() }))
vi.mock('../../shared/state/useToast', () => ({
  useToast: () => ({ success: vi.fn(), error: toastError, showUndo: vi.fn(), dismissUndo: vi.fn() }),
}))

import { defineComponent, h, type Component, type UnwrapRef } from 'vue'
import MediaGrid from './components/MediaGrid.vue'
import { mount, flushPromises } from '@vue/test-utils'
import { useMediaTrash } from './useMediaTrash'
import { memberMemorySource } from './source'
import { listTrash, restoreMedia, purgeMedia, openGrid, hasDerivatives, unsealMeta, originalBlobMeta, type MediaItem } from './media'
import { realI18n, t } from '../../test/i18n'
import { mediaItem, treeNode } from '../../test/models'
import { closeListing } from './openedListing'

const KEY = new Uint8Array(32)
const item = (id: string): MediaItem => mediaItem({ mediaId: id })

/** Pick the tile menu's Restore for [mediaId] as the rendered menu does: open it on the tile, run the entry, and do
 *  not await it (the menu's `command` returns nothing). */
function restoreFromTileMenu(vm: UnwrapRef<ReturnType<typeof useMediaTrash>>, mediaId: string) {
  vm.openTrashMenu(new Event('click'), mediaId)
  const restore = vm.trashMenuModel[0]
  restore.command!(new Event('click'))
}

/** Mount a harness that exposes the composable's return + the two host callbacks as spies. */
function setup() {
  const reloadGallery = vi.fn()
  const liftTombstone = vi.fn()
  const wrapper = mount(
    defineComponent({
      setup(_, { expose }) {
        const api = useMediaTrash({
          source: memberMemorySource({ scopeId: () => 'scope-1' }),
          scopeId: () => 'scope-1',
          node: () => treeNode(),
          memoryKey: () => KEY,
          reloadGallery,
          liftTombstone,
        })
        expose(api)
        return () => h('div')
      },
    }),
    { global: { plugins: [realI18n()] } },
  )
  // `wrapper.vm` unwraps the exposed refs at runtime; type it as the unwrapped shape (refs → values, fns intact).
  return { vm: wrapper.vm as unknown as UnwrapRef<ReturnType<typeof useMediaTrash>>, reloadGallery, liftTombstone, wrapper }
}

beforeEach(() => {
  vi.clearAllMocks()
  closeListing('scope-1', KEY) // the opened listing keeps a value per seal; each case's mocks answer anew
  vi.mocked(restoreMedia).mockResolvedValue(undefined)
  vi.mocked(purgeMedia).mockResolvedValue(undefined)
  vi.mocked(openGrid).mockImplementation(async () => new Uint8Array([1, 2, 3]))
  vi.mocked(hasDerivatives).mockReturnValue(true)
  vi.mocked(unsealMeta).mockReturnValue({ v: 1, w: 100, h: 100 })
  vi.mocked(originalBlobMeta).mockReturnValue(null)
})

describe('useMediaTrash', () => {
  it('loadTrash lists the trashed media and lands ready; a thumbnail is read for each tile its grid wants', async () => {
    vi.mocked(listTrash).mockResolvedValue([item('a'), item('b'), item('c')])
    const { vm } = setup()
    await vm.loadTrash()
    await flushPromises()
    expect(listTrash).toHaveBeenCalledWith('scope-1', 'node-1')
    expect(vm.trashedItems.map((i) => i.mediaId)).toEqual(['a', 'b', 'c'])
    expect(vm.trashStatus).toBe('ready')
    expect(openGrid).not.toHaveBeenCalled() // the list alone reads no thumbnail (ADR 0105 decision 2)
    vm.wantTrashThumbs(['c', 'a']) // the grid's window, nearest first
    await flushPromises()
    expect(vi.mocked(openGrid).mock.calls.map(([, , m]) => m.mediaId)).toEqual(['c', 'a'])
    expect([...vm.trashThumbs.keys()].sort()).toEqual(['a', 'c'])
  })

  it('loadTrash lands error when the list fails', async () => {
    vi.mocked(listTrash).mockRejectedValue(new Error('boom'))
    const { vm } = setup()
    await vm.loadTrash()
    await flushPromises()
    expect(vm.trashStatus).toBe('error')
  })

  it('restoreSelected restores each, lifts the gallery tombstone, drops them, and re-lists once', async () => {
    vi.mocked(listTrash).mockResolvedValue([item('a'), item('b')])
    const { vm, reloadGallery, liftTombstone } = setup()
    await vm.loadTrash()
    await flushPromises()
    vm.toggleTrashSelect('a')
    vm.toggleTrashSelect('b')
    await vm.restoreSelected()
    expect(restoreMedia).toHaveBeenCalledTimes(2)
    expect(liftTombstone).toHaveBeenCalledWith('a')
    expect(liftTombstone).toHaveBeenCalledWith('b')
    expect(reloadGallery).toHaveBeenCalledTimes(1)
    expect(vm.trashedItems).toHaveLength(0)
    expect(vm.selectedTrash.size).toBe(0)
    await flushPromises()
    expect(toastError).not.toHaveBeenCalled() // a restore that went says nothing (inbox #432)
    expect(listTrash).toHaveBeenCalledTimes(1) // ... and does not re-list the tab
  })

  it("the menu's Restore restores the one, lifts its tombstone, drops it, re-lists the gallery, and says nothing", async () => {
    vi.mocked(listTrash).mockResolvedValue([item('a'), item('b')])
    const { vm, reloadGallery, liftTombstone } = setup()
    await vm.loadTrash()
    await flushPromises()
    restoreFromTileMenu(vm, 'b')
    await flushPromises()
    expect(restoreMedia).toHaveBeenCalledWith('scope-1', 'b')
    expect(liftTombstone).toHaveBeenCalledWith('b')
    expect(reloadGallery).toHaveBeenCalledTimes(1)
    expect(vm.trashedItems.map((i) => i.mediaId)).toEqual(['a'])
    expect(toastError).not.toHaveBeenCalled()
    expect(listTrash).toHaveBeenCalledTimes(1)
  })

  it('confirmPurge hard-deletes the confirmed ids and drops them from the tab', async () => {
    vi.mocked(listTrash).mockResolvedValue([item('a')])
    const { vm } = setup()
    await vm.loadTrash()
    await flushPromises()
    vm.purgeConfirm = { ids: ['a'] }
    await vm.confirmPurge()
    expect(purgeMedia).toHaveBeenCalledWith('scope-1', 'a')
    expect(vm.trashedItems).toHaveLength(0)
    expect(vm.purgeConfirm).toBeNull()
  })

  it('toggleSelectAllTrash selects all visible ↔ clears, tracked by allTrashSelected + the bar label (cr-0152)', async () => {
    vi.mocked(listTrash).mockResolvedValue([item('a'), item('b')])
    const { vm } = setup()
    expect(vm.allTrashSelected).toBe(false) // empty trash never counts as "all selected"
    await vm.loadTrash()
    await flushPromises()
    vm.toggleTrashSelect('a') // partial selection → select-all still offers "select all"
    expect(vm.allTrashSelected).toBe(false)
    expect(vm.selectedTrashLabel).toBe(t('memory.trash.selected', { selected: 1, visible: 2 }))
    vm.toggleSelectAllTrash()
    expect(vm.selectedTrash.size).toBe(2)
    expect(vm.allTrashSelected).toBe(true)
    expect(vm.selectedTrashLabel).toBe(t('memory.trash.selected', { selected: 2, visible: 2 }))
    vm.toggleSelectAllTrash() // all selected → the same toggle deselects
    expect(vm.selectedTrash.size).toBe(0)
    expect(vm.allTrashSelected).toBe(false)
  })

  it('resetTrash clears listing/status/selection (Memory switch)', async () => {
    vi.mocked(listTrash).mockResolvedValue([item('a')])
    const { vm } = setup()
    await vm.loadTrash()
    await flushPromises()
    vm.toggleTrashSelect('a')
    vm.resetTrash()
    expect(vm.trashedItems).toHaveLength(0)
    expect(vm.trashStatus).toBe('idle')
    expect(vm.selectedTrash.size).toBe(0)
    expect(vm.trashThumbs.size).toBe(0)
  })
})

/** A generated-client refusal: the `ResponseError` shape `decodeHttpError` reads (`.response` with a JSON `code`). */
const refusal = (status: number, code: string) =>
  Object.assign(new Error(code), { response: new Response(JSON.stringify({ code }), { status, headers: { 'content-type': 'application/json' } }) })

describe('useMediaTrash — a restore the server refuses (inbox #432)', () => {
  it('restoreSelected names the one refused of three with its reason, restores the other two, and re-lists the tab', async () => {
    vi.mocked(listTrash).mockResolvedValueOnce([item('a'), item('b'), item('c')]).mockResolvedValueOnce([item('b')])
    vi.mocked(originalBlobMeta).mockImplementation((_s, _k, m) => ({ v: 1, type: 'image/jpeg', name: `${m.mediaId}.jpg` }))
    vi.mocked(restoreMedia).mockImplementation(async (_s, id) => {
      if (id === 'b') throw refusal(409, 'scope_deleting')
    })
    const { vm, reloadGallery } = setup()
    await vm.loadTrash()
    await flushPromises()
    vm.toggleSelectAllTrash()
    await vm.restoreSelected()
    await flushPromises()

    expect(restoreMedia).toHaveBeenCalledTimes(3) // the refusal did not stop the rest
    expect(toastError.mock.calls.map(([line]) => line)).toEqual(['Not restored: b.jpg. This space is being deleted.'])
    expect(reloadGallery).toHaveBeenCalledTimes(1) // a and c reappear in the gallery
    expect(listTrash).toHaveBeenCalledTimes(2) // the tab re-lists: b is still in the trash
    expect(vm.trashedItems.map((i) => i.mediaId)).toEqual(['b'])
  })

  it('restoreSelected names a medium without a sealed file name by its place in the trash grid, one error per reason', async () => {
    vi.mocked(listTrash).mockResolvedValue([item('a'), item('b'), item('c')])
    vi.mocked(restoreMedia).mockImplementation(async (_s, id) => {
      if (id === 'a') throw refusal(404, 'media_not_found') // purged meanwhile
      if (id === 'c') throw new TypeError('Failed to fetch')
    })
    const { vm } = setup()
    await vm.loadTrash()
    await flushPromises()
    vm.toggleSelectAllTrash()
    await vm.restoreSelected()
    await flushPromises()
    expect(toastError.mock.calls.map(([line]) => line)).toEqual([
      'Not restored: Item 1. Already gone from this Memory, or you no longer have access.',
      'Not restored: Item 3. Please try again.',
    ])
  })

  it('a restore of a medium the operator blocked is named as deletable, not restorable, and the rest is still restored', async () => {
    // uc.moderation.take-a-measure: a blocked medium's restore answers 451 blocked_by_operator; its delete stays allowed.
    vi.mocked(listTrash).mockResolvedValue([item('a'), item('b')])
    vi.mocked(originalBlobMeta).mockImplementation((_s, _k, m) => ({ v: 1, type: 'image/jpeg', name: `${m.mediaId}.jpg` }))
    vi.mocked(restoreMedia).mockImplementation(async (_s, id) => {
      if (id === 'a') throw refusal(451, 'blocked_by_operator')
    })
    const { vm } = setup()
    await vm.loadTrash()
    await flushPromises()
    vm.toggleSelectAllTrash()
    await vm.restoreSelected()
    await flushPromises()

    expect(toastError.mock.calls.map(([line]) => line)).toEqual([
      'Not restored: a.jpg. Blocked by the operator: it can be deleted, not restored.',
    ])
    expect(restoreMedia).toHaveBeenCalledTimes(2) // the refusal did not stop b
  })

  it("the menu's Restore names its refused restore, with no unhandled rejection", async () => {
    const unhandled = vi.fn()
    process.on('unhandledRejection', unhandled)
    try {
      vi.mocked(listTrash).mockResolvedValue([item('a'), item('b')])
      vi.mocked(restoreMedia).mockRejectedValue(refusal(404, 'media_not_found'))
      const { vm, reloadGallery } = setup()
      await vm.loadTrash()
      await flushPromises()
      restoreFromTileMenu(vm, 'b')
      await flushPromises()
      await new Promise((r) => setTimeout(r, 0)) // let Node notice a rejection nobody handled

      expect(restoreMedia).toHaveBeenCalledWith('scope-1', 'b')
      expect(toastError.mock.calls.map(([line]) => line)).toEqual([
        'Not restored: Item 2. Already gone from this Memory, or you no longer have access.',
      ])
      expect(reloadGallery).toHaveBeenCalledTimes(1)
      expect(listTrash).toHaveBeenCalledTimes(2) // the tab re-lists after the refusal
      expect(unhandled).not.toHaveBeenCalled()
    } finally {
      process.off('unhandledRejection', unhandled)
    }
  })
})

describe('useMediaTrash — a purge the server refuses (cr-object-trash decision 5d)', () => {
  it('confirmPurge names each refused purge with its reason, one error per reason, purges the rest, and re-lists', async () => {
    vi.mocked(listTrash).mockResolvedValueOnce([item('a'), item('b'), item('c')]).mockResolvedValueOnce([item('b'), item('c')])
    vi.mocked(originalBlobMeta).mockImplementation((_s, _k, m) => (m.mediaId === 'b' ? { v: 1, type: 'image/jpeg', name: 'b.jpg' } : null))
    vi.mocked(purgeMedia).mockImplementation(async (_s, id) => {
      if (id === 'b') throw refusal(409, 'scope_deleting')
      if (id === 'c') throw new TypeError('Failed to fetch')
    })
    const { vm } = setup()
    await vm.loadTrash()
    await flushPromises()
    vm.purgeConfirm = { ids: ['a', 'b', 'c'] }
    await vm.confirmPurge()
    await flushPromises()
    expect(purgeMedia).toHaveBeenCalledTimes(3) // a refusal does not stop the rest
    expect(toastError.mock.calls.map(([line]) => line)).toEqual([
      'Not deleted for good: b.jpg. This space is being deleted.',
      'Not deleted for good: Item 3. Please try again.',
    ])
    expect(listTrash).toHaveBeenCalledTimes(2)
    expect(vm.trashedItems.map((i) => i.mediaId)).toEqual(['b', 'c'])
  })

  it('a purge where every medium went says nothing and does not re-list (control)', async () => {
    vi.mocked(listTrash).mockResolvedValue([item('a'), item('b')])
    const { vm } = setup()
    await vm.loadTrash()
    await flushPromises()
    vm.purgeConfirm = { ids: ['a', 'b'] }
    await vm.confirmPurge()
    await flushPromises()
    expect(toastError).not.toHaveBeenCalled()
    expect(listTrash).toHaveBeenCalledTimes(1)
  })
})

describe('useMediaTrash — what each tile says (ADR 0163)', () => {
  const ERASED = new Date('2026-12-31T10:00:00Z')
  it('a GPX track and a music track are tiles of their kind by their sealed name; a photo is its picture; each says its day', async () => {
    vi.mocked(listTrash).mockResolvedValue([
      mediaItem({ mediaId: 'gpx', purgeAfter: ERASED }),
      mediaItem({ mediaId: 'song', purgeAfter: ERASED }),
      mediaItem({ mediaId: 'named-gpx', purgeAfter: ERASED }),
      mediaItem({ mediaId: 'photo', purgeAfter: ERASED }),
      mediaItem({ mediaId: 'unnamed-song' }),
    ])
    vi.mocked(originalBlobMeta).mockImplementation((_s, _k, m) =>
      ({
        gpx: { v: 1, type: 'application/gpx+xml', name: 'alpine-loop.gpx' },
        'named-gpx': { v: 1, type: 'application/gpx+xml', name: 'track.gpx' },
        song: { v: 1, type: 'audio/mpeg', name: 'Summer Song.mp3' },
        photo: { v: 1, type: 'image/jpeg', name: 'beach.jpg' },
        'unnamed-song': { v: 1, type: 'audio/mpeg' },
      })[m.mediaId] ?? null,
    )
    vi.mocked(unsealMeta).mockImplementation((_s, _k, m) => (m.mediaId === 'named-gpx' ? { v: 1, trackName: 'Ridge walk' } : { v: 1, w: 100, h: 100 }))
    const { vm } = setup()
    await vm.loadTrash()
    await flushPromises()
    expect(vm.trashLayoutItems.map((i) => [i.id, i.tile.kind, i.tile.label])).toEqual([
      ['gpx', 'track', 'alpine-loop'], // its file's name without `.gpx`, as the Map tab lists it
      ['song', 'music', 'Summer Song'], // its title, as the Music tab lists it
      ['named-gpx', 'track', 'Ridge walk'], // the name a member gave it
      ['photo', 'picture', 'beach.jpg'],
      ['unnamed-song', 'music', t('memory.trash.kindMusic')], // no name sealed: its kind, never "Item 5"
    ])
    expect(vm.trashLayoutItems.slice(0, 4).every((i) => i.tile.purgeAfter?.getTime() === ERASED.getTime())).toBe(true)
    expect(vm.trashLayoutItems[4]!.tile.purgeAfter).toBeNull() // none served: the tile says no day
  })

  it('a refused restore names a track by its name, not its place (control: an unnamed photo by its place)', async () => {
    vi.mocked(listTrash).mockResolvedValue([mediaItem({ mediaId: 'gpx' }), item('p')])
    vi.mocked(originalBlobMeta).mockImplementation((_s, _k, m) => (m.mediaId === 'gpx' ? { v: 1, type: 'application/gpx+xml', name: 'alpine-loop.gpx' } : null))
    vi.mocked(restoreMedia).mockRejectedValue(refusal(404, 'media_not_found'))
    const { vm } = setup()
    await vm.loadTrash()
    await flushPromises()
    vm.toggleSelectAllTrash()
    await vm.restoreSelected()
    await flushPromises()
    expect(toastError.mock.calls.map(([line]) => line)).toEqual([
      'Not restored: alpine-loop, Item 2. Already gone from this Memory, or you no longer have access.',
    ])
  })
})

// ADR 0105 (uc.memory.delete-media): the trash is the same windowed grid over the same thumbnail queue — the REAL
// MediaGrid over the composable's tiles, its `window` wired as MemoryDetail wires it. A trash of 2,000 mounts about a
// window, reads the thumbnails of that window only, and its select-all still selects all 2,000 by id. happy-dom lays
// nothing out: every box is 960 px wide, the window is happy-dom's own viewport.
describe('useMediaTrash — a trash of 2,000 on the windowed grid (ADR 0105)', () => {
  beforeEach(() => {
    vi.spyOn(Element.prototype, 'getBoundingClientRect').mockReturnValue({ width: 960, height: 0, top: 0, left: 0, right: 960, bottom: 0, x: 0, y: 0, toJSON: () => ({}) })
    vi.stubGlobal('ResizeObserver', class { observe() {} unobserve() {} disconnect() {} })
  })
  afterEach(() => vi.unstubAllGlobals())

  it('mounts about a window, reads only its thumbnails, and select-all selects all 2,000', async () => {
    vi.mocked(listTrash).mockResolvedValue(Array.from({ length: 2000 }, (_, i) => item(`m${i}`)))
    let api!: ReturnType<typeof useMediaTrash>
    const wrapper = mount(
      defineComponent({
        setup() {
          api = useMediaTrash({
            source: memberMemorySource({ scopeId: () => 'scope-1' }),
            scopeId: () => 'scope-1',
            node: () => treeNode(),
            memoryKey: () => KEY,
            reloadGallery: vi.fn(),
            liftTombstone: vi.fn(),
          })
          return () =>
            h(MediaGrid as unknown as Component, { items: api.trashLayoutItems.value, onWindow: api.wantTrashThumbs }, {
              tile: ({ tile }: { tile: { id: string } }) => h('div', { class: 'media-tile', 'data-media-id': tile.id }),
            })
        },
      }),
      { global: { plugins: [realI18n()] }, attachTo: document.body },
    )
    await api.loadTrash()
    await flushPromises()
    const windowed = wrapper.findAll('.media-tile').length
    expect(windowed).toBeGreaterThan(0)
    expect(windowed).toBeLessThan(200)
    expect(vi.mocked(openGrid).mock.calls.length).toBe(windowed) // the window's thumbnails, nothing beyond it
    api.toggleSelectAllTrash()
    expect(api.selectedTrash.value.size).toBe(2000)
    expect(api.allTrashSelected.value).toBe(true)
  })
})
