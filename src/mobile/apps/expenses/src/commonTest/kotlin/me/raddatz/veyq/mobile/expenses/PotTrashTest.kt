package me.raddatz.veyq.mobile.expenses

import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import me.raddatz.veyq.mobile.navigation.ApplicationId
import me.raddatz.veyq.mobile.navigation.HeaderAction
import me.raddatz.veyq.mobile.navigation.ObjectRef
import me.raddatz.veyq.mobile.words.Msg
import me.raddatz.veyq.mobile.words.Notice
import me.raddatz.veyq.mobile.words.Notices
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A Pot's trash (ADR 0163 decision 4) over a Pot the test plays: its deleted entries with when each was deleted and its
 * window, *Restore* on the row for a writer within the window — through the Pot's own restore —, none for a reader or past
 * the window, a refusal under its row; and the header's door, offered to every reader once the Pot is read, never on a TV.
 */
class PotTrashTest {
    private val rome = ObjectRef("s", "p", "EXPENSES_POT", ApplicationId.EXPENSES, "Rome")
    private val noon = 1_794_484_800_000L // 2026-11-12T12:00:00Z
    private val dinner = PotFixture.DINNER
    private val lunch = "0e000000-0000-4000-9000-000000000002"

    /** Dinner deleted with its window open until [until], lunch deleted with its window closed at noon; a live taxi. */
    private fun entries(until: Long? = noon + 1) = listOf(
        PotFixture.Rev(dinner, 1, PotFixture.expense("Dinner", 3000)),
        PotFixture.Rev(dinner, 2, Deleted, purgeAfter = until),
        PotFixture.Rev(lunch, 1, PotFixture.expense("Lunch", 1200)),
        PotFixture.Rev(lunch, 2, Deleted, purgeAfter = noon),
        PotFixture.Rev("0e000000-0000-4000-9000-000000000003", 1, PotFixture.expense("Taxi", 800)),
    )

    /** A played Pot: a restore written makes the entry live again, as the server's next read would. */
    private class Played(var view: PotView, val restored: PotView? = null, val tv: Boolean = false) : PotModel.Opened {
        val ops = mutableListOf<PotModel.Op>()
        var outcome = PotSession.WriteOutcome.WRITTEN
        override val session: PotSession? = null
        override val viewOnly: Boolean get() = tv
        override fun view() = view
        override suspend fun poll() = false
        override suspend fun refresh() {}
        override suspend fun rekeyed() {}
        override fun newId() = "id"
        override suspend fun write(op: PotModel.Op): PotSession.WriteOutcome {
            ops += op
            if (outcome == PotSession.WriteOutcome.WRITTEN && restored != null) view = restored
            return outcome
        }
    }

    private fun TestScope.model(pot: Played) = PotModel(null, { noon }, { pot }, backgroundScope)

    @Test
    fun eachDeletedEntryShowsWhenItWasDeletedAndItsWindow() = runTest {
        val m = model(Played(PotFixture.view(entries())))
        val trash = m.trash()
        assertNull(trash.current.rows, "rows before the Pot was read")
        m.open(rome)
        runCurrent()
        val rows = trash.state.value.rows!!
        assertEquals(setOf(dinner, lunch), rows.map { it.id }.toSet(), "the live entry is in the trash, or a deleted one is not")
        val d = rows.single { it.id == dinner }
        val l = rows.single { it.id == lunch }
        // the fixture stores revision i at 1000 * (i + 1) ms: people first (two), then the entries in order
        assertEquals(4_000L, d.deletedAt)
        assertEquals(6_000L, l.deletedAt)
        assertEquals(noon + 1 to Msg.POT_TRASH_UNTIL, d.purgeAfter to d.window)
        assertTrue(d.restorable && !d.expired)
        assertEquals(Msg.POT_TRASH_EXPIRED, l.window, "a row past its window says so")
        assertFalse(l.restorable, "a row past its window offers Restore")
        assertEquals("Dinner", (d.entry.row.title))
        assertTrue(m.headerActions == listOf(HeaderAction.TRASH) && m.label(HeaderAction.TRASH) == Msg.TRASH_TITLE)
    }

    @Test
    fun theNewestDeletedComesFirstWhateverItsDate() = runTest {
        // lunch is recorded after dinner (the Pot's own list puts it first) but deleted before it: the trash lists dinner first
        val revs = listOf(
            PotFixture.Rev(dinner, 1, PotFixture.expense("Dinner", 3000)),
            PotFixture.Rev(lunch, 1, PotFixture.expense("Lunch", 1200)),
            PotFixture.Rev(lunch, 2, Deleted, purgeAfter = noon + 1),
            PotFixture.Rev(dinner, 2, Deleted, purgeAfter = noon + 1),
        )
        val view = PotFixture.view(revs)
        assertEquals(listOf(lunch, dinner), view.deletedEntries.map { it.id }, "control: the Pot's own order is by entry")
        val m = model(Played(view))
        m.open(rome)
        val rows = m.trash().current.rows!!
        assertEquals(listOf(dinner, lunch), rows.map { it.id }, "the trash is not newest deleted first")
        assertTrue(rows[0].deletedAt!! > rows[1].deletedAt!!)
    }

    @Test
    fun aRestoreGoesThroughThePotAndTheRowLeaves() = runTest {
        val restored = PotFixture.view(entries().filterNot { it.id == dinner && it.revision == 2L })
        val pot = Played(PotFixture.view(entries()), restored)
        val m = model(pot)
        m.open(rome)
        val trash = m.trash()
        assertEquals(Msg.POT_TRASH_HINT, trash.current.hint, "a writer is not told a restore makes an entry count again")
        assertTrue(trash.restore(dinner))
        assertEquals(listOf<PotModel.Op>(PotModel.Op.Restore(dinner, 2)), pot.ops)
        assertEquals(listOf(lunch), trash.current.rows!!.map { it.id }, "the restored entry stayed in the trash")
        assertNull(trash.current.busy)
        assertNull(trash.current.error)
    }

    @Test
    fun aRefusedRestoreStandsUnderItsRowAndAClosedWindowSendsNothing() = runTest {
        val pot = Played(PotFixture.view(entries())).apply { outcome = PotSession.WriteOutcome.STALE }
        val m = model(pot)
        m.open(rome)
        val trash = m.trash()
        assertFalse(trash.restore(dinner))
        assertEquals(dinner, trash.current.errorRow)
        assertEquals(Notice(Msg.POT_TRASH_STALE), trash.current.error, "a stale restore does not say the trash was read again")
        // past its window: not offered, nothing sent
        assertFalse(trash.restore(lunch))
        assertEquals(1, pot.ops.size, "a restore past its window was sent")
        // control: any other refusal is the Pot's own
        pot.outcome = PotSession.WriteOutcome.BLOCKED
        assertFalse(trash.restore(dinner))
        assertEquals(Notice(Notices.potRefused("BLOCKED")), trash.current.error)
    }

    @Test
    fun aReaderSeesTheTrashWithoutRestore() = runTest {
        // a READ guest: the view does not write
        val m = model(Played(PotFixture.view(entries(), canWrite = false, guest = true)))
        m.open(rome)
        val trash = m.trash()
        val rows = trash.current.rows!!
        assertEquals(2, rows.size)
        assertTrue(rows.none { it.restorable }, "a reader is offered Restore")
        assertEquals(Msg.POT_TRASH_HINT_READER, trash.current.hint, "a reader is told of a restore it is not offered")
        assertEquals(Msg.POT_TRASH_UNTIL, rows.single { it.id == dinner }.window, "a reader is not told the window")
        assertEquals(listOf(HeaderAction.TRASH), m.headerActions, "a reader is not offered the trash")
        assertFalse(trash.restore(dinner))
    }

    @Test
    fun aTvIsOfferedNoTrash() = runTest {
        // a TV views (ADR 0159 decision 3) and draws no trash, as a Memory's media trash is none there (MemoryRights)
        val m = model(Played(PotFixture.view(entries(), canWrite = false), tv = true))
        m.open(rome)
        assertTrue(m.current?.view != null, "the Pot did not read")
        assertEquals(emptyList(), m.headerActions, "a TV is offered the Pot's trash")
    }

    @Test
    fun theDoorWaitsForThePotToBeRead() = runTest {
        val m = model(Played(PotFixture.view(emptyList())))
        assertEquals(emptyList(), m.headerActions)
        m.open(rome)
        assertEquals(listOf(HeaderAction.TRASH), m.headerActions)
        assertTrue(m.trash().current.empty)
    }
}
