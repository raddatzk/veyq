// The Memories application's registration with the platform registry (ADR 0079). Called once, from the
// composition root (`src/web/src/applications.ts`), which is the only core file allowed to import this application.
// The registry is a parameter, not an import of the singleton, so a test can register into a fresh one.
//
// Memories' rows of the folder level (`memoryRows`, inbox #407) ride on its two kinds' descriptors: core's level view calls
// the row factory once and draws every Memory as a row or a tile of the one list (cr-files-application P4b). So do its dialogs
// (P4c): `MemoryNodeDialog` creates a Memory or a chapter (the kind picks which), `ShareDialog` manages a Memory's or a
// chapter's links (every role's, one dialog); a rename of either is core's - its header's name edited in place, a row's
// `FolderNameDialog`, one write (`core/node/nodeName.ts`). The same detail
// serves a member and a share guest (inbox #401): the host picks the data source by `access.mode`. Memories adds nothing to the shell: the sidebar's
// Favorites section is core's (`core/favorites/PinnedNodes.vue`, inbox #409), and so is the top bar's upload status
// (`core/blob/UploadStatusMenu.vue`, cr-files-application B3), which lists Memories' batches with every other application's.
import { defineAsyncComponent } from 'vue'
import { MEMORY_KIND, CHAPTER_KIND } from './kinds'
import { MEMORIES } from '../platform/capabilities'
import { FOLDER_KIND } from '../../core/node/kind'
import type { ApplicationSearch, KindCover, LevelActionContext, LevelMenuEntry, Registry } from '../../core/applications/registry'
import { MEMORY_VIEWS } from './memoryViews'
import { memoryRows } from './levelRows'
import { memoriesLifecycle } from './lifecycle'
import { memorySearch } from './searchFacets'
import { MEMORIES_SHORTCUTS } from './shortcuts'
import { memoryRights } from './rights'
import { targetOf } from '../../core/access'
import { lazyHook } from '../../core/applications/lazy'
import type { ExportContentHook, ImportContentHook } from '../../core/export/hooks'
import type { RekeyContentHook, ScopeRekeyParticipant } from '../../core/node/rekey/hooks'
import { validateMemoryContent, MEMORIES_CONTENT_VERSION } from './contentSchema'
// Memories' global stylesheet (inbox #513), eager with the descriptor - the level's rows draw its classes; what its place
// before core's `style.css`, and before its lazy components' own styles, means for its rules is that sheet's header.
import './memories.css'

// Every component below is LAZY (its own chunk, fetched on first use), so the entry chunk carries what the shell asks of
// this application eagerly - its kinds, labels, rights, rows and hooks - and not its pages and dialogs (ADR 0079
// Consequences, the measurement there). `.default` explicitly: a test's `vi.mock` of the module is no ES-module namespace
// Vue would unwrap on its own (core's registry does the same for its folder share dialog).
const MemoryDetailHost = defineAsyncComponent(() => import('./components/MemoryDetailHost.vue').then((m) => m.default))
const MemoryNodeDialog = defineAsyncComponent(() => import('./components/MemoryNodeDialog.vue').then((m) => m.default))
const ShareDialog = defineAsyncComponent(() => import('./components/ShareDialog.vue').then((m) => m.default))
const MemoryShareBody = defineAsyncComponent(() => import('./components/MemoryShareBody.vue').then((m) => m.default))
const PersonMemories = defineAsyncComponent(() => import('./components/PersonMemories.vue').then((m) => m.default))
const MediumReview = defineAsyncComponent(() => import('./components/MediumReview.vue').then((m) => m.default))

/** Memories' URL route slug (inbox #328): the segment before the name of a Memory in the fragment path. */
export const MEMORIES_ROUTE_SLUG = 'memories'

export function registerMemories(registry: Registry): void {
  // Memories names itself once (its entry of the capability register, which switches its kinds as one,
  // uc.platform.switch-application-off) and registers everything else through the registrar it is answered: its kinds are
  // the ones registered here.
  const app = registry.registerApplication({ id: MEMORIES, name: 'memory.memories', about: 'memory.about' })
  // A Memory (cr-0104) and a chapter (ADR 0080 Decision 13) are both share roots for every role — the backend's
  // `MemoryShareRoots` — and both open the same detail, to the gallery (cr-0060). A chapter's share wraps its own
  // `K_node`: its guest holds nothing of the Memory above it.
  // Both name the one row source (called once, handed the nodes of both; a CHAPTER sits only inside a MEMORY, so at a folder
  // level that is the Memories).
  // One create dialog and one share dialog serve both kinds: the create's `kind` prop picks Memory or chapter, the
  // share dialog reads `nodeKind` for its wording. Core's delete dialog titles each by its own noun (`deleteTitle`):
  // "Delete Memory", "Delete chapter".
  // Its `views`: the card grid, its list variant and the places map (inbox #370) - core's level toolbar offers them; the grid
  // and list are core's, the map is Memories' own, drawn by the factory (its pins span the level's whole subtree); the person's
  // profile offers the very same list (`memoryViews.ts`, inbox #417). The same list names its tab and the plain text of that
  // tab while it has nothing.
  const list = { rows: memoryRows, tabLabel: 'memory.memories', views: MEMORY_VIEWS, emptyText: () => 'memory.memoryEmpty' }
  const memories = {
    detail: MemoryDetailHost, icon: 'images' as const, list, createDialog: MemoryNodeDialog, shareDialog: ShareDialog,
    // The header's priority (owner, 2026-10-23, ADR 0110): what is first a button. Delete and report are always the ⋯ menu's
    // last entries. Core draws the header; `MemoryDetail` contributes its actions, facts and banner.
    header: { order: ['favorite', 'upload', 'share', 'music', 'download', 'banner', 'move', 'copy'] },
    // Both carry a cover (inbox #411: core's action, dialog, upload and display), set only by an upload in core's dialog. A
    // picked image equal to a gallery medium's original shares that medium's PREVIEW instead of being stored again.
    cover: { findStored: lazyHook<NonNullable<KindCover['findStored']>>(() => import('./storedMatch').then((m) => m.findStoredCover)) },
    exportContent: lazyHook<ExportContentHook>(() => import('./exportImport').then((m) => m.exportMemoryContent)),
    contentSchema: { version: MEMORIES_CONTENT_VERSION },
    validateContent: validateMemoryContent,
    // What a copy or an import does not carry of a Memory (core's copy dialog lists it). `importStreams`: a copy hands each
    // medium's existing tiers and sealed facts over and its import uploads them as they are, so it never decodes an original
    // (ADR 0082 decision 11, `exportImport.ts`); a download's import still does.
    copyLosses: ['memory.copyLoss'],
    importStreams: true,
  }
  // Where each may be moved (core's move dialog, inbox #358) mirrors the backend's `MemoryNodeKindRules`: a Memory at the
  // root or in a folder, a chapter only directly in a Memory.
  // Only a Memory is created from a level (core's "New" menu, inbox #406): the entry shows where Memories' rights
  // matrix lets a Memory be created, and is greyed while the scope's keys are locked. A chapter is created inside its Memory.
  const rekeyContent = lazyHook<RekeyContentHook>(() => import('./rekey').then((m) => m.rekeyMemoryContent))
  const newMemory: LevelMenuEntry = {
    label: 'memory.create', icon: 'images', order: 10,
    allowed: (ctx: LevelActionContext) => memoryRights(ctx.access, targetOf(ctx.tree, ctx.folder)).createMemory,
    enabled: (ctx: LevelActionContext) => ctx.epochs !== null,
  }
  // Core's search (ADR 0125 decision 6): each kind's noun is its kind chip's word; its facets - the date range, the place, who
  // was there - come from its sealed meta; its page contributes the open Memory's photos and videos (`search.ts`).
  app.kind(MEMORY_KIND, {
    ...memories, importContent: lazyHook<ImportContentHook>(() => import('./exportImport').then((m) => m.importMemoryContent(MEMORY_KIND))), rekeyContent, createEntry: newMemory, deleteTitle: 'memory.deleteMemoryTitle', nounWithArticle: 'memory.aMemory',
    placement: { root: true, parents: [FOLDER_KIND] }, search: memorySearch('memory.kindMemory'),
  })
  app.kind(CHAPTER_KIND, {
    ...memories, importContent: lazyHook<ImportContentHook>(() => import('./exportImport').then((m) => m.importMemoryContent(CHAPTER_KIND))), rekeyContent, deleteTitle: 'memory.deleteChapterTitle', nounWithArticle: 'memory.aChapter',
    placement: { root: false, parents: [MEMORY_KIND] }, search: memorySearch('memory.kindChapter'),
  })
  // Its nodes' URLs carry the application's segment: a Memory `rom` in `reisen` is `#reisen/memories/rom`, its chapters
  // extend that (`…/rom/tag-1`). The slug is reserved in the unprefixed namespace: a folder called "Memories" is
  // `memories-2` (`core/node/location.ts`, inbox #328).
  app.route(MEMORIES_ROUTE_SLUG)
  // The drop page of a WRITE_ONLY link rooted at a MEMORY or a CHAPTER (`PublicShare.rootKind`): its guest holds no key,
  // so it is the one page Memories draws for a guest alone. A viewer's or contributor's link is the detail above, for a
  // guest through core's share page (inbox #401).
  app.shareBody(MEMORY_KIND, MemoryShareBody)
  app.shareBody(CHAPTER_KIND, MemoryShareBody)
  // A person's profile (`#people/<username>`, ADR 0083) lists the Memories they took part in: Memories' section of core's page.
  app.personSection(PersonMemories)
  // A reported medium's review (uc.moderation.review-a-case A5): a medium is Memories' record, core cannot draw it.
  app.itemReview(MediumReview)
  // Core's search of every space (ADR 0125 decision 8a): every photo and video of every Memory, read by the space's listing.
  app.search({ scopeDocuments: lazyHook<ApplicationSearch['scopeDocuments']>(() => import('./search').then((m) => m.scopeMediaDocuments)) })
  // Core's keyboard shortcut overview (uc.platform.keyboard-shortcuts): the gallery's keys and the large view's.
  app.shortcuts(MEMORIES_SHORTCUTS)
  app.lifecycle(memoriesLifecycle)
  // the item marks' value keys are wrapped under the scope key: a rotation re-wraps them through this, never
  // rewriting a set (ADR 0115 decision 2)
  app.scopeRekey(lazyHook<ScopeRekeyParticipant>(() => import('./itemFavorites').then((m) => m.stageItemMarksRekey)))
}

