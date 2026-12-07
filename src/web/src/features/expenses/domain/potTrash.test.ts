// A Pot's trash (ADR 0163 decision 4), each rule beside its control: only deleted entries, newest deleted first whatever
// their date (the Pot's own list orders by date), each with when it was deleted and its window, Restore for a writer within
// the window only, and a row past its window kept, not restorable.
import { describe, it, expect } from 'vitest'
import { buildLedger } from './ledger'
import { deletedAtOf, potTrashRows } from './potTrash'
import { ANNA, BEN, EUR, PotServer, expense, person } from '../potTestUtil'

const DINNER = '0e000000-0000-4000-9000-000000000001'
const LUNCH = '0e000000-0000-4000-9000-000000000002'
const TAXI = '0e000000-0000-4000-9000-000000000003'
const NOW = new Date('2026-09-01T00:00:00Z')

/** Dinner recorded first, lunch after it — then lunch deleted before dinner; a live taxi. */
function pot(): PotServer {
  const s = new PotServer()
  s.append([{ entryId: ANNA, content: person('Anna', 1) }, { entryId: BEN, content: person('Ben', 2) }])
  s.append([{ entryId: DINNER, content: expense('Dinner', 3000, ANNA, [ANNA, BEN]) }])
  s.append([{ entryId: LUNCH, content: expense('Lunch', 1200, ANNA, [ANNA, BEN]) }])
  s.append([{ entryId: TAXI, content: expense('Taxi', 800, ANNA, [ANNA, BEN]) }])
  s.append([{ entryId: LUNCH, content: { kind: 'deleted' } }])
  s.rows.at(-1)!.purgeAfter = new Date('2026-08-01T00:00:00Z') // past NOW
  s.append([{ entryId: DINNER, content: { kind: 'deleted' } }])
  s.rows.at(-1)!.purgeAfter = new Date('2026-10-01T00:00:00Z') // after NOW
  return s
}
const rowsOf = (s: PotServer, canWrite = true) => potTrashRows(buildLedger(s.held(), EUR), s.held(), canWrite, NOW)

describe('potTrashRows', () => {
  it('lists the deleted entries newest deleted first, whatever their date (control: the live one is not there)', () => {
    const s = pot()
    const rows = rowsOf(s)
    expect(rows.map((r) => r.entry.id)).toEqual([DINNER, LUNCH])
    // control: by the Pot's own order (same date, the one recorded last first) lunch would lead
    expect(rows[0]!.entry.recordedAt.getTime()).toBeLessThan(rows[1]!.entry.recordedAt.getTime())
    expect(rows[0]!.deletedAt!.getTime()).toBeGreaterThan(rows[1]!.deletedAt!.getTime())
  })

  it('says each one’s window: Restore within it, the row kept and not restorable past it', () => {
    const [dinner, lunch] = rowsOf(pot())
    expect(dinner).toMatchObject({ purgeAfter: new Date('2026-10-01T00:00:00Z'), expired: false, restorable: true })
    expect(lunch).toMatchObject({ purgeAfter: new Date('2026-08-01T00:00:00Z'), expired: true, restorable: false })
  })

  it('offers a reader no Restore (control: the writer above is offered it)', () => {
    const rows = rowsOf(pot(), false)
    expect(rows).toHaveLength(2)
    expect(rows.every((r) => !r.restorable)).toBe(true)
    expect(rows[0]!.expired).toBe(false) // still within its window, only not the reader's to restore
  })

  it('an entry restored meanwhile leaves the trash, and its deletion time with it', () => {
    const s = pot()
    s.append([{ entryId: DINNER, content: expense('Dinner', 3000, ANNA, [ANNA, BEN]) }])
    expect(rowsOf(s).map((r) => r.entry.id)).toEqual([LUNCH])
    expect(deletedAtOf(s.held(), DINNER)).toBeNull()
    expect(deletedAtOf(s.held(), LUNCH)).toEqual(s.rows.find((r) => r.entryId === LUNCH && r.revision === 2)!.createdAt)
  })
})
