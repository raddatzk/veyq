package me.raddatz.veyq.mobile.memories

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import me.raddatz.veyq.mobile.blob.RangeReader
import me.raddatz.veyq.mobile.blob.UploadSource
import me.raddatz.veyq.mobile.crypto.V1
import me.raddatz.veyq.mobile.blob.FileSave
import me.raddatz.veyq.mobile.navigation.NodeAt
import me.raddatz.veyq.mobile.navigation.NodeRef
import me.raddatz.veyq.mobile.words.Msg
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * A Memory's page and its lightbox both phones drew (ADR 0161 decision 2; moved into the core, its Consequences) — over
 * a gallery the test plays: the rows and the tiers they read, when the gallery reads anew, a Memory's chapters, the lightbox's
 * index across a re-read, a video's reader and when it closes, a blocked medium, the uploaders read once, the original saved.
 */
class GalleryModelTest {
    private val memory = NodeAt("s", "m", "MEMORY", "Ostsee 2026")
    private val chapter = NodeAt("s", "c1", "CHAPTER", "Day one")

    private fun blob(id: String, size: Int = 29) = MemoryMedia.Blob(id, 1, size.toLong() + V1.FRAME_OVERHEAD, "", null)

    private fun item(
        id: String, at: Long? = null, type: String = "image/jpeg", thumbnail: Boolean = true, preview: Boolean = true,
        owner: String? = "user:u1", blocked: Boolean = false, originalSize: Int = 29, name: String? = "$id.jpg",
    ) = MemoryMedia.Item(
        "s", "m", id, blob("o-$id", originalSize), if (thumbnail) blob("t-$id") else null, if (preview) blob("p-$id") else null,
        at?.let { MemoryMedia.Meta(4000, 3000, it, null, "exif", null, null, null, null) }, type, name, owner, blocked, ByteArray(0),
    )

    /** A played gallery: its media, what each read asked for, the space's nodes. */
    private class Door(var items: List<MemoryMedia.Item>?) : GalleryModel.Door {
        val lists = MutableStateFlow<Any?>(Any())
        override val revisions = lists
        override val uploaded = MutableSharedFlow<String>(extraBufferCapacity = 8)
        override val uploading = MutableStateFlow<List<UploadTile>>(emptyList())
        var listings = 0
        var nodeReads = 0
        val reads = mutableListOf<String>()
        val readers = mutableListOf<RangeReader>()
        var exifReads = 0
        val uploaderReads = mutableListOf<Set<String>>()
        var nodes = listOf(
            NodeRef("s", "c1", "m", "CHAPTER", "Day one"),
            NodeRef("s", "c2", "m", "CHAPTER", "Day two"),
            NodeRef("s", "f", "m", "FOLDER", "Not a chapter"),
            NodeRef("s", "x", "other", "CHAPTER", "Another Memory's"),
        )
        val original = ByteArray(3 * V1.FRAME_PLAINTEXT + 17) { (it % 251).toByte() }
        var uploads = 0
        val reach = MutableStateFlow(true)
        override val online get() = reach
        var marks: GalleryModel.Marks? = null
        var trashes = GalleryModel.Removal.DONE
        override fun marks() = marks
        override suspend fun trash(mediaId: String) = trashes

        override suspend fun gallery(): MemoryMedia.Gallery? {
            listings++
            return items?.let { MemoryMedia.Gallery(MemoryMedia.order(it), listings, 0) }
        }
        override suspend fun scopeNodes(): List<NodeRef> {
            nodeReads++
            return nodes
        }
        override suspend fun read(item: MemoryMedia.Item, blob: MemoryMedia.Blob): ByteArray? {
            reads += blob.blobId
            return blob.blobId.encodeToByteArray()
        }
        override fun reader(item: MemoryMedia.Item): RangeReader =
            RangeReader(original.size.toLong(), 4) { first, until, sink ->
                for (i in first until until) sink(original.copyOfRange(i * V1.FRAME_PLAINTEXT, minOf(original.size, (i + 1) * V1.FRAME_PLAINTEXT)))
            }.also { readers += it }
        override suspend fun stream(item: MemoryMedia.Item, sink: suspend (ByteArray) -> Unit): Boolean {
            original.toList().chunked(V1.FRAME_PLAINTEXT).forEach {
                sink(it.toByteArray())
                kotlinx.coroutines.yield() // a frame fetched: a watcher sees each step
            }
            return true
        }
        override suspend fun exif(item: MemoryMedia.Item): MediaDetails.Exif? {
            exifReads++
            return null
        }
        override suspend fun uploaders(items: List<MemoryMedia.Item>): Map<String, MediaDetails.Uploader> {
            val keys = items.mapNotNull { it.ownerKey }.toSet()
            uploaderReads += keys
            return keys.associateWith { if (it.startsWith("share:")) MediaDetails.Uploader(MediaDetails.UploaderKind.GUEST) else MediaDetails.Uploader(MediaDetails.UploaderKind.MEMBER, "Anna") }
        }
        override fun upload(sources: List<UploadSource>): Int {
            uploads += sources.size
            return sources.size
        }
    }

    private fun TestScope.open(door: Door, at: NodeAt = memory): GalleryModel =
        GalleryModel(at, door, backgroundScope, backgroundScope).also { runCurrent() }

    // ADR 0146 decision 8: the page contributes its photos to the search and takes the request the search left
    @Test
    fun theSearchGetsThePagesPhotosAndItsRequestOpensTheLightbox() = runTest {
        val requests = me.raddatz.veyq.mobile.search.OpenRequests()
        val contributions = me.raddatz.veyq.mobile.search.SearchContributions()
        // a request left before the page read: taken once its listing holds the medium
        requests.request(me.raddatz.veyq.mobile.search.OpenRequests.Request("s", "m", "b"))
        val door = Door(listOf(item("a", at = 10), item("b", at = 30), item("x", blocked = true), item("song", type = "audio/mpeg")))
        val g = GalleryModel(memory, door, backgroundScope, backgroundScope, search = GalleryModel.Search(requests, contributions)).also { runCurrent() }
        val c = contributions.current.value!!
        assertEquals("m", c.nodeId)
        assertEquals(listOf("b", "a"), c.documents.map { it.id }, "the photos, no blocked medium, no music track")
        assertEquals("b", g.current.searchOpened)
        assertEquals("b", g.openLightbox?.current?.let { g.current.rows!![it.index].mediaId })
        assertEquals(null, requests.request.value)
        g.searchOpenedSeen()
        // the page's own photo chosen while it shows: taken at once
        requests.request(me.raddatz.veyq.mobile.search.OpenRequests.Request("s", "m", "a"))
        runCurrent()
        assertEquals("a", g.current.searchOpened)
        // another Memory's request is not this page's
        requests.request(me.raddatz.veyq.mobile.search.OpenRequests.Request("s", "other", "a"))
        runCurrent()
        assertEquals(me.raddatz.veyq.mobile.search.OpenRequests.Request("s", "other", "a"), requests.request.value)
        g.close()
        assertEquals(null, contributions.current.value, "a page that went withdraws its contribution")
    }

    @Test
    fun theRowsAreTheGridsOrderEachReadingItsOwnTier() = runTest {
        val door = Door(
            MemoryMedia.order(
                listOf(
                    item("a", at = 10),
                    item("b", at = 30),
                    item("small", at = 20, thumbnail = false, preview = false), // a small original is its own tile and picture
                    item("big", at = 5, thumbnail = false, preview = false, originalSize = MemoryMedia.GRID_ORIGINAL_MAX.toInt() + 1),
                    item("clip", type = "video/mp4", thumbnail = false, preview = false), // a video without a poster
                ),
            ),
        )
        val g = open(door)
        val rows = assertNotNull(g.current.rows)
        assertEquals(listOf("b", "small", "a", "big", "clip"), rows.map { it.mediaId }, "the grid's order, an undated row last")
        assertEquals(5, g.current.count)
        assertContentEquals("t-b".encodeToByteArray(), g.tile("b"), "a tile is the thumbnail")
        assertContentEquals("o-small".encodeToByteArray(), g.tile("small"), "a small original without a thumbnail is its own tile")
        assertNull(g.tile("big"), "a large original is no tile: the icon")
        assertNull(g.tile("clip"), "a video without a poster has no tile")
        assertEquals(listOf("t-b", "o-small"), door.reads)
        val box = g.lightbox(0)
        assertContentEquals("p-b".encodeToByteArray(), box.picture("b"), "the lightbox shows the preview")
        assertContentEquals("o-big".encodeToByteArray(), box.picture("big"), "else the original")
        assertNull(box.picture("clip"), "a video without a poster shows no picture")
        assertTrue(rows.last().isVideo)
        assertNull(rows.last().picture)
        assertEquals("p-b", rows.first().picture)
        assertEquals("t-b", rows.first().tile)
    }

    /**
     * A GPX track and a music track are media of a Memory that another view claims (ADR 0135 decision 2, the web's
     * `isGalleryMedium`): no row, no count, no lightbox page; a type no view claims stays a row with its icon.
     */
    @Test
    fun aTrackAndAMusicTrackAreNoPhotoViewsMedia() = runTest {
        val door = Door(
            listOf(
                item("photo", at = 30),
                item("route", at = 20, type = "application/gpx+xml", thumbnail = false, preview = false, name = "route.gpx"),
                item("walk", at = 19, type = "application/octet-stream", thumbnail = false, preview = false, name = "Walk.GPX"),
                item("song", at = 18, type = "audio/mpeg", thumbnail = false, preview = false, name = "song.mp3"),
                item("notes", at = 10, type = "application/pdf", thumbnail = false, preview = false, name = "notes.pdf"),
            ),
        )
        val g = open(door)
        assertEquals(listOf("photo", "notes"), g.current.rows?.map { it.mediaId }, "a track and a music track are no photo view's")
        assertEquals(2, g.current.count)
        val box = g.lightbox(0)
        assertEquals(2, box.current.count, "the lightbox pages the photo view's media only")
        assertTrue(GalleryMedium.shows("image/heic", "a.heic") && GalleryMedium.shows(null, null), "an unclaimed type stays")
        assertTrue(!GalleryMedium.shows("application/xml", "a.gpx") && GalleryMedium.shows("application/xml", "a.xml"))
        assertTrue(!GalleryMedium.shows(" Audio/OGG ", "x"), "the type read as the web reads it")
    }

    @Test
    fun itReadsAnewOnTheListsRevisionAndOnAnOwnUploadIntoItNotOtherwise() = runTest {
        val door = Door(listOf(item("a", at = 1)))
        val g = open(door)
        assertEquals(1, door.listings)
        // the shell's lists read anew: the gallery with them
        door.items = listOf(item("a", at = 1), item("b", at = 2))
        door.lists.value = Any()
        runCurrent()
        assertEquals(2, door.listings)
        assertEquals(listOf("b", "a"), g.current.rows?.map { it.mediaId })
        // a medium this device uploaded into this node is in
        door.uploaded.tryEmit("m")
        runCurrent()
        assertEquals(3, door.listings)
        // one uploaded into another node is not this gallery's
        door.uploaded.tryEmit("other")
        runCurrent()
        assertEquals(3, door.listings, "another node's upload reads nothing")
        // a read that fails keeps what is shown and says so
        door.items = null
        door.lists.value = Any()
        runCurrent()
        assertEquals(listOf("b", "a"), g.current.rows?.map { it.mediaId })
        assertTrue(g.current.failed)
        assertEquals(Msg.MEMORY_GALLERY_FAILED, g.current.failure)
        g.close()
        door.lists.value = Any()
        runCurrent()
        assertEquals(4, door.listings, "a closed page reads nothing")
    }

    /**
     * A gallery the offline store does not hold (a Memory not kept offline, its listing cleared) says so offline — not
     * that the load failed, which is what it says online (phase 6's Android pass read "The gallery could not be loaded."
     * offline). Bite: [GalleryModel.State.failure] without its offline case → red.
     */
    @Test
    fun offlineAGalleryTheStoreDoesNotHoldSaysSoNotThatItFailed() = runTest {
        val door = Door(null)
        door.reach.value = false
        val g = open(door)
        assertTrue(g.current.failed)
        assertNull(g.current.rows)
        assertEquals(Msg.OFFLINE_NOT_KEPT, g.current.failure, "offline, a gallery not kept reads as a failed load")
        // the read failing before the reach says offline: the same once it does
        val late = Door(null)
        val h = open(late)
        assertEquals(Msg.MEMORY_GALLERY_FAILED, h.current.failure, "online, a read that fails says the load failed")
        late.reach.value = false
        runCurrent()
        assertEquals(Msg.OFFLINE_NOT_KEPT, h.current.failure)
        // back online and read: nothing to say
        late.items = listOf(item("a", at = 1))
        late.reach.value = true
        runCurrent()
        assertNull(h.current.failure)
        assertEquals(listOf("a"), h.current.rows?.map { it.mediaId })
    }

    @Test
    fun aMemoryShowsItsChaptersAChapterNone() = runTest {
        val door = Door(emptyList())
        val g = open(door)
        assertEquals(listOf("Day one", "Day two"), g.current.chapters.map { it.name })
        assertEquals(1, door.nodeReads)
        val c = Door(emptyList())
        val inChapter = open(c, chapter)
        assertEquals(emptyList(), inChapter.current.chapters)
        assertEquals(0, c.nodeReads, "a chapter reads no nodes for chapters it cannot hold")
        assertEquals(emptyList(), inChapter.current.rows?.map { it.mediaId })
    }

    @Test
    fun theLightboxKeepsItsMediumByIdAcrossARereadAndGivesWayToItsNeighbour() = runTest {
        val door = Door(listOf(item("c", at = 3), item("b", at = 2), item("a", at = 1)))
        val g = open(door)
        val box = g.lightbox(1)
        assertEquals("b", box.current.row?.mediaId)
        // a newer medium came in before it: the index moves, the medium stays
        door.items = listOf(item("d", at = 4), item("c", at = 3), item("b", at = 2), item("a", at = 1))
        door.lists.value = Any()
        runCurrent()
        assertEquals(2, box.current.index)
        assertEquals("b", box.current.row?.mediaId)
        assertEquals(4, box.current.count)
        // it went: the one now at its place shows
        door.items = listOf(item("d", at = 4), item("c", at = 3), item("a", at = 1))
        door.lists.value = Any()
        runCurrent()
        assertEquals("a", box.current.row?.mediaId)
        // the last went too: the first (the advance goes round, as paging does; the web's since 2026-11-26)
        door.items = listOf(item("d", at = 4), item("c", at = 3))
        door.lists.value = Any()
        runCurrent()
        assertEquals("d", box.current.row?.mediaId)
        door.items = emptyList()
        door.lists.value = Any()
        runCurrent()
        assertNull(box.current.row)
        assertEquals(-1, box.current.index)
    }

    @Test
    fun theOpenLightboxIsTheGallerysUntilItCloses() = runTest {
        val door = Door(listOf(item("c", at = 3), item("b", at = 2), item("a", at = 1)))
        val g = open(door)
        assertNull(g.openLightbox, "none opened")
        val box = g.lightbox(1)
        box.go(2)
        // a view drawn anew (a recreated activity) finds the same lightbox on the same medium
        assertSame(box, g.openLightbox)
        assertEquals("a", g.openLightbox?.current?.row?.mediaId)
        val other = g.lightbox(0)
        assertSame(other, g.openLightbox, "one at a time: the newer one")
        other.close()
        assertNull(g.openLightbox, "closed: no lightbox shows again")
        g.lightbox(0)
        g.close()
        assertNull(g.openLightbox, "the gallery closed: none")
    }

    @Test
    fun aVideosReaderOpensOnlyForAVideoAndClosesWhenPagedAwayOrTheLightboxCloses() = runTest {
        val door = Door(listOf(item("v1", at = 3, type = "video/mp4"), item("p", at = 2), item("v2", at = 1, type = "video/mp4")))
        val g = open(door)
        val box = g.lightbox(1)
        assertNull(box.play(), "a picture opens no reader")
        assertTrue(door.readers.isEmpty())
        box.go(0)
        val reader = assertNotNull(box.play())
        assertSame(reader, box.current.reader)
        assertTrue(box.current.playing)
        assertSame(reader, box.play(), "playing already: the same reader")
        assertEquals(1, door.readers.size)
        assertContentEquals(door.original.copyOfRange(10, 30), reader.read(10, 20))
        box.go(1)
        assertTrue(reader.isClosed, "paged away: its reader closed")
        assertFalse(box.current.playing)
        assertFailsWith<IllegalStateException> { reader.read(0, 1) }
        box.go(2)
        val second = assertNotNull(box.play())
        box.stop()
        assertTrue(second.isClosed, "the player went: closed")
        val third = assertNotNull(box.play())
        box.close()
        assertTrue(third.isClosed, "the lightbox closed: closed")
        assertNull(box.play(), "a closed lightbox opens nothing")
        val again = g.lightbox(0)
        val fourth = assertNotNull(again.play())
        g.close()
        assertTrue(fourth.isClosed, "the gallery closed (its tenant with it): closed")
    }

    @Test
    fun aRereadThatTakesThePlayingVideoAwayClosesItsReader() = runTest {
        val door = Door(listOf(item("v", at = 2, type = "video/mp4"), item("p", at = 1)))
        val g = open(door)
        val box = g.lightbox(0)
        val reader = assertNotNull(box.play())
        door.items = listOf(item("v", at = 2, type = "video/mp4"), item("p", at = 1), item("q", at = 0))
        door.lists.value = Any()
        runCurrent()
        assertFalse(reader.isClosed, "still on the page: it plays on")
        door.items = listOf(item("p", at = 1))
        door.lists.value = Any()
        runCurrent()
        assertTrue(reader.isClosed, "the video went: its reader closed")
        assertEquals("p", box.current.row?.mediaId)
    }

    @Test
    fun aBlockedMediumIsSaidAndOffersNothing() = runTest {
        val door = Door(listOf(item("x", at = 1, blocked = true, type = "video/mp4"), item("ok", at = 0)))
        val g = open(door)
        val blocked = g.current.rows!!.first()
        assertEquals(Msg.MEMORY_BLOCKED, blocked.said)
        assertNull(g.current.rows!!.last().said)
        assertNull(blocked.tile)
        assertNull(blocked.picture)
        assertNull(g.tile("x"))
        val box = g.lightbox(0)
        assertNull(box.picture("x"))
        assertNull(box.play(), "a blocked video opens no reader")
        assertNull(box.save { error("nothing is written") }, "a blocked original is not saved")
        assertTrue(door.reads.isEmpty() && door.readers.isEmpty())
    }

    // inbox #1356: the filter's added-by chip names its contributors by the lightbox's uploader read, asked once
    @Test
    fun theFiltersContributorsAreReadOnceAndNamedAsTheContributionsTabNamesThem() = runTest {
        val door = Door(listOf(item("a", at = 3), item("b", at = 2, owner = "share:g1"), item("c", at = 1)))
        val g = open(door)
        assertEquals(emptyMap(), g.contributors(), "nothing named before the read")
        runCurrent()
        assertEquals(listOf(setOf("user:u1", "share:g1")), door.uploaderReads)
        val named = g.contributors()
        assertEquals(me.raddatz.veyq.mobile.words.Piece.Plain("Anna"), named["user:u1"])
        assertEquals(Msg.MEMORY_BUCKETS_CONTRIBUTOR, (named["share:g1"] as me.raddatz.veyq.mobile.words.Piece.Said).notice.msg, "an unnamed guest")
        g.filter(GalleryFilter.State(text = "ann"))
        val offered = g.suggestions("Photo", "Video", named.mapValues { (it.value as? me.raddatz.veyq.mobile.words.Piece.Plain)?.text ?: "Contribution" })
        assertEquals(listOf(GalleryFilter.Chip.AddedBy("user:u1", "Anna") to ""), offered.filter { it.first is GalleryFilter.Chip.AddedBy })
        g.filter(GalleryFilter.State(chips = listOf(GalleryFilter.Chip.AddedBy("user:u1", "Anna"))))
        assertEquals(listOf("a", "c"), g.current.shown!!.map { it.mediaId }, "the grid and the lightbox page what Anna added")
        g.contributors()
        runCurrent()
        assertEquals(1, door.uploaderReads.size, "asked once")
        // one contributor narrows nothing: no read, nothing named
        val one = Door(listOf(item("a", at = 3), item("c", at = 1)))
        val solo = open(one)
        assertEquals(emptyMap(), solo.contributors())
        runCurrent()
        assertEquals(emptyList(), one.uploaderReads)
    }

    /** A Memory's marks as a test plays them: the caller's own, a co-member's; [reads] false: they did not read. */
    private class PlayedMarks(own: Set<String>, val other: Set<String>, override val personal: Boolean = false, var reads: Boolean = true) : GalleryModel.Marks {
        val own = own.toMutableSet()
        var lands = true

        /** The write waits for it, as for a slow server; null: it answers at once. */
        var answer: CompletableDeferred<Unit>? = null
        override fun count(mediaId: String) = listOf(own, other).count { mediaId in it }.takeIf { !personal }
        override fun markedByMe(mediaId: String) = mediaId in own
        override fun markedByAnyone() = own + other
        override fun mine(): Set<String> = own
        override suspend fun load(overlay: suspend () -> Map<String, Boolean>) = reads
        override suspend fun toggle(mediaId: String, flipped: () -> Unit): ItemMarks.Toggled {
            setLocal(mediaId, mediaId !in own)
            flipped()
            var landed = false
            try {
                answer?.await()
                landed = lands
            } finally {
                if (!landed) setLocal(mediaId, mediaId !in own)
            }
            return if (landed) ItemMarks.Toggled.DONE else ItemMarks.Toggled.SAVE_FAILED
        }
        override fun setLocal(mediaId: String, marked: Boolean) { if (marked) own += mediaId else own -= mediaId }
    }

    // uc.memory.gallery step 7: the marks' mode's numbers follow what changes them
    @Test
    fun theModesNumbersFollowAMarkAChipATrashAndAPoll() = runTest {
        val door = Door(listOf(item("a", at = 3), item("b", at = 2), item("c", at = 1))).apply { marks = PlayedMarks(setOf("a"), setOf("a", "b")) }
        val g = open(door)
        assertEquals(GalleryFilter.Counts(3, 2, 1), g.current.counts)
        assertEquals(GalleryFilter.Mode.ALL, g.current.filter.mode, "the gallery opens on all, whatever is marked")

        g.toggleMark("c")
        assertEquals(GalleryFilter.Counts(3, 3, 2), g.current.counts)
        g.toggleMark("c")
        assertEquals(GalleryFilter.Counts(3, 2, 1), g.current.counts)
        (door.marks as PlayedMarks).lands = false
        g.toggleMark("c")
        assertEquals(GalleryFilter.Counts(3, 2, 1), g.current.counts, "a mark put back")

        g.filter(GalleryFilter.State(text = "b.jpg"))
        assertEquals(GalleryFilter.Counts(1, 1, 0), g.current.counts)
        g.filter(GalleryFilter.State(mode = GalleryFilter.Mode.MINE))
        assertEquals(GalleryFilter.Counts(3, 2, 1), g.current.counts)

        g.trash("a")
        assertEquals(emptyList(), g.current.shown)
        assertEquals(GalleryFilter.Counts(2, 1, 0), g.current.counts, "a mark on a trashed medium does not count")

        door.items = listOf(item("b", at = 2), item("c", at = 1), item("d", at = 4))
        g.readAnew()
        runCurrent()
        assertEquals(GalleryFilter.Counts(3, 1, 0), g.current.counts)
    }

    // uc.memory.gallery step 7 and E8: the heart and the numbers do not wait for the server
    @Test
    fun aMarkShowsBeforeTheServerAnswersAndGoesBackWhereItDidNotLand() = runTest {
        val played = PlayedMarks(emptySet(), emptySet())
        val g = open(Door(listOf(item("a", at = 3), item("b", at = 2))).apply { marks = played })
        val none = GalleryFilter.Counts(2, 0, 0)
        val one = GalleryFilter.Counts(2, 1, 1)

        fun press() = CompletableDeferred<Unit>().also { played.answer = it }.let { it to backgroundScope.launch { g.toggleMark("a") } }
        val (refused, _) = press()
        runCurrent()
        assertEquals(true, g.current.marks["a"]?.mine, "marked while the write is under way")
        assertEquals(one, g.current.counts)
        assertNull(g.current.markSaid)
        played.lands = false
        refused.complete(Unit)
        runCurrent()
        assertNull(g.current.marks["a"], "put back")
        assertEquals(none, g.current.counts)
        assertEquals(Msg.MEDIA_MARKS_SAVE_FAILED, g.current.markSaid?.msg)

        played.lands = true
        val (_, cancelled) = press()
        runCurrent()
        assertEquals(one, g.current.counts)
        cancelled.cancel()
        runCurrent()
        assertEquals(none, g.current.counts, "a cancelled write leaves no heart behind")

        val (landed, _) = press()
        runCurrent()
        landed.complete(Unit)
        runCurrent()
        assertEquals(one, g.current.counts)
    }

    @Test
    fun beforeTheMarksAreReadOnlyAllHasANumber() = runTest {
        val played = PlayedMarks(emptySet(), emptySet(), reads = false)
        val door = Door(listOf(item("a", at = 3))).apply { marks = played }
        val g = open(door)
        assertEquals(GalleryFilter.Counts(1, null, null), g.current.counts, "a read that failed says no 0")
        played.reads = true
        g.readMarks()
        assertEquals(GalleryFilter.Counts(1, 0, 0), g.current.counts)
        door.items = null
        assertNull(open(door).current.counts, "nothing listed yet: no number at all")
    }

    @Test
    fun whereTheModeIsNotOfferedThereAreNoNumbers() = runTest {
        val door = Door(listOf(item("a", at = 3))).apply { marks = PlayedMarks(setOf("a"), emptySet(), personal = true) }
        val personal = open(door)
        assertFalse(personal.marksModeOffered)
        assertNull(personal.current.counts)
        door.marks = null // a guest's page, the web's
        assertNull(open(door).current.counts)
    }

    @Test
    fun theUploadersAreReadOncePerGalleryAndTheExifOncePerMedium() = runTest {
        val door = Door(listOf(item("a", at = 3), item("b", at = 2, owner = "share:g1"), item("c", at = 1, owner = "user:u2")))
        val g = open(door)
        val box = g.lightbox(0)
        val a = assertNotNull(box.details("a"))
        assertEquals(MediaDetails.UploaderKind.MEMBER, a.uploader?.kind)
        val b = assertNotNull(box.details("b"))
        assertEquals(MediaDetails.UploaderKind.GUEST, b.uploader?.kind)
        box.details("c")
        box.details("a")
        assertEquals(listOf(setOf("user:u1", "share:g1", "user:u2")), door.uploaderReads, "one request for every owner key")
        assertEquals(3, door.exifReads, "the EXIF tier once per medium")
        // a medium that came since, by someone not asked yet: asked with the next
        door.items = listOf(item("d", at = 4, owner = "user:u3")) + door.items!!
        door.lists.value = Any()
        runCurrent()
        box.details("d")
        assertEquals(setOf("user:u3"), door.uploaderReads.last())
        assertEquals(2, door.uploaderReads.size)
        assertEquals(MediaDetails.uploaderAt(a.rows), a.uploaderAt)
        assertNull(box.details("gone"))
    }

    @Test
    fun theOriginalIsSavedUnderItsNameWithItsProgressAndACancelLeavesNothing() = runTest {
        val door = Door(listOf(item("b", at = 2, name = null), item("a", at = 1, name = "beach.jpg")))
        val g = open(door)
        val box = g.lightbox(0)
        val written = mutableListOf<ByteArray>()
        assertEquals("Ostsee 2026 1.jpg", box.downloadName(), "what a save dialog proposes")
        val save = assertNotNull(box.save { produce -> produce { written += it } })
        assertEquals("Ostsee 2026 1.jpg", save.name, "no name of its own: the Memory's and its place")
        assertSame(save, box.current.save)
        val seen = mutableListOf<Long>()
        backgroundScope.launch { save.state.collect { seen += it.written } }
        runCurrent()
        assertEquals(FileSave.End.SAVED, save.current.end)
        assertContentEquals(door.original, written.fold(ByteArray(0)) { acc, b -> acc + b })
        assertEquals(door.original.size.toLong(), save.current.written)
        assertTrue(seen.size > 2, "its progress, a frame at a time: $seen")
        assertEquals(Msg.DOWNLOAD_DONE, save.current.notice.msg)
        // the second, cancelled: the sink's producer is stopped, nothing kept
        box.go(1)
        var kept: Boolean? = null
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val second = assertNotNull(
            box.save { produce ->
                try {
                    produce { gate.complete(Unit) }.also { kept = it }
                } finally {
                    if (kept == null) kept = false
                }
            },
        )
        assertEquals("beach.jpg", second.name)
        gate.await()
        assertTrue(second.cancel())
        assertEquals(FileSave.End.CANCELLED, second.current.end)
        assertEquals(false, kept, "nothing kept where the person chose")
        box.close()
        assertEquals(FileSave.End.CANCELLED, second.current.end)
    }

    @Test
    fun whatItAddsGoesThroughTheAppsUploads() = runTest {
        val door = Door(emptyList())
        val g = open(door)
        assertEquals(2, g.upload(listOf(UploadSource.of("a.jpg", 1, "image/jpeg", null) { _, n -> ByteArray(n) }, UploadSource.of("b.mp4", 1, "video/mp4", null) { _, n -> ByteArray(n) })))
        assertEquals(2, door.uploads)
    }

    /**
     * ADR 0145 decision 3: what this device sends into the page shows in its grid as placeholder tiles, first, in the order
     * queued — waiting, running and failed ones, and one in whose medium the listing does not name yet (no gap, no
     * duplicate: it gives way once its medium lists) —; a cancelled one is none.
     */
    @Test
    fun aMediumOnItsWayShowsAsAPlaceholderTileFirstUntilItsMediumLists() = runTest {
        val door = Door(MemoryMedia.order(listOf(item("a", at = 10))))
        val g = open(door)
        fun tile(id: String, status: me.raddatz.veyq.mobile.blob.UploadQueue.Status, mediaId: String? = null, video: Boolean = false) =
            UploadTile(id, "$id.jpg", video, status, 0.4, mediaId)
        door.uploading.value = listOf(
            tile("u1", me.raddatz.veyq.mobile.blob.UploadQueue.Status.UPLOADING),
            tile("u2", me.raddatz.veyq.mobile.blob.UploadQueue.Status.FAILED, video = true),
            tile("u3", me.raddatz.veyq.mobile.blob.UploadQueue.Status.DONE, mediaId = "a"),
            tile("u4", me.raddatz.veyq.mobile.blob.UploadQueue.Status.DONE, mediaId = "fresh"),
            tile("u5", me.raddatz.veyq.mobile.blob.UploadQueue.Status.CANCELLED),
        )
        runCurrent()
        assertEquals(listOf("u1", "u2", "u4"), g.current.uploading.map { it.id }, "a listed medium's tile gave way, a cancelled one is none")
        assertTrue(g.current.uploading[1].failed)
        assertTrue(g.current.uploading[1].isVideo)
        val layout = GalleryModel.layout(assertNotNull(g.current.rows), g.current.uploading, 360.0)
        assertEquals(listOf("upload:u1", "upload:u2", "upload:u4", "a"), layout.tiles.map { it.id }, "the placeholders first, then the grid")
        assertEquals("u2", UploadTile.idOf("upload:u2"))
        assertNull(UploadTile.idOf("a"), "a medium's id is no placeholder's")
        // the medium lists: its placeholder gives way to its tile
        door.items = MemoryMedia.order(listOf(item("a", at = 10), item("fresh", at = 20)))
        door.lists.value = Any()
        runCurrent()
        assertEquals(listOf("u1", "u2"), g.current.uploading.map { it.id })
    }
}
