package me.raddatz.veyq.mobile.memories

import me.raddatz.veyq.mobile.sharing.AskedUpload
import me.raddatz.veyq.mobile.PlatformApi
import kotlin.native.HiddenFromObjC
import me.raddatz.veyq.mobile.audio.PageMusic
import me.raddatz.veyq.mobile.navigation.NodeHeaderModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.random.Random
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.raddatz.veyq.mobile.audio.MusicPlayer
import me.raddatz.veyq.mobile.blob.RangeReader
import me.raddatz.veyq.mobile.memories.music.MusicQueue
import me.raddatz.veyq.mobile.memories.music.MusicTrack
import me.raddatz.veyq.mobile.blob.UploadSource
import me.raddatz.veyq.mobile.blob.FileSave
import me.raddatz.veyq.mobile.navigation.NodeAt
import me.raddatz.veyq.mobile.navigation.HeaderAction
import me.raddatz.veyq.mobile.navigation.NodeRef
import me.raddatz.veyq.mobile.session.LivePoll
import me.raddatz.veyq.mobile.words.Msg
import me.raddatz.veyq.mobile.words.Notice
import me.raddatz.veyq.mobile.words.Piece

/**
 * A Memory's or a chapter's page (Memories' `MemoryDetail.vue` with `MediaGrid.vue`, ADR 0161 decision 2): the chapters a
 * Memory holds, then its media as [Row]s in the grid's order ([MemoryMedia.order]), each tile the grid's tier
 * ([MemoryMedia.Item.gridBlob]) read when the platform asks for it ([tile]) — the core caches no bytes; decoding and the
 * decoded picture's cache are the platform's (ADR 0161 decision 1).
 *
 * **When it reads anew is the core's:** on each revision of the shell's lists ([Door.revisions]), and when a medium this
 * device uploaded into this node is in ([Door.uploaded], [MediaUploads]); nothing else re-reads it. A lightbox opened on it
 * ([lightbox]) follows each read. The details' uploaders are read once per gallery for every owner key it shows. While a
 * screen shows the page it runs [live] (the web runs this model too, ADR 0155 § The gallery model's move: core's [LivePoll] at the item lists'
 * cadence, a conditional read that reads the gallery anew only when the node's media moved, and one of the scope's tree
 * that reads the shell's lists — and so this page — anew only when the tree moved: a peer's change of the node's meta,
 * [Door.treeMoved]), ended when the page closes.
 *
 * **One page for a member and a link's guest** (share view = member view, inbox #401): what it offers is
 * [MemoryRights.of] who looks ([State.rights]) — an upload, a delete, a chapter made —, never a view of its own. A medium
 * deleted goes the way the rights say: a member's to the trash, out of the rows at once with its Undo offered for
 * [NodeHeaderModel.TRASH_UNDO_MS] ([trash], [undo]: restore is reached only from that Undo, as the web's); a guest's own one is a
 * purge, asked first and without Undo ([askPurge], [purge]).
 *
 * **Offline** (ADR 0140 decisions 5 and 7) the page shows the listing the offline store kept, [State.offline] saying as
 * of when; a tile it did not keep reads as none. It is read-only then: [State.rights] offers no write, and every write
 * is refused with one notice ([Msg.OFFLINE_READ_ONLY]). Back online it reads anew.
 *
 * **Its music** (ADR 0142 decisions 4–6 and 13, with [music]: the account's one player): the node's audio media are its
 * music, never rows — [State.music], listed and numbered as its Music view lists them ([MusicQueue.tracks]) —; the header's
 * music action plays or stops them ([HeaderAction.MUSIC], [toggleMusic]), a track's delete is a medium's ([trash]), and a video the
 * lightbox plays interrupts what plays ([Lightbox.videoPlaying]).
 *
 * Each app draws [state] (or [watch]); [close] when the page goes (a lightbox on it closes with it).
 */
class GalleryModel(
    override val node: NodeAt,
    private val door: Door,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    /** Where an original's save runs ([Lightbox.save]): not the page's own [scope], so a save outlives its page. */
    private val saves: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    /** Who looks: the apps open a gallery as a member today; a link's guest is a source, never another view. */
    access: MemoryRights.Access = MemoryRights.Access.Member(),
    /** The account's music player and how an untitled track is named; null: the page plays no music. */
    val music: PageMusic? = null,
    /** The tenant's search (ADR 0146 decision 8): what the page contributes and the request it takes; null: none. */
    private val search: Search? = null,
    /** The viewer's calendar for the filter's day chips (ADR 0149 decision 5): the platform's; ISO dates in UTC by default. */
    private val calendar: GalleryFilter.Calendar = GalleryFilter.Calendar.UTC,
    /** A clock in milliseconds for the live poll's catch-up gap (only its differences count). */
    private val now: () -> Long = monotonicMs(),
) : me.raddatz.veyq.mobile.navigation.PageIntake {
    /**
     * The tenant's search as a page meets it (ADR 0146 decision 8; the web's `contribution.ts` and `openRequest.ts`): the
     * page contributes its media as documents at no fetch of their own ([contributions]), and takes a request the search
     * left to open one of them in the lightbox ([requests]).
     */
    class Search(val requests: me.raddatz.veyq.mobile.search.OpenRequests, val contributions: me.raddatz.veyq.mobile.search.SearchContributions)

    /** What the page reads (`ShellModel.galleryModel` over a tenant, a test over its own). */
    interface Door {
        /** The node's gallery as listed now (`MemoryMedia.list`); null or a throw where it did not read. */
        suspend fun gallery(): MemoryMedia.Gallery?

        /** Every node of the node's space this device opens (a Memory's chapters are among them). */
        suspend fun scopeNodes(): List<NodeRef>

        /** The page shows the offline store's copy as of [at], or no longer (null): the shell's banner dates by it. */
        fun shownOffline(at: me.raddatz.veyq.mobile.session.OfflineAsOf?) {}

        /** [blob] of [item], whole (a tile, a lightbox's picture); null where it does not read. */
        suspend fun read(item: MemoryMedia.Item, blob: MemoryMedia.Blob): ByteArray?

        /** [item]'s original read at any offset (a video played); null where it does not open. */
        fun reader(item: MemoryMedia.Item): RangeReader?

        /** [item]'s original handed to [sink] a frame at a time; false where it did not open. */
        suspend fun stream(item: MemoryMedia.Item, sink: suspend (ByteArray) -> Unit): Boolean

        /** [item]'s heavy EXIF tier; null where none was sealed. */
        suspend fun exif(item: MemoryMedia.Item): MediaDetails.Exif?

        /** Who added each of [items], by owner key (`MediaDetails.uploaders`). */
        suspend fun uploaders(items: List<MemoryMedia.Item>): Map<String, MediaDetails.Uploader>

        /** The picked [sources] queued into this node ([MediaUploads.upload]); how many were. */
        fun upload(sources: List<UploadSource>): Int

        /**
         * The picked [sources] queued into this node, each medium handed to [filed] by id once it is in ([MediaUploads.upload]
         * with a filer: the Contributions view's upload into a sub-bucket, inbox #1065); how many were. Absent: none is
         * taken — a door that cannot file uploads nothing rather than leave the media in the primary unsaid.
         */
        fun upload(sources: List<UploadSource>, filed: suspend (mediaId: String) -> Unit): Int = 0

        /**
         * Whether a write here may go on as whoever writes: a member at once; a link's guest not named yet is asked its name
         * first, at the write, through the core's one naming flow (`GuestAccess.naming`, ADR 0154 decision 1) — false where it
         * declined.
         */
        suspend fun named(): Boolean = true

        /** Each revision of the shell's lists (its first value: the lists as they are when the page opens). */
        val revisions: Flow<Any?>

        /** The node ids a medium this device uploaded went into, each as it is in ([MediaUploads.uploaded]). */
        val uploaded: Flow<String>

        /**
         * Whether the node's media moved since the listing [since] (the conditional read, `listNodeMedia` with its revision
         * as `If-None-Match`: a `304` is no); a throw where the read failed. Absent: never (no live poll).
         */
        suspend fun moved(since: MemoryMedia.Gallery): Boolean = false

        /**
         * Whether the node's scope tree moved since it was read (a conditional `listNodes`, ADR 0081: a `304` is no) — the
         * node's meta among it: participants, date, place, banner —, the shell's lists read anew where it did, which this page
         * follows through [revisions] (inbox #953; the web's open node follows the same signal, `useLevelLive.ts`). A throw
         * where the read failed. Absent: never.
         */
        suspend fun treeMoved(): Boolean = false

        /** Medium [mediaId] to the node's trash (a member's delete). Absent: refused. */
        suspend fun trash(mediaId: String): Removal = Removal.FAILED

        /** Medium [mediaId] back from the trash (a member's Undo). Absent: refused. */
        suspend fun restore(mediaId: String): Removal = Removal.FAILED

        /** Whether [mediaId] is one this device sent under the guest's link identity (a guest's own set). Absent: none. */
        fun isOwn(mediaId: String): Boolean = false

        /** A guest's own medium [mediaId] purged for good; whether it went. Absent: refused. */
        suspend fun purge(mediaId: String): Boolean = false

        /** A chapter [name] made in this Memory. Absent: refused. */
        suspend fun createChapter(name: String): MemoryCreate.Made = MemoryCreate.Made(null, MemoryCreate.refused(null))

        /** Node [nodeId]'s cover picture as stored (core's `NodeCover`), or null where it has none. Absent: none. */
        suspend fun cover(nodeId: String): ByteArray? = null

        /** Whether the account reaches its server: false while it is offline. Absent: always. */
        val online: Flow<Boolean> get() = kotlinx.coroutines.flow.flowOf(true)

        /** The node's date and place as its tree holds them now (`MemoryFacts.of`); null where it does not read. Absent: none. */
        suspend fun facts(): me.raddatz.veyq.mobile.memories.place.MemoryFacts.Facts? = null

        /**
         * The settle over the node's [items] (`MemoryFacts.reconcile`: the `auto` range, then the `auto` place and its name);
         * whether it wrote. Absent: nothing.
         */
        suspend fun settle(items: List<MemoryMedia.Item>): Boolean = false

        /**
         * Photo [item]'s place name resolved once and sealed where [mayWrite] and no [slideshow] (`PhotoPlace.resolve`); the
         * name sealed, or null. Absent: none.
         */
        suspend fun placeName(item: MemoryMedia.Item, mayWrite: Boolean, slideshow: Boolean): String? = null

        /**
         * What this device is sending into the node now, in the order queued (`MediaUploads.tiles`): the grid's placeholder
         * tiles (ADR 0145 decision 3). Absent: none.
         */
        val uploading: Flow<List<UploadTile>> get() = kotlinx.coroutines.flow.flowOf(emptyList())

        /** The node is in a personal scope, which has no participants (ADR 0144 decision 1). Absent: not. */
        val personal: Boolean get() = false

        /** The scope's current members (`TenantSession.scopeMembers`); null where they did not read. Absent: none read. */
        suspend fun members(): List<me.raddatz.veyq.mobile.session.Person>? = null

        /** The node's participants set to [wanted], the editor having opened with [openedWith] (`Participants.set`). Absent: refused. */
        suspend fun setParticipants(wanted: List<String>, openedWith: List<String>): me.raddatz.veyq.mobile.memories.place.MemoryFacts.Outcome =
            me.raddatz.veyq.mobile.memories.place.MemoryFacts.Outcome.Refused(-1, null)

        /**
         * Whether a write made here offline is queued (ADR 0153 decision 3: `VeyqAccount.queues`): this device keeps the
         * account's store. Then, offline, an upload, a trash, a mark, a capture time and a chapter are queued through the
         * door's own writes (each queues where the account is offline), never refused. Absent: offline is read-only.
         */
        val queues: Boolean get() = false

        /** The picked [sources] queued into the node offline, each sealed at once (`QueuedMemories.media`); how many. Absent: none. */
        suspend fun queueMedia(sources: List<UploadSource>): Int = 0

        /** Medium [mediaId] marked or not ([marked]) offline (`QueuedMemories.mark`); whether it was queued. Absent: never. */
        suspend fun queueMark(mediaId: String, marked: Boolean): Boolean = false

        /**
         * What the outbox holds for this node (ADR 0153 decision 5, the overlay): the media whose trash waits — not shown —,
         * the marks set or taken away offline, the capture times set offline and the chapters made in it offline (#1040).
         * Absent: nothing.
         */
        suspend fun queuedHere(): QueuedHere = QueuedHere()

        /** Medium [item]'s capture time corrected to [overrideMs], or reset for null (`CaptureTime`). Absent: refused. */
        suspend fun captureTime(item: MemoryMedia.Item, overrideMs: Long?): CaptureTime.Outcome = CaptureTime.Outcome.Failed("refused")

        /**
         * Medium [item]'s override set to [overrideMs] exactly (its seconds kept), or removed for null, online only — one
         * write of a selection's shift ([SelectionShift]), never queued. Absent: refused.
         */
        suspend fun shiftCaptureTime(item: MemoryMedia.Item, overrideMs: Long?): CaptureTime.Outcome = CaptureTime.Outcome.Failed("refused")

        /** The picture the node's banner draws — an image, a video's poster — as stored (`Banner.picture`); null for none. Absent: none. */
        suspend fun bannerPicture(): ByteArray? = null

        /** The node's video banner read at any offset (`Banner.reader`); null for none. Absent: none. */
        suspend fun bannerReader(): me.raddatz.veyq.mobile.blob.RangeReader? = null

        /**
         * [picked] made the node's banner, the dialog having opened on [openedWith], an equal medium of [items] shared
         * (`BannerWrite.set`). Absent: refused.
         */
        suspend fun setBanner(
            openedWith: me.raddatz.veyq.mobile.memories.banner.Banner.Slots, picked: me.raddatz.veyq.mobile.memories.banner.BannerWrite.Picked,
            items: List<MemoryMedia.Item>, progress: (Double) -> Unit,
        ): me.raddatz.veyq.mobile.memories.banner.BannerWrite.Outcome = me.raddatz.veyq.mobile.memories.banner.BannerWrite.Outcome.Refused("refused")

        /** The node's banner removed, the dialog having opened on [openedWith] (`BannerWrite.remove`). Absent: refused. */
        /** The node's item marks (ADR 0149 decision 4: `ItemMarks.of`); null: none read here (a guest's, a test's). */
        fun marks(): Marks? = null

        /** [item] reported as an ITEM (`MediumReport.report`, ADR 0149 decision 6). */
        suspend fun report(item: MemoryMedia.Item, category: String, reason: String, contact: String): me.raddatz.veyq.mobile.session.NodeReport.Sent =
            throw IllegalStateException("report not offered")

        /** Whether the server takes reports at all (it publishes a moderation key). */
        suspend fun reportOffered(): Boolean = false

        /** The tenant's origin, under which its privacy notice is served (the report sheet's). */
        val origin: String get() = ""

        suspend fun removeBanner(openedWith: me.raddatz.veyq.mobile.memories.banner.Banner.Slots): me.raddatz.veyq.mobile.memories.banner.BannerWrite.Outcome =
            me.raddatz.veyq.mobile.memories.banner.BannerWrite.Outcome.Refused("refused")
    }

    /**
     * The node's item marks as the page reads and toggles them (ADR 0149 decision 4): core's [ItemMarks] over the tenant, a
     * test's own. A port, not the class, so a page whose door reads none (a guest's, the web's — whose marks are still its
     * own, inbox #1340) reaches no session, no API client and no serializer through it (ADR 0155 § The gallery model's move, D2).
     */
    interface Marks {
        /** A personal scope: no count is shown. */
        val personal: Boolean

        /** How many members marked [mediaId]; null in a personal scope. */
        fun count(mediaId: String): Int?

        /** Whether the caller's own set holds [mediaId]. */
        fun markedByMe(mediaId: String): Boolean

        /** Every medium anyone marked (the filter's *everyone*). */
        fun markedByAnyone(): Set<String>

        /** The caller's own marks (the filter's *mine*). */
        fun mine(): Set<String>

        /** Every member's set read, [overlay] (the marks queued offline) laid over the own set; false where it did not read. */
        suspend fun load(overlay: suspend () -> Map<String, Boolean> = { emptyMap() }): Boolean

        /** The caller's mark on [mediaId] flipped, [flipped] called, then written; put back where it did not land. */
        suspend fun toggle(mediaId: String, flipped: () -> Unit = {}): ItemMarks.Toggled

        /** The caller's own set as shown holding [mediaId] or not: a mark made offline, waiting to be sent. */
        fun setLocal(mediaId: String, marked: Boolean)
    }

    /** What a trash or a restore of a medium came to (`deleteMedia`, `restoreMedia`). */
    /**
     * What the outbox holds for a gallery's node ([Door.queuedHere]): media whose trash waits, marks set offline, each
     * capture time set offline by medium ([times]: the correction, null where it goes back to the derived time), and the
     * chapters made in it offline ([chapters]: what each says under its name, *Waiting to send* or why it is held).
     */
    class QueuedHere(
        val trashed: Set<String> = emptySet(),
        val marks: Map<String, Boolean> = emptyMap(),
        val times: Map<String, Long?> = emptyMap(),
        val chapters: Map<String, Notice> = emptyMap(),
    )

    enum class Removal {
        DONE,
        /** Already gone from this node, or no access (`404`). */
        GONE,
        /** The space is being deleted (`409`). */
        SCOPE_DELETING,
        /** The operator blocked it: deleted, never restored (`451`). */
        BLOCKED,
        FAILED,
    }

    /** One medium as the page shows it. */
    class Row internal constructor(@PlatformApi @HiddenFromObjC val item: MemoryMedia.Item) {
        val mediaId: String get() = item.mediaId
        /** The original's sealed name (a claim). */
        val name: String? get() = item.name
        /** The original's sealed type (a claim; a player is handed it). */
        val type: String? get() = item.type
        val isVideo: Boolean get() = item.isVideo
        /** The operator blocked it: no bytes are served, the lightbox says [said]. */
        val blocked: Boolean get() = item.blocked
        /** The blob the grid draws ([tile] reads it; a platform's cache keys by it); null: the grid shows an icon. */
        val tile: String? get() = item.gridBlob?.blobId?.takeIf { !item.blocked }
        /** The blob the lightbox shows ([Lightbox.picture] reads it); null for a video without a poster and a blocked one. */
        val picture: String? get() = item.lightboxBlob.blobId.takeIf { item.hasPicture && !item.blocked }
        /** The effective capture time (epoch ms), the platform formats it; null where none is known. */
        val capturedAt: Long? get() = item.meta?.effectiveCapturedAt
        val width: Int? get() = item.meta?.width
        val height: Int? get() = item.meta?.height
        /** Its tile's aspect in the justified grid ([MediaGridLayout.displayAspect] of its sealed dimensions). */
        val aspect: Double get() = MediaGridLayout.displayAspect(width, height)
        /** What the lightbox says in its picture's place: a blocked medium's words; null otherwise. */
        val said: Msg? get() = if (item.blocked) Msg.MEMORY_BLOCKED else null
    }

    data class State(
        /** The media in the grid's order; null while the first read runs. */
        val rows: List<Row>? = null,
        /** A Memory's chapters (none for a chapter); one made offline among them ([chapterSaid]). */
        val chapters: List<NodeRef> = emptyList(),
        /**
         * The [chapters] made offline and not sent yet, by id (ADR 0153 decision 5, #1040): what each says under its name —
         * *Waiting to send*, or why it is held. Such a chapter opens as its own page, empty but for what waits to go into it.
         */
        val chapterSaid: Map<String, Notice> = emptyMap(),
        /** The gallery did not read (the last read stays shown); [failure] says why. */
        val failed: Boolean = false,
        /** What the page offers whoever looks ([MemoryRights.of]); an action shows only where it says yes. */
        val rights: MemoryRights.Rights = MemoryRights.NONE,
        /** While a trashed medium's Undo is offered, what it says ("Moved to trash"); null once its window passed. */
        val undo: Notice? = null,
        /** A guest's own medium whose purge is asked ([purge] does it, [cancelAsk] does not). */
        val purging: String? = null,
        /** What the last delete or Undo left to say (a restore refused, a purge failed); null once seen ([seen]). */
        val said: Notice? = null,
        /** Shown from the offline store, read-only, its content as of when (ADR 0140 decision 5); null online. */
        val offline: me.raddatz.veyq.mobile.session.OfflineAsOf? = null,
        /** The node's music: its audio media, sorted and numbered as its Music view lists them (a blocked one included). */
        val music: List<MusicTrack> = emptyList(),
        /** This node's music is the player's queue now (playing or paused): the header offers its stop. */
        val musicHere: Boolean = false,
        /** The node's GPX tracks (its Map view's, ADR 0143 D8; a blocked one included), as listed. */
        val tracks: List<MemoryMedia.Item> = emptyList(),
        /** The node's date and place as sealed (the header's facts line, ADR 0143 D5); null before they read. */
        val facts: me.raddatz.veyq.mobile.memories.place.MemoryFacts.Facts? = null,
        /**
         * The header's people line (ADR 0144 decision 1): where the participants are shown — a member's, on a Memory, not
         * in a personal scope, offline too (ADR 0144 decision 7) — and somebody is listed or whoever looks may add someone; null otherwise.
         */
        val people: Participants.Line? = null,
        /**
         * A member's delete of the banner's picture asked first (ADR 0144 decision 5, A2): the medium whose original's
         * digest is the banner's; [trashBannerPicture] answers, [cancelAsk] declines.
         */
        val bannerPicture: String? = null,
        /**
         * The photos and videos this device is sending into the node, as placeholder tiles before [rows] (ADR 0145
         * decision 3): one whose medium [rows] lists gave way to it.
         */
        val uploading: List<UploadTile> = emptyList(),
        /**
         * A medium the search asked this page to open (ADR 0146 decision 8): its lightbox is open on it ([openLightbox]); the
         * platform shows it and says [searchOpenedSeen].
         */
        val searchOpened: String? = null,
        /**
         * Each medium's mark as the tile's badge shows it (ADR 0149 decision 4): how many marked it (null: a personal scope,
         * no count) and whether the caller did; a medium nobody marked is absent.
         */
        val marks: Map<String, Mark> = emptyMap(),
        /** The caller's own set read: the mark may be toggled (ADR 0077); false before, or where it did not read. */
        val marksLoaded: Boolean = false,
        /** The page's filter (ADR 0149 decision 5): stored nowhere, gone with the page. */
        val filter: GalleryFilter.State = GalleryFilter.State(),
        /**
         * Who added the gallery's media as read for the filter's *added by* chip (inbox #1356, [GalleryModel.contributors]): the
         * details' uploaders by owner key; null until the filter first asked.
         */
        val uploaders: Map<String, MediaDetails.Uploader>? = null,
        /** Shown offline where writes made here are queued (ADR 0153): marks, uploads, trashes and capture times are offered. */
        val queues: Boolean = false,
        /** What the last mark toggle said (too many, not saved); null once seen ([seen]). */
        val markSaid: Notice? = null,
        /** The grid's direction (the web's sort toggle, [sort]): oldest first, else newest first — an undated medium last either way. */
        val oldestFirst: Boolean = false,
        /** The filter's predicate over a medium id, as the filter, the marks and the rows last made it; null: nothing narrows. */
        internal val keep: ((String) -> Boolean)? = null,
        /**
         * How many media each marks' mode shows ([GalleryFilter.counts]), made with [keep]; null before the rows are listed and
         * where the mode is not offered ([marksModeOffered]).
         */
        val counts: GalleryFilter.Counts? = null,
    ) {
        /** The rows the grid and the lightbox page: [rows] narrowed by the filter (ADR 0149 decision 5). */
        val shown: List<Row>? get() = rows?.let { r -> keep?.let { k -> r.filter { k(it.mediaId) } } ?: r }

        /** Whether a mark is offered here: the right, online (nothing is marked offline, ADR 0140 decision 7). */
        val marking: Boolean get() = rights.mark && (offline == null || queues)
        /** The banner above the header (ADR 0144 decision 4) as sealed: what it shows; null for none (no frame drawn). */
        val banner: me.raddatz.veyq.mobile.memories.banner.Banner.Shown? get() = me.raddatz.veyq.mobile.memories.banner.Banner.shown(facts?.banner)

        /** Whether the banner's dialog is offered: the right, online (nothing is edited offline, ADR 0140 decision 7). */
        val editsBanner: Boolean get() = rights.setBanner && offline == null

        /** The `auto` range the node's media give now (the date editor's preview, and the header's before one is sealed). */
        val autoRange: me.raddatz.veyq.mobile.memories.place.MemoryDate
            get() = me.raddatz.veyq.mobile.memories.place.MemoryDate.autoRange(rows.orEmpty().map { it.item })

        /** The date the header shows: a manual one as sealed, else the sealed `auto` range, else the live one. */
        val date: me.raddatz.veyq.mobile.memories.place.MemoryDate
            get() = me.raddatz.veyq.mobile.memories.place.MemoryDate.effective(facts?.date, autoRange)

        /** Whether the date and the place may be edited here (their editors, ADR 0143 D5): the meta writable by whoever looks, online. */
        val editsFacts: Boolean get() = rights.editMeta && offline == null

        /** Every photo's GPS point (the place editor's dots and the Map view's). */
        val gpsPoints: List<me.raddatz.veyq.mobile.map.LatLng>
            get() = me.raddatz.veyq.mobile.memories.place.MemoryLocation.gpsPoints(rows.orEmpty().map { it.item })

        val count: Int get() = rows?.size ?: 0

        /** Whether the node has music that plays: a track the operator did not block. */
        val hasMusic: Boolean get() = music.any { !it.blocked }

        /**
         * What the page says where the gallery did not read ([failed]): offline, that the store does not hold it (a node
         * not kept offline, or its listing cleared) — not a failed load; online, that the load failed. Null where it read.
         */
        val failure: Msg? get() = when {
            !failed -> null
            offline != null -> Msg.OFFLINE_NOT_KEPT
            else -> Msg.MEMORY_GALLERY_FAILED
        }
    }

    /** A medium's badge: how many marked it (null: no count, a personal scope) and whether the caller did. */
    data class Mark(val count: Int?, val mine: Boolean)

    /** What whoever looks may do here online; offline the page offers none of its writes ([State.rights]). */
    private val granted = MemoryRights.of(access, node.kind)

    private val _state = MutableStateFlow(State(rights = granted))
    val state: StateFlow<State> = _state.asStateFlow()
    val current: State get() = _state.value

    /** The page's rights (who looks, on this node). */
    val rights: MemoryRights.Rights get() = current.rights

    /**
     * The page's own header actions, joining core's where the kind's order puts them (`AppKinds.headerOrder`): adding
     * photos and videos where the rights let whoever looks upload, the music where it has some, the media trash where
     * whoever looks may read it, online ([trashOffered]), the banner where it may be added or changed (the web's
     * `MemoryDetail` header: `upload`, `music`, `banner`; its *Trash* tab). Each is an entry of the header's plan every
     * platform draws (ADR 0154 decision 2); none is the page body's.
     */
    val headerActions: List<HeaderAction> get() = listOfNotNull(
        HeaderAction.UPLOAD.takeIf { rights.upload },
        // offline too: a pinned node's music plays (ADR 0142 decision 12)
        HeaderAction.MUSIC.takeIf { music != null && (current.hasMusic || current.musicHere) },
        HeaderAction.TRASH.takeIf { trashOffered },
        HeaderAction.BANNER.takeIf { current.editsBanner },
    )

    /**
     * Whether the node's media trash is offered (ADR 0163 decisions 2 and 3, `ShellModel.mediaTrash`): the rights hold it
     * — a member's, not a TV's —, online (the trash is read from the server alone, never kept).
     */
    val trashOffered: Boolean get() = rights.mediaTrash && current.offline == null

    /**
     * What a medium's tile offers beside opening it (ADR 0154 decision 2; the web's `MediaGrid` tile: open, the mark toggle
     * where the rights allow, and on a link guest's own upload its delete — `MemoryDetail.vue`'s overlay, `isOwnMedia`): its
     * mark, once the caller's own set is read; the delete where the rights delete the guest's own media only and this one is
     * its own ([deletes]; a member deletes from the medium's own view, not from a tile). A platform draws it through its own
     * gesture (a context menu, a long press); a Mac's *Open in New Window* is the platform's, beside it.
     */
    fun tileActions(row: Row): List<TileAction> = listOfNotNull(
        TileAction.MARK.takeIf { current.marking && current.marksLoaded && !row.blocked },
        TileAction.DELETE.takeIf { rights.deleteMedia == MemoryRights.DeleteMedia.OWN && deletes(row.mediaId) },
    )

    /** What the page's own New makes here ([MemoryCreate.offered] on this node, where the rights allow): a chapter on a Memory. */
    val creates: List<String> get() = MemoryCreate.offered(node.kind).filter { it == MemoryCreate.CHAPTER && rights.createChapter }

    /**
     * An own header action's words ([headerActions]: adding photos and videos, the music's play or stop, the trash, the
     * banner's add or change); null for one this page does not offer.
     */
    fun label(id: HeaderAction): Msg? = when (id) {
        HeaderAction.UPLOAD -> Msg.MEMORY_ADD
        HeaderAction.MUSIC -> if (current.musicHere) Msg.MUSIC_STOP else Msg.MUSIC_PLAY
        HeaderAction.BANNER -> if (current.banner != null) Msg.MEMORY_BANNER_CHANGE else Msg.MEMORY_BANNER_ADD
        HeaderAction.TRASH -> Msg.TRASH_TITLE
        HeaderAction.FAVORITE, HeaderAction.SHARE, HeaderAction.RENAME, HeaderAction.MOVE, HeaderAction.COPY, HeaderAction.COVER,
        HeaderAction.DOWNLOAD, HeaderAction.OFFLINE, HeaderAction.REPORT, HeaderAction.DELETE, HeaderAction.REPLACE,
        HeaderAction.SEND, HeaderAction.OPEN_OWN_PAGE, HeaderAction.REPORT_SHARED -> null
    }

    // ---- the music ----

    /** The header's music action: this node's music stopped where it is the player's queue, else started. */
    fun toggleMusic() {
        val m = music ?: return
        if (current.musicHere) m.player.stop() else playMusic()
    }

    /**
     * The node's music played (ADR 0135 decision 6): [startId] first, then the rest shuffled; null shuffled from the start.
     * A snapshot of the tracks listed now (one added later plays from the next start); nothing where none plays.
     */
    fun playMusic(startId: String? = null) {
        val m = music ?: return
        val tracks = current.music
        if (tracks.none { !it.blocked }) return
        m.player.play(MusicQueue.queue(node, tracks, m.untitled, { item -> door.reader(item)?.let { MusicQueue.source(item, it) } }, startId))
    }

    /** The player's queue key of this node's music. */
    val musicKey: String get() = MusicQueue.key(node.scopeId, node.nodeId)

    /** A music track of the node, by its medium id. */
    internal fun track(mediaId: String): MusicTrack? = current.music.firstOrNull { it.mediaId == mediaId }

    /**
     * Whether medium [mediaId] offers its delete to whoever looks ([trash]): every one a member's (to the trash), a guest's
     * own one only (a purge); none where the rights delete nothing or it is not shown.
     */
    fun deletes(mediaId: String): Boolean = known(mediaId) && when (rights.deleteMedia) {
        MemoryRights.DeleteMedia.ANY -> true
        MemoryRights.DeleteMedia.OWN -> door.isOwn(mediaId)
        MemoryRights.DeleteMedia.NONE -> false
    }

    /**
     * Chapter [nodeId]'s cover picture as stored, for its row (the platform decodes it), where it is one of this Memory's
     * chapters ([State.chapters]); null where it is not, has no cover or did not read.
     */
    suspend fun chapterCover(nodeId: String): ByteArray? {
        if (current.chapters.none { it.nodeId == nodeId }) return null
        return runCatching { door.cover(nodeId) }.getOrNull()
    }

    class Watch internal constructor(private val job: Job) {
        fun stop() = job.cancel()
    }

    /** Calls [listener] with the state now and with each change after (on a background thread). */
    fun watch(listener: (State) -> Unit): Watch = Watch(scope.launch { state.collect { listener(it) } })

    private val reading = Mutex()

    /** The scope's current members as last read (the people line's names, the picker's candidates); null: not read. */
    private var members: List<me.raddatz.veyq.mobile.session.Person>? = null

    /** What the door last said is on its way here (the placeholders before the listing drops those in). */
    private val queuedNow = MutableStateFlow<List<UploadTile>>(emptyList())
    private val queued: List<UploadTile> get() = queuedNow.value

    /** When the last listing the server answered was read (epoch ms, [now]'s own clock is no wall clock). */
    private var listedAt: Long? = null

    /** [this] offline as of [at] (read-only), or online again (null). */
    private fun State.offline(at: me.raddatz.veyq.mobile.session.OfflineAsOf?): State =
        copy(offline = at, rights = if (at == null || door.queues) granted else readOnly(granted), queues = at != null && door.queues)

    /**
     * The online rights less every write: what the page offers offline where nothing is queued (ADR 0140 decision 7). Where
     * writes are queued (ADR 0153) the rights stay, and each write that never queues (the banner, the facts, the
     * participants, a purge, an undo) refuses offline by its own check.
     */
    private fun readOnly(r: MemoryRights.Rights) = r.copy(
        upload = false, deleteMedia = MemoryRights.DeleteMedia.NONE, createMemory = false, createChapter = false, editMeta = false,
    )

    /** The notice every write offline is refused with. */
    private val readOnlyNotice get() = Notice(Msg.OFFLINE_READ_ONLY)

    /**
     * The grid's direction turned ([State.oldestFirst]; the web's newest/oldest toggle): the rows put in it
     * at once, no read; every read after orders in it ([MemoryMedia.order]).
     */
    fun sort(oldestFirst: Boolean) = _state.update { s ->
        if (s.oldestFirst == oldestFirst) return@update s
        s.copy(
            oldestFirst = oldestFirst,
            rows = s.rows?.let { r -> MemoryMedia.order(r.map { it.item }, oldestFirst).map(::Row) },
        ).refiltered()
    }

    /** The gallery read anew (a pull to refresh). */
    fun reload() {
        scope.launch { read() }
    }

    /**
     * The gallery read anew on its own scope, returning once its rows hold that listing (or the read failed): what a write
     * that moved the rows awaits before it reads what follows them — a curation's buckets (`Contributions`, inbox #990).
     */
    suspend fun readAnew() {
        scope.launch { read() }.join()
    }

    /** Every medium id the rows list (a placeholder whose medium is among them gives way). */
    private val State.listedIds: Set<String> get() = rows.orEmpty().mapTo(HashSet()) { it.mediaId }

    /** The last listing that read: what the live poll asks whether the media moved since. */
    private var listed: MemoryMedia.Gallery? = null

    /** Media trashed here whose listing may still name them (a read racing the trash): kept out of the rows. */
    private val pending = HashSet<String>()

    private suspend fun read() = reading.withLock {
        val listing = runCatching { door.gallery() }.getOrNull()
        val here = runCatching { door.queuedHere() }.getOrDefault(QueuedHere())
        val hidden = here.trashed
        // the grid's order is the model's, in the page's direction ([sort]); a capture time set offline shows in place: the
        // medium in the grid's order its new time gives it (#1040)
        val timed = listing?.items?.map { i -> if (i.mediaId in here.times) MemoryMedia.withCaptureTime(i, here.times[i.mediaId]) else i }
        val read = listing?.let { g -> MemoryMedia.Gallery(MemoryMedia.order(timed!!, current.oldestFirst), g.mediaRevision, g.deleteRevision, g.offline) }
        val chapters = if (node.kind == MEMORY) {
            runCatching { MediaDetails.chapters(node.kind, node.nodeId, door.scopeNodes()) }.getOrNull()
        } else {
            emptyList()
        }
        val facts = runCatching { door.facts() }.getOrNull()
        if (read != null) {
            listed = listing
            if (read.offline == null) listedAt = wallClock()
            // a trashed one the listing no longer names is settled
            pending.retainAll(read.items.map { it.mediaId }.toSet())
        }
        _state.update { prior ->
            val s = if (read != null) prior.offline(read.offline) else prior
            val withFacts = (if (chapters != null) s.copy(chapters = chapters, chapterSaid = here.chapters.filterKeys { id -> chapters.any { it.nodeId == id } }) else s)
                .let { if (facts != null) it.copy(facts = facts) else it }
            if (read == null) withFacts.copy(failed = true)
            // a photo view's media only: a track and a music track are another view's (GalleryMedium, ADR 0135 decision 2)
            else withFacts.copy(
                rows = read.items.filter { it.mediaId !in pending && it.mediaId !in hidden && GalleryMedium.shows(it.type, it.name) }.map(::Row),
                // the music and the tracks as the door listed them: each view orders its own (the grid's order is the rows')
                music = MusicQueue.tracks(timed!!.filter { it.mediaId !in pending && it.mediaId !in hidden }),
                tracks = timed.filter { it.mediaId !in pending && it.mediaId !in hidden && it.isTrack },
                failed = false,
            ).let { it.copy(uploading = UploadTile.shown(queued, it.listedIds)) }.refiltered()
        }
        if (read != null) {
            searched(settled = true)
            // the marks with each listing (a kept read: offline as last read), the badges and the filter after them
            scope.launch { readMarks() }
        }
        // the Memory opening is a settle point (the self-heal): once, on its first listing the server answered
        if (read != null && read.offline == null && !openedSettle) {
            openedSettle = true
            scope.launch { settle() }
        }
    }

    // ---- the item marks and the filter (ADR 0149 decisions 4 and 5) ----

    /** The node's marks, made once ([Door.marks]); null where none are read here. */
    private val itemMarks: Marks? by lazy { if (granted.mark) door.marks() else null }

    /** The filter's facts of the rows they were made of, made at the first narrowing and again for other rows. */
    private var filterFacts: Pair<List<Row>?, GalleryFilter.Facts>? = null

    private fun factsOf(rows: List<Row>?): GalleryFilter.Facts =
        filterFacts?.takeIf { it.first === rows }?.second
            ?: GalleryFilter.Facts.of(rows.orEmpty().map { it.item }, calendar.dayOf, calendar.label).also { filterFacts = rows to it }

    private fun factsNow(): GalleryFilter.Facts = factsOf(current.rows)

    /**
     * Every member's marks read (with the gallery's first read and its live poll's), the marks set offline and not sent
     * yet shown as the person set them; the badges and the filter follow. The outbox is read after the listing, inside
     * [ItemMarks.load] — never a copy taken before it: a mark queued while the read was in flight stands (inbox #1100).
     */
    suspend fun readMarks() {
        val m = itemMarks ?: return
        val ok = runCatching { m.load { runCatching { door.queuedHere().marks }.getOrDefault(emptyMap()) } }.getOrDefault(false)
        _state.update { it.copy(marksLoaded = ok || it.marksLoaded) }
        refilter()
    }

    /** The badges and the predicate made anew from the marks, the filter and the rows as they stand. */
    private fun refilter() = _state.update { it.refiltered() }

    /**
     * [this] with its badges, predicate and numbers made anew: one state, so no host ever sees a filter without its rows.
     * Every update that changes [State.rows] ends in it, else the numbers count what the grid no longer shows.
     */
    private fun State.refiltered(): State {
        val m = itemMarks
        return let { s ->
            val ids = s.rows.orEmpty().map { it.mediaId }
            val badges = if (m == null) emptyMap() else ids.mapNotNull { id ->
                val mine = m.markedByMe(id)
                val count = m.count(id)
                if (mine || (count ?: 0) > 0) id to Mark(count, mine) else null
            }.toMap()
            val keep = if (s.filter.narrows && s.rights.filterFacts) GalleryFilter.predicate(s.filter, { factsOf(s.rows) }, m, m?.personal != false) else null
            // the facts are asked for by a chip or the text only: an unfiltered gallery builds none for its numbers
            val counts = if (s.rows == null || !s.rights.filterFacts || !s.marksModeOffered) null
            else GalleryFilter.counts(ids, s.filter, { factsOf(s.rows) }, m.takeIf { s.marksLoaded })
            s.copy(marks = badges, keep = keep, counts = counts)
        }
    }

    /**
     * The caller's mark on [mediaId] flipped (the lightbox's heart, a tile's menu), shown before the server answered; refused
     * before the own set was read. What did not land is put back and said ([State.markSaid]).
     */
    suspend fun toggleMark(mediaId: String): Notice? {
        val m = itemMarks ?: return null
        if (!current.marking || !current.marksLoaded) return null
        if (current.offline != null) {
            // offline the mark is queued (ADR 0153) and shown as set at once
            val marked = !m.markedByMe(mediaId)
            if (!runCatching { door.queueMark(mediaId, marked) }.getOrDefault(false)) return readOnlyNotice
            m.setLocal(mediaId, marked)
            refilter()
            return null
        }
        val out = try {
            m.toggle(mediaId, ::refilter)
        } finally {
            refilter() // a mark put back, a cancelled write's too
        }
        out.notice?.let { said -> _state.update { it.copy(markSaid = said) } }
        return out.notice
    }

    /** The filter changed to [filter] (its text, a chip added or taken, the marks' mode, cleared); the grid narrows at once. */
    fun filter(filter: GalleryFilter.State) = _state.update { it.copy(filter = filter).refiltered() }

    /**
     * The chips offered for the filter's text ([photo], [video]: the kinds' words; [contributors]: [contributors]' names as the
     * platform writes them), none already chosen.
     */
    fun suggestions(photo: String, video: String, contributors: Map<String, String>): List<Pair<GalleryFilter.Chip, String>> =
        if (!current.rights.filterFacts) emptyList() else GalleryFilter.suggest(current.filter.text, current.filter.chips, factsNow(), photo, video, contributors)

    /** The chips offered for the filter's text without who added them (a host that draws no *added by* chip yet). */
    fun suggestions(photo: String, video: String): List<Pair<GalleryFilter.Chip, String>> = suggestions(photo, video, emptyMap())

    /** The owner keys the filter has asked the uploaders of: each once, so a key that does not read is not asked on every draw. */
    private val filterAsked = HashSet<String>()

    /**
     * Who added the gallery's media, for the filter's *added by* chip (inbox #1356): each owner key named as the
     * *Contributions* tab names it ([GalleryFilter.contributorName]) — empty where the filter is not offered, where one
     * contributor or none added them all (one narrows nothing), and until the uploaders are read: asking reads them once
     * (the lightbox's read, [Door.uploaders], one request for every key not read yet), and [State.uploaders] changes then.
     */
    fun contributors(): Map<String, Piece> {
        if (!current.rights.filterFacts) return emptyMap()
        val keys = factsNow().contributors
        if (keys.size < 2) return emptyMap()
        val fresh = keys.filter { it !in filterAsked }
        if (fresh.isNotEmpty()) {
            filterAsked += fresh
            scope.launch {
                val read = details.withLock { readUploaders(); HashMap(uploaders) }
                _state.update { it.copy(uploaders = read) }
            }
        }
        val named = current.uploaders ?: return emptyMap()
        return keys.associateWith { GalleryFilter.contributorName(it, named[it]) }
    }

    /** Whether the marks' mode is offered (a member's, not in a personal scope, E4). */
    val marksModeOffered: Boolean get() = current.marksModeOffered

    private val State.marksModeOffered: Boolean get() = rights.mark && itemMarks?.personal == false

    /** What [State.markSaid] said was seen. */
    fun markSeen() = _state.update { it.copy(markSaid = null) }

    /**
     * Whether a medium's report is offered here: the server whoever looks reports to takes reports — the tenant's for a
     * member, the link's own instance for a viewing guest (#1033).
     */
    suspend fun reportOffered(): Boolean = runCatching { door.reportOffered() }.getOrDefault(false)

    /** Medium [mediaId]'s report (an ITEM) in the one report sheet, whole only; null where not offered (the server takes none). */
    suspend fun reportSheet(mediaId: String): me.raddatz.veyq.mobile.navigation.ReportSheet? {
        val row = row(mediaId) ?: return null
        if (!runCatching { door.reportOffered() }.getOrDefault(false)) return null
        return me.raddatz.veyq.mobile.navigation.ReportSheet(node, object : me.raddatz.veyq.mobile.navigation.ReportSheet.Door {
            override val origin get() = door.origin
            override suspend fun send(scope: me.raddatz.veyq.mobile.session.NodeReport.Scope, category: String, reason: String, contact: String) =
                door.report(row.item, category, reason, contact)
        }, offersName = false)
    }

    // ---- the search (ADR 0146 decision 8) ----

    /**
     * After a read: the page's media contributed to the search (its photos and videos, a blocked one left out), and a request
     * the search left for one of them taken — the lightbox opened on it; one this page cannot answer once [settled] dropped.
     */
    private fun searched(settled: Boolean) {
        val s = search ?: return
        val rows = current.rows ?: return
        s.contributions.contribute(
            me.raddatz.veyq.mobile.search.SearchContributions.Contribution(node.scopeId, node.nodeId, rows.filter { !it.blocked }.mapNotNull { row ->
                val i = row.item
                MemoriesSearch.mediumDocument(i.mediaId, node.nodeId, i.metaRevision, i.original.blobId, i.meta, i.type, i.name) { "" }?.let {
                    // unnamed: the search names it by its word
                    me.raddatz.veyq.mobile.search.ContributedDocument(it.kind, it.id, it.revision, it.name, it.facets, it.icon)
                }
            }),
        )
        takeRequest(settled)
    }

    private fun takeRequest(settled: Boolean) {
        val s = search ?: return
        val rows = current.rows ?: return
        val id = s.requests.take(node.scopeId, node.nodeId, { want -> rows.any { it.mediaId == want && !it.blocked } }, settled) ?: return
        lightboxOn(id)
        _state.update { it.copy(searchOpened = id) }
    }

    /** The platform showed the lightbox [State.searchOpened] asked for. */
    fun searchOpenedSeen() = _state.update { it.copy(searchOpened = null) }

    // ---- the settle (ADR 0143 D5): the `auto` range and place kept current ----

    private var openedSettle = false
    private val settling = Mutex()

    /**
     * The settle at the page's settle points — its opening, a medium's trash and a live poll that found the media moved (an
     * upload batch settles in [MediaUploads]):
     * the `auto` range and the `auto` place re-derived from the media listed now and re-sealed only where they changed,
     * where whoever looks may edit the meta and online; one at a time. The facts line reads anew when it wrote.
     */
    private suspend fun settle() = settling.withLock {
        if (!current.rights.editMeta || current.offline != null) return@withLock
        val items = listed?.items?.filter { it.mediaId !in pending } ?: return@withLock
        if (runCatching { door.settle(items) }.getOrDefault(false)) {
            runCatching { door.facts() }.getOrNull()?.let { f -> _state.update { it.copy(facts = f) } }
        }
    }

    // ---- the participants (ADR 0144 decision 1) ----

    /**
     * Whether the participants are shown here: a member's right on a Memory, not a personal scope — offline too, named from
     * the kept member list (ADR 0144 decision 7); offline the rights edit nothing, so the line offers no edit.
     */
    private val showsParticipants: Boolean get() = current.rights.participants && !door.personal

    /** The people line drawn anew: the members read once where somebody is to be named. */
    private suspend fun people() {
        if (!showsParticipants) return _state.update { it.copy(people = null) }
        val ids = current.facts?.participants.orEmpty()
        if (members == null && ids.isNotEmpty()) members = runCatching { door.members() }.getOrNull()
        _state.update { it.copy(people = Participants.line(ids, members, it.rights.editMeta)) }
    }

    /**
     * The participants picker over the scope's current members, where they are shown and whoever looks may edit the
     * node's meta (online); null otherwise. Its save has the header's line follow.
     */
    fun participantsPicker(): ParticipantsPicker? {
        if (!showsParticipants || !current.rights.editMeta) return null
        return ParticipantsPicker(
            current.facts?.participants.orEmpty(),
            members = { door.members()?.also { members = it } },
        ) { wanted, openedWith -> door.setParticipants(wanted, openedWith).also { factsChanged() } }
    }

    // ---- the banner (ADR 0144 decisions 4 and 5) ----

    /** The banner's picture (an image, a video's poster) as stored; null for none or one that does not read. */
    suspend fun bannerPicture(): ByteArray? = if (current.banner == null) null else runCatching { door.bannerPicture() }.getOrNull()

    /** The video banner's bytes for its player (a tap plays it); null for an image or none. */
    suspend fun bannerReader(): me.raddatz.veyq.mobile.blob.RangeReader? =
        if (current.banner?.medium != me.raddatz.veyq.mobile.memories.banner.Banner.Medium.VIDEO) null else runCatching { door.bannerReader() }.getOrNull()

    /**
     * The banner's dialog over the platform's [pictures], where whoever looks may set the banner and online; null otherwise.
     * It opens on the banner as the page holds it (a peer's change meanwhile is its stale), shares an equal gallery medium's
     * object, and its save or removal has the page's banner follow.
     */
    fun bannerEditor(pictures: me.raddatz.veyq.mobile.memories.banner.BannerWrite.Pictures): me.raddatz.veyq.mobile.memories.banner.BannerEditor? {
        if (!current.editsBanner) return null
        var openedWith = current.facts?.bannerSlots ?: me.raddatz.veyq.mobile.memories.banner.Banner.Slots.NONE
        // a peer's change said (stale): the page and the dialog follow the peer's banner, so Save again writes over it, as
        // the web's dialog does (its save takes the page's node, which the conflict updated)
        suspend fun follow(out: me.raddatz.veyq.mobile.memories.banner.BannerWrite.Outcome) {
            if (out != me.raddatz.veyq.mobile.memories.banner.BannerWrite.Outcome.Stale) return factsChanged()
            val f = runCatching { door.facts() }.getOrNull() ?: return
            _state.update { it.copy(facts = f) }
            openedWith = f.bannerSlots ?: me.raddatz.veyq.mobile.memories.banner.Banner.Slots.NONE
        }
        return me.raddatz.veyq.mobile.memories.banner.BannerEditor(
            openedWith.blobId != null, pictures,
            write = { picked, progress -> door.setBanner(openedWith, picked, listed?.items.orEmpty(), progress).also { follow(it) } },
            removeBanner = { door.removeBanner(openedWith).also { follow(it) } },
        )
    }

    // ---- a medium's capture time (ADR 0144 decision 3) ----

    /**
     * Medium [mediaId]'s capture-time editor, where whoever looks may write its meta and online; null otherwise (or where
     * the medium is not in the gallery). Each save has the gallery read anew, so it re-orders by the effective time.
     */
    fun captureTimeEditor(mediaId: String): CaptureTimeEditor? {
        if (!current.rights.editMeta || (current.offline != null && !current.queues)) return null
        val item = row(mediaId)?.item ?: return null
        return CaptureTimeEditor(item.meta?.capturedAt, item.meta?.capturedAtOverride) { overrideMs ->
            runCatching { door.captureTime(item, overrideMs) }.getOrElse { CaptureTime.Outcome.Failed("failed") }.also { reload() }
        }
    }

    /**
     * The capture-time shift of the selected [mediaIds] (uc.memory.buckets § Correct a selection's capture time), where
     * whoever looks may write the meta and online, two or more of them are in the gallery and one has a capture time;
     * null otherwise. Its anchor is the first of [mediaIds] (in the order they were selected) with a capture time, and
     * every medium is taken as the rows hold it now: each write states that revision, so a peer's change meanwhile is
     * refused, never shifted from the peer's value. Its run has the gallery read anew once.
     */
    fun selectionShift(mediaIds: List<String>): SelectionShift? {
        if (!current.rights.editMeta || current.offline != null) return null
        val items = mediaIds.distinct().mapNotNull { row(it)?.item }
        if (items.size < 2) return null
        val anchor = items.firstOrNull { it.meta?.effectiveCapturedAt != null } ?: return null
        return SelectionShift(
            anchor, items,
            one = { item, overrideMs -> runCatching { door.captureTime(item, overrideMs) }.getOrElse { CaptureTime.Outcome.Failed("failed") } },
            exact = { item, overrideMs -> runCatching { door.shiftCaptureTime(item, overrideMs) }.getOrElse { CaptureTime.Outcome.Failed("failed") } },
            rereadGallery = { readAnew(); mediaIds.mapNotNull { row(it)?.item } },
        )
    }

    /** The node's facts read anew (an editor saved): the header's line follows. */
    fun factsChanged() {
        scope.launch { runCatching { door.facts() }.getOrNull()?.let { f -> _state.update { it.copy(facts = f) } } }
    }

    // ---- the live poll ----

    private val closed = MutableStateFlow(false)

    /**
     * The page's one poll, across its [live] runs: a run that starts again — the page shown again — ticks at once unless a
     * tick started within the cadence's gap ([LivePoll]'s catch-up, the web's return to a visible tab). A poll made anew
     * per run never caught up, its last start always now (ADR 0155 § The gallery model's move, D4).
     */
    private val poll by lazy { LivePoll(now = now) }

    /**
     * The page's live poll (core's [LivePoll] at [LivePoll.ITEMS], the web's too) for as long as the
     * caller runs it — a screen while it shows the page, so nothing is asked in the background: each tick asks whether the
     * node's media moved since the last listing ([Door.moved], a conditional read) and reads the gallery anew only when they
     * did. It ends when the page closes.
     */
    suspend fun live() {
        if (closed.value) return
        coroutineScope {
            val ticking = launch {
                poll.run {
                    val since = listed ?: return@run LivePoll.Tick.SKIP
                    // media that moved are a settle point too (uc.memory.live-updates: a peer's additions reach the `auto`
                    // date sooner, uc.memory.date E5 — the web's answer, ADR 0155 § The gallery model's move, D8)
                    if (door.moved(since)) {
                        read()
                        scope.launch { settle() }
                    }
                    // a peer's change of the node's meta: the lists' new revision reads this page anew (inbox #953)
                    door.treeMoved()
                    LivePoll.Tick.DONE
                }
            }
            closed.first { it }
            ticking.cancel()
        }
    }

    /** [live] in the page's own scope, for a platform that cannot run a suspend loop: stopped with [Watch.stop] or the page's close. */
    fun startLive(): Watch = Watch(scope.launch { live() })

    private fun row(mediaId: String): Row? = current.rows?.firstOrNull { it.mediaId == mediaId }

    /** Whether [mediaId] is shown here: a row of the grid or a track of the music. */
    private fun known(mediaId: String): Boolean = row(mediaId) != null || track(mediaId) != null || gpx(mediaId) != null

    /** A GPX track of the node, by its medium id. */
    private fun gpx(mediaId: String): MemoryMedia.Item? = current.tracks.firstOrNull { it.mediaId == mediaId }

    /** GPX track [mediaId]'s original, whole (the Map view parses it on the device); null where it is none or did not read. */
    internal suspend fun trackOriginal(mediaId: String): ByteArray? {
        val item = gpx(mediaId)?.takeIf { !it.blocked } ?: return null
        return runCatching { door.read(item, item.original) }.getOrNull()
    }

    /** The grid's tier of medium [mediaId], whole, for the platform to decode; null where it has none or it did not read. */
    suspend fun tile(mediaId: String): ByteArray? {
        val row = row(mediaId) ?: return null
        val blob = row.item.gridBlob?.takeIf { row.tile != null } ?: return null
        return runCatching { door.read(row.item, blob) }.getOrNull()
    }

    /** The lightbox's tier of medium [mediaId] (its preview, else the original); null where it shows none. */
    internal suspend fun picture(mediaId: String): ByteArray? {
        val row = row(mediaId)?.takeIf { it.picture != null } ?: return null
        return runCatching { door.read(row.item, row.item.lightboxBlob) }.getOrNull()
    }

    /**
     * The picked [sources] added to this Memory or chapter (the app's one upload queue), where the rights let whoever looks
     * upload; how many were queued.
     */
    override fun upload(sources: List<UploadSource>): Int {
        if (!takesUploads) return 0
        if (current.offline == null) return door.upload(sources)
        // offline each is sealed at once and waits to be sent (ADR 0153 decision 1): a placeholder tile marked waiting
        scope.launch { runCatching { door.queueMedia(sources) } }
        return sources.count { MediaUpload.isMedia(it.type, it.name) }
    }

    /**
     * The picked [sources] added to this Memory or chapter online, each medium handed to [filed] once it is in (the
     * Contributions view's upload into a sub-bucket: the move is a write, online only, ADR 0140 decision 7); how many were
     * queued — none offline or where the rights take no upload.
     */
    fun upload(sources: List<UploadSource>, filed: suspend (mediaId: String) -> Unit): Int =
        if (!takesUploads || current.offline != null) 0 else door.upload(sources, filed)

    /**
     * The picked [sources] added as [upload] does, whoever writes asked first where the door says (a link's guest not named
     * yet, [Door.named]); how many were queued ([AskedUpload]) — declined, none, and each source is closed here (#1091: a
     * decline is told from a refusal, which is said). Every app's *Add photos* and drop go through it, so no app reads a
     * guest's session to offer one (#1044).
     */
    suspend fun uploadAsking(sources: List<UploadSource>): AskedUpload {
        if (!takesUploads || sources.isEmpty()) return AskedUpload.REFUSED
        // `takesUploads` holds: a door that writes did not get its writer's name — the guest declined (a member's is always named)
        if (!door.named()) {
            sources.forEach { runCatching { it.close() } }
            return AskedUpload.DECLINED
        }
        return AskedUpload(upload(sources))
    }

    /** Whether this page takes an upload now: the rights let whoever looks upload, online or queued offline. */
    val takesUploads: Boolean get() = rights.upload && (current.offline == null || current.queues)

    // ---- the page's intake: a drop and *Add here* (core's `PageIntake`, ADR 0156) ----

    /** What a drop or a share keeps here: photos and videos ([MemoryShare.answer]). */
    override val answer: me.raddatz.veyq.mobile.navigation.ShareAnswer get() = MemoryShare.answer

    /** A drop lands here where the page takes uploads ([takesUploads]), else it is not taken here. */
    override fun dropIntake(): me.raddatz.veyq.mobile.navigation.PageIntake.Intake =
        if (takesUploads) me.raddatz.veyq.mobile.navigation.PageIntake.Intake.Takes else me.raddatz.veyq.mobile.navigation.PageIntake.Intake.NotHere

    /** A dropped folder is said by name, never walked into one Memory, which would flatten it (owner 2026-11-13). */
    override fun foldersNotTaken(names: List<String>): List<Notice> = names.map { Notice(Msg.MEMORY_DROP_FOLDER, it) }

    /** Dropped files that are no photo or video, said by count ([MediaUploads.notTaken]). */
    override fun filesNotTaken(count: Int): Notice? = MediaUploads.notTaken(count)

    /** *Add here* on this page ([MemoryShare.offered]). */
    override fun offersShare(inbox: me.raddatz.veyq.mobile.navigation.ShareInbox): Boolean = MemoryShare.offered(inbox, this)

    /** *Add here* pressed on this page ([MemoryShare.addHere]). */
    override fun takeShare(inbox: me.raddatz.veyq.mobile.navigation.ShareInbox): me.raddatz.veyq.mobile.navigation.ShareInbox.Taken? =
        MemoryShare.addHere(inbox, this)

    // ---- a chapter made ----

    /**
     * A chapter [name] made in this Memory, where the rights allow it ([creates]); the node made (the page opens it), or why
     * not. The gallery's chapters are read again with the lists.
     */
    suspend fun createChapter(name: String): MemoryCreate.Made {
        if (current.offline != null && !current.queues) return MemoryCreate.Made(null, readOnlyNotice)
        if (MemoryCreate.CHAPTER !in creates) return MemoryCreate.Made(null, Notice(Msg.NODE_ILLEGAL_STRUCTURE))
        if (name.isBlank()) return MemoryCreate.Made(null, Notice(Msg.FOLDER_NAME_EMPTY))
        return runCatching { door.createChapter(name.trim()) }.getOrElse { MemoryCreate.Made(null, MemoryCreate.refused(null)) }
            // one made offline is listed among the chapters at once, marked, and opens (#1040)
            .also { if (it.queued) reload() }
    }

    // ---- a medium deleted: a member's trash with its Undo, a guest's own purge asked first ----

    /** A trashed medium's Undo while it is offered; [trashed] completes with what its trash came to. */
    private class Undoing(val mediaId: String, val name: Any) {
        val trashed = kotlinx.coroutines.CompletableDeferred<Removal>()
    }

    private var undoing: Undoing? = null
    private var undoWindow: Job? = null

    /** The name a refusal says a medium by: its original's sealed name, else its place in the grid (`Item {n}`). */
    private fun nameOf(mediaId: String): Any {
        track(mediaId)?.let { t -> return t.title ?: Notice(Msg.MUSIC_UNTITLED, t.number) }
        gpx(mediaId)?.let { g -> return g.meta?.trackName ?: g.name ?: Notice(Msg.MEMORY_UNNAMED, 1) }
        val rows = current.rows.orEmpty()
        val at = rows.indexOfFirst { it.mediaId == mediaId }
        return rows.getOrNull(at)?.name?.takeIf { it.isNotBlank() } ?: Notice(Msg.MEMORY_UNNAMED, if (at >= 0) at + 1 else 1)
    }

    /**
     * Medium [mediaId] deleted the way the rights say: a member's to the trash — out of the rows at once, its Undo offered
     * for [NodeHeaderModel.TRASH_UNDO_MS] ([State.undo]); a trash that did not go drops the Undo and reads the gallery anew (the
     * web's) —; a guest's own one asked first ([State.purging], then [purge]). What to say at once, or null.
     */
    suspend fun trash(mediaId: String): Notice? {
        if (!known(mediaId)) return null
        if (current.offline != null && !current.queues) return readOnlyNotice
        return when (rights.deleteMedia) {
            MemoryRights.DeleteMedia.ANY -> if (asksBanner(mediaId)) {
                _state.update { it.copy(bannerPicture = mediaId) }
                null
            } else trashAny(mediaId)
            MemoryRights.DeleteMedia.OWN -> {
                askPurge(mediaId)
                null
            }
            MemoryRights.DeleteMedia.NONE -> null
        }
    }

    /** Whether trashing [mediaId] asks about the banner first: whoever looks may set it, and its original is the banner's file. */
    private fun asksBanner(mediaId: String): Boolean {
        if (!rights.setBanner) return false
        val item = row(mediaId)?.item ?: track(mediaId)?.let { t -> listed?.items?.firstOrNull { it.mediaId == t.mediaId } } ?: gpx(mediaId)
        return item != null && me.raddatz.veyq.mobile.memories.banner.StoredMatch.isBannerPicture(current.facts?.banner, item)
    }

    /**
     * The banner-picture question answered (A2): the medium trashed as any member's is (with its Undo), the banner kept —
     * or, with [removeBanner], removed too (one `removeMemoryBanner`). Nothing where no question is asked.
     */
    suspend fun trashBannerPicture(removeBanner: Boolean): Notice? {
        val mediaId = current.bannerPicture ?: return null
        _state.update { it.copy(bannerPicture = null) }
        if (current.offline != null) return readOnlyNotice
        val said = trashAny(mediaId)
        if (removeBanner) {
            val out = runCatching { door.removeBanner(current.facts?.bannerSlots ?: me.raddatz.veyq.mobile.memories.banner.Banner.Slots.NONE) }
                .getOrElse { me.raddatz.veyq.mobile.memories.banner.BannerWrite.Outcome.Refused(null) }
            factsChanged()
            if (out != me.raddatz.veyq.mobile.memories.banner.BannerWrite.Outcome.Done) return Notice(Msg.MEMORY_REFUSED_FAILED)
        }
        return said
    }

    private suspend fun trashAny(mediaId: String): Notice {
        val name = nameOf(mediaId) // before the removal: a refused restore names it
        pending += mediaId
        _state.update { s -> s.copy(rows = s.rows?.filter { it.mediaId != mediaId }, music = s.music.filter { it.mediaId != mediaId }, tracks = s.tracks.filter { it.mediaId != mediaId }).refiltered() }
        val u = Undoing(mediaId, name)
        // offline the trash is queued: no Undo (a restore never queues); the tray discards it
        val queuedOffline = current.offline != null
        val said = Notice(Msg.MEMORY_MOVED_TO_TRASH).let { if (queuedOffline) it.living(me.raddatz.veyq.mobile.words.NoticeKind.SAID) else it }
        if (!queuedOffline) offerUndo(u, said)
        val done = runCatching { door.trash(mediaId) }.getOrDefault(Removal.FAILED)
        u.trashed.complete(done)
        if (done != Removal.DONE) {
            if (undoing?.mediaId == mediaId) endUndo()
            pending -= mediaId
            read()
        } else if (!queuedOffline) scope.launch { settle() } // a medium's trash is a settle point
        return said
    }

    private fun offerUndo(u: Undoing, said: Notice) {
        undoWindow?.cancel()
        undoing = u
        _state.update { it.copy(undo = said) }
        undoWindow = scope.launch {
            delay(NodeHeaderModel.TRASH_UNDO_MS)
            endUndo()
        }
    }

    private fun endUndo() {
        undoing = null
        _state.update { it.copy(undo = null) }
    }

    /**
     * The Undo of the last trash while it is offered: the medium restored and the gallery read anew (it comes back at its
     * place). Why not — named with its reason, as the web's —, or null; nothing once its window passed. An Undo pressed
     * while the trash is still on its way waits for it: a restore sent first would find nothing to restore, and the trash
     * landing after it would take the medium for good (measured on Android, 2026-11-15).
     */
    suspend fun undo(): Notice? {
        val u = undoing ?: return null
        if (current.offline != null) return readOnlyNotice
        undoWindow?.cancel()
        endUndo()
        // a trash that did not go has read the gallery anew already: nothing to restore
        if (u.trashed.await() != Removal.DONE) return null
        pending -= u.mediaId
        val r = runCatching { door.restore(u.mediaId) }.getOrDefault(Removal.FAILED)
        read()
        if (r == Removal.DONE) return null
        val reason = when (r) {
            Removal.GONE -> Msg.MEMORY_REFUSED_GONE
            Removal.SCOPE_DELETING -> Msg.MEMORY_REFUSED_SCOPE_DELETING
            Removal.BLOCKED -> Msg.MEMORY_REFUSED_BLOCKED
            else -> Msg.MEMORY_REFUSED_FAILED
        }
        val said = Notice(Msg.MEMORY_RESTORE_REFUSED, u.name, Notice(reason))
        _state.update { it.copy(said = said) }
        return said
    }

    /** "Delete" on a guest's own medium [mediaId]: asked first (it is purged for good, no Undo). Not for another's. */
    fun askPurge(mediaId: String) {
        if (current.offline != null || rights.deleteMedia != MemoryRights.DeleteMedia.OWN || !known(mediaId) || !door.isOwn(mediaId)) return
        _state.update { it.copy(purging = mediaId) }
    }

    /** The purge's question, while one is asked: the confirmation's words. */
    val purgeQuestion: Notice get() = Notice(Msg.MEMORY_DELETE_OWN_CONFIRM)

    /** The question declined: nothing is purged. */
    fun cancelAsk() = _state.update { it.copy(purging = null, bannerPicture = null) }

    /**
     * The purge asked, answered: the guest's own medium purged for good, out of the rows; why not ([State.said]: the tile
     * stays, to try again), or null. Nothing where no purge was asked.
     */
    suspend fun purge(): Notice? {
        val mediaId = current.purging ?: return null
        _state.update { it.copy(purging = null) }
        if (current.offline != null) return readOnlyNotice
        if (rights.deleteMedia != MemoryRights.DeleteMedia.OWN || !door.isOwn(mediaId)) return null
        val gone = runCatching { door.purge(mediaId) }.getOrDefault(false)
        if (!gone) {
            val said = Notice(Msg.MEMORY_DELETE_OWN_FAILED)
            _state.update { it.copy(said = said) }
            return said
        }
        _state.update { s -> s.copy(rows = s.rows?.filter { it.mediaId != mediaId }, music = s.music.filter { it.mediaId != mediaId }, tracks = s.tracks.filter { it.mediaId != mediaId }).refiltered() }
        return null
    }

    /** What [State.said] said was seen: it goes. */
    fun seen() = _state.update { it.copy(said = null) }

    /**
     * Media [mediaIds] restored from the node's trash elsewhere (a Trash view; the web's `useMediaTrash`): trashed here, they
     * were kept out of the rows until a listing no longer named them — a restore before that read would have stayed hidden
     * (ADR 0155 § The gallery model's move, D5). The next read shows them.
     */
    fun restored(mediaIds: List<String>) {
        pending.removeAll(mediaIds.toSet())
    }

    // ---- the details: the EXIF tier once per medium, the uploaders once per gallery ----

    private val exifs = HashMap<String, MediaDetails.Exif?>()
    private val uploaders = HashMap<String, MediaDetails.Uploader>()
    private val asked = HashSet<String>()
    private val details = Mutex()

    /**
     * Medium [mediaId]'s details: its rows with its EXIF tier (read once, when first shown) and who added it — the
     * uploaders read once for every owner key the gallery shows (one request, not one per medium), a key not read yet
     * (a medium that came since) asked with the next. Null where the medium is not in the gallery.
     */
    internal suspend fun details(mediaId: String): Lightbox.Details? = details.withLock {
        val row = row(mediaId) ?: return@withLock null
        val item = row.item
        val exif = if (mediaId in exifs) exifs[mediaId] else runCatching { door.exif(item) }.getOrNull().also { exifs[mediaId] = it }
        val key = item.ownerKey
        if (key != null && key !in asked) readUploaders()
        val rows = MediaDetails.rows(item, exif)
        Lightbox.Details(mediaId, rows, key?.let { uploaders[it] }, MediaDetails.uploaderAt(rows), me.raddatz.veyq.mobile.memories.place.PhotoPlace.mapOf(item, exif))
    }

    /** The uploaders of every owner key the gallery shows not read yet, in one request (held under [details]' lock). */
    private suspend fun readUploaders() {
        val all = current.rows.orEmpty().map { it.item }.filter { it.ownerKey != null && it.ownerKey !in asked }
        if (all.isEmpty()) return
        val read = runCatching { door.uploaders(all) }.getOrNull()
        if (read != null) {
            uploaders.putAll(read)
            // a member the space's list did not read is left out of the answer: asked again with the next
            asked.addAll(read.keys)
        }
    }

    /** Music track [mediaId]'s original saved through [into] as the lightbox saves a medium's ([Lightbox.save]); null where it is not one or may not be. */
    internal fun saveTrack(mediaId: String, into: suspend (produce: suspend (sink: (ByteArray) -> Unit) -> Boolean) -> Boolean): FileSave? {
        gpx(mediaId)?.let { g -> return save(Row(g), current.tracks.indexOf(g), into) }
        val t = track(mediaId) ?: return null
        return save(Row(t.item), t.number - 1, into)
    }

    /**
     * Photo [mediaId]'s place name resolved once and sealed where it has a coordinate and no name, the meta may be written
     * here, the device's consent holds and no [slideshow] runs ([me.raddatz.veyq.mobile.memories.place.PhotoPlace]); the
     * gallery reads anew when it was. The name, or null.
     */
    internal suspend fun placeName(mediaId: String, slideshow: Boolean): String? {
        val item = row(mediaId)?.item ?: return null
        val name = runCatching { door.placeName(item, current.rights.editMeta && current.offline == null, slideshow) }.getOrNull() ?: return null
        reload()
        return name
    }

    internal fun reader(row: Row): RangeReader? =
        if ((rights.download || rights.play) && row.isVideo && !row.blocked) door.reader(row.item) else null

    internal fun save(row: Row, index: Int, into: suspend (produce: suspend (sink: (ByteArray) -> Unit) -> Boolean) -> Boolean): FileSave? {
        if (row.blocked || !rights.download) return null
        val item = row.item
        val name = MediaDetails.downloadName(item, node.name, index)
        return FileSave.of(name, item.original.size, saves) { progress ->
            into { sink ->
                var written = 0L
                door.stream(item) { frame ->
                    sink(frame)
                    written += frame.size
                    progress(written)
                }
            }
        }
    }

    // ---- the lightbox ----

    private var open: Lightbox? = null

    /**
     * The lightbox open over this page, until it closes: a view drawn anew over the same gallery shows it again — an
     * Android activity a rotation recreated (#934) —, its medium, slideshow and reader as they were.
     */
    val openLightbox: Lightbox? get() = open?.takeIf { !it.current.closed }

    /** The lightbox opened at row [index] (one at a time: an open one closes). */
    fun lightbox(index: Int): Lightbox {
        open?.close()
        return Lightbox(this, index, scope).also { open = it }
    }

    /**
     * The lightbox opened on medium [mediaId] (one at a time: an open one closes) — a page opened anew for it, a window of
     * its own on a Mac, before its first read: it shows that medium once the rows hold it, else the first.
     */
    fun lightboxOn(mediaId: String): Lightbox = lightboxOver(mediaId) { it.shown }

    /**
     * The lightbox opened on medium [mediaId] over the rows [pages] picks from the gallery's state (one at a time: an open
     * one closes) — a bucket's media in the Contributions view (`Contributions.lightbox`, inbox #996), which it pages and
     * follows across the gallery's reads; [lightboxOn] is the one over the shown rows.
     */
    fun lightboxOver(mediaId: String, pages: (State) -> List<Row>?): Lightbox {
        open?.close()
        val at = pages(current)?.indexOfFirst { it.mediaId == mediaId } ?: -1
        return Lightbox(this, maxOf(at, 0), scope, wanted = mediaId.takeIf { at < 0 }, pages = pages).also { open = it }
    }

    /** The page went: nothing more is read or watched; its lightbox closes (its reader with it). */
    fun close() {
        search?.contributions?.withdraw(node.scopeId, node.nodeId)
        open?.close()
        open = null
        closed.value = true
        undoWindow?.cancel()
        scope.cancel()
        door.shownOffline(null)
    }

    /*
     * The collectors start last: they run on other threads at once, and Kotlin sets the fields in declaration order — one
     * declared below an `init` that a collector reaches is still null then (`pending`, `settling`: a read NPE'd), or reset
     * after the collector set it (`openedSettle`). A field the collectors use may sit anywhere above this block.
     */
    init {
        // the page's own kept time offline, for the shell's banner (`PagesOffline`); [close] takes it back
        scope.launch { state.map { it.offline }.distinctUntilChanged().collect { door.shownOffline(it) } }
        scope.launch { door.revisions.collect { read() } }
        music?.let { m ->
            scope.launch {
                m.player.state.collect { p -> _state.update { it.copy(musicHere = p.nowPlaying?.key == musicKey) } }
            }
        }
        scope.launch { door.uploaded.collect { if (it == node.nodeId) read() } }
        scope.launch {
            door.uploading.collect { tiles ->
                queuedNow.value = tiles
                _state.update { it.copy(uploading = UploadTile.shown(tiles, it.listedIds)) }
            }
        }
        // the people line follows the participants sealed, the rights and going offline or online
        scope.launch {
            state.map { Triple(it.facts?.participants, it.rights, it.offline) }.distinctUntilChanged().collect { people() }
        }
        // a request the search leaves while this page shows (its own photo chosen) is taken at once
        search?.let { s -> scope.launch { s.requests.request.collect { if (it != null) reading.withLock { takeRequest(settled = false) } } } }
        scope.launch {
            door.online.collect { on ->
                if (!on) _state.update { it.offline(it.offline ?: me.raddatz.veyq.mobile.session.OfflineAsOf(listedAt)) }
                else if (current.offline != null) read()
            }
        }
    }

    companion object {
        const val MEMORY = "MEMORY"
        const val CHAPTER = "CHAPTER"

        /**
         * Memory or chapter [node] as the page an app opens (Memories' object): a chapter is no object of a list
         * (`applicationOf` names no application for it, so `NodeRef.asObject` gives none), yet a chapter row and a chapter
         * just made open it. Null for any other kind.
         */
        fun page(node: NodeAt): me.raddatz.veyq.mobile.navigation.ObjectRef? =
            if (node.kind == MEMORY || node.kind == CHAPTER) {
                me.raddatz.veyq.mobile.navigation.ObjectRef(node.scopeId, node.nodeId, node.kind, me.raddatz.veyq.mobile.navigation.ApplicationId.MEMORIES, node.name)
            } else {
                null
            }

        /** [page] of a listed node (a Memory's chapter row). */
        fun rowPage(row: me.raddatz.veyq.mobile.navigation.NodeRef): me.raddatz.veyq.mobile.navigation.ObjectRef? =
            page(NodeAt(row.scopeId, row.nodeId, row.kind, row.name))

        /**
         * [rows] laid out as the justified grid [width] wide (the web's `MediaGrid.vue`, [MediaGridLayout]): each tile's frame
         * in the platform's unit, every row justified to the width but the last, the row height aiming at
         * [MediaGridLayout.targetHeight] of the width (a phone two to four tiles a row). A platform lays [State.rows] out
         * with it whenever the rows or its width change, and draws only the rows near its viewport.
         */
        fun layout(rows: List<Row>, width: Double): MediaGridLayout.Layout = layout(rows, emptyList(), width)

        /**
         * [layout] with [uploading]'s placeholders first (ADR 0145 decision 3), each square, under its [UploadTile.tileId]: a
         * platform draws a tile whose id [UploadTile.idOf] names as the placeholder of that upload.
         */
        fun layout(rows: List<Row>, uploading: List<UploadTile>, width: Double): MediaGridLayout.Layout =
            MediaGridLayout.justify(
                uploading.map { MediaGridLayout.Source(it.tileId, PLACEHOLDER_ASPECT) } + rows.map { MediaGridLayout.Source(it.mediaId, it.aspect) },
                width, MediaGridLayout.targetHeight(width),
            )

        /** A placeholder's aspect: square, its picture's size unknown until its medium lists. */
        private const val PLACEHOLDER_ASPECT = 1.0

        /** The wall clock (epoch ms): what an offline page says its content is as of. */
        @OptIn(kotlin.time.ExperimentalTime::class)
        private fun wallClock(): Long = kotlin.time.Clock.System.now().toEpochMilliseconds()

        private fun monotonicMs(): () -> Long {
            val start = kotlin.time.TimeSource.Monotonic.markNow()
            return { start.elapsedNow().inWholeMilliseconds }
        }
    }
}

/**
 * The lightbox over a [GalleryModel] (the web's `MediaLightbox.vue`): the current medium by index over the gallery's rows,
 * kept by its id when the gallery reads anew — a removed one gives way to the one now at its place (its neighbour) —, its
 * picture read when asked ([picture]), a video's original opened for the player ([play]) and **closed by the model** when
 * the lightbox pages away, stops, closes or its gallery does; the details ([details]); the original saved ([save]); the
 * medium deleted as its gallery deletes ([trash]).
 *
 * **Paging goes round its ends, as the web's** (owner 2026-11-26, `MediaLightbox.vue`): past the last medium comes the
 * first and before the first the last ([next], [previous]); only a single medium has nowhere to page ([State.canPage]).
 * A removed last medium gives way to the first.
 *
 * **The slideshow is the web's** (`MediaLightbox.vue`, [SLIDESHOW_MS]): the model runs its clock, no view keeps a timer.
 * Started where another medium exists, it steps on every interval through the media in the grid's order — a video shows its
 * poster for one interval and is never played by it —, goes round past the last medium until it is paused, and pauses on
 * any [go], [next], [previous] or [play] (the web pauses on any key, pointer or wheel; a platform whose view is touched
 * pauses it with [slideshow] off). **Shuffled** ([shuffle], the web's toggle beside play / pause, inbox #862; offered from
 * three media on, [State.canShuffle]) it runs in ROUNDS: every medium once in a shuffled order, then a fresh round, which
 * never opens with the medium the last one ended on; turned on, the round starts after the shown medium. It orders the
 * slideshow only — paging by hand keeps the grid's order —, a medium removed meanwhile is skipped, turning it is no
 * interaction that pauses, and it lasts while the lightbox is open, stored nowhere.
 * Zoom is the platform's; the model knows nothing of it.
 *
 * **The music** (ADR 0142 decisions 5 and 13): while the account's player holds a queue, [State.music] is what the compact
 * controls draw ([musicControls] their commands; closing the lightbox stops nothing, and the slideshow's pause leaves the
 * music alone). A video it plays interrupts the music: the platform's player reports it playing ([videoPlaying] true) and
 * paused or ended (false); paging to another medium, [stop] and [close] end the interruption too, and the music plays on
 * where nothing a listener did came between (the player's rule).
 */
class Lightbox internal constructor(
    private val gallery: GalleryModel,
    start: Int,
    parent: CoroutineScope,
    /** The medium to show once the rows first hold any ([GalleryModel.lightboxOn] before the gallery's first read). */
    private var wanted: String? = null,
    /** The rows it pages, from the gallery's state: the shown ones (a filter narrows them), or a bucket's ([GalleryModel.lightboxOver]). */
    private val pages: (GalleryModel.State) -> List<GalleryModel.Row>? = { it.shown },
) {
    /** A medium's details as the lightbox shows them: its rows, who added it, where that row stands ([MediaDetails.uploaderAt]). */
    class Details(
        val mediaId: String, val rows: List<MediaDetails.Row>, val uploader: MediaDetails.Uploader?, val uploaderAt: Int,
        /** The photo's small map (ADR 0143 D7): its point at zoom 15 and its direction; null without GPS. */
        val map: me.raddatz.veyq.mobile.memories.place.PhotoPlace.PhotoMap? = null,
    )

    data class State(
        /** The gallery's rows, paged through. */
        val rows: List<GalleryModel.Row>,
        /** The current row's index; -1 where the gallery holds none. */
        val index: Int,
        /** The current video's original, open while it plays; null otherwise. */
        val reader: RangeReader? = null,
        /** The last save of an original started here (it outlives the lightbox). */
        val save: FileSave? = null,
        /** The slideshow: running or paused; null before it first started. */
        val slideshow: Slideshow? = null,
        /** The slideshow runs in shuffled rounds ([shuffle]); paging by hand keeps the grid's order. */
        val shuffled: Boolean = false,
        val closed: Boolean = false,
        /** What the account's player plays (any node's queue), for the compact controls; null: they are not shown. */
        val music: me.raddatz.veyq.mobile.audio.NowPlaying? = null,
    ) {
        val count: Int get() = rows.size
        val row: GalleryModel.Row? get() = rows.getOrNull(index)
        val playing: Boolean get() = reader != null
        /** Whether there is anywhere to page — another medium; paging goes round the ends (the web's `canPage`). */
        val canPage: Boolean get() = rows.size > 1
        /** Whether the shuffle is offered: from three media on — with two, a shuffled round is the grid's order or its reverse. */
        val canShuffle: Boolean get() = rows.size > 2
    }

    /** The Memory or chapter whose gallery it pages (a window of its own is titled by it and reopened by its ids). */
    val node: NodeAt get() = gallery.node

    /** Whether the heart is offered on the current medium: the mark's right, online, the own set read (ADR 0149 decision 4). */
    val canMark: Boolean get() = gallery.current.let { it.marking && it.marksLoaded } && current.row != null

    /** The current medium's badge (its count, whether it is mine); null where nobody marked it. */
    val mark: GalleryModel.Mark? get() = current.row?.let { gallery.current.marks[it.mediaId] }

    /** The current medium's mark flipped (the toolbar's heart); what did not land said. */
    suspend fun toggleMark(): Notice? = current.row?.let { gallery.toggleMark(it.mediaId) }

    /** The current medium's report in the one report sheet; null where not offered. */
    suspend fun reportSheet(): me.raddatz.veyq.mobile.navigation.ReportSheet? = current.row?.let { gallery.reportSheet(it.mediaId) }

    private val _state: MutableStateFlow<State>
    val state: StateFlow<State>
    val current: State get() = _state.value

    // the gallery's own dispatcher, a child of its scope: it goes when the gallery does
    private val scope = CoroutineScope(parent.coroutineContext + SupervisorJob(parent.coroutineContext[Job]))

    init {
        val rows = pages(gallery.current).orEmpty()
        _state = MutableStateFlow(State(rows, if (rows.isEmpty()) -1 else start.coerceIn(0, rows.size - 1)))
        state = _state.asStateFlow()
        // the rows the grid shows: a filter narrows the lightbox's pages too (ADR 0149 decision 5); a bucket's, its media
        scope.launch { gallery.state.collect { s -> pages(s)?.let(::follow) } }
        gallery.music?.let { m -> scope.launch { m.player.state.collect { p -> _state.update { it.copy(music = p.nowPlaying) } } } }
    }

    /** The compact controls' commands (previous, play/pause, next): the account's player; null where the page plays no music. */
    val musicControls: me.raddatz.veyq.mobile.audio.PlayerCommands? get() = gallery.music?.player

    private var interruption: MusicPlayer.Interruption? = null

    /**
     * The video the lightbox shows started ([playing] true; a muted one too) or paused or ended (false), as the platform's
     * player reports it: the music is interrupted while it plays, and plays again after (ADR 0142 decision 13).
     */
    fun videoPlaying(playing: Boolean) {
        if (!playing) return endInterruption()
        if (current.closed || interruption != null) return
        interruption = gallery.music?.player?.interrupt()
    }

    private fun endInterruption() {
        interruption?.end()
        interruption = null
    }

    class Watch internal constructor(private val job: Job) {
        fun stop() = job.cancel()
    }

    /** Where the slideshow stands (the web's `slideshowState`, which a screen reader is told); it ends nowhere, it goes round. */
    enum class Slideshow { PLAYING, PAUSED }

    /** Calls [listener] with the state now and with each change after (on a background thread). */
    fun watch(listener: (State) -> Unit): Watch = Watch(scope.launch { state.collect { listener(it) } })

    /** The gallery read anew: the current medium kept by its id, else the one now at its place. */
    private fun follow(rows: List<GalleryModel.Row>) {
        var stale: RangeReader? = null
        val want = wanted
        _state.update { s ->
            if (s.closed || s.rows === rows) return@update s
            // the first rows of a lightbox opened on a medium before they were read: that medium's place
            val id = s.row?.mediaId ?: want
            val kept = rows.indexOfFirst { it.mediaId == id }
            val index = when {
                rows.isEmpty() -> -1
                kept >= 0 -> kept
                // the one now at its place; past the end, the first (the advance goes round, as paging does)
                s.index in rows.indices -> s.index
                else -> 0
            }
            val same = kept >= 0
            if (!same) stale = s.reader
            s.copy(rows = rows, index = index, reader = if (same) s.reader else null)
        }
        if (rows.isNotEmpty()) wanted = null
        if (stale != null) endInterruption()
        stale?.close()
    }

    /** Paged to row [index] by the person: the slideshow pauses; a video playing on the page left is stopped, its reader closed. */
    fun go(index: Int) {
        pause()
        step(index)
    }

    /** Paged to the next medium by the person, the first after the last (as [go]). */
    fun next() {
        pause()
        current.let { if (it.canPage) step(around(it.index, 1, it.count)) }
    }

    /** Paged to the previous medium by the person, the last before the first (as [go]). */
    fun previous() {
        pause()
        current.let { if (it.canPage) step(around(it.index, -1, it.count)) }
    }

    private fun step(index: Int) {
        var stale: RangeReader? = null
        var moved = false
        _state.update { s ->
            if (s.closed || index !in s.rows.indices || index == s.index) return@update s
            stale = s.reader
            moved = true
            s.copy(index = index, reader = null)
        }
        // another medium: a video that played on the one left no longer does
        if (moved) endInterruption()
        stale?.close()
    }

    // ---- the slideshow ----

    private var ticking: Job? = null

    /**
     * The slideshow started ([on]) where another medium exists — a video playing stops first — or paused. It steps every
     * [SLIDESHOW_MS], round past the last medium (or through the shuffle's rounds), until it is paused.
     */
    fun slideshow(on: Boolean) {
        if (!on) return pause()
        val s = current
        if (s.closed || s.slideshow == Slideshow.PLAYING || !s.canPage) return
        stop()
        _state.update { it.copy(slideshow = Slideshow.PLAYING) }
        ticking = scope.launch {
            while (true) {
                delay(SLIDESHOW_MS)
                val now = current
                // the others were removed under it: nothing left to go to
                if (!now.canPage) return@launch pause()
                if (now.shuffled) {
                    step(upcomingInRound())
                    if (round.isNotEmpty()) round.removeAt(0)
                } else step(around(now.index, 1, now.count))
            }
        }
    }

    private fun pause() {
        if (current.slideshow != Slideshow.PLAYING) return
        ticking?.cancel()
        ticking = null
        _state.update { it.copy(slideshow = Slideshow.PAUSED) }
    }

    // ---- the shuffle (the web's, inbox #862) ----

    /** Where a round's order comes from; a test sets its own. The order is no secret, so no secure source is needed. */
    internal var random: Random = Random.Default

    /** The round's media by id, its head shown next; an id no longer among the rows is skipped. */
    private val round = mutableListOf<String>()

    /**
     * The slideshow shuffled ([on]; offered from three media on, [State.canShuffle]) or back in the grid's order. Turned
     * on, its first round holds every medium but the shown one. A running slideshow keeps running.
     */
    fun shuffle(on: Boolean) {
        val s = current
        if (s.closed || on == s.shuffled || (on && !s.canShuffle)) return
        round.clear()
        if (on) round += newRound(s.row?.mediaId, withLeaving = false)
        _state.update { it.copy(shuffled = on) }
    }

    /** A new round, in a shuffled order: every medium but [leaving], or (a later round, [withLeaving]) every one, never [leaving] at its head. */
    private fun newRound(leaving: String?, withLeaving: Boolean): List<String> {
        val ids = current.rows.map { it.mediaId }
        val next = (if (withLeaving) ids else ids.filter { it != leaving }).toMutableList()
        // Fisher-Yates, as the web's
        for (i in next.size - 1 downTo 1) {
            val j = random.nextInt(i + 1)
            next[i] = next[j].also { next[j] = next[i] }
        }
        if (next.size > 1 && next[0] == leaving) {
            val j = 1 + random.nextInt(next.size - 1)
            next[0] = next[j].also { next[j] = next[0] }
        }
        return next
    }

    /** The row the shuffled slideshow shows next (the round's head), the round refilled where it ran out. */
    private fun upcomingInRound(): Int {
        val s = current
        val shown = s.row?.mediaId
        repeat(2) {
            while (round.isNotEmpty()) {
                val at = s.rows.indexOfFirst { it.mediaId == round[0] }
                if (at >= 0 && round[0] != shown) return at
                round.removeAt(0) // removed meanwhile, or the medium on screen
            }
            round += newRound(shown, withLeaving = true)
        }
        return around(s.index, 1, s.count) // unreachable while two media are left: a fresh round always holds another
    }

    /** Medium [mediaId]'s picture in the lightbox (its preview, else its original), whole; null where it shows none. */
    suspend fun picture(mediaId: String): ByteArray? = gallery.picture(mediaId)

    /**
     * The current medium's original opened for the player, where it is a video not blocked (null otherwise); held as
     * [State.reader] until the lightbox pages away, [stop]s, closes or its gallery does.
     */
    fun play(): RangeReader? {
        val s = current
        if (s.closed) return null
        pause()
        s.reader?.let { return it }
        val row = s.row ?: return null
        val reader = gallery.reader(row) ?: return null
        var kept = false
        _state.update { now ->
            if (now.closed || now.row?.mediaId != row.mediaId || now.reader != null) now
            else now.copy(reader = reader).also { kept = true }
        }
        if (!kept) {
            reader.close()
            return current.reader
        }
        return reader
    }

    /** The player went (its view left): the reader closes. */
    fun stop() {
        var stale: RangeReader? = null
        _state.update { s -> stale = s.reader; s.copy(reader = null) }
        endInterruption()
        stale?.close()
    }

    /** Medium [mediaId]'s details ([GalleryModel]'s reads: the EXIF tier once per medium, the uploaders once per gallery). */
    suspend fun details(mediaId: String): Details? = gallery.details(mediaId)

    /** Medium [mediaId]'s capture-time editor in its details ([GalleryModel.captureTimeEditor]); null where not offered. */
    fun captureTimeEditor(mediaId: String): CaptureTimeEditor? = gallery.captureTimeEditor(mediaId)

    /**
     * Medium [mediaId]'s place name resolved once, when its details show (ADR 0143 D7) — never while the slideshow runs;
     * the name sealed, or null.
     */
    suspend fun resolvePlace(mediaId: String): String? = gallery.placeName(mediaId, slideshow = current.slideshow == Slideshow.PLAYING)

    /** What the current medium's original is saved as (`MediaDetails.downloadName`), what a save dialog proposes; null for none. */
    fun downloadName(): String? {
        val s = current
        val row = s.row?.takeIf { !it.blocked } ?: return null
        return MediaDetails.downloadName(row.item, gallery.node.name, s.index)
    }

    /**
     * The current medium's original saved through [into] (as `FileModel.save`: the platform opens where the person chose
     * and hands its sink — natively core's `FileSink`, which removes a copy that did not finish — and answers whether it
     * kept it), under [downloadName], a frame at a time; it outlives the lightbox. Null for a blocked medium.
     */
    fun save(into: suspend (produce: suspend (sink: (ByteArray) -> Unit) -> Boolean) -> Boolean): FileSave? {
        val s = current
        val row = s.row ?: return null
        val save = gallery.save(row, s.index, into) ?: return null
        _state.update { it.copy(save = save) }
        return save
    }

    /**
     * The current medium deleted as its gallery deletes it ([GalleryModel.trash]: a member's to the trash with its Undo, a
     * guest's own one asked first); the lightbox then shows the one now at its place. What to say at once, or null.
     */
    suspend fun trash(): Notice? {
        val row = current.row ?: return null
        pause()
        return gallery.trash(row.mediaId)
    }

    /** The lightbox went: its reader closes, nothing more is followed. */
    fun close() {
        var stale: RangeReader? = null
        ticking?.cancel()
        _state.update { s -> stale = s.reader; s.copy(reader = null, closed = true, slideshow = s.slideshow?.let { if (it == Slideshow.PLAYING) Slideshow.PAUSED else it }) }
        endInterruption()
        stale?.close()
        scope.cancel()
    }

    companion object {
        /** The row [step] places away from [at] among [count], going round past either end. */
        private fun around(at: Int, step: Int, count: Int): Int = ((at + step) % count + count) % count

        /** The slideshow's step (the web's `SLIDESHOW_INTERVAL_MS`, `MediaLightbox.vue`; `LightboxSlideshowPinTest` holds it there). */
        const val SLIDESHOW_MS = 5_000L
    }
}
