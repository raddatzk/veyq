package me.raddatz.veyq.mobile.memories

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import me.raddatz.veyq.mobile.crypto.V1
import me.raddatz.veyq.mobile.navigation.HeaderAction
import me.raddatz.veyq.mobile.navigation.NodeAt
import me.raddatz.veyq.mobile.navigation.NodeRef
import me.raddatz.veyq.mobile.words.Joined
import me.raddatz.veyq.mobile.words.Msg
import me.raddatz.veyq.mobile.words.Notice
import me.raddatz.veyq.mobile.words.Piece
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A Memory's media trash (ADR 0163 decisions 2, 3 and 5; the web's `useMediaTrash`) over a trash the test plays: newest
 * deleted first, a medium with no picture named with its kind, the selection, a restore and a purge of one or many — each
 * medium one call, a refusal not stopping the rest, every refused medium named with its reason, one line per reason, and the
 * trash read anew —, a blocked medium never offered a restore, the confirmed media purged though the question was cleared
 * first; and the header's door, offered to a member online alone.
 */
class MediaTrashTest {
    private val memory = NodeAt("s", "m", "MEMORY", "Ostsee 2026")

    private fun blob(id: String) = MemoryMedia.Blob(id, 1, 29L + V1.FRAME_OVERHEAD, "", null)

    private fun item(id: String, type: String = "image/jpeg", name: String? = "$id.jpg", blocked: Boolean = false, trackName: String? = null) =
        MemoryMedia.Item(
            "s", "m", id, blob("o-$id"), blob("t-$id"), blob("p-$id"),
            MemoryMedia.Meta(4000, 3000, null, null, null, null, null, null, null, trackName = trackName), type, name, "user:u1", blocked, ByteArray(0),
        )

    private fun trashed(item: MemoryMedia.Item, at: String?) = MemoryMedia.Trashed(item, at, at?.let { "2027-01-01T00:00:00Z" })

    /** A played trash: its rows, each call's answer by medium, what was asked. */
    private class Door(var rows: MutableList<MemoryMedia.Trashed>?) : MediaTrash.Door {
        val answers = HashMap<String, GalleryModel.Removal>()
        val restores = mutableListOf<String>()
        val purges = mutableListOf<String>()
        var lists = 0
        override suspend fun list(): List<MemoryMedia.Trashed>? {
            lists++
            return rows?.toList()
        }
        private fun answer(id: String) = (answers[id] ?: GalleryModel.Removal.DONE).also { if (it == GalleryModel.Removal.DONE) rows?.removeAll { r -> r.item.mediaId == id } }
        override suspend fun restore(mediaId: String) = answer(mediaId).also { restores += mediaId }
        override suspend fun purge(mediaId: String) = answer(mediaId).also { purges += mediaId }
        override suspend fun read(item: MemoryMedia.Item, blob: MemoryMedia.Blob) = blob.blobId.encodeToByteArray()
    }

    @Test
    fun theTrashIsNewestDeletedFirstAndAMediumWithNoPictureShowsItsNameAndKind() = runTest {
        val ordered = MemoryMedia.trashOrder(
            listOf(
                trashed(item("old"), "2026-12-01T10:00:00Z"),
                trashed(item("none"), null),
                trashed(item("new"), "2026-12-07T10:00:00.5Z"),
                trashed(item("mid"), "2026-12-07T10:00:00Z"),
            ),
        )
        assertEquals(listOf("new", "mid", "old", "none"), ordered.map { it.item.mediaId }, "newest deleted first, an unknown time last")

        val door = Door(
            mutableListOf(
                trashed(item("gpx", type = "application/gpx+xml", name = "ride.gpx", trackName = "Morning ride"), "2026-12-07T10:00:00Z"),
                trashed(item("song", type = "audio/mpeg", name = "Waves.mp3"), "2026-12-06T10:00:00Z"),
                trashed(item("untitled", type = "audio/mpeg", name = null), "2026-12-05T10:00:00Z"),
                trashed(item("photo", name = null), "2026-12-04T10:00:00Z"),
                trashed(item("clip", type = "video/mp4", name = "clip.mp4"), "2026-12-03T10:00:00Z"),
                trashed(item("ride", type = "application/gpx+xml", name = "Evening ride.GPX"), "2026-12-02T10:00:00Z"),
            ),
        )
        val trash = MediaTrash(memory, door, scope = backgroundScope)
        assertNull(trash.current.rows)
        trash.load()
        val rows = trash.current.rows!!
        assertEquals(
            listOf(MediaTrash.Kind.TRACK, MediaTrash.Kind.MUSIC, MediaTrash.Kind.MUSIC, MediaTrash.Kind.PHOTO, MediaTrash.Kind.VIDEO, MediaTrash.Kind.TRACK),
            rows.map { it.kind },
        )
        assertEquals(Piece.Plain("Morning ride"), rows[0].title, "a track is not named by its own name")
        assertEquals(Piece.Plain("Evening ride"), rows[5].title, "an unnamed track is not named by its file without .gpx, as the web's trash")
        assertEquals(Piece.Plain("Waves"), rows[1].title, "a music track is not named by its title")
        assertEquals(Piece.Said(Notice(Msg.MEMORY_KIND_MUSIC)), rows[2].title, "a nameless music track is not named by its kind")
        assertEquals(Piece.Said(Notice(Msg.MEMORY_UNNAMED, 4)), rows[3].title, "a nameless photo is not named by its place")
        assertEquals(listOf(null, null, null, "t-photo", "t-clip", null), rows.map { it.tile }, "a medium with no picture reads a tile")
        assertNull(trash.tile("gpx"), "a track's tile was read")
        assertContentEquals("t-photo".encodeToByteArray(), trash.tile("photo"))
        assertEquals("2026-12-07T10:00:00Z" to "2027-01-01T00:00:00Z", rows[0].deletedAt to rows[0].purgeAfter)
    }

    @Test
    fun aSelectionsRestoreNamesEachRefusalByReasonAndReadsTheTrashAnew() = runTest {
        val door = Door(mutableListOf(trashed(item("a"), "2026-12-07T10:00:03Z"), trashed(item("b"), "2026-12-07T10:00:02Z"), trashed(item("c"), "2026-12-07T10:00:01Z"), trashed(item("d"), "2026-12-07T10:00:00Z")))
        door.answers["b"] = GalleryModel.Removal.GONE
        door.answers["c"] = GalleryModel.Removal.GONE
        door.answers["d"] = GalleryModel.Removal.SCOPE_DELETING
        val handed = mutableListOf<List<String>>()
        val trash = MediaTrash(memory, door, restored = { handed += it }, scope = backgroundScope)
        trash.load()
        trash.toggleAll()
        assertTrue(trash.current.allSelected)
        assertEquals(Notice(Msg.SELECT_COUNT, 4), trash.current.selectedCount)
        trash.restoreSelected()
        assertEquals(listOf("a", "b", "c", "d"), door.restores.sorted(), "a refusal stopped the rest")
        assertEquals(listOf(listOf("a")), handed, "the gallery was told of what did not go, or not of what went")
        assertEquals(
            listOf(
                Notice(Msg.MEMORY_RESTORE_REFUSED, Joined(listOf("b.jpg", "c.jpg"), ", "), Notice(Msg.MEMORY_REFUSED_GONE)),
                Notice(Msg.MEMORY_RESTORE_REFUSED, Joined(listOf("d.jpg"), ", "), Notice(Msg.MEMORY_REFUSED_SCOPE_DELETING)),
            ),
            trash.current.said,
        )
        assertEquals(listOf("b", "c", "d"), trash.current.rows!!.map { it.mediaId }, "the trash was not read anew after a refusal")
        assertEquals(2, door.lists)
        assertTrue(trash.current.selected.isEmpty())
        assertFalse(trash.current.busy)
        trash.seen()
        assertTrue(trash.current.said.isEmpty())
    }

    @Test
    fun aRestoreThatAllWentSaysNothingAndReadsNothing() = runTest {
        val door = Door(mutableListOf(trashed(item("a"), "2026-12-07T10:00:00Z"), trashed(item("b"), "2026-12-06T10:00:00Z")))
        val trash = MediaTrash(memory, door, scope = backgroundScope)
        trash.load()
        trash.toggle("b")
        trash.restore(listOf("a"))
        assertEquals(listOf("b"), trash.current.rows!!.map { it.mediaId })
        assertEquals(setOf("b"), trash.current.selected, "a restore of one row cleared another's selection")
        assertTrue(trash.current.said.isEmpty())
        assertEquals(1, door.lists)
    }

    @Test
    fun aBlockedMediumIsNotOfferedARestoreAndIsNamedWhereASelectionHoldsIt() = runTest {
        val door = Door(mutableListOf(trashed(item("x", blocked = true), "2026-12-07T10:00:00Z")))
        door.answers["x"] = GalleryModel.Removal.BLOCKED
        val trash = MediaTrash(memory, door, scope = backgroundScope)
        trash.load()
        val x = trash.current.rows!!.single()
        assertFalse(x.restorable)
        assertNull(x.tile, "a blocked medium's tile is read")
        trash.restore(listOf("x"))
        assertEquals(listOf(Notice(Msg.MEMORY_RESTORE_REFUSED, Joined(listOf("x.jpg"), ", "), Notice(Msg.MEMORY_REFUSED_BLOCKED))), trash.current.said)
    }

    @Test
    fun deleteForeverErasesTheConfirmedMediaThoughTheQuestionWasClearedFirst() = runTest {
        val door = Door(mutableListOf(trashed(item("a"), "2026-12-07T10:00:02Z"), trashed(item("b"), "2026-12-07T10:00:01Z"), trashed(item("c"), "2026-12-07T10:00:00Z")))
        door.answers["c"] = GalleryModel.Removal.FAILED
        var told = 0
        val trash = MediaTrash(memory, door, restored = { told++ }, scope = backgroundScope)
        trash.load()
        trash.askPurge(listOf("a", "c", "gone"))
        assertEquals(listOf("a", "c"), trash.current.purging, "an unlisted medium was asked")
        assertEquals(Notice(Msg.MEDIA_TRASH_PURGE_CONFIRM, 2), trash.current.purgeQuestion)
        // Apple's confirmationDialog cleared the question before its button's action ran
        trash.cancelPurge()
        trash.purge(listOf("a", "c"))
        assertEquals(listOf("a", "c"), door.purges.sorted())
        assertNull(trash.current.purging)
        assertEquals(listOf(Notice(Msg.MEMORY_PURGE_REFUSED, Joined(listOf("c.jpg"), ", "), Notice(Msg.MEMORY_REFUSED_FAILED))), trash.current.said)
        assertEquals(listOf("b", "c"), trash.current.rows!!.map { it.mediaId })
        assertEquals(0, told, "a purge told the gallery of a restore")
        assertTrue(door.restores.isEmpty())
    }

    @Test
    fun aFailedReadKeepsTheRowsAndSaysSo() = runTest {
        val door = Door(mutableListOf(trashed(item("a"), "2026-12-07T10:00:00Z")))
        val trash = MediaTrash(memory, door, scope = backgroundScope)
        trash.load()
        door.rows = null
        trash.load()
        assertTrue(trash.current.failed)
        assertEquals(listOf("a"), trash.current.rows!!.map { it.mediaId })
        door.rows = mutableListOf()
        trash.load()
        assertTrue(trash.current.empty && !trash.current.failed)
    }

    /** A gallery over nothing, for its header's door. */
    private class Gallery : GalleryModel.Door {
        override val revisions = MutableStateFlow<Any?>(Any())
        override val uploaded = MutableSharedFlow<String>()
        override val uploading = MutableStateFlow<List<UploadTile>>(emptyList())
        override suspend fun gallery() = MemoryMedia.Gallery(emptyList(), 1, 1)
        override suspend fun scopeNodes() = emptyList<NodeRef>()
        override suspend fun read(item: MemoryMedia.Item, blob: MemoryMedia.Blob): ByteArray? = null
        override fun reader(item: MemoryMedia.Item) = null
        override suspend fun stream(item: MemoryMedia.Item, sink: suspend (ByteArray) -> Unit) = false
        override suspend fun exif(item: MemoryMedia.Item) = null
        override suspend fun uploaders(items: List<MemoryMedia.Item>) = emptyMap<String, MediaDetails.Uploader>()
        override fun upload(sources: List<me.raddatz.veyq.mobile.blob.UploadSource>) = 0
    }

    @Test
    fun theHeadersTrashIsAMembersOnline() = runTest {
        fun page(access: MemoryRights.Access) = GalleryModel(memory, Gallery(), backgroundScope, backgroundScope, access = access).also { runCurrent() }
        val member = page(MemoryRights.Access.Member())
        assertTrue(HeaderAction.TRASH in member.headerActions)
        assertEquals(Msg.TRASH_TITLE, member.label(HeaderAction.TRASH))
        assertFalse(HeaderAction.TRASH in page(MemoryRights.Access.Guest(me.raddatz.veyq.mobile.session.ShareLinks.READ_WRITE)).headerActions, "a guest is offered the trash")
        assertFalse(HeaderAction.TRASH in page(MemoryRights.Access.Member(viewOnly = true)).headerActions, "a TV is offered the trash")
    }
}
