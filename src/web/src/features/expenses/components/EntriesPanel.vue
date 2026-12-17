<script setup lang="ts">
// A Pot's entries (uc.expenses.record-entries): the live ones newest first — by date, then the one recorded last on top
// (the server's time of its first revision; an edit does not move it) — an invalid one marked and counted nowhere
// (owner 2026-10-24), one that did not open marked as such. A deleted entry is not here: it is in the Pot's Trash tab
// (`PotTrashPanel`, ADR 0163 decision 4). A row opens the entry dialog.
import { computed } from 'vue'
import { useI18n } from 'vue-i18n'
import VeyqButton from '../../../shared/ui/VeyqButton.vue'
import type { PotMeta } from '../domain/potMeta'
import type { LedgerEntry, PotLedger } from '../domain/ledger'
import type { MemberDirectory } from '../people'
import { useEntryRow } from './entryRow'

/** `directory`: the space's members for a member's view (a member participant by their current name), none for a guest. */
const props = defineProps<{ ledger: PotLedger; meta: PotMeta; canWrite: boolean; directory?: MemberDirectory }>()
const emit = defineEmits<{ open: [entryId: string | null] }>()
const { t } = useI18n()
const { title, subtitle, amount } = useEntryRow(props)

const byDate = (a: LedgerEntry, b: LedgerEntry) =>
  (b.content?.date ?? '').localeCompare(a.content?.date ?? '') || b.recordedAt.getTime() - a.recordedAt.getTime() || a.id.localeCompare(b.id)
const live = computed(() => props.ledger.entries.filter((e) => e.status !== 'deleted').sort(byDate))
</script>

<template>
  <section class="expenses-entries">
    <div class="veyq-section-header">
      <h2>{{ t('expenses.tabs.entries') }}</h2>
      <VeyqButton v-if="canWrite" :label="t('expenses.entries.add')" icon="plus" size="small" @click="emit('open', null)" />
    </div>
    <p v-if="!live.length" class="veyq-empty veyq-empty-inline">{{ canWrite ? t('expenses.entries.empty') : t('expenses.entries.emptyReadOnly') }}</p>
    <ul v-else class="veyq-list">
      <li v-for="e in live" :key="e.id">
        <button type="button" class="veyq-list-row expenses-row" :data-entry="e.id" @click="emit('open', e.id)">
          <span class="veyq-row-main">
            <span class="veyq-row-title">{{ title(e) }}</span>
            <span class="veyq-row-subtitle">{{ subtitle(e) }}</span>
          </span>
          <span class="expenses-row-badges">
            <span v-if="e.status === 'invalid'" class="veyq-badge warning">{{ t('expenses.entries.invalid') }}</span>
            <span v-else-if="e.status === 'unreadable'" class="veyq-badge warning">{{ t('expenses.entries.unreadableBadge') }}</span>
            <span v-if="e.edited" class="veyq-badge muted">{{ t('expenses.entries.edited') }}</span>
          </span>
          <span class="expenses-amount">{{ amount(e) }}</span>
        </button>
      </li>
    </ul>
  </section>
</template>
