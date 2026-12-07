// uc.memory.delete-media (web) — the Memory Trash-tab reactive slice of MemoryDetail, extracted into a composable
// (cr-0147, audit #77/P4a). A lightbox delete soft-deletes a photo into a per-Memory trash; this tab lists the
// trashed media (restorable until the retention purge, cr-0110), loaded lazily on open, with batch selection, a
// per-tile restore/purge menu, and the irreversible-purge confirm (cr-0111). It owns its own thumbnail object-URL
// lifecycle (revoked on unmount). Two outward effects go back to the host via callbacks: a restore/purge lifts the
// gallery's optimistic-delete tombstone (`liftTombstone`) and a restore re-lists the gallery (`reloadGallery`). A
// refused restore is named with its reason, as the organizer's delete and Undo name theirs (inbox #427, #429, #432).
// Its thumbnails go through the gallery's own pipeline (`useThumbnailPipeline`, ADR 0105 decision 2): read for the tiles
// its windowed grid announces, nearest first, through the same read scheduler — never every one of a long trash at once.
// Every tile says the day the retention erases it (its `purgeAfter`, the server's window — never a number of days in the
// words, ADR 0163 decision 5). A medium with no picture of its own — a GPX track, a music track, which the server cannot
// tell apart (their type is sealed) — is its kind's glyph with its sealed name, never "Open item N" (CR cr-object-trash
// decision 2, as the core's `MediaTrash.Row`). A refused purge is named with its reason as a refused restore is.
import { ref, computed } from 'vue'
import { useI18n } from 'vue-i18n'
import type VeyqMenu from '../../shared/ui/VeyqMenu.vue'
import type { VeyqMenuItem } from '../../shared/ui/menu'
import { hasDerivatives, type MediaItem } from './media'
import { openListing, openedBlobMeta, openedMeta } from './openedListing'
import { isAudioMeta, musicTrackTitle } from './music/audio'
import { isTrackMeta, trackName } from './track/gpx'
import { trackLabelOf } from './track/trackLabel'
import type { MemorySource } from './source'
import { galleryDisplayAspectRatio } from './mediaGridLayout'
import { MEDIA_REFUSAL_TEXT, refusalsByReason } from './mediaRefusal'
import { useThumbnailPipeline } from './useThumbnailPipeline'
import { useToast } from '../../shared/state/useToast'
import type { TreeNode } from '../../core/node/tree'

/** The reactive context MemoryDetail hands the trash slice — getters so props stay reactive, plus the two host
 *  effects: re-list the gallery after a restore, and lift the gallery's pending-delete tombstone. */
export interface MediaTrashContext {
  /** The session's data source: its media trash (`trash`; absent — a guest's — nothing here reads or writes) and the
   *  tiles' grid loader. */
  source: MemorySource
  scopeId: () => string
  node: () => TreeNode
  memoryKey: () => Uint8Array | null
  reloadGallery: () => void
  liftTombstone: (mediaId: string) => void
}

/** What a trashed medium is, for its tile: a picture of its own (a photo, a video, any other file), or a GPX track or a
 *  music track, drawn as its kind's glyph. */
export type TrashedKind = 'picture' | 'track' | 'music'

/** A trashed medium's tile, as the tab draws it: its kind, its sealed name (null where none was sealed) and what it is
 *  called (that name, else its place in the grid for a picture, else its kind's word), and the day it is erased. */
export interface TrashedTile {
  kind: TrashedKind
  name: string | null
  label: string
  purgeAfter: Date | null
}

export function useMediaTrash(ctx: MediaTrashContext) {
  const { t } = useI18n()
  const toast = useToast()

  const trashedItems = ref<MediaItem[]>([])
  // The tiles' thumbnails: the gallery's pipeline over the trash's own list — read for what its grid wants, each URL
  // revoked on replace, drop, reset and unmount, a read that failed for good the tile's error state (inbox #488).
  const thumbs = useThumbnailPipeline<MediaItem>({
    idOf: (m) => m.mediaId,
    isDerivable: hasDerivatives,
    decryptTile: (m, signal) => {
      const key = ctx.memoryKey()
      return key ? ctx.source.loaders.grid(m, key, signal) : Promise.resolve(null)
    },
    donorPreviewFor: () => null, // nothing in the trash is still uploading
  })
  const trashStatus = ref<'idle' | 'loading' | 'ready' | 'error'>('idle')
  // Trash tab (cr-0111): batch selection + the per-tile overflow menu + the irreversible-purge confirm.
  const selectedTrash = ref<Set<string>>(new Set())
  const trashMenu = ref<InstanceType<typeof VeyqMenu> | null>(null)
  const menuTargetId = ref<string | null>(null)
  const purgeConfirm = ref<{ ids: string[] } | null>(null)

  /** Restore a media from the Trash tab (its 3-dot menu) — `restoreFromTrash` for the one. */
  async function onRestoreFromTrash(mediaId: string) {
    await restoreFromTrash([mediaId])
  }

  /** Restore [ids] from the Trash tab: drop them from the tab (optimistic), restore each server-side (a refusal does
   *  not stop the rest), one re-list of the gallery. Every refused restore is named — by the name it had in the tab:
   *  its sealed file name, else its place in the trash grid — with its reason, one error per reason, and the tab
   *  re-lists so a medium still in the trash shows again (inbox #432). What was restored just leaves the tab. */
  async function restoreFromTrash(ids: string[]) {
    const trash = ctx.source.trash
    if (!ids.length || !trash) return
    const names = ids.map(trashedNameOf) // before the drop: a name by its place needs the tab as it was
    ids.forEach((id) => { dropFromTrash(id); ctx.liftTombstone(id) }) // cr-0111: a genuine restore lifts the tombstone
    const results = await Promise.allSettled(ids.map((id) => trash.restore(id)))
    ctx.reloadGallery()
    const refused = await refusalsByReason(results, names)
    for (const [why, refusedNames] of refused) {
      toast.error(t('memory.buckets.restoreRefused', { names: refusedNames.join(', '), reason: t(MEDIA_REFUSAL_TEXT[why]) }))
    }
    if (refused.size) void loadTrash() // resync the tab, as a refused purge does
  }

  /** A trashed medium's name for a refusal: what its tile is called ({@link tileOf}) — by the name it had in the tab. */
  function trashedNameOf(mediaId: string): string {
    const at = trashedItems.value.findIndex((it) => it.mediaId === mediaId)
    return at >= 0 ? tileOf(trashedItems.value[at]!, at).label : t('memory.buckets.unnamedMedia', { n: 1 })
  }

  /**
   * A trashed medium's tile at [index] in the grid: a GPX track (its own name, else its file's without `.gpx`, as the
   * Map tab lists it) or a music track (its title, as the Music tab lists it) by its kind's glyph; anything else by its
   * picture, named by its sealed file name, else by its place (the organizer's `memory.buckets.unnamedMedia`). A medium
   * whose meta does not open is a picture: its tile is then the gallery's file or error tile, as before.
   */
  function tileOf(item: MediaItem, index: number): TrashedTile {
    const key = ctx.memoryKey()
    const blobMeta = key ? openedBlobMeta(ctx.scopeId(), key, item) : null
    const fileName = typeof blobMeta?.name === 'string' && blobMeta.name.trim() ? blobMeta.name.trim() : undefined
    const purgeAfter = item.purgeAfter ?? null
    if (isTrackMeta(blobMeta) || isAudioMeta(blobMeta)) {
      const track = isTrackMeta(blobMeta)
      const listed = key ? openedMeta(ctx.scopeId(), key, item) : null
      const name = track ? (trackLabelOf(listed).name ?? trackName(null, fileName)) : musicTrackTitle(listed, fileName)
      return { kind: track ? 'track' : 'music', name, label: name ?? t(track ? 'memory.trash.kindTrack' : 'memory.trash.kindMusic'), purgeAfter }
    }
    return { kind: 'picture', name: fileName ?? null, label: fileName ?? t('memory.buckets.unnamedMedia', { n: index + 1 }), purgeAfter }
  }

  /** Drop a media from the Trash tab locally (revoke its thumb + deselect) — the optimistic half of restore/purge. */
  function dropFromTrash(mediaId: string) {
    thumbs.dropThumb(mediaId)
    trashedItems.value = trashedItems.value.filter((it) => it.mediaId !== mediaId)
    if (selectedTrash.value.has(mediaId)) {
      const n = new Set(selectedTrash.value)
      n.delete(mediaId)
      selectedTrash.value = n
    }
  }

  /** Load the Memory's trashed media for the Trash tab (lazy, on open) — decrypt each thumbnail like the gallery. */
  async function loadTrash() {
    const key = ctx.memoryKey()
    const trash = ctx.source.trash
    if (!key || !trash) return
    const nodeId = ctx.node().id
    trashStatus.value = 'loading'
    thumbs.revokeAll()
    try {
      const list = await trash.list(nodeId)
      if (ctx.node().id !== nodeId) return
      await openListing(ctx.scopeId(), key, list) // the tiles' aspect, opened off the main thread before they are laid out
      if (ctx.node().id !== nodeId) return
      trashedItems.value = list
      thumbs.reconcile(list) // the thumbnails its grid wants are read now ([wantTrashThumbs])
      trashStatus.value = 'ready'
    } catch {
      if (ctx.node().id === nodeId) trashStatus.value = 'error'
    }
  }

  /** Drop the previous Memory's trash state when a different Memory/chapter opens (cr-0110/0111). */
  function resetTrash() {
    thumbs.revokeAll()
    trashedItems.value = []
    trashStatus.value = 'idle'
    selectedTrash.value = new Set()
  }

  // --- Trash tab redesign (cr-0111): the SAME MediaGrid, a per-tile checkbox (batch select) + a 3-dot menu
  // (restore / purge), and a confirm for the irreversible hard-delete. ---

  /** The trashed media as MediaGrid tiles — the same justified layout as the gallery (aspect from the sealed dims). */
  const trashLayoutItems = computed(() =>
    trashedItems.value.map((m, index) => {
      const dims = ctx.memoryKey() ? openedMeta(ctx.scopeId(), ctx.memoryKey()!, m) : null
      return { id: m.mediaId, aspectRatio: galleryDisplayAspectRatio(dims?.w, dims?.h), media: m, index, tile: tileOf(m, index) }
    }),
  )

  function toggleTrashSelect(mediaId: string) {
    const next = new Set(selectedTrash.value)
    if (next.has(mediaId)) next.delete(mediaId)
    else next.add(mediaId)
    selectedTrash.value = next
  }
  /** Whether every trashed item is selected — drives the select-all ↔ deselect-all toggle (cr-0152). */
  const allTrashSelected = computed(
    () => trashedItems.value.length > 0 && trashedItems.value.every((m) => selectedTrash.value.has(m.mediaId)),
  )
  function toggleSelectAllTrash() {
    selectedTrash.value = allTrashSelected.value ? new Set() : new Set(trashedItems.value.map((m) => m.mediaId))
  }
  /** "{selected} of {visible} selected" — the always-visible bar's count (matches the Beiträge bar, cr-0122). */
  const selectedTrashLabel = computed(() =>
    t('memory.trash.selected', { selected: selectedTrash.value.size, visible: trashedItems.value.length }),
  )

  /** Open the per-tile overflow menu (restore / purge) anchored at the click, targeting [mediaId]. */
  function openTrashMenu(event: Event, mediaId: string) {
    menuTargetId.value = mediaId
    trashMenu.value?.toggle(event)
  }
  const trashMenuModel = computed<VeyqMenuItem[]>(() => {
    const id = menuTargetId.value
    return [
      // A medium a moderator blocked is deleted, never restored (uc.moderation.take-a-measure): its menu offers no restore.
      ...(trashedItems.value.find((it) => it.mediaId === id)?.blocked
        ? []
        : [{ label: t('memory.trash.restore'), icon: 'replay' as const, command: () => { if (id) void onRestoreFromTrash(id) } }]),
      { label: t('memory.trash.purge'), icon: 'trash', command: () => { if (id) requestPurge([id]) } },
    ]
  })

  /** Ask to confirm the irreversible purge of [ids] (a single item from the menu, or the batch selection). */
  function requestPurge(ids: string[]) {
    if (ids.length) purgeConfirm.value = { ids: [...ids] }
  }

  /** Batch restore the current selection — `restoreFromTrash` for the selection. */
  async function restoreSelected() {
    await restoreFromTrash([...selectedTrash.value])
  }
  function purgeSelected() {
    requestPurge([...selectedTrash.value])
  }

  /** Permanently delete the confirmed ids now (cr-0111): optimistic drop from the tab, then the hard-delete purge, one
   *  call each (a refusal does not stop the rest). Every refused purge is named — by the name it had in the tab — with its
   *  reason, one error per reason, as a refused restore is (uc.memory.delete-media E7), and the tab re-lists. Busy while
   *  the round-trip runs (cr-0154) — the confirm dialog shows progress and gates cancel/close on it. */
  const purgeBusy = ref(false)
  async function confirmPurge() {
    const ids = purgeConfirm.value?.ids ?? []
    const trash = ctx.source.trash
    if (!ids.length || !trash) {
      purgeConfirm.value = null
      return
    }
    purgeBusy.value = true
    try {
      const names = ids.map(trashedNameOf) // before the drop: a name by its place needs the tab as it was
      ids.forEach(dropFromTrash)
      const results = await Promise.allSettled(ids.map((id) => trash.purge(id)))
      const refused = await refusalsByReason(results, names)
      for (const [why, refusedNames] of refused) {
        toast.error(t('memory.trash.purgeRefused', { names: refusedNames.join(', '), reason: t(MEDIA_REFUSAL_TEXT[why]) }))
      }
      if (refused.size) void loadTrash() // resync the tab on any failure
    } finally {
      purgeBusy.value = false
      purgeConfirm.value = null
    }
  }

  return {
    trashedItems, // read-only to the host (its empty-state check); mutated only inside this composable
    trashThumbs: thumbs.thumbs,
    trashThumbFailed: thumbs.failed,
    /** The tiles the trash's grid mounts, nearest first: their thumbnails are read (ADR 0105 decision 2). */
    wantTrashThumbs: (ids: readonly string[]) => thumbs.want('trash', ids),
    trashStatus,
    selectedTrash,
    trashMenu,
    purgeConfirm,
    purgeBusy,
    trashLayoutItems,
    trashMenuModel,
    loadTrash,
    resetTrash,
    toggleTrashSelect,
    allTrashSelected,
    toggleSelectAllTrash,
    selectedTrashLabel,
    openTrashMenu,
    restoreSelected,
    purgeSelected,
    confirmPurge,
  }
}
