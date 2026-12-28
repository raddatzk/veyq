package me.raddatz.veyq.mobile.navigation

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import me.raddatz.veyq.mobile.offline.PlayedTenant
import me.raddatz.veyq.mobile.offline.removeAll
import me.raddatz.veyq.mobile.words.Msg
import me.raddatz.veyq.mobile.words.Notice
import me.raddatz.veyq.mobile.words.Piece

/** What the shell says of each row for a host that draws it as sent ([ShellModel.rowDetails], inbox #1455). */
class ShellRowDetailsTest {
    init { me.raddatz.veyq.mobile.composition.AppComposition.install() }

    private val played = mutableListOf<PlayedTenant>()

    @AfterTest
    fun cleanUp() = played.forEach { removeAll(it.root) }

    private fun pot(currency: String) = mapOf("pot" to buildJsonObject { put("v", 1); put("baseCurrency", currency); put("baseMinorUnits", 2) })

    @Test
    fun aRowSaysItsFacts_andAnewAfterAReadThatLeftTheListsEqual() = runTest {
        val t = PlayedTenant().also { played += it }
        val s = t.scope("s1")
        val pot = t.node(s, "pot", kind = "EXPENSES_POT", name = "Ausgaben").also { it.meta = pot("EUR") }
        val box = t.dropBox(s, "box")
        t.remember()
        val a = t.resume()
        val shell = ShellModel(a.open(a.tenants.first()), Hidden({}, emptySet())) { 0L }
        // one watch over the whole test, as a host holds it
        val said = shell.rowDetails.produceIn(backgroundScope)
        assertEquals(emptyMap(), said.receive(), "nothing is said before the lists are read")
        shell.load(openLastUsed = false)
        val first = said.receive()
        assertEquals(listOf<Piece>(Piece.Plain("EUR")), first[pot.id])
        assertEquals(listOf<Piece>(Piece.Said(Notice(Msg.DROPBOX_PEOPLE_NONE))), first[box.id])

        // the Pot's currency changed: the lists read equal, the row still says the new one
        val lists = shell.current!!.lists
        pot.meta = pot("CHF")
        s.revision++
        shell.refresh()
        assertEquals(lists.objects, shell.current!!.lists.objects)
        assertEquals(listOf<Piece>(Piece.Plain("CHF")), said.receive()[pot.id])
    }
}
