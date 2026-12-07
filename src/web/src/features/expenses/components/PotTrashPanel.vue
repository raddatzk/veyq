<script setup lang="ts">
// A Pot's Trash tab (ADR 0163 decision 4, uc.expenses.entry-history steps 3–4): its deleted entries newest deleted first,
// each with the day it was deleted and the day its restore ends (its tombstone's `purgeAfter`, the server's window — never a
// number of days in the words, decision 5), or that it can no longer be restored. Restore sits on the row for a writer (a
// member, a `READ_WRITE` guest) while the window lasts and writes the entry's last content anew, as the entry dialog's
// Restore does; a `READ` guest sees the rows without it. It erases nothing: there is no Delete forever (ADR 0108 decision 6).
// The row itself opens the entry dialog, its history among it. The rows are `../domain/potTrash.ts`' rule.
import { computed, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import VeyqButton from '../../../shared/ui/VeyqButton.vue'
import VeyqMessage from '../../../shared/ui/VeyqMessage.vue'
import { httpStatus } from '../../../shared/httpError'
import type { PotMeta } from '../domain/potMeta'
import type { PotLedger } from '../domain/ledger'
import { PotWriteRefused, StaleRevisionError } from '../domain/potApi'
import { potTrashRows, type PotTrashRow } from '../domain/potTrash'
import { problemTextKey } from '../entryForm'
import type { PotSession } from '../potSession'
import type { MemberDirectory } from '../people'
import { useEntryRow } from './entryRow'

const props = defineProps<{ session: PotSession; ledger: PotLedger; meta: PotMeta; canWrite: boolean; directory?: MemberDirectory }>()
const emit = defineEmits<{ open: [entryId: string] }>()
const { t, locale } = useI18n()
const { title, subtitle, amount, recordedAmount } = useEntryRow(props)

const rows = computed(() => potTrashRows(props.ledger, props.session.held.value, props.canWrite))
const busy = ref<string | null>(null)
const error = ref<string | null>(null)

/** A day as the trash says it: days, not moments (cr-object-trash decision 5e). */
const day = (d: Date) => new Intl.DateTimeFormat(locale.value === 'de' ? 'de-DE' : 'en-US', { dateStyle: 'medium' }).format(d)

/** The row's second line: the day it was deleted, then until when it can be restored, or that it no longer can. */
function windowLine(r: PotTrashRow): string {
  const parts: string[] = []
  if (r.deletedAt) parts.push(t('expenses.trash.deletedOn', { date: day(r.deletedAt) }))
  if (r.expired) parts.push(t('expenses.trash.expired'))
  else if (r.purgeAfter) parts.push(t('expenses.trash.until', { date: day(r.purgeAfter) }))
  return parts.join(' · ')
}

/** Restore [r]'s entry: its last content before the delete as the next revision, on the revision the trash read. Once
 *  written the Pot is read anew and the row leaves; a stale one is read anew too and says so (uc E3). */
async function restore(r: PotTrashRow) {
  const content = r.entry.content
  if (!r.restorable || !content || busy.value) return
  error.value = null
  busy.value = r.entry.id
  try {
    await props.session.write([{ entryId: r.entry.id, content, basedOn: r.entry.revision }])
  } catch (e) {
    error.value = refusalText(e)
  } finally {
    busy.value = null
  }
}

/** Why a restore was not stored, as the entry dialog says it; null for a guest who declined to name themselves. */
function refusalText(e: unknown): string | null {
  if (e instanceof StaleRevisionError) return t('expenses.trash.stale') // the session read the Pot anew, so the trash too
  if (e instanceof PotWriteRefused) return t(problemTextKey(e.reason))
  if (httpStatus(e) === 451) return t('words.ed_blocked') // a moderator blocked the Pot or this entry since it was read
  if (e instanceof Error && e.name === 'GuestDeclinedError') return null
  return t('words.ed_save_failed')
}
</script>

<template>
  <section class="expenses-trash">
    <div class="veyq-section-header">
      <h2>{{ t('expenses.tabs.trash') }}</h2>
    </div>
    <p class="veyq-form-copy" data-trash-hint>{{ t(canWrite ? 'expenses.trash.hint' : 'expenses.trash.hintReader') }}</p>
    <VeyqMessage v-if="error" tone="error">{{ error }}</VeyqMessage>
    <p v-if="!rows.length" class="veyq-empty veyq-empty-inline">{{ t('expenses.trash.empty') }}</p>
    <ul v-else class="veyq-list">
      <li v-for="r in rows" :key="r.entry.id" class="veyq-list-row expenses-static-row expenses-trash-row" :data-trash-entry="r.entry.id">
        <button type="button" class="veyq-row-main expenses-trash-open" :data-entry="r.entry.id" @click="emit('open', r.entry.id)">
          <span class="veyq-row-title">{{ title(r.entry) }}</span>
          <span class="veyq-row-subtitle">{{ subtitle(r.entry, !!r.entry.effect) }}</span>
          <span class="veyq-row-subtitle" data-trash-window>{{ windowLine(r) }}</span>
        </button>
        <span class="expenses-amount">{{ amount(r.entry) || recordedAmount(r.entry) }}</span>
        <VeyqButton
          v-if="r.restorable"
          :label="t('expenses.entry.restore')"
          icon="undo"
          variant="secondary"
          appearance="outlined"
          size="small"
          :loading="busy === r.entry.id"
          :disabled="busy !== null"
          @click="restore(r)"
        />
      </li>
    </ul>
  </section>
</template>
