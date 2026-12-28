package me.raddatz.veyq.mobile.navigation

import kotlin.test.Test
import kotlin.test.assertEquals
import me.raddatz.veyq.mobile.words.Msg
import me.raddatz.veyq.mobile.words.Notice
import me.raddatz.veyq.mobile.words.Piece

/** What a row outside its folder says of where its object lies ([RowPlaces], ADR 0122 decision 5). */
class RowPlacesTest {
    init { me.raddatz.veyq.mobile.composition.AppComposition.install() }

    private val spaces = listOf(SpaceRef("t", "TENANT", "Familie"), SpaceRef("p", "PERSONAL", "x"), SpaceRef("g", "GROUP", ""))
    private val nodes = listOf(
        NodeRef("t", "trips", null, "FOLDER", "Reisen"),
        NodeRef("t", "mallorca", "trips", "FOLDER", "Urlaub Mallorca"),
        NodeRef("t", "pot", "mallorca", "EXPENSES_POT", "Ausgaben"),
        NodeRef("t", "top", null, "EXPENSES_POT", "Haushalt"),
        NodeRef("p", "own", null, "MEMORY", "Ostsee"),
        NodeRef("g", "crew", null, "MEMORY", "Alpen"),
        NodeRef("t", "lost", "unopened", "EXPENSES_POT", "Ausgaben"),
        NodeRef("t", "a1", null, "FOLDER", "Anna", createdAt = 1.0),
        NodeRef("t", "a2", null, "FOLDER", "Anna", createdAt = 2.0),
        NodeRef("t", "file", "a2", "FILE", "plan.pdf"),
        NodeRef("t", "day", "memory", "CHAPTER", "Tag 1"),
        NodeRef("t", "memory", null, "MEMORY", "Rom"),
    )
    private val places = RowPlaces.of(spaces, nodes)

    @Test
    fun anObjectInAFolderSaysThatFolderAlone_notThePath() = assertEquals(Piece.Plain("Urlaub Mallorca"), places["pot"])

    @Test
    fun atASpacesTopItSaysTheSpace_asTheSwitcherNamesIt() {
        assertEquals(Piece.Plain("Familie"), places["top"])
        assertEquals(Piece.Said(Notice(Msg.SPACE_PERSONAL)), places["own"])
        assertEquals(Piece.Said(Notice(Msg.SPACE_GROUP)), places["crew"])
    }

    @Test
    fun aFolderIsCalledAsItsLevelLabelsIt() = assertEquals(Piece.Plain("Anna (2)"), places["file"])

    @Test
    fun whatLiesInAMemorySaysTheMemory() = assertEquals(Piece.Plain("Rom"), places["day"])

    @Test
    fun underAFolderThatDidNotOpenItSaysNothing_neverTheSpace() = assertEquals(null, places["lost"])

    @Test
    fun theListsHoldThePlaceOfEveryNodeButAFolder() {
        val favorite = nodes.first { it.nodeId == "pot" }.asObject()!!
        val held = nodes.filter { it.nodeId in listOf("mallorca", "pot", "top", "memory", "day") }
        val lists = ShellModel.Lists(spaces, held, emptyList(), listOf(favorite), ApplicationId.entries, listOf(null), ArrangedList(listOf(favorite), emptyList(), emptyList()))
        assertEquals(mapOf<String, Piece>("pot" to Piece.Plain("Urlaub Mallorca"), "top" to Piece.Plain("Familie"), "memory" to Piece.Plain("Familie"), "day" to Piece.Plain("Rom")), lists.places)
    }
}
