package me.raddatz.veyq.mobile.bridge

import me.raddatz.veyq.mobile.media.Derivation
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import me.raddatz.veyq.mobile.AppKinds
import me.raddatz.veyq.mobile.blob.RangeReader
import me.raddatz.veyq.mobile.blob.UploadQueue
import me.raddatz.veyq.mobile.blob.UploadSource
import me.raddatz.veyq.mobile.crypto.BouncyCastlePrimitives
import me.raddatz.veyq.mobile.crypto.V1
import me.raddatz.veyq.mobile.blob.FileSave
import me.raddatz.veyq.mobile.memories.GalleryModel
import me.raddatz.veyq.mobile.memories.MediaDetails
import me.raddatz.veyq.mobile.memories.MediaUpload
import me.raddatz.veyq.mobile.memories.MediaUploads
import me.raddatz.veyq.mobile.memories.MemoryCreate
import me.raddatz.veyq.mobile.memories.MemoryMedia
import me.raddatz.veyq.mobile.navigation.Connection
import me.raddatz.veyq.mobile.navigation.Hidden
import me.raddatz.veyq.mobile.navigation.NodeAt
import me.raddatz.veyq.mobile.navigation.NodeHeaderModel
import me.raddatz.veyq.mobile.navigation.NodeRef
import me.raddatz.veyq.mobile.navigation.ShellModel
import me.raddatz.veyq.mobile.navigation.SpaceRef
import me.raddatz.veyq.mobile.navigation.TenantRef
import me.raddatz.veyq.mobile.session.OpenNode
import me.raddatz.veyq.mobile.session.SessionModel
import me.raddatz.veyq.mobile.session.SessionModel.Gate
import me.raddatz.veyq.mobile.session.StaySignedIn
import me.raddatz.veyq.mobile.session.TrustChange
import me.raddatz.veyq.mobile.session.TrustedDevice
import me.raddatz.veyq.mobile.words.Msg
import me.raddatz.veyq.mobile.words.Notice
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Memories through the bridge (ADR 0123's Consequences, the bridge; ADR 0137): a Memory's page and its lightbox, the
 * media added by path with the tiers a host the test plays makes through real [Host] requests and replies (the JPEGs as the
 * reply's payload, [HostTiers]), a video read through its reader, an original saved, a medium trashed and undone, a chapter
 * made — every call and watch as JSON, over a Memory the test plays as the server ([PlayedMemory]) and core's own
 * `GalleryModel`, `Lightbox` and `MediaUploads`. The dispatch is one line per call: what is held here is that each reaches
 * its model, answers what the host acts on at once, and that nothing outlives what holds it.
 */
class MemoriesDispatchTest {
    private data class Acc(override val key: String, override val tenants: List<TenantRef>) : Connection {
        override val label: String get() = key.substringBefore('#')
    }

    private class Door : SessionModel.Door<Acc, String> {
        val account = Acc("a.example#u1", listOf(TenantRef("ta", "A", "a.example")))
        override val primitives = BouncyCastlePrimitives
        override fun trusted() = emptyList<TrustedDevice>()
        override suspend fun signIn(server: String, email: String, password: String, secretKey: String) = account
        override suspend fun signInWithKey(server: String, email: String, password: String, secretKey: ByteArray): Acc = error("no kit")
        override suspend fun unlockOnDevice(record: TrustedDevice, password: String) = error("no trusted device")
        override suspend fun resume(record: TrustedDevice) = error("no trusted device")
        override suspend fun trust(account: Acc, password: String) {}
        override suspend fun stay(account: Acc, level: StaySignedIn) = TrustChange.FAILED
        override suspend fun trustWithPassword(account: Acc, password: String) = TrustChange.FAILED
        override fun defaultTenant(account: Acc) = account.tenants.firstOrNull()
        override fun trustedBy(account: Acc): TrustedDevice? = null
        override suspend fun open(account: Acc, tenant: TenantRef) = "${account.key}/${tenant.tenantId}"
        override suspend fun spaces(session: String) = listOf(SpaceRef(session, "SHARED", session))
        override suspend fun signOut(account: Acc) {}
        override suspend fun forgetDevice(account: Acc) {}
        override fun staySignedIn() = emptySet<StaySignedIn>()
        override fun declined(account: Acc) = false
        override fun setDeclined(account: Acc, declined: Boolean) {}
    }

    /** A header's door that only reads: a Memory's header, its plan joined by its page's own actions. */
    private object Header : NodeHeaderModel.Door {
        override fun isFavorite(ref: NodeAt) = false
        override fun inIdentityFolder(ref: NodeAt) = false
        override fun linksOn() = true
        override suspend fun reportOffered() = false
        override suspend fun toggleFavorite(ref: NodeAt) = false
        override suspend fun trash(ref: NodeAt): NodeHeaderModel.Trashed = error("not here")
        override suspend fun undoTrash(node: OpenNode): Notice? = null
        override suspend fun rename(ref: NodeAt, name: String): NodeHeaderModel.Renamed = error("not here")
        override fun closeOpen(ref: NodeAt) {}
        override fun changed() {}
    }

    private val memory = NodeAt("s", "m", "MEMORY", "Ostsee 2026")
    private val chapter = NodeAt("s", "c1", "CHAPTER", "Day one")
    private val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 0x0d, 0x0a, 0x1a, 0x0a, 0, 0, 0, 13, 7)

    /**
     * A Memory the test plays as the server for its page and its uploads: a photo, a video with a poster, a video without one
     * and a blocked photo, each tier's bytes its blob's id, the video's original in frames of the suite's size; a trashed
     * medium is out of the listing until restored; a medium uploaded joins it once its job ran; what each call reached is
     * recorded. Chapter "c1" has a cover.
     */
    private class PlayedMemory {
        val original = byteArrayOf(0x1a, 0x45, 0xdf.toByte(), 0xa3.toByte()) +
            ByteArray(3 * V1.FRAME_PLAINTEXT + 333) { ((it * 5 + it / V1.FRAME_PLAINTEXT) % 249).toByte() }
        private val frames = original.toList().chunked(V1.FRAME_PLAINTEXT).map { it.toByteArray() }
        val items = CopyOnWriteArrayList<MemoryMedia.Item>()
        val trashed: MutableSet<String> = ConcurrentHashMap.newKeySet()
        @Volatile var rowCoverOpens = 0
        val sent = CopyOnWriteArrayList<String>()
        val listings = AtomicInteger()
        val moved = AtomicInteger()
        val derived = ConcurrentHashMap<String, Derivation.Derived>()
        val revisions = MutableStateFlow<Any?>(Any())
        /** What the page is told is on its way into it (its placeholder tiles, ADR 0145 decision 3). */
        val tiles = MutableStateFlow<List<me.raddatz.veyq.mobile.memories.UploadTile>>(emptyList())

        private fun blob(id: String, size: Int = 29, chunks: Int = 1) = MemoryMedia.Blob(id, chunks, size.toLong() + chunks * V1.FRAME_OVERHEAD, "", null)

        fun item(id: String, at: Long, nodeId: String = "m", type: String = "image/jpeg", thumbnail: Boolean = true, preview: Boolean = true, blocked: Boolean = false, bucket: String = "b1") =
            MemoryMedia.Item(
                "s", nodeId, id,
                if (type.startsWith("video/")) blob("o-$id", original.size, frames.size) else blob("o-$id"),
                if (thumbnail) blob("t-$id") else null, if (preview) blob("p-$id") else null,
                MemoryMedia.Meta(4000, 3000, at * 1000, null, "exif", null, null, null, null), type, "$id.${type.substringAfter('/')}",
                "user:u1", blocked, ByteArray(0), bucketId = bucket,
            )

        /** Media [ids] re-filed into bucket [bucket], as the server's move does. */
        fun refile(ids: List<String>, bucket: String?) = items.replaceAll {
            if (it.mediaId !in ids) it
            else MemoryMedia.Item(it.scopeId, it.nodeId, it.mediaId, it.original, it.thumbnail, it.preview, it.meta, it.type, it.name, it.ownerKey, it.blocked, ByteArray(0), bucketId = bucket)
        }

        init {
            items += item("a", 30)
            items += item("clip", 20, type = "video/webm")
            items += item("raw", 10, type = "video/mp4", thumbnail = false, preview = false, bucket = "b2")
            items += item("bad", 5, blocked = true)
        }

        /** The Memory's item marks, where a case reads any. */
        var marks: GalleryModel.Marks? = null

        fun door(node: NodeAt, uploads: MediaUploads) = object : GalleryModel.Door {
            override fun marks() = marks
            override suspend fun gallery(): MemoryMedia.Gallery {
                val n = listings.incrementAndGet()
                return MemoryMedia.Gallery(MemoryMedia.order(items.filter { it.nodeId == node.nodeId && it.mediaId !in trashed }), n, 0)
            }
            override suspend fun scopeNodes() = listOf(NodeRef("s", "c1", "m", "CHAPTER", "Day one"), NodeRef("s", "f", null, "FOLDER", "Not one"))
            override suspend fun read(item: MemoryMedia.Item, blob: MemoryMedia.Blob) = blob.blobId.encodeToByteArray()
            override fun reader(item: MemoryMedia.Item) =
                RangeReader(original.size.toLong(), frames.size) { first, until, sink -> (first until until).forEach { sink(frames[it]) } }
            override suspend fun stream(item: MemoryMedia.Item, sink: suspend (ByteArray) -> Unit): Boolean {
                frames.forEach { sink(it) }
                return true
            }
            override suspend fun exif(item: MemoryMedia.Item): MediaDetails.Exif? = null
            override suspend fun uploaders(items: List<MemoryMedia.Item>) =
                items.mapNotNull { it.ownerKey }.toSet().associateWith { MediaDetails.Uploader(MediaDetails.UploaderKind.MEMBER, "Ada") }
            override fun upload(sources: List<UploadSource>) = uploads.upload(node.scopeId, node.nodeId, node.name, sources)
            override val revisions = this@PlayedMemory.revisions
            override val uploaded = uploads.uploaded
            override val uploading = tiles
            override suspend fun moved(since: MemoryMedia.Gallery) = moved.incrementAndGet() == 1
            override suspend fun trash(mediaId: String): GalleryModel.Removal {
                sent += "trash:$mediaId"
                trashed += mediaId
                return GalleryModel.Removal.DONE
            }
            override suspend fun restore(mediaId: String): GalleryModel.Removal {
                sent += "restore:$mediaId"
                trashed -= mediaId
                return GalleryModel.Removal.DONE
            }
            override suspend fun createChapter(name: String): MemoryCreate.Made {
                sent += "chapter:$name"
                return MemoryCreate.Made(NodeAt("s", "c-new", "CHAPTER", name), null)
            }
            override suspend fun cover(nodeId: String): ByteArray? = if (nodeId == "c1") "cover-c1".encodeToByteArray() else null
            override suspend fun shiftCaptureTime(item: MemoryMedia.Item, overrideMs: Long?): me.raddatz.veyq.mobile.memories.CaptureTime.Outcome {
                sent += "shift:${item.mediaId}:$overrideMs"
                items.replaceAll {
                    if (it.mediaId != item.mediaId) it
                    else MemoryMedia.Item(
                        it.scopeId, it.nodeId, it.mediaId, it.original, it.thumbnail, it.preview,
                        MemoryMedia.Meta(4000, 3000, it.meta?.capturedAt, overrideMs, "exif", null, null, null, null), it.type, it.name, it.ownerKey,
                        it.blocked, ByteArray(0), metaRevision = it.metaRevision + 1, bucketId = it.bucketId,
                    )
                }
                return me.raddatz.veyq.mobile.memories.CaptureTime.Outcome.Done(overrideMs)
            }
        }

        /** Memories' uploads over the app's queue, each job the core's shape: its tiers prepared ahead, its file read in frames. */
        fun uploads(queue: UploadQueue, deriver: Derivation.Deriver) = MediaUploads(queue, object : MediaUploads.Door {
            override fun job(scopeId: String, nodeId: String, source: UploadSource) = Job(source, deriver, nodeId)
            override fun musicJob(scopeId: String, nodeId: String, track: me.raddatz.veyq.mobile.memories.music.MusicUpload.Check.Taken) =
                Job(track.source, deriver, nodeId)
            override fun changed() {
                sent += "changed"
            }
            override fun left(source: UploadSource) {}
        })

        inner class Job(private val source: UploadSource, private val deriver: Derivation.Deriver, private val nodeId: String) : UploadQueue.Job {
            override val name get() = source.name
            override val sizeBytes get() = source.size
            override val prepares get() = true
            private var tiers: Derivation.Derived? = null
            private val lock = kotlinx.coroutines.sync.Mutex()

            // once, as the core's job: the queue prepares ahead while its run awaits the same work
            override suspend fun prepare() = lock.withLock {
                if (tiers == null) tiers = suspendCancellableCoroutine { c -> deriver.derive(source, source.type ?: "", { c.resume(it) }) }
            }

            override suspend fun run(progress: (Double) -> Unit) {
                prepare()
                var from = 0L
                while (from < source.size) {
                    val n = minOf(V1.FRAME_PLAINTEXT.toLong(), source.size - from).toInt()
                    source.read(from, n)
                    from += n
                    progress(from.toDouble() / source.size)
                }
                source.close()
                derived[source.name] = tiers!!
                sent += "upload:$nodeId/${source.name}"
                items += item("up-${source.name}", 100 + items.size.toLong(), nodeId, source.type ?: "image/jpeg")
            }
        }
    }

    /**
     * The host the tests play over a real [Host]: each request recorded as JSON reads it back; a video lasts 150 ms; a file's
     * tiers are `P-<name>` and `T-<name>` packed into the reply's payload — but a file whose name starts with "raw" does not
     * decode here (no tiers).
     */
    private class PlayedHost {
        val asked: MutableList<HostRequest> = java.util.Collections.synchronizedList(ArrayList())
        lateinit var host: Host

        init {
            host = Host { token, json ->
                val request = wire.decodeFromString(HostRequest.serializer(), json)
                asked += request
                val (reply, payload) = when (request) {
                    is HostRequest.MediaDuration -> HostReply.Value("150") to null
                    is HostRequest.MediaTiers -> {
                        val name = File(request.path).name
                        if (name.startsWith("raw")) HostReply.Tiers(null, null, 0) to null
                        else ("P-$name".encodeToByteArray() to "T-$name".encodeToByteArray()).let { (p, t) -> HostReply.Tiers(640, 480, p.size) to p + t }
                    }
                    else -> HostReply.Failed("no store here") to null
                }
                host.reply(token, wire.encodeToString(HostReply.serializer(), reply), payload)
            }
        }
    }

    /**
     * The galleries' clock: their models run unconfined on it, so a medium's undo window (`TRASH_UNDO_MS`, a `delay` in
     * the model's scope) is virtual and closes only where a test advances it. On `Dispatchers.Default` it was 6 s of real
     * time, which a CI runner's four threads, shared with every earlier test's coroutines, could outlast between the
     * trash's answer and the undo's call: the undo then answered as it does past its window, restored nothing, and the
     * wait for the medium's return ran out (the same window as the header's in `DispatchTest`).
     */
    private val galleryClock = kotlinx.coroutines.test.TestCoroutineScheduler()

    /** A bridge over [played] and [host]; each gallery on [galleryClock]. */
    private fun bridge(
        played: PlayedMemory, host: PlayedHost,
        contributions: ((GalleryModel) -> me.raddatz.veyq.mobile.memories.Contributions)? = null,
        mediaTrash: ((GalleryModel) -> me.raddatz.veyq.mobile.memories.MediaTrash?)? = null,
    ) = Bridge {
        val hidden = Hidden({}, emptySet())
        Composition(SessionModel(Door(), hidden), hidden, JvmFiles, tiers = HostTiers(host.host)) { _ ->
            Tenant(
                shell = null, pot = null, me = "u1", pictures = MutableStateFlow(emptyMap()), loadPictures = {},
                header = { node, facts, _ -> NodeHeaderModel(node, facts, Header) },
                mediaUploads = { queue, deriver, _ -> played.uploads(queue, deriver) },
                gallery = { node, uploads, _ ->
                    // a clock whose first reading is the poll's start and every later one long after: the poll ticks at once
                    val reads = AtomicInteger()
                    GalleryModel(
                        node, played.door(node, uploads),
                        scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.test.UnconfinedTestDispatcher(galleryClock)),
                        now = { if (reads.getAndIncrement() == 0) 0L else 1_000_000L },
                    )
                },
                // a Memory "m" whose cover frames the picture's middle half; every other node names none
                rowCover = { nodeId, held ->
                    val cover = if (nodeId != "m") null else me.raddatz.veyq.mobile.session.NodeCover.read(kotlinx.serialization.json.JsonObject(mapOf("cover" to
                        me.raddatz.veyq.mobile.session.NodeCover.uploaded(me.raddatz.veyq.mobile.blob.ApplicationBlobs.Plan("b-m", 1, 5, "d3JhcA==", "m"), me.raddatz.veyq.mobile.session.NodeCover.Crop(0.25, 0.0, 0.5, 1.0)))))
                    me.raddatz.veyq.mobile.session.NodeCover.row(cover, held) { played.rowCoverOpens++; "row-m".encodeToByteArray() }
                },
                contributions = contributions,
                mediaTrash = mediaTrash,
                createMemory = { scopeId, parentId, name, _, _ ->
                    MemoryCreate.check(MemoryCreate.MEMORY, parentId?.let { "FOLDER" }, name, emptyList())?.let { MemoryCreate.Made(null, it) }
                        ?: MemoryCreate.Made(NodeAt(scopeId, "m-new", MemoryCreate.MEMORY, name.trim()), null)
                },
            )
        }
    }.also { bridges += it }

    /** Every bridge a case made ([bridge]): shut down after it, failed or not, so none keeps working beside the next. */
    private val bridges = mutableListOf<Bridge<*, *>>()

    @AfterTest
    fun shutDown() = bridges.forEach { it.shutdown() }

    private suspend fun Bridge<*, *>.signedIn() {
        val gate = watching(Watched.Session)
        assertEquals(Answer.Done, ask(Call.SessionStart))
        assertEquals(Answer.Done, ask(Call.SessionSignIn("a.example", "p@a.example", "right", "A3-SECRET")))
        gate.until { (it as Update.Session).gate as? Gate.Signed }
        unwatch(gate.id)
    }

    /** A Memory's media trash the test plays: its rows, a refusal by medium, what each call asked. */
    private class PlayedMediaTrash : me.raddatz.veyq.mobile.memories.MediaTrash.Door {
        private fun blob(id: String) = MemoryMedia.Blob(id, 1, 29L + V1.FRAME_OVERHEAD, "", null)
        private fun trashed(id: String, type: String, name: String?, at: String) = MemoryMedia.Trashed(
            MemoryMedia.Item("s", "m", id, blob("o-$id"), blob("t-$id"), null, null, type, name, "user:u1", false, ByteArray(0)),
            at, "2027-01-01T00:00:00Z",
        )
        val rows = CopyOnWriteArrayList(
            listOf(
                trashed("p1", "image/jpeg", "beach.jpg", "2026-12-07T10:00:02Z"),
                trashed("p2", "image/jpeg", "dune.jpg", "2026-12-07T10:00:01Z"),
                trashed("song", "audio/mpeg", "Waves.mp3", "2026-12-07T10:00:00Z"),
            ),
        )
        val refused = ConcurrentHashMap<String, GalleryModel.Removal>()
        val restores = CopyOnWriteArrayList<String>()
        val purges = CopyOnWriteArrayList<String>()
        override suspend fun list() = rows.toList()
        private fun answer(id: String) = (refused[id] ?: GalleryModel.Removal.DONE).also { if (it == GalleryModel.Removal.DONE) rows.removeIf { r -> r.item.mediaId == id } }
        override suspend fun restore(mediaId: String) = answer(mediaId).also { restores += mediaId }
        override suspend fun purge(mediaId: String) = answer(mediaId).also { purges += mediaId }
        override suspend fun read(item: MemoryMedia.Item, blob: MemoryMedia.Blob) = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte()) + blob.blobId.encodeToByteArray()
    }

    @Test
    fun aMemorysMediaTrashIsListedRestoredAndPurgedThroughCalls() = runBlocking {
        val played = PlayedMemory()
        val trashDoor = PlayedMediaTrash()
        var offered = true
        val b = bridge(played, PlayedHost(), mediaTrash = { g -> if (offered) me.raddatz.veyq.mobile.memories.MediaTrash(g.node, trashDoor, restored = { g.restored(it) }) else null })
        b.signedIn()
        assertEquals(Answer.Refused(Answer.Why.NO_SUCH_GALLERY), b.ask(Call.MediaTrashOpen(99)))
        val g = (b.ask(Call.GalleryOpen(memory)) as Answer.GalleryOpened).gallery
        val id = (b.ask(Call.MediaTrashOpen(g)) as Answer.TrashOpened).trash
        val w = b.watching(Watched.MediaTrash(id))
        val listed = w.until { u -> (u as Update.MediaTrash).shown?.rows }
        assertEquals(listOf("p1", "p2", "song"), listed.map { it.mediaId }, "not newest deleted first")
        assertEquals(listOf("t-p1", "t-p2", null), listed.map { it.tile })
        val song = listed.last()
        assertEquals(me.raddatz.veyq.mobile.memories.MediaTrash.Kind.MUSIC to Msg.MEMORY_KIND_MUSIC, song.kind to song.kindWord)
        assertEquals(me.raddatz.veyq.mobile.words.Piece.Plain("Waves"), song.title)
        assertNotNull(song.untilText, "a row does not say until when it is kept")

        // a tile's bytes beside the answer; a glyph's none
        val (tileAnswer, tile) = b.askWithPayload(Call.MediaTrashTile(id, "p1"))
        assertEquals(Answer.Bytes("image/jpeg"), tileAnswer)
        assertContentEquals(byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte()) + "t-p1".encodeToByteArray(), tile)
        assertEquals(Answer.Refused(Answer.Why.NO_BYTES), b.ask(Call.MediaTrashTile(id, "song")))

        // the selection, restored: what went leaves; a refusal is said, one line per reason
        assertEquals(Answer.Done, b.ask(Call.MediaTrashToggleAll(id)))
        val all = w.until { u -> (u as Update.MediaTrash).shown?.takeIf { it.allSelected } }
        assertEquals(listOf("p1", "p2", "song"), all.selected)
        assertEquals(Answer.Done, b.ask(Call.MediaTrashToggle(id, "song")))
        val two = w.until { u -> (u as Update.MediaTrash).shown?.takeIf { it.selected.size == 2 } }
        trashDoor.refused["p2"] = GalleryModel.Removal.GONE
        assertEquals(Answer.Done, b.ask(Call.MediaTrashRestore(id, two.selected)))
        // read anew after the refusal: the refused medium shows again, its refusal said
        val after = w.until { u -> (u as Update.MediaTrash).shown?.takeIf { !it.busy && it.said.isNotEmpty() && it.rows?.size == 2 } }
        assertEquals(listOf(Notice(Msg.MEMORY_RESTORE_REFUSED, me.raddatz.veyq.mobile.words.Joined(listOf("dune.jpg"), ", "), Notice(Msg.MEMORY_REFUSED_GONE))), after.said)
        assertEquals(listOf("p2", "song"), after.rows!!.map { it.mediaId })
        assertEquals(listOf("p1", "p2"), trashDoor.restores.sorted())
        assertEquals(Answer.Done, b.ask(Call.MediaTrashSeen(id)))

        // Delete forever: asked, then the confirmed media handed back
        assertEquals(Answer.Done, b.ask(Call.MediaTrashAskPurge(id, listOf("song"))))
        val asking = w.until { u -> (u as Update.MediaTrash).shown?.takeIf { it.purging != null } }
        assertEquals(Notice(Msg.MEDIA_TRASH_PURGE_CONFIRM, 1), asking.purgeQuestion)
        assertEquals(Answer.Done, b.ask(Call.MediaTrashCancelPurge(id)))
        assertEquals(Answer.Done, b.ask(Call.MediaTrashPurge(id, listOf("song"))))
        assertEquals(listOf("song"), trashDoor.purges)
        w.until { u -> (u as Update.MediaTrash).shown?.rows?.takeIf { r -> r.map { it.mediaId } == listOf("p2") } }
        assertEquals(Answer.Done, b.ask(Call.MediaTrashReload(id)))

        // closed with its gallery; a page that offers none is refused
        assertEquals(Answer.Done, b.ask(Call.GalleryClose(g)))
        listOf(Call.MediaTrashToggle(id, "p2"), Call.MediaTrashRestore(id, listOf("p2")), Call.MediaTrashPurge(id, listOf("p2")), Call.MediaTrashTile(id, "p2"), Call.MediaTrashClose(id))
            .forEach { assertEquals(Answer.Refused(Answer.Why.NO_SUCH_TRASH), b.ask(it), "$it") }
        val again = (b.ask(Call.GalleryOpen(memory)) as Answer.GalleryOpened).gallery
        offered = false
        assertEquals(Answer.Refused(Answer.Why.NOT_OFFERED), b.ask(Call.MediaTrashOpen(again)))
    }

    @Test
    fun aMemoryIsMadeShownFilledByPathPlayedSavedTrashedAndUndoneThroughCalls() = runBlocking<Unit> {
        val played = PlayedMemory()
        val host = PlayedHost()
        val b = bridge(played, host)
        assertEquals(Answer.Refused(Answer.Why.NO_TENANT_OPEN), b.ask(Call.GalleryOpen(memory)))
        b.signedIn()

        // New Memory: made, or said as the web's dialog says it
        assertEquals(Answer.Created(NodeAt("s", "m-new", "MEMORY", "Ostsee"), null), b.ask(Call.ShellCreateMemory("s", null, " Ostsee ")))
        assertEquals(Answer.Created(null, Notice(Msg.FOLDER_NAME_EMPTY)), b.ask(Call.ShellCreateMemory("s", "f", "  ")))

        // the page: only a Memory's or a chapter's
        assertEquals(Answer.Refused(Answer.Why.NOT_OFFERED), b.ask(Call.GalleryOpen(NodeAt("s", "f", "FOLDER", "Trip"))))
        val g = (b.ask(Call.GalleryOpen(memory)) as Answer.GalleryOpened).gallery
        val page = b.watching(Watched.Gallery(g))
        val shown = page.until { u -> (u as Update.Gallery).shown?.takeIf { it.rows != null } }
        assertEquals(listOf("a", "clip", "raw", "bad"), shown.rows!!.map { it.mediaId }, "the grid's order")
        assertEquals(Notice(Msg.MEMORY_ITEMS, 4), shown.count)
        assertEquals(listOf(chapter), shown.chapters)
        assertEquals(listOf(AppKinds.Create.CHAPTER), shown.creates.map { it.create }, "a Memory's page makes a chapter")
        assertTrue(shown.canUpload && shown.canSave)
        val bad = shown.rows.single { it.mediaId == "bad" }
        assertEquals(Msg.MEMORY_BLOCKED to null, bad.said to bad.tile)
        assertTrue(shown.rows.all { it.canDelete })

        // a local function each: the test's one body is near the JVM's method size limit
        suspend fun sortTurns() {
            // the grid's direction (Gallery.Sort, the core's `sort`): oldest first, then back
            assertEquals(Answer.Done, b.ask(Call.GallerySort(g, oldestFirst = true)))
            val oldest = page.until { u -> (u as Update.Gallery).shown?.takeIf { it.oldestFirst } }
            assertEquals(shown.rows.map { it.mediaId }.toSet(), oldest.rows!!.map { it.mediaId }.toSet())
            assertTrue(oldest.rows.map { it.mediaId } != shown.rows.map { it.mediaId }, "turned")
            assertEquals(Answer.Done, b.ask(Call.GallerySort(g, oldestFirst = false)))
            page.until { u -> (u as Update.Gallery).shown?.takeIf { !it.oldestFirst && it.rows?.map { r -> r.mediaId } == shown.rows.map { r -> r.mediaId } } }
        }
        sortTurns()

        // a tile is the grid's tier, beside the JSON; a video without a poster has none; a chapter's cover by its row
        val (tileAnswer, tile) = b.askWithPayload(Call.GalleryTile(g, "a"))
        assertEquals(Answer.Bytes(null), tileAnswer)
        assertContentEquals("t-a".encodeToByteArray(), tile, "a tile's bytes are not its tier's")
        assertEquals(Answer.Refused(Answer.Why.NO_BYTES), b.ask(Call.GalleryTile(g, "raw")))
        assertContentEquals("cover-c1".encodeToByteArray(), b.askWithPayload(Call.GalleryChapterCover(g, "c1")).second)
        assertEquals(Answer.Refused(Answer.Why.NO_COVER), b.ask(Call.GalleryChapterCover(g, "f")), "a node that is no chapter of this Memory")

        // a list row's cover (Memories' list): the stored picture with its frame and crop once, then the frame alone while
        // the host holds it — a row redrawn on every state opens no blob again
        val (rowAnswer, rowBytes) = b.askWithPayload(Call.ShellRowCover("m", null))
        val rowCover = rowAnswer as Answer.RowCover
        assertEquals(Answer.RowCover(rowCover.frame, me.raddatz.veyq.mobile.session.NodeCover.Crop(0.25, 0.0, 0.5, 1.0), true, null), rowCover)
        assertContentEquals("row-m".encodeToByteArray(), rowBytes, "a row's cover is the stored picture")
        val (heldAnswer, heldBytes) = b.askWithPayload(Call.ShellRowCover("m", rowCover.frame))
        assertEquals(Answer.RowCover(rowCover.frame, rowCover.crop, false, null), heldAnswer, "a held frame is not sent again")
        assertEquals(null, heldBytes)
        assertEquals(1, played.rowCoverOpens, "a held frame's blob is not opened again")
        assertEquals(Answer.Refused(Answer.Why.NO_COVER), b.ask(Call.ShellRowCover("f", null)), "a node with no cover")

        // the justified grid is the core's (ADR 0161's Consequences): every row 4:3, so 1 000 wide (target 200) holds all four in one justified row,
        // 500 wide (target 150) three justified and a widow at the target height; the host only places the frames
        val wide = b.ask(Call.GalleryLayout(g, 1000.0, 0.0, 600.0)) as Answer.GridLayout
        assertEquals(listOf(listOf("a", "clip", "raw", "bad")), wide.rows.map { r -> r.tiles.map { it.mediaId } }, "the grid's rows in its order")
        val row = wide.rows.single()
        assertEquals(1000.0, row.tiles.last().let { it.left + it.width }, 1e-9, "a full row justified to the width")
        assertEquals((1000.0 - 3 * 8.0) / (4 * 4.0 / 3.0), row.height, 1e-9)
        assertEquals(row.height, wide.height, 1e-9)
        val narrow = b.ask(Call.GalleryLayout(g, 500.0, 0.0, 600.0)) as Answer.GridLayout
        assertEquals(listOf(3, 1), narrow.rows.map { it.tiles.size }, "laid out anew at another width")
        assertEquals(listOf(0, 1), narrow.rows.map { it.index })
        assertEquals(150.0, narrow.rows[1].height, 1e-9, "the widow keeps the target height")
        assertEquals(narrow.rows[0].height + 8.0, narrow.rows[1].top, 1e-9, "the gap between rows")
        // only the rows near the view are handed over (ADR 0105): a short view at the top mounts the first row (and its
        // one view below), a view far past the end none — the grid's height and its count stay the whole grid's
        val top = b.ask(Call.GalleryLayout(g, 500.0, 0.0, 10.0)) as Answer.GridLayout
        assertEquals(listOf(0), top.rows.map { it.index }, "the window, not every row")
        assertEquals(narrow.height to 2, top.height to top.count)
        val past = b.ask(Call.GalleryLayout(g, 500.0, 5000.0, 10.0)) as Answer.GridLayout
        assertEquals(emptyList(), past.rows.map { it.index })
        assertEquals(2, past.count)
        assertEquals(Answer.Refused(Answer.Why.NO_SUCH_GALLERY), b.ask(Call.GalleryLayout(-1, 500.0, 0.0, 600.0)))

        // what this device sends into the page: placeholder tiles first, each named for a screen reader (ADR 0145 decision 3)
        played.tiles.value = listOf(
            me.raddatz.veyq.mobile.memories.UploadTile("u1", "beach.jpg", false, me.raddatz.veyq.mobile.blob.UploadQueue.Status.UPLOADING, 0.5, null),
            me.raddatz.veyq.mobile.memories.UploadTile("u2", "clip.mp4", true, me.raddatz.veyq.mobile.blob.UploadQueue.Status.FAILED, 0.0, null),
        )
        val sending = page.until { u -> (u as Update.Gallery).shown?.takeIf { it.uploading.size == 2 } }
        assertEquals(listOf("upload:u1", "upload:u2"), sending.uploading.map { it.id })
        assertEquals(listOf(Notice(Msg.MEMORY_UPLOAD_TILE, "beach.jpg"), Notice(Msg.MEMORY_UPLOAD_TILE_FAILED, "clip.mp4")), sending.uploading.map { it.label })
        assertEquals(listOf(false to 0.5, true to 0.0), sending.uploading.map { it.failed to it.progress })
        assertTrue(sending.uploading[1].video)
        val placed = b.ask(Call.GalleryLayout(g, 1000.0, 0.0, 600.0)) as Answer.GridLayout
        assertEquals(listOf("upload:u1", "upload:u2", "a", "clip", "raw", "bad"), placed.rows.flatMap { r -> r.tiles.map { it.mediaId } }, "the placeholders lead the grid")
        played.tiles.value = emptyList()
        page.until { u -> (u as Update.Gallery).shown?.takeIf { it.uploading.isEmpty() } }

        // the header's plan holds the page's own "Add photos" once the page is named
        val header = (b.ask(Call.HeaderOpen(memory, AppKinds.Facts(), 3)) as Answer.HeaderOpened).header
        assertEquals(Answer.Done, b.ask(Call.HeaderFacts(header, AppKinds.Facts(), gallery = g)))
        val plan = b.watching(Watched.Header(header)).until { u ->
            (u as Update.Header).shown?.plan?.takeIf { p -> (p.buttons + p.menu + p.last).any { it.id == me.raddatz.veyq.mobile.navigation.HeaderAction.UPLOAD } }
        }
        assertEquals(Msg.MEMORY_ADD, (plan.buttons + plan.menu + plan.last).single { it.id == me.raddatz.veyq.mobile.navigation.HeaderAction.UPLOAD }.word)
        // and its trash (ADR 0163 decision 3): a member's, online, in the menu
        assertEquals(Msg.TRASH_TITLE, plan.menu.single { it.id == me.raddatz.veyq.mobile.navigation.HeaderAction.TRASH }.word)

        // added by path: each read at offsets a frame at a time, its tiers the host's (on the queue's thread, the core's spec)
        val dir = java.nio.file.Files.createTempDirectory("veyq-memory").toFile()
        val photo = File(dir, "photo.jpg").apply { writeBytes(byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte()) + ByteArray(2 * V1.FRAME_PLAINTEXT + 10) { (it % 13).toByte() }) }
        val movie = File(dir, "movie.webm").apply { writeBytes(byteArrayOf(0x1a, 0x45, 0xdf.toByte(), 0xa3.toByte()) + ByteArray(100)) }
        val notes = File(dir, "notes.txt").apply { writeText("not a medium") }
        JvmFiles.reads.clear()
        val queued = b.ask(Call.MemoryUpload(g, listOf(photo.path, movie.path, notes.path, File(dir, "gone.jpg").path)))
        assertEquals(Answer.Queued(2, Notice(Msg.MEMORY_NOT_MEDIA, 2)), queued, "an upload answered before it was queued, or what it left out unsaid")
        val filled = page.until { u -> (u as Update.Gallery).shown?.rows?.takeIf { r -> r.count { it.mediaId.startsWith("up-") } == 2 } }
        assertEquals(listOf("up-movie.webm", "up-photo.jpg"), filled.take(2).map { it.mediaId }.sorted(), "a medium in is read anew on its page")
        val photoReads = JvmFiles.reads.filter { it.startsWith("photo.jpg@") }
        assertTrue(photoReads.isNotEmpty() && photoReads.none { it.endsWith("@whole") }, "a path read whole: $photoReads")
        assertTrue(photoReads.all { it.substringAfter('+').toInt() <= V1.FRAME_PLAINTEXT }, "$photoReads")
        assertEquals(listOf("upload:m/photo.jpg", "upload:m/movie.webm").sorted(), played.sent.filter { it.startsWith("upload:") }.sorted())
        assertContentEquals("P-photo.jpg".encodeToByteArray(), played.derived.getValue("photo.jpg").preview)
        assertContentEquals("T-photo.jpg".encodeToByteArray(), played.derived.getValue("photo.jpg").thumbnail)
        assertEquals(640 to 480, played.derived.getValue("photo.jpg").let { it.width to it.height })
        val asked = synchronized(host.asked) { host.asked.toList() }
        assertTrue(
            HostRequest.MediaTiers(photo.path, "image/jpeg", MediaUpload.PREVIEW_EDGE, MediaUpload.PREVIEW_QUALITY, MediaUpload.THUMBNAIL_EDGE, MediaUpload.THUMBNAIL_QUALITY, 0) in asked,
            "$asked",
        )
        assertTrue(HostRequest.MediaDuration(movie.path) in asked)
        assertEquals(75L, asked.filterIsInstance<HostRequest.MediaTiers>().single { it.path == movie.path }.posterAtMs, "a 150 ms video's poster at its half")
        assertTrue(asked.none { it is HostRequest.MediaTiers && it.path == notes.path }, "a file that is no medium was sent to the host")

        // the live poll while watched: a moved gallery read anew, nothing of its own delivered; no poll outlives its watch
        val before = played.listings.get()
        val live = b.watching(Watched.GalleryLive(g))
        withTimeout(10.seconds) { while (played.listings.get() == before) delay(10) }
        assertNull(live.pending(), "the poll's watch delivered an update of its own")
        b.unwatch(live.id)
        val polls = played.moved.get()
        delay(200.milliseconds)
        assertEquals(polls, played.moved.get())

        // the lightbox: a picture's tier, a video's reader in ranges, closed when paged away, stopped, closed
        val rows = (b.watching(Watched.Gallery(g)).next() as Update.Gallery).shown!!.rows!!
        val clipAt = rows.indexOfFirst { it.mediaId == "clip" }
        val l = (b.ask(Call.LightboxOpen(g, clipAt)) as Answer.LightboxOpened).lightbox
        val box = b.watching(Watched.Lightbox(l))
        val atClip = box.until { u -> (u as Update.Lightbox).shown?.takeIf { it.row?.mediaId == "clip" } }
        assertEquals(Notice(Msg.MEMORY_ITEM_POSITION, clipAt + 1, rows.size), atClip.position)
        assertEquals("clip.webm", atClip.downloadName)
        assertContentEquals("p-a".encodeToByteArray(), b.askWithPayload(Call.LightboxPicture(l, "a")).second, "the lightbox shows the preview")
        val reader = b.ask(Call.MediumReader(l)) as Answer.Reader
        assertEquals(played.original.size.toLong() to "video/webm", reader.size to reader.mediaType)
        val edge = V1.FRAME_PLAINTEXT.toLong()
        val (range, bytes) = b.askWithPayload(Call.ReaderRead(reader.reader, edge - 100, 200))
        assertEquals(Answer.Bytes(null), range)
        assertContentEquals(played.original.copyOfRange((edge - 100).toInt(), (edge + 100).toInt()), bytes, "a range across a frame's edge")
        box.until { u -> (u as Update.Lightbox).shown?.takeIf { it.playing } }
        assertEquals(Answer.Done, b.ask(Call.LightboxGo(l, clipAt - 1)))
        assertEquals(Answer.Refused(Answer.Why.NO_SUCH_READER), b.ask(Call.ReaderRead(reader.reader, 0, 4)), "a reader not closed when paged away")
        assertEquals(Answer.Refused(Answer.Why.NO_MEDIUM), b.ask(Call.MediumReader(l)), "a picture opened a reader")
        assertEquals(Answer.Done, b.ask(Call.LightboxGo(l, clipAt)))
        val stopped = (b.ask(Call.MediumReader(l)) as Answer.Reader).reader
        assertEquals(Answer.Done, b.ask(Call.LightboxStop(l)))
        assertEquals(Answer.Refused(Answer.Why.NO_SUCH_READER), b.ask(Call.ReaderRead(stopped, 0, 4)), "a reader outlived its player")

        // the details: the listing's facts at once, who added it
        val details = b.ask(Call.LightboxDetails(l, "a")) as Answer.MediumDetails
        assertEquals(Msg.MEMORY_FIELD_CAPTURED to 30_000L, details.rows.first().let { it.label to it.moment })
        assertEquals(me.raddatz.veyq.mobile.words.Piece.Plain("Ada"), details.uploader)
        assertEquals(Answer.Refused(Answer.Why.NO_MEDIUM), b.ask(Call.LightboxDetails(l, "nowhere")))

        // the slideshow's clock is the core's: started, paused
        assertEquals(Answer.Done, b.ask(Call.LightboxSlideshow(l, true)))
        box.until { u -> (u as Update.Lightbox).shown?.takeIf { it.slideshow == SlideshowState.PLAYING } }
        assertEquals(Answer.Done, b.ask(Call.LightboxSlideshow(l, false)))
        box.until { u -> (u as Update.Lightbox).shown?.takeIf { it.slideshow == SlideshowState.PAUSED } }

        suspend fun pagesRound() {
            // paging goes round the ends (Lightbox.Step, the core's next / previous); the shuffle is the core's state
            assertEquals(Answer.Done, b.ask(Call.LightboxGo(l, rows.size - 1)))
            assertEquals(Answer.Done, b.ask(Call.LightboxStep(l, forward = true)))
            val round = box.until { u -> (u as Update.Lightbox).shown?.takeIf { it.index == 0 } }
            assertTrue(round.canPage, "past the last, the first")
            assertEquals(rows.size > 2, round.canShuffle)
            assertEquals(Answer.Done, b.ask(Call.LightboxStep(l, forward = false)))
            box.until { u -> (u as Update.Lightbox).shown?.takeIf { it.index == rows.size - 1 } }
            if (round.canShuffle) {
                assertEquals(Answer.Done, b.ask(Call.LightboxShuffle(l, true)))
                box.until { u -> (u as Update.Lightbox).shown?.takeIf { it.shuffled } }
                assertEquals(Answer.Done, b.ask(Call.LightboxShuffle(l, false)))
                box.until { u -> (u as Update.Lightbox).shown?.takeIf { !it.shuffled } }
            }
        }
        pagesRound()

        // the original saved by the path the dialog gave, watched as a file's save; a blocked one has none to save
        assertEquals(Answer.Done, b.ask(Call.LightboxGo(l, clipAt)))
        val path = File(dir, "saved.webm")
        val save = (b.ask(Call.MediumSave(l, path.path)) as Answer.Saving).save
        val saved = b.watching(Watched.Save(save)).until { u -> (u as Update.Save).shown?.takeIf { it.end != null } }
        assertEquals(FileSave.End.SAVED to "clip.webm", saved.end to saved.name)
        assertContentEquals(played.original, path.readBytes(), "the copy is not the original")
        assertEquals(Answer.Done, b.ask(Call.LightboxGo(l, rows.indexOfFirst { it.mediaId == "bad" })))
        assertEquals(Answer.Refused(Answer.Why.NOTHING_TO_DOWNLOAD), b.ask(Call.MediumSave(l, File(dir, "bad.jpg").path)))
        assertTrue(!File(dir, "bad.jpg").exists())

        // a medium trashed: out of the rows at once, its Undo offered by the answer; undone, back
        val trashed = b.ask(Call.GalleryTrash(g, "a"))
        assertEquals(Answer.Trashed(Notice(Msg.MEMORY_MOVED_TO_TRASH), undoable = true), trashed)
        page.until { u -> (u as Update.Gallery).shown?.takeIf { s -> s.undo != null && s.rows!!.none { it.mediaId == "a" } } }
        assertEquals(Answer.Said(null), b.ask(Call.GalleryUndo(g)))
        page.until { u -> (u as Update.Gallery).shown?.takeIf { s -> s.undo == null && s.rows!!.any { it.mediaId == "a" } } }
        // another from the lightbox; its Undo ends with its window (the core's clock, here [galleryClock]), after which
        // nothing is restored
        assertEquals(Answer.Done, b.ask(Call.LightboxGo(l, rows.indexOfFirst { it.mediaId == "raw" })))
        assertEquals(Answer.Trashed(Notice(Msg.MEMORY_MOVED_TO_TRASH), undoable = true), b.ask(Call.LightboxTrash(l)))
        // (the medium leaves the rows a moment before its Undo is offered: the offer first, then its end)
        page.until { u -> (u as Update.Gallery).shown?.takeIf { s -> s.undo != null && s.rows!!.none { it.mediaId == "raw" } } }
        galleryClock.advanceTimeBy(NodeHeaderModel.TRASH_UNDO_MS)
        galleryClock.runCurrent()
        page.until { u -> (u as Update.Gallery).shown?.takeIf { s -> s.undo == null && s.rows!!.none { it.mediaId == "raw" } } }
        assertEquals(Answer.Said(null), b.ask(Call.GalleryUndo(g)))
        assertEquals(listOf("trash:a", "restore:a", "trash:raw"), played.sent.filter { it.startsWith("trash:") || it.startsWith("restore:") }, "an Undo after its window")

        // a chapter made on a Memory; a chapter's page makes none
        assertEquals(Answer.Created(NodeAt("s", "c-new", "CHAPTER", "Day two"), null), b.ask(Call.GalleryCreateChapter(g, " Day two ")))
        val c = (b.ask(Call.GalleryOpen(chapter)) as Answer.GalleryOpened).gallery
        val inChapter = b.watching(Watched.Gallery(c)).until { u -> (u as Update.Gallery).shown?.takeIf { it.rows != null } }
        assertEquals(emptyList(), inChapter.creates, "a chapter offered outside a Memory")
        assertEquals(emptyList(), inChapter.chapters)
        assertEquals(Answer.Created(null, Notice(Msg.NODE_ILLEGAL_STRUCTURE)), b.ask(Call.GalleryCreateChapter(c, "Inner")))
        assertEquals(listOf("chapter:Day two"), played.sent.filter { it.startsWith("chapter:") })

        // closed: its lightbox with it, the reader too; every page goes with its tenant
        val held = (b.ask(Call.MediumReader(l)).let { it as? Answer.Reader } ?: run {
            b.ask(Call.LightboxGo(l, rows.indexOfFirst { it.mediaId == "clip" }))
            b.ask(Call.MediumReader(l)) as Answer.Reader
        }).reader
        assertEquals(Answer.Done, b.ask(Call.GalleryClose(g)))
        assertEquals(Answer.Refused(Answer.Why.NO_SUCH_READER), b.ask(Call.ReaderRead(held, 0, 4)), "a reader outlived its page")
        assertEquals(Update.Lightbox(l, null), b.watching(Watched.Lightbox(l)).next())
        listOf(Call.GalleryTile(g, "a"), Call.MemoryUpload(g, emptyList()), Call.LightboxOpen(g, 0))
            .forEach { assertEquals(Answer.Refused(Answer.Why.NO_SUCH_GALLERY), b.ask(it), "$it") }
        val again = (b.ask(Call.GalleryOpen(memory)) as Answer.GalleryOpened).gallery
        b.watching(Watched.Gallery(again)).until { u -> (u as Update.Gallery).shown?.takeIf { it.rows != null } }
        val box2 = (b.ask(Call.LightboxOpen(again, rows.indexOfFirst { it.mediaId == "clip" })) as Answer.LightboxOpened).lightbox
        val last = (b.ask(Call.MediumReader(box2)) as Answer.Reader).reader
        assertEquals(Answer.Done, b.ask(Call.SessionSignOut("a.example#u1")))
        assertEquals(Answer.Refused(Answer.Why.NO_SUCH_READER), b.ask(Call.ReaderRead(last, 0, 4)), "a reader outlived its tenant")
        assertEquals(Answer.Refused(Answer.Why.NO_SUCH_GALLERY), b.ask(Call.GalleryTile(again, "a")), "a page outlived its tenant")
        dir.deleteRecursively()
    }

    @Test
    fun theTiersAreAskedOffTheThreadThatDerivesAndRideInBesideTheReply() = runBlocking {
        // the host answers only once derive has returned: an ask on the deriving thread would wait for itself
        val returned = CompletableDeferred<Unit>()
        val asked = java.util.Collections.synchronizedList(ArrayList<HostRequest>())
        lateinit var host: Host
        host = Host(timeout = 5.seconds) { token, json ->
            val request = wire.decodeFromString(HostRequest.serializer(), json)
            asked += request
            val waited = runBlocking { kotlinx.coroutines.withTimeoutOrNull(2.seconds) { returned.await() } }
            val reply = when {
                waited == null -> HostReply.Failed("asked on the deriving thread") to null
                request is HostRequest.MediaDuration -> HostReply.Value("10000") to null
                else -> HostReply.Tiers(2048, 1536, 3) to byteArrayOf(1, 2, 3, 4, 5)
            }
            host.reply(token, wire.encodeToString(HostReply.serializer(), reply.first), reply.second)
        }
        val tiers = HostTiers(host)
        val source = PathSource("/home/p/clip.mp4", UploadSource.of("clip.mp4", 5, "video/mp4", null) { _, n -> ByteArray(n) })
        val done = CompletableDeferred<Derivation.Derived>()
        tiers.derive(source, "video/mp4") { done.complete(it) }
        returned.complete(Unit)
        val d = withTimeout(10.seconds) { done.await() }
        assertContentEquals(byteArrayOf(1, 2, 3), d.preview, "the tiers were asked on the deriving thread, or not read from the payload")
        assertContentEquals(byteArrayOf(4, 5), d.thumbnail)
        assertEquals(2048 to 1536, d.width to d.height)
        assertEquals(MediaUpload.POSTER_AT_MS, asked.filterIsInstance<HostRequest.MediaTiers>().single().posterAtMs, "a 10 s video's poster at the core's time")

        // a source that names no path asks nothing; a reply that is no set of tiers goes up alone
        val none = CompletableDeferred<Derivation.Derived>()
        tiers.derive(UploadSource.of("x.jpg", 1, "image/jpeg", null) { _, n -> ByteArray(n) }, "image/jpeg") { none.complete(it) }
        assertNull(withTimeout(5.seconds) { none.await() }.preview)
        assertEquals(2, asked.size)
    }

    /** A Contributions view the test plays: the caller's primary and a sub-bucket of it, one create per call recorded, a move re-filing [played]'s media. */
    private class PlayedBuckets(val played: PlayedMemory) : me.raddatz.veyq.mobile.memories.Contributions.Door {
        val created = CopyOnWriteArrayList<String>()
        override suspend fun list() = me.raddatz.veyq.mobile.memories.Buckets.Listed(
            listOf(
                me.raddatz.veyq.mobile.memories.Buckets.Bucket("b1", "user:u1", null, true, played.items.count { it.bucketId == "b1" }, null, null, null),
                me.raddatz.veyq.mobile.memories.Buckets.Bucket("b2", "user:u1", "b1", false, played.items.count { it.bucketId == "b2" }, null, null, null),
            ),
            null,
        ) to mapOf<String, String?>("b2" to "Sunsets")
        override val self = "u1"
        override fun person(userId: String) = "Ana"
        override suspend fun create(name: String, parent: String?) = me.raddatz.veyq.mobile.memories.Buckets.Outcome.DONE.also { created += name }
        override suspend fun rename(bucketId: String, name: String) = me.raddatz.veyq.mobile.memories.Buckets.Outcome.DONE
        override suspend fun delete(bucketId: String) = me.raddatz.veyq.mobile.memories.Buckets.Outcome.DONE
        override suspend fun move(mediaIds: List<String>, target: String?) = me.raddatz.veyq.mobile.memories.Buckets.Outcome.DONE.also { played.refile(mediaIds, target) }
    }

    @Test
    fun theContributionsTheFilterAndTheTilesAnswerThroughCalls_andTheViewClosesWithItsTenant() = runBlocking {
        val played = PlayedMemory()
        val buckets = PlayedBuckets(played)
        val b = bridge(played, PlayedHost(), contributions = { g -> me.raddatz.veyq.mobile.memories.Contributions(g, buckets) })
        b.signedIn()
        val g = (b.ask(Call.GalleryOpen(memory)) as Answer.GalleryOpened).gallery
        val page = b.watching(Watched.Gallery(g))
        val shown = page.until { u -> (u as Update.Gallery).shown?.takeIf { it.rows != null } }
        assertTrue(shown.contributions, "a member's page offers its Contributions view")
        assertEquals(false, shown.marking, "no marks read here: no tile marks")

        val id = (b.ask(Call.BucketsOpen(g)) as Answer.BucketsOpened).buckets
        val view = b.watching(Watched.Buckets(id)).until { u -> (u as Update.Buckets).shown?.takeIf { !it.loading } }
        assertEquals(listOf("b1", "b2"), view.rows.map { it.bucketId })
        assertEquals(listOf(true, true), view.rows.map { it.own })
        assertEquals("b1", view.selected, "the own primary first")
        assertEquals(listOf("b2"), view.moveTargets, "a medium moves within its root")
        assertEquals(true to false, view.createsSub to view.renames)
        assertEquals(Answer.BucketsDone(me.raddatz.veyq.mobile.memories.Buckets.Outcome.DONE), b.ask(Call.BucketsCreate(id, "Sunsets")))
        assertEquals(listOf("Sunsets"), buckets.created)

        // a bucket's tile opens a lightbox over that bucket (#996): the gallery holds more
        val b1 = view.media.map { it.mediaId }
        val l = (b.ask(Call.BucketsLightbox(id, b1.last())) as Answer.LightboxOpened).lightbox
        val box = b.watching(Watched.Lightbox(l)).until { u -> (u as Update.Lightbox).shown?.takeIf { it.row != null } }
        assertEquals(b1.size to b1.last(), box.count to box.row?.mediaId)
        assertTrue(b1.size < (page.until { u -> (u as Update.Gallery).shown?.rows }).size, "the bucket is fewer than the gallery")
        assertEquals(Answer.Done, b.ask(Call.LightboxClose(l)))

        // a selection's capture-time shift (uc.memory.buckets): two selected, the anchor a, everything by its offset, the Undo
        val picking = b.watching(Watched.Buckets(id))
        assertEquals(Answer.Refused(Answer.Why.NOT_OFFERED), b.ask(Call.BucketsShift(id)), "nothing selected: nothing to shift")
        assertEquals(Answer.Done, b.ask(Call.BucketsToggle(id, "a")))
        assertEquals(Answer.Done, b.ask(Call.BucketsToggle(id, "clip")))
        assertEquals(listOf("a", "clip"), picking.until { u -> (u as Update.Buckets).shown?.takeIf { it.shifts } }.picked)
        val shiftId = (b.ask(Call.BucketsShift(id)) as Answer.CaptureTimeShiftOpened).shift
        val shift = b.watching(Watched.CaptureTimeShift(shiftId))
        assertEquals(30_000L, shift.until { u -> (u as Update.CaptureTimeShift).shown }.anchorAtMs)
        assertEquals(Answer.Refused(Answer.Why.NOT_TAKEN), b.ask(Call.CaptureTimeShiftPropose(shiftId, 30_000)), "nothing moved")
        assertEquals(Answer.Done, b.ask(Call.CaptureTimeShiftPropose(shiftId, 3_630_000)))
        assertEquals(ShiftStep.CHOOSE, shift.until { u -> (u as Update.CaptureTimeShift).shown?.takeIf { it.all != null } }.step)
        assertEquals(Answer.Done, b.ask(Call.CaptureTimeShiftAll(shiftId)))
        val done = shift.until { u -> (u as Update.CaptureTimeShift).shown?.takeIf { it.step == ShiftStep.DONE && it.undoable } }
        assertEquals(Notice(Msg.MEMORY_SHIFT_DONE, 2), done.done)
        assertEquals(setOf("shift:a:3630000", "shift:clip:3620000"), played.sent.filter { it.startsWith("shift:") }.toSet(), "each by the offset, +1 h")
        assertEquals(Answer.Done, b.ask(Call.CaptureTimeShiftUndo(shiftId)))
        assertEquals(setOf("shift:a:null", "shift:clip:null"), played.sent.filter { it.startsWith("shift:") }.drop(2).toSet(), "back to none")
        assertEquals(Answer.Done, b.ask(Call.BucketsClearPicked(id)))
        // a second one, to be the tenant's: gone with it
        b.ask(Call.BucketsToggle(id, "a")); b.ask(Call.BucketsToggle(id, "clip"))
        val second = (b.ask(Call.BucketsShift(id)) as Answer.CaptureTimeShiftOpened).shift
        assertEquals(Answer.Done, b.ask(Call.BucketsClearPicked(id)))

        // a move answers once the moved medium has left the chosen bucket (#990): the state after it says so
        val watched = b.watching(Watched.Buckets(id))
        assertEquals(Answer.BucketsDone(me.raddatz.veyq.mobile.memories.Buckets.Outcome.DONE), b.ask(Call.BucketsMove(id, listOf("a"), "b2")))
        val after = watched.until { u -> (u as Update.Buckets).shown?.takeIf { s -> s.media.none { it.mediaId == "a" } } }
        assertEquals(b1 - "a", after.media.map { it.mediaId })
        assertEquals(me.raddatz.veyq.mobile.memories.Buckets.Outcome.REFUSED.let(Answer::BucketsDone), b.ask(Call.BucketsMove(id, listOf("clip"), "elsewhere")), "never outside its root")

        // the mark's notice told seen (#997)
        assertEquals(Answer.Done, b.ask(Call.MarksSeen(g)))
        assertEquals(Answer.Refused(Answer.Why.NO_SUCH_GALLERY), b.ask(Call.MarksSeen(-1)))

        // the filter narrows the rows the host lays out
        assertEquals(Answer.Done, b.ask(Call.FilterText(g, "no such name")))
        val narrowed = page.until { u -> (u as Update.Gallery).shown?.takeIf { it.filter?.text == "no such name" } }
        assertEquals(0, narrowed.rows?.size)
        assertEquals(Answer.Done, b.ask(Call.FilterClear(g)))
        // no marks read here: the toggle and the mode are not offered
        assertEquals(Answer.Refused(Answer.Why.NOT_OFFERED), b.ask(Call.MarksToggle(g, "a")))
        assertEquals(Answer.Refused(Answer.Why.NOT_OFFERED), b.ask(Call.FilterMode(g, MarkMode.MINE)))
        val tiles = b.ask(Call.ViewTiles(360.0, 3, 40.0)) as Answer.Tiles
        assertEquals(2, tiles.columns)
        assertEquals(TileFrame(0.0, 226.0, 174.0).let { listOf(it.x, it.y, it.size) }, tiles.frames[2].let { listOf(it.x, it.y, it.size) })

        // the view is the tenant's: gone with it
        assertEquals(Answer.Done, b.ask(Call.SessionSignOut("a.example#u1")))
        assertEquals(Answer.Refused(Answer.Why.NO_SUCH_BUCKETS), b.ask(Call.BucketsCreate(id, "After")), "a Contributions view outlived its tenant")
        assertEquals(Answer.Refused(Answer.Why.NO_SUCH_CAPTURE_TIME), b.ask(Call.CaptureTimeShiftAll(second)), "a shift outlived its tenant")
        assertEquals(listOf("Sunsets"), buckets.created)
    }

    /** The marks a test plays: the caller's own and everyone's; [reads] false: they did not read. */
    private class PlayedMarks(val own: MutableSet<String>, val others: Set<String>, var reads: Boolean = true) : GalleryModel.Marks {
        override val personal = false
        override fun count(mediaId: String) = (if (mediaId in own) 1 else 0) + (if (mediaId in others) 1 else 0)
        override fun markedByMe(mediaId: String) = mediaId in own
        override fun markedByAnyone() = own + others
        override fun mine(): Set<String> = own
        override suspend fun load(overlay: suspend () -> Map<String, Boolean>) = reads
        override suspend fun toggle(mediaId: String, flipped: () -> Unit): me.raddatz.veyq.mobile.memories.ItemMarks.Toggled {
            if (!own.remove(mediaId)) own += mediaId
            flipped()
            return me.raddatz.veyq.mobile.memories.ItemMarks.Toggled.DONE
        }
        override fun setLocal(mediaId: String, marked: Boolean) = error("online")
    }

    /** The marks' mode's numbers (`uc.memory.gallery` step 7): what each mode shows, under the text, following a mark. */
    @Test
    fun theMarksModesNumbersCrossAsTextAndFollowAMark() = runBlocking {
        val played = PlayedMemory().apply { marks = PlayedMarks(mutableSetOf("a"), setOf("a", "clip", "a-trashed-medium")) }
        val b = bridge(played, PlayedHost())
        b.signedIn()
        val g = (b.ask(Call.GalleryOpen(NodeAt("s", "m", "MEMORY", "Ostsee"))) as Answer.GalleryOpened).gallery
        val page = b.watching(Watched.Gallery(g))
        suspend fun until(all: Int, everyone: Int, mine: Int): FilterShown = page.until { u ->
            (u as Update.Gallery).shown?.filter?.takeIf { it.allText?.text("en") == "$all" && it.everyoneText?.text("en") == "$everyone" && it.mineText?.text("en") == "$mine" }
        }
        val total = until(played.items.size, 2, 1).total
        assertEquals(played.items.size, total)
        assertEquals(Answer.Said(null), b.ask(Call.MarksToggle(g, "clip")))
        until(total, 2, 2)
        assertEquals(Answer.Done, b.ask(Call.FilterText(g, "no such name")))
        until(0, 0, 0)
        assertEquals(Answer.Done, b.ask(Call.GalleryClose(g)))
    }
}
