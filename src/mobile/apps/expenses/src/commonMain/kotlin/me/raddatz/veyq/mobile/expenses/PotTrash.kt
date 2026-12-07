package me.raddatz.veyq.mobile.expenses

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import me.raddatz.veyq.mobile.words.Msg
import me.raddatz.veyq.mobile.words.Notice

/**
 * A Pot's trash as every app's sheet shows it (ADR 0163 decision 4; ADR 0108 decision 6): a view over the open Pot's
 * deleted entries ([PotView.deletedEntries]) newest deleted first, as a Memory's trash lists its media (one deleted at no
 * served time last; a tie keeps the list's order), each with when it was deleted and until when it can be
 * restored — the tombstone's `purgeAfter`, the server's window, never a number of days in the words. *Restore* sits on
 * the row for a writer while the window lasts ([Row.restorable], [PotView.restorable] on the core's clock) and goes
 * through the Pot's own restore ([PotModel.restore]: a `409 stale_revision` reads the Pot anew, uc.expenses.entry-history
 * E3); a `READ` guest sees the rows without it. It erases nothing: there is no *Delete forever* (no guest action erases
 * anything at once). Past its window a row stays and says it can no longer be restored ([Row.expired]). Tapping a row
 * opens the entry's history, as the Pot's page does (`PotView.history`).
 *
 * Opened by [PotModel.trash] over the Pot open in that model; it follows the Pot's state (a live poll's tick, a write
 * elsewhere), so a row someone else restored meanwhile leaves.
 */
class PotTrash internal constructor(
    private val pot: PotModel,
    private val now: () -> Long,
    private val scope: CoroutineScope,
) {
    /**
     * One deleted entry: its row as the Pot's list shows it ([entry]: its line and amount), when it was deleted and when
     * its restore ends (epoch ms; null where the server served none), whether its window has passed ([expired]), and
     * whether *Restore* is offered on it ([restorable]: a writer, within the window).
     */
    class Row(val entry: PotView.ShownEntry, val deletedAt: Long?, val purgeAfter: Long?, val expired: Boolean, val restorable: Boolean) {
        val id: String get() = entry.row.id

        /** What the row says of its window, its day the host's [purgeAfter]: until when it can be restored, or that it can no longer be; null where no time was served. */
        val window: Msg? get() = when {
            purgeAfter == null -> null
            expired -> Msg.POT_TRASH_EXPIRED
            else -> Msg.POT_TRASH_UNTIL
        }
    }

    data class State(
        /** The deleted entries; null while the Pot is read. */
        val rows: List<Row>?,
        /** The Pot did not open. */
        val failed: Boolean,
        /** The row a restore runs on. */
        val busy: String? = null,
        /** The row an error stands under, and the error (the Pot's refusal: past its window, stale, offline, …). */
        val errorRow: String? = null,
        val error: Notice? = null,
        /**
         * The line under its title: what a deleted entry is, and for a writer that a restore makes it count again; a
         * reader who may not restore is told no restore sentence (cr-object-trash decision 6c).
         */
        val hint: Msg = Msg.POT_TRASH_HINT_READER,
    ) {
        /** The Pot read and has no deleted entry: the empty state. */
        val empty: Boolean get() = rows?.isEmpty() == true
    }

    private class Local(val busy: String? = null, val errorRow: String? = null, val error: Notice? = null)

    private val local = MutableStateFlow(Local())

    private fun stateOf(p: PotModel.State?, l: Local): State {
        val view = p?.view
        val at = now()
        val rows = view?.deletedShown()?.map { e ->
            val purgeAfter = view.purgeAfter(e.row.id)
            Row(e, view.deletedAt(e.row.id), purgeAfter, purgeAfter != null && purgeAfter <= at, view.restorable(e.row.id, at))
        }?.sortedByDescending { it.deletedAt ?: Long.MIN_VALUE } // stable: a tie keeps PotView's order
        val hint = if (view?.canWrite == true) Msg.POT_TRASH_HINT else Msg.POT_TRASH_HINT_READER
        return State(rows, failed = p?.failed == true, busy = l.busy, errorRow = l.errorRow, error = l.error, hint = hint)
    }

    /** The trash now, computed from the Pot's state on the core's clock. */
    val current: State get() = stateOf(pot.state.value, local.value)

    val state: StateFlow<State> = combine(pot.state, local, ::stateOf).stateIn(scope, SharingStarted.Eagerly, current)

    /** A watch for a platform without flows: stopped with [stop]. */
    class Watch internal constructor(private val job: kotlinx.coroutines.Job) {
        fun stop() = job.cancel()
    }

    fun watch(listener: (State) -> Unit): Watch = Watch(scope.launch { state.collect { listener(it) } })

    /**
     * Deleted entry [entryId] restored on its latest revision ([PotModel.restore]), where its row offers it: it leaves the
     * trash as the Pot reads it after the write; why not stands under the row ([State.error]). Whether it was stored.
     */
    suspend fun restore(entryId: String): Boolean {
        if (current.rows?.firstOrNull { it.id == entryId }?.restorable != true) return false
        local.update { Local(busy = entryId) }
        val stored = pot.restore(entryId)
        local.update { if (stored) Local() else Local(errorRow = entryId, error = refusal()) }
        return stored
    }

    /**
     * Why the last restore was not stored: a stale one (`409 stale_revision`) says the entry changed meanwhile and the
     * trash was read again, as the Pot was (cr-object-trash decision 6c); any other the Pot's own refusal.
     */
    private fun refusal(): Notice =
        if (pot.state.value?.message == PotSession.WriteOutcome.STALE.name) Notice(Msg.POT_TRASH_STALE) else pot.refusal()

    /** The row listed under [entryId], for a host that names rows by id (the bridge); null once it left the trash. */
    fun row(entryId: String): Row? = current.rows?.firstOrNull { it.id == entryId }
}
