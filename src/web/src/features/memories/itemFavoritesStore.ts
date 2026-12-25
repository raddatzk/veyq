// Reactive item-mark state for the OPEN Memory (ADR 0068). The shared counterpart to favoritesStore: where a
// Memory pin is private to its member, an item mark is seen by the whole scope. Held per node, because that is
// how it is stored and because nothing outside one gallery consumes it.
//
// What this store can and cannot say is the point. It holds every member's marked set for the node, so it can
// answer "is this item marked by anyone", "is it marked by me" and "by how many" — and it can answer nothing
// else, because the wire carries no member id. Aggregate-only is therefore not a discipline the components
// have to keep; it is the only thing the data supports.
import { reactive } from 'vue'
import { loadItemFavorites, saveItemFavorites, type MemberMarks } from './itemFavorites'
import { copyScopeKey, zeroScopeKey, type ScopeKey } from '../spaces/epochs'

export const itemFavoritesStore = reactive({
  nodeId: null as string | null,
  marks: [] as MemberMarks[],
  loaded: false,
})

const mineOf = (marks: MemberMarks[]): Set<string> =>
  marks.find((m) => m.own)?.ids ?? new Set<string>()

/** One toggle on its way: what the caller made of this item's mark. */
interface Change {
  mediaId: string
  marked: boolean
}

/**
 * A node's writes under way. Each replaces the whole set, so they go one at a time, each the set the server last took with
 * its own change: two at once could land in either order and lose a mark, and a change that did not land goes alone.
 */
interface Lane {
  /** The own set the server last took; null: none. */
  landed: Set<string> | null
  /** The changes not answered yet, in the order made; shown over `landed`. */
  waiting: Change[]
  /** Settles with the last write queued; never rejects. */
  tail: Promise<unknown>
}

/** By node, while a write is under way: they outlive the gallery that made them. */
const lanes = new Map<string, Lane>()

/** The reads under way: each with the own set as changed here since it started, which its listing may be too old to hold. */
const reads = new Set<{ nodeId: string; own: Set<string> | null | undefined }>()

const changed = (ids: Set<string> | null, change: Change): Set<string> => {
  const next = new Set(ids)
  if (change.marked) next.add(change.mediaId)
  else next.delete(change.mediaId)
  return next
}

const shownOf = (lane: Lane): Set<string> | null => lane.waiting.reduce(changed, lane.landed)

const withOwn = (marks: MemberMarks[], ids: Set<string> | null): MemberMarks[] => {
  const others = marks.filter((m) => !m.own)
  return ids ? [...others, { own: true, ids }] : others
}

/** The lane's set shown, where its node is the open one, and handed to the reads under way. */
function show(nodeId: string, lane: Lane): void {
  const own = shownOf(lane)
  for (const read of reads) if (read.nodeId === nodeId) read.own = own
  if (itemFavoritesStore.loaded && itemFavoritesStore.nodeId === nodeId) itemFavoritesStore.marks = withOwn(itemFavoritesStore.marks, own)
}

/** Is this item marked by the caller? */
export function isMarkedByMe(mediaId: string): boolean {
  return mineOf(itemFavoritesStore.marks).has(mediaId)
}

/** How many members have marked this item — the aggregate, and the most the UI is ever allowed to show. */
export function markCount(mediaId: string): number {
  return itemFavoritesStore.marks.reduce((n, m) => n + (m.ids.has(mediaId) ? 1 : 0), 0)
}

/** Every item anyone in the scope has marked. */
export function markedByAnyone(): Set<string> {
  const all = new Set<string>()
  for (const m of itemFavoritesStore.marks) for (const id of m.ids) all.add(id)
  return all
}

/**
 * Load every member's marked set for this Memory (once per Memory open). Where the caller's own set changed here while
 * the read was under way, or a write was, the set shown is newer than the one listed and stays.
 */
export async function loadItemFavoritesFor(
  scopeId: string,
  nodeId: string,
  scopeKey: ScopeKey,
): Promise<void> {
  const lane = lanes.get(nodeId)
  const read = { nodeId, own: lane && shownOf(lane) }
  reads.add(read)
  try {
    const marks = await loadItemFavorites(scopeId, nodeId, scopeKey)
    itemFavoritesStore.nodeId = nodeId
    itemFavoritesStore.marks = read.own === undefined ? marks : withOwn(marks, read.own)
    itemFavoritesStore.loaded = true
  } finally {
    reads.delete(read)
  }
}

/**
 * Toggle the caller's mark on an item — optimistic, written after the toggles before it; a write that does not land
 * reverts this one mark AND rethrows, so the heart's owner says why (inbox #500: a heart that springs back without a
 * word reads as a click that missed).
 * `ItemMarksTooMany` is the one failure with its own message: the set is full, and trying again will not help.
 *
 * **Refused until the caller's own set has loaded for THIS node** (ADR 0077 point 5, inbox #274). The write
 * replaces the whole set, so a toggle before the load — or after a load that failed, which leaves `loaded` false
 * — would store a one-element set over the real one. It does nothing instead: no flip, no write.
 */
export async function toggleItemFavorite(
  mediaId: string,
  scopeId: string,
  nodeId: string,
  scopeKey: ScopeKey,
): Promise<void> {
  if (!itemFavoritesStore.loaded || itemFavoritesStore.nodeId !== nodeId) return
  const lane = lanes.get(nodeId)
    ?? { landed: itemFavoritesStore.marks.find((m) => m.own)?.ids ?? null, waiting: [], tail: Promise.resolve() }
  const first = !lanes.has(nodeId)
  lanes.set(nodeId, lane)
  const change: Change = { mediaId, marked: !shownOf(lane)?.has(mediaId) }
  lane.waiting.push(change)
  show(nodeId, lane)

  const send = async (key: ScopeKey) => {
    try {
      const ids = changed(lane.landed, change)
      await saveItemFavorites(scopeId, nodeId, key, ids)
      lane.landed = ids
    } finally {
      lane.waiting.splice(lane.waiting.indexOf(change), 1)
      if (!lane.waiting.length) lanes.delete(nodeId)
      show(nodeId, lane)
    }
  }
  const sendAfter = () => {
    // a copy: the caller's key is zeroed when its space closes, and a write sealed under zeros is one anybody opens
    const own = copyScopeKey(scopeKey)
    return lane.tail.then(() => send(own)).finally(() => zeroScopeKey(own))
  }
  const write = first ? send(scopeKey) : sendAfter()
  lane.tail = write.catch(() => undefined)
  await write
}

export function clearItemFavorites(): void {
  itemFavoritesStore.nodeId = null
  itemFavoritesStore.marks = []
  itemFavoritesStore.loaded = false
}
