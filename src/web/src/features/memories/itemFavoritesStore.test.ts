import { describe, it, expect, vi, beforeEach } from 'vitest'

vi.mock('./itemFavorites', () => ({
  loadItemFavorites: vi.fn(),
  saveItemFavorites: vi.fn(),
}))

import {
  itemFavoritesStore,
  isMarkedByMe,
  markCount,
  markedByAnyone,
  loadItemFavoritesFor,
  toggleItemFavorite,
  clearItemFavorites,
} from './itemFavoritesStore'
import { loadItemFavorites, saveItemFavorites } from './itemFavorites'
import type { ScopeKey } from '../spaces/epochs'

// The scope's one key at the epoch a write states (ADR 0115 decision 3): the read opens under its bytes, the write is
// handed the whole of it.
const KEY: ScopeKey = { epoch: 2, key: new Uint8Array(32).fill(3) }

/** Two co-members and the caller, as the read hands them over: `own` is the only identity there is. */
const threeMembers = [
  { own: true, ids: new Set(['a', 'b']) },
  { own: false, ids: new Set(['b']) },
  { own: false, ids: new Set(['b', 'c']) },
]

beforeEach(() => {
  vi.clearAllMocks()
  clearItemFavorites()
})

describe('itemFavoritesStore', () => {
  /**
   * **The aggregate.** The count is across ALL members, not the caller's own — that is the whole difference
   * between this and a private pin, and it is what the tile heart shows. Counting only the caller's set
   * reddens here.
   */
  it('counts a mark across every member, not just the caller', async () => {
    vi.mocked(loadItemFavorites).mockResolvedValue(threeMembers)
    await loadItemFavoritesFor('s', 'n', KEY)

    expect(loadItemFavorites).toHaveBeenCalledWith('s', 'n', KEY) // the read opens each wrap under the key at its epoch
    expect(markCount('b')).toBe(3) // all three
    expect(markCount('a')).toBe(1) // the caller alone
    expect(markCount('c')).toBe(1) // one co-member alone
    expect(markCount('zzz')).toBe(0)
  })

  it('tells the caller-s own marks from everyone-s', async () => {
    vi.mocked(loadItemFavorites).mockResolvedValue(threeMembers)
    await loadItemFavoritesFor('s', 'n', KEY)

    expect(isMarkedByMe('a')).toBe(true)
    expect(isMarkedByMe('c')).toBe(false) // marked, but not by me
    expect([...markedByAnyone()].sort()).toEqual(['a', 'b', 'c'])
  })

  /**
   * The aggregate-only rule is carried by the DATA, not by the components. There is no member id anywhere in
   * what this store holds, so no view can leak one however it is written — and any future change that puts an
   * identity back on the wire has to pass through this assertion first.
   */
  it('holds no member identity beyond "is this mine"', async () => {
    vi.mocked(loadItemFavorites).mockResolvedValue(threeMembers)
    await loadItemFavoritesFor('s', 'n', KEY)

    for (const m of itemFavoritesStore.marks) {
      expect(Object.keys(m).sort()).toEqual(['ids', 'own'])
    }
    // and exactly one of them is the caller's
    expect(itemFavoritesStore.marks.filter((m) => m.own)).toHaveLength(1)
  })

  it('toggles optimistically and persists only the caller-s own set', async () => {
    vi.mocked(loadItemFavorites).mockResolvedValue(threeMembers)
    await loadItemFavoritesFor('s', 'n', KEY)
    vi.mocked(saveItemFavorites).mockResolvedValue(undefined)

    await toggleItemFavorite('c', 's', 'n', KEY)

    expect(isMarkedByMe('c')).toBe(true)
    expect(saveItemFavorites).toHaveBeenCalledWith('s', 'n', KEY, new Set(['a', 'b', 'c']))
    // the co-members' sets are untouched — the count for 'c' is now the caller plus the one who had it
    expect(markCount('c')).toBe(2)
  })

  it('reverts the optimistic mark when the write fails', async () => {
    vi.mocked(loadItemFavorites).mockResolvedValue(threeMembers)
    await loadItemFavoritesFor('s', 'n', KEY)
    const network = new Error('network')
    vi.mocked(saveItemFavorites).mockRejectedValue(network)

    await expect(toggleItemFavorite('c', 's', 'n', KEY)).rejects.toBe(network) // rethrown: MemoryDetail says why (inbox #500)

    expect(isMarkedByMe('c')).toBe(false)
    expect(markCount('c')).toBe(1) // back to the one co-member who had it
  })

  /**
   * W9 (#274, live defect): the write replaces the caller's whole set for the node, so a toggle before that set
   * loaded — or after a load that failed, which leaves `loaded` false — stored a one-element set over the real one.
   * It now does nothing: no optimistic flip, no write. A load for ANOTHER node does not count either. Control:
   * after this node's load the same toggle saves the loaded set plus the new id.
   */
  it('W9: a toggle before this node\'s set loaded does nothing; after the load it keeps the loaded set', async () => {
    vi.mocked(saveItemFavorites).mockResolvedValue(undefined)
    await toggleItemFavorite('c', 's', 'n', KEY)
    expect(saveItemFavorites).not.toHaveBeenCalled()
    expect(isMarkedByMe('c')).toBe(false)

    vi.mocked(loadItemFavorites).mockRejectedValueOnce(new Error('network'))
    await loadItemFavoritesFor('s', 'n', KEY).catch(() => undefined) // a failed load leaves the store unloaded
    await toggleItemFavorite('c', 's', 'n', KEY)
    expect(saveItemFavorites).not.toHaveBeenCalled()

    vi.mocked(loadItemFavorites).mockResolvedValue(threeMembers)
    await loadItemFavoritesFor('s', 'other-node', KEY)
    await toggleItemFavorite('c', 's', 'n', KEY)
    expect(saveItemFavorites).not.toHaveBeenCalled()

    await loadItemFavoritesFor('s', 'n', KEY)
    await toggleItemFavorite('c', 's', 'n', KEY)
    expect(saveItemFavorites).toHaveBeenCalledWith('s', 'n', KEY, new Set(['a', 'b', 'c']))
  })

  /** The writes of a node answered by hand, in the order sent: each one's ids, its key's bytes as sent, and its answer. */
  function heldWrites() {
    const sent: { nodeId: string; ids: string[]; key: number[]; land: () => void; fail: () => void }[] = []
    vi.mocked(saveItemFavorites).mockImplementation((_scope, nodeId, key, ids) => new Promise<void>((land, no) => {
      sent.push({ nodeId, ids: [...ids].sort(), key: [...key.key], land, fail: () => no(new Error('network')) })
    }))
    return sent
  }
  const settle = () => new Promise((r) => setTimeout(r))

  /** Every write replaces the whole set, so two under way at once could land in either order and lose the later mark. */
  it('sends one write at a time: a mark made meanwhile shows at once and goes with the next', async () => {
    vi.mocked(loadItemFavorites).mockResolvedValue(threeMembers)
    await loadItemFavoritesFor('s', 'n', KEY)
    const sent = heldWrites()
    const c = toggleItemFavorite('c', 's', 'n', KEY)
    const d = toggleItemFavorite('d', 's', 'n', KEY)
    await settle()
    expect([isMarkedByMe('c'), isMarkedByMe('d')]).toEqual([true, true])
    expect(sent.map((w) => w.ids)).toEqual([['a', 'b', 'c']])

    sent[0]!.land()
    await c
    await settle()
    expect(sent.map((w) => w.ids)).toEqual([['a', 'b', 'c'], ['a', 'b', 'c', 'd']])
    sent[1]!.land()
    await d
    expect([isMarkedByMe('c'), isMarkedByMe('d')]).toEqual([true, true])
  })

  it('puts back only the mark that did not land, and the next write leaves it out', async () => {
    vi.mocked(loadItemFavorites).mockResolvedValue(threeMembers)
    await loadItemFavoritesFor('s', 'n', KEY)
    const sent = heldWrites()
    const c = toggleItemFavorite('c', 's', 'n', KEY)
    const d = toggleItemFavorite('d', 's', 'n', KEY)
    sent[0]!.fail()
    await expect(c).rejects.toThrow('network')
    await settle()
    expect([isMarkedByMe('c'), isMarkedByMe('d')]).toEqual([false, true])
    expect(sent[1]?.ids).toEqual(['a', 'b', 'd'])
    sent[1]!.land()
    await d
    expect([isMarkedByMe('c'), isMarkedByMe('d')]).toEqual([false, true])
  })

  /** A listing taken before a write landed is older than the set shown: over it, the next toggle would drop the mark. */
  it('keeps the own set over a read that a write overtook, and takes the others from it', async () => {
    vi.mocked(loadItemFavorites).mockResolvedValue(threeMembers)
    await loadItemFavoritesFor('s', 'n', KEY)
    const sent = heldWrites()
    const c = toggleItemFavorite('c', 's', 'n', KEY)
    let answer!: (m: typeof threeMembers) => void
    vi.mocked(loadItemFavorites).mockReturnValueOnce(new Promise((r) => { answer = r }))
    const read = loadItemFavoritesFor('s', 'n', KEY)
    sent[0]!.land()
    await c
    answer([threeMembers[0]!, { own: false, ids: new Set(['z']) }])
    await read
    expect(isMarkedByMe('c')).toBe(true)
    expect([...markedByAnyone()].sort()).toEqual(['a', 'b', 'c', 'z'])

    // control: a read that starts with nothing under way takes the own set as listed
    await loadItemFavoritesFor('s', 'n', KEY)
    expect(isMarkedByMe('c')).toBe(false)
  })

  /** The view zeroes its scope key when it closes; a write still waiting must not seal under those zeros. */
  it('finishes the waiting writes of a Memory that was left, under their own key, and leaves the open one alone', async () => {
    vi.mocked(loadItemFavorites).mockResolvedValue(threeMembers)
    const key: ScopeKey = { epoch: 2, key: new Uint8Array(32).fill(7) }
    await loadItemFavoritesFor('s', 'n', key)
    const sent = heldWrites()
    const c = toggleItemFavorite('c', 's', 'n', key)
    const d = toggleItemFavorite('d', 's', 'n', key)
    clearItemFavorites()
    key.key.fill(0)
    vi.mocked(loadItemFavorites).mockResolvedValue([{ own: true, ids: new Set(['x']) }])
    await loadItemFavoritesFor('s', 'other-node', KEY)

    sent[0]!.fail()
    await expect(c).rejects.toThrow('network')
    await settle()
    expect(sent[1]).toMatchObject({ nodeId: 'n', ids: ['a', 'b', 'd'], key: Array(32).fill(7) })
    sent[1]!.land()
    await d
    expect(itemFavoritesStore.nodeId).toBe('other-node')
    expect([...markedByAnyone()]).toEqual(['x'])
  })

  it('clears when the Memory closes', async () => {
    vi.mocked(loadItemFavorites).mockResolvedValue(threeMembers)
    await loadItemFavoritesFor('s', 'n', KEY)
    clearItemFavorites()
    expect(itemFavoritesStore.loaded).toBe(false)
    expect(markCount('b')).toBe(0)
  })
})
