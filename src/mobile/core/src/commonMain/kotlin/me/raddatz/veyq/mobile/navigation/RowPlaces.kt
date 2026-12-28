package me.raddatz.veyq.mobile.navigation

import me.raddatz.veyq.mobile.words.Piece

/**
 * Where an object lies, for a list that shows it out of its folder (ADR 0122 decision 5): an application's list and the
 * drawer's Favorites and Recent. There a Pot named "Expenses" in the folder "Mallorca" reads as any other of that name, so
 * its row and its tile say the place first on their second line, before the application's facts ([RowDetails]) — always,
 * not only where two share a name, so no row changes because of another. An open object's header says it under its name,
 * however it was opened. A level (Home) says none: its title is the folder.
 */
object RowPlaces {
    /**
     * The place of each of [nodes] but a folder, by node id — a chapter's too, which no list shows but which opens as a
     * page: the node right above it, as its level labels it ([Home.labelled]), or its space's name at the space's top
     * ([ShellWords.space]). None where what lies above did not open on this device — the space alone would then name the
     * wrong place.
     */
    fun of(spaces: List<SpaceRef>, nodes: List<NodeRef>): Map<String, Piece> {
        val byId = nodes.associateBy { it.scopeId to it.nodeId }
        val spaceById = spaces.associateBy { it.scopeId }
        val folders = nodes.filter { it.isFolder }.groupBy { it.scopeId to it.parentId }
        val labels = HashMap<Pair<String, String?>, Map<String, String>>()
        fun label(above: NodeRef): String {
            if (!above.isFolder) return above.name
            val level = above.scopeId to above.parentId
            return labels.getOrPut(level) { Home.labelled(folders.getValue(level)).associate { it.nodeId to it.displayName } }.getValue(above.nodeId)
        }
        return buildMap {
            for (node in nodes) {
                if (node.isFolder) continue
                val place = when (val parent = node.parentId) {
                    null -> spaceById[node.scopeId]?.let(ShellWords::space)
                    else -> byId[node.scopeId to parent]?.let { Piece.Plain(label(it)) }
                }
                if (place != null) put(node.nodeId, place)
            }
        }
    }
}
