// What an entry's row says, in the Pot's list (EntriesPanel) and in its trash (PotTrashPanel) alike: its title, its line
// (the date, the category or the transfer's two people, who paid or received, and an amount in a foreign currency) and its
// amount in the Pot's base currency.
import { computed } from 'vue'
import { useI18n } from 'vue-i18n'
import { formatMoney } from '@veyq/core-js/expenses'
import { categoryLabel } from '../domain/categories'
import { ownCategoryNames, type PotMeta } from '../domain/potMeta'
import type { LedgerEntry, PotLedger } from '../domain/ledger'
import { personLabel, type MemberDirectory } from '../people'

/** `directory`: the space's members for a member's view (a member participant by their current name), none for a guest. */
export function useEntryRow(props: { ledger: PotLedger; meta: PotMeta; directory?: MemberDirectory }) {
  const { t, locale } = useI18n()
  const own = computed(() => ownCategoryNames(props.meta))
  const dateFormat = computed(() => new Intl.DateTimeFormat(locale.value === 'de' ? 'de-DE' : 'en-US', { dateStyle: 'medium', timeZone: 'UTC' }))

  function title(e: LedgerEntry): string {
    const c = e.content
    if (!c) return t('expenses.entries.unreadable')
    if (c.kind === 'transfer') return c.title || t('expenses.kind.transfer')
    return c.title
  }
  /** Its line; [foreign] false leaves out the amount in a foreign currency (a row whose amount already says it). */
  function subtitle(e: LedgerEntry, foreign = true): string {
    const c = e.content
    if (!c) return ''
    const name = (id: string) => personLabel(props.ledger, id, t, props.directory ?? null)
    const parts = [dateFormat.value.format(new Date(`${c.date}T00:00:00Z`))]
    if (c.kind === 'transfer') parts.push(t('expenses.entries.transferFromTo', { from: name(c.from), to: name(c.to) }))
    else {
      const l = categoryLabel(c.category, own.value)
      parts.push('key' in l ? t(l.key) : 'name' in l ? l.name : t('expenses.unknownCategory'))
      // The kind in words: an expense by who paid, a refund to who received it (its amount is shown negative).
      const who = [...new Set((c.kind === 'expense' ? c.payers : c.receivers).map((p) => name(p.participant)))].join(', ')
      parts.push(t(c.kind === 'expense' ? 'expenses.entries.expenseBy' : 'expenses.entries.refundTo', { names: who }))
    }
    if (foreign && c.currency !== props.meta.base.currency) parts.push(formatMoney(BigInt(c.amount), c.currency, c.minorUnits, locale.value))
    return parts.join(' · ')
  }
  /** Its amount in the base currency, where it counts (a refund's negative); empty for one that counts nowhere. */
  function amount(e: LedgerEntry): string {
    if (e.effect) return formatMoney(e.content?.kind === 'refund' ? -e.effect.base : e.effect.base, props.meta.base.currency, props.meta.base.minorUnits, locale.value)
    return ''
  }
  /** Its amount as it was recorded, in its own currency (a refund's negative): a deleted entry's, which counts nowhere. */
  function recordedAmount(e: LedgerEntry): string {
    const c = e.content
    if (!c) return ''
    const minor = BigInt(c.amount)
    return formatMoney(c.kind === 'refund' ? -minor : minor, c.currency, c.minorUnits, locale.value)
  }
  return { title, subtitle, amount, recordedAmount }
}
