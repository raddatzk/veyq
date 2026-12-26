// The Expenses application's registration with the platform registry (ADR 0079, ADR 0108). Called once, from the
// composition root (`src/web/src/applications.ts`). The registry is a parameter, so a test registers into a fresh one.
//
// The `EXPENSES_POT` kind: its rows in the unified level list (`levelRows.ts`, the base currency as the row's detail, CR
// decision 8), a "New Pot" entry in the level's menu for a member (`createDialog`: a name, the base currency, the first
// people), its `detail` (the Pot page — entries, balances, overview, people, settings — for a member and, with functions
// removed, for a `READ` or `READ_WRITE` guest: core's page of a link mounts it, inbox #401), its `shareDialog` (`READ` and
// `READ_WRITE` links only), its download, import and copy (`exportImport.ts`), its re-key (`rekey.ts`: every revision's
// `K_rev` and every receipt's `K_blob` re-wrapped, no body touched) and the moderator's review of a reported entry or receipt
// (`PotEntryReview`). No share body: a Pot is never a `WRITE_ONLY` root, so every guest gets core's page. A Pot carries a
// cover (owner 2026-11-04): core's action, dialog, upload, header and row display - Expenses only opts in.
import { defineAsyncComponent } from 'vue'
import { FOLDER_KIND } from '../../core/node/kind'
import type { LevelActionContext, Registry } from '../../core/applications/registry'
import { targetOf } from '../../core/access'
import { EXPENSES } from '../platform/capabilities'
import { POT_KIND } from './kinds'
import { expensesRights } from './rights'
import { potRows } from './levelRows'
import { lazyHook } from '../../core/applications/lazy'
import type { ExportContentHook, ImportContentHook } from '../../core/export/hooks'
import type { RekeyContentHook } from '../../core/node/rekey/hooks'
import { EXPENSES_CONTENT_VERSION, validatePotContent } from './contentSchema'
// Expenses' global stylesheet, eager with the descriptor (Memories' `memories.css` header has what its place means).
import './expenses.css'

// Every component below is LAZY (its own chunk, fetched on first use), so the entry chunk carries what the shell asks of
// this application eagerly - its kinds, labels, rights, rows and hooks - and not its pages and dialogs (ADR 0079
// Consequences, the measurement there). `.default` explicitly: a test's `vi.mock` of the module is no ES-module namespace
// Vue would unwrap on its own (core's registry does the same for its folder share dialog).
const PotCreateDialog = defineAsyncComponent(() => import('./components/PotCreateDialog.vue').then((m) => m.default))
const PotDetail = defineAsyncComponent(() => import('./components/PotDetail.vue').then((m) => m.default))
const PotShareDialog = defineAsyncComponent(() => import('./components/PotShareDialog.vue').then((m) => m.default))
const PotEntryReview = defineAsyncComponent(() => import('./components/PotEntryReview.vue').then((m) => m.default))

/** Where "New Pot" sits in the level's "New" menu: after core's folder (0), Memories' Memory (10), Depot's drop box (20)
 *  and its uploads (30, 31). */
const NEW_POT_ORDER = 40

/** Where a Pot lives (the backend's `ExpensesNodeKindRules`): at the root or directly in a folder, never inside another
 *  node's content. */
const POT_PLACEMENT = { root: true, parents: [FOLDER_KIND] } as const

function emptyText(ctx: LevelActionContext): string {
  if (expensesRights(ctx.access, targetOf(ctx.tree, ctx.folder)).createPot) return 'expenses.empty'
  return 'expenses.emptyReadOnly'
}

export function registerExpenses(registry: Registry): void {
  // Expenses names itself once (its entry of the capability register, which switches its kind,
  // uc.platform.switch-application-off) and registers everything else through its registrar.
  const app = registry.registerApplication({ id: EXPENSES, name: 'expenses.title', about: 'expenses.about' })
  app.kind(POT_KIND, {
    icon: 'wallet',
    // The header's priority (ADR 0110): favorite, sharing (a Pot is kept together), its download, then rename, move, copy.
    header: { order: ['favorite', 'share', 'download', 'move', 'copy'] },
    // A Pot carries a cover (owner 2026-11-04: core's action, dialog, upload and display, as a folder's and a drop box's);
    // a copy or a download does not carry it (`copyLosses`), as a folder's does not.
    cover: {},
    detail: PotDetail,
    shareDialog: PotShareDialog,
    deleteTitle: 'expenses.delete',
    deleteCopy: 'expenses.deleteConfirm',
    nounWithArticle: 'expenses.aPot',
    // Core's search (ADR 0125 decision 6): the kind's noun is its kind chip's word; a Pot is found by its name, no facets.
    search: { label: 'expenses.kindPot' },
    list: { rows: potRows, tabLabel: 'expenses.title', emptyText },
    createDialog: PotCreateDialog,
    createEntry: {
      label: 'expenses.create.entry', icon: 'wallet', order: NEW_POT_ORDER,
      allowed: (ctx: LevelActionContext) => expensesRights(ctx.access, targetOf(ctx.tree, ctx.folder)).createPot,
      enabled: (ctx: LevelActionContext) => ctx.epochs !== null,
    },
    placement: POT_PLACEMENT,
    rekeyContent: lazyHook<RekeyContentHook>(() => import('./rekey').then((m) => m.rekeyPotContent)),
    exportContent: lazyHook<ExportContentHook>(() => import('./exportImport').then((m) => m.exportPot)),
    importContent: lazyHook<ImportContentHook>(() => import('./exportImport').then((m) => m.importPot)),
    contentSchema: { version: EXPENSES_CONTENT_VERSION },
    validateContent: validatePotContent,
    // The import reads a receipt's payload only through the upload pump's frame-sized slices (the CSV is for a spreadsheet
    // only, never read), so a copy hands it the original read by frame and nothing is buffered whole.
    importStreams: true,
    copyLosses: ['expenses.copyLoss', 'expenses.copyLossCover'],
  })
  app.route('expenses')
  app.itemReview(PotEntryReview)
}

