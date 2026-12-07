// A Pot's trash (ADR 0163 decision 4, uc.expenses.entry-history steps 3–4 and E2): its deleted entries, newest deleted
// first as a Memory's trash lists its media, each with when it was deleted (its tombstone's server-stored time) and when
// its restore ends (the tombstone's `purgeAfter`, the server's window). Restore is offered on a row to a writer while the
// window lasts; past it the row stays and says so. It erases nothing: there is no Delete forever. Pure, so each rule is
// tested beside its control. The core's `PotTrash` (src/mobile, apps/expenses) is the apps' twin of this rule: the web
// keeps its own Pot in TypeScript until Expenses moves onto the core (ADR 0155), as cr-object-trash decision 2 has it.
import type { LedgerEntry, PotLedger } from './ledger'
import type { HeldRevision } from './revisions'
import { purgeAfterOf, restoreOffered } from './receiptRules'

/** One deleted entry in the Pot's trash. */
export type PotTrashRow = {
  entry: LedgerEntry
  /** When it was deleted: its tombstone's server-stored time. */
  deletedAt: Date | null
  /** When its restore ends and its receipts are erased; null where the server served no time (then it stays offered). */
  purgeAfter: Date | null
  /** Its window has passed: it can no longer be restored. */
  expired: boolean
  /** Restore is offered on its row: a writer, within its window, and an entry whose last content opened. */
  restorable: boolean
}

/** When deleted entry [entryId] was deleted: its latest revision's server time while that is its tombstone, else null. */
export function deletedAtOf(held: readonly HeldRevision[], entryId: string): Date | null {
  let latest: HeldRevision | null = null
  for (const r of held) if (r.entryId === entryId && (!latest || r.revision > latest.revision)) latest = r
  return latest?.body?.kind === 'deleted' ? latest.createdAt : null
}

/** The order of the Pot's own list (by date, then the one recorded last): a tie in the trash keeps it. */
const byDate = (a: LedgerEntry, b: LedgerEntry) =>
  (b.content?.date ?? '').localeCompare(a.content?.date ?? '') || b.recordedAt.getTime() - a.recordedAt.getTime() || a.id.localeCompare(b.id)

/** The trash of [ledger]: its deleted entries newest deleted first (one deleted at no served time last), for a viewer who
 *  writes entries ([canWrite]) or not, at [now]. */
export function potTrashRows(ledger: PotLedger, held: readonly HeldRevision[], canWrite: boolean, now: Date = new Date()): PotTrashRow[] {
  const at = (r: PotTrashRow) => r.deletedAt?.getTime() ?? Number.NEGATIVE_INFINITY
  return ledger.entries
    .filter((e) => e.status === 'deleted')
    .map((entry) => {
      const purgeAfter = purgeAfterOf(held, entry.id)
      const expired = !restoreOffered(purgeAfter, now)
      return { entry, deletedAt: deletedAtOf(held, entry.id), purgeAfter, expired, restorable: canWrite && !expired && entry.content !== null }
    })
    .sort((a, b) => at(b) - at(a) || byDate(a.entry, b.entry))
}
