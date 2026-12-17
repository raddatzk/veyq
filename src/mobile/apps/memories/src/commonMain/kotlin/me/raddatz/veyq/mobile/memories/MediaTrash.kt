package me.raddatz.veyq.mobile.memories

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import me.raddatz.veyq.mobile.PlatformApi
import me.raddatz.veyq.mobile.navigation.NodeAt
import me.raddatz.veyq.mobile.words.Joined
import me.raddatz.veyq.mobile.words.Msg
import me.raddatz.veyq.mobile.words.Notice
import me.raddatz.veyq.mobile.words.Piece
import kotlin.native.HiddenFromObjC

/**
 * A Memory's or a chapter's media trash as every app's sheet shows it (ADR 0163 decisions 2, 3 and 5; the web's
 * `useMediaTrash`, uc.memory.delete-media step 4 and E7): the trashed media newest deleted first, each saying until when
 * it is kept ([Row.purgeAfter], the server's window — never a number of days in the words), a selection over them, and
 * *Restore* and *Delete forever* for one medium or the selection, *Delete forever* asked first. Each medium is one call;
 * a refusal does not stop the rest, and every refused medium is named — its sealed name, else its place in the trash's
 * grid — with its reason, one line per reason ([State.said]); after a refusal the trash is read anew, so a medium still in
 * it shows again. What went leaves at once; a restored medium is handed to [restored] (the open gallery's
 * `GalleryModel.restored`, which shows it again on its next read). A blocked medium is never offered a restore
 * ([Row.restorable]); a selection's restore that holds one names it refused by the operator.
 *
 * A medium with no picture — a GPX track, a music track: the server cannot tell them from a photo, their type is sealed —
 * shows its sealed name and its kind ([Row.kind], a glyph each app draws) in place of a thumbnail ([Row.tile] null).
 *
 * Opened by `ShellModel.mediaTrash` over a gallery whose rights hold `mediaTrash`, online; the thumbnails are the
 * gallery's tier reads ([tile]). Each app draws [state] (or [watch]); the logic is here (ADR 0161).
 */
class MediaTrash(
    val node: NodeAt,
    private val door: Door,
    private val restored: (mediaIds: List<String>) -> Unit = {},
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) {
    /** The trash's reads and writes (`ShellModel.mediaTrash` over a tenant, a test over its own). */
    interface Door {
        /** The trashed media ([MemoryMedia.trashed]); null or a throw where they did not read. */
        suspend fun list(): List<MemoryMedia.Trashed>?
        suspend fun restore(mediaId: String): GalleryModel.Removal
        suspend fun purge(mediaId: String): GalleryModel.Removal
        /** A tier's plaintext, whole ([MemoryMedia.read]); null where it does not read. */
        suspend fun read(item: MemoryMedia.Item, blob: MemoryMedia.Blob): ByteArray?
    }

    /** What a trashed medium is, as its tile shows it: a picture of its own (a photo, a video's poster) or a glyph. */
    @kotlinx.serialization.Serializable
    enum class Kind(val word: Msg) {
        PHOTO(Msg.SEARCH_KIND_PHOTO),
        VIDEO(Msg.SEARCH_KIND_VIDEO),
        TRACK(Msg.MEMORY_KIND_TRACK),
        MUSIC(Msg.MEMORY_KIND_MUSIC),
    }

    /** One trashed medium, at [place] in the trash's grid (from 1). */
    class Row internal constructor(
        @PlatformApi @HiddenFromObjC val item: MemoryMedia.Item,
        /** When it was trashed and when the retention erases it: the server's ISO instants (null: not served). */
        val deletedAt: String?,
        val purgeAfter: String?,
        val place: Int,
    ) {
        val mediaId: String get() = item.mediaId
        val kind: Kind = when {
            item.isTrack -> Kind.TRACK
            item.isAudio -> Kind.MUSIC
            item.isVideo -> Kind.VIDEO
            else -> Kind.PHOTO
        }

        /** Whether its tile is a picture of its own; a track's and a music track's is the glyph of its [kind]. */
        val hasPicture: Boolean get() = kind == Kind.PHOTO || kind == Kind.VIDEO

        /**
         * Its sealed name: a GPX track's listed name, else its file's without `.gpx` (`Gpx.trackName`, as the Map view
         * lists it and the web's trash names it); a music track's title (`MusicQueue.trackTitle`); a photo's or a video's
         * file name. Null where none was sealed.
         */
        val name: String? = when (kind) {
            Kind.TRACK -> me.raddatz.veyq.mobile.memories.tracks.Gpx.trackName(item.meta?.trackName, item.name)
            Kind.MUSIC -> me.raddatz.veyq.mobile.memories.music.MusicQueue.trackTitle(item.meta?.trackName, item.name)
            Kind.PHOTO, Kind.VIDEO -> item.name?.trim()?.takeIf { it.isNotEmpty() }
        }

        /** What the tile is called (its label, and how a refusal names it): [name], else its place (a picture) or its kind. */
        val title: Piece get() = when (val n = named) {
            is String -> Piece.Plain(n)
            else -> Piece.Said(n as Notice)
        }

        internal val named: Any get() = name ?: if (hasPicture) Notice(Msg.MEMORY_UNNAMED, place) else Notice(kind.word)

        /** The blob the grid draws (a platform's cache keys by it); null: the glyph of its [kind] stands in. */
        val tile: String? get() = if (hasPicture && !item.blocked) item.gridBlob?.blobId else null

        /** Its tile's aspect in the justified grid. */
        val aspect: Double get() = MediaGridLayout.displayAspect(item.meta?.width, item.meta?.height)

        /** The operator blocked it: deleted, never restored (uc.moderation.take-a-measure). */
        val blocked: Boolean get() = item.blocked

        /** Whether *Restore* is offered on it: not where the operator blocked it. */
        val restorable: Boolean get() = !item.blocked
    }

    data class State(
        /** The trashed media, newest deleted first; null while the first read runs. */
        val rows: List<Row>? = null,
        /** The last read failed (the rows before it stay). */
        val failed: Boolean = false,
        /** The selected media, by id. */
        val selected: Set<String> = emptySet(),
        /** A restore or a purge is running. */
        val busy: Boolean = false,
        /** The media whose *Delete forever* is asked ([purge] does it, [cancelPurge] does not); null while none is. */
        val purging: List<String>? = null,
        /** What the last restore or purge refused, one line per reason; empty once seen ([seen]). */
        val said: List<Notice> = emptyList(),
    ) {
        /** Every listed medium is selected (the toggle offers none then). */
        val allSelected: Boolean get() = !rows.isNullOrEmpty() && rows.all { it.mediaId in selected }

        /** The trash read and holds nothing: the empty state. */
        val empty: Boolean get() = rows?.isEmpty() == true

        /** *Delete forever*'s question while one is asked: how many media go for good. */
        val purgeQuestion: Notice? get() = purging?.let { Notice(Msg.MEDIA_TRASH_PURGE_CONFIRM, it.size) }

        /** The selection's count as its bar shows it. */
        val selectedCount: Notice get() = Notice(Msg.SELECT_COUNT, selected.size)
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()
    val current: State get() = _state.value

    /** A watch for a platform without flows: stopped with [stop]. */
    class Watch internal constructor(private val job: kotlinx.coroutines.Job) {
        fun stop() = job.cancel()
    }

    fun watch(listener: (State) -> Unit): Watch = Watch(scope.launch { state.collect { listener(it) } })

    /** One restore or purge at a time. */
    private val acting = Mutex()

    /** The trash read (again): the rows replaced, a selected medium no longer listed dropped from the selection. */
    suspend fun load() {
        val read = runCatching { door.list() }.getOrNull()
        _state.update { s ->
            if (read == null) return@update s.copy(failed = true)
            val rows = read.mapIndexed { i, t -> Row(t.item, t.deletedAt, t.purgeAfter, i + 1) }
            val listed = rows.mapTo(HashSet()) { it.mediaId }
            s.copy(rows = rows, failed = false, selected = s.selected.filterTo(LinkedHashSet()) { it in listed })
        }
    }

    /** Medium [mediaId] selected, or no longer. */
    fun toggle(mediaId: String) = _state.update { s ->
        if (s.rows?.any { it.mediaId == mediaId } != true) return@update s
        s.copy(selected = if (mediaId in s.selected) s.selected - mediaId else s.selected + mediaId)
    }

    /** Every listed medium selected, or — where all are — none (the web's select-all toggle). */
    fun toggleAll() = _state.update { s ->
        s.copy(selected = if (s.allSelected) emptySet() else s.rows.orEmpty().mapTo(LinkedHashSet()) { it.mediaId })
    }

    /** The selection, in the grid's order. */
    private fun selection(): List<String> = current.rows.orEmpty().filter { it.mediaId in current.selected }.map { it.mediaId }

    /**
     * Media [mediaIds] restored (one call each, a refusal does not stop the rest): what went leaves the trash and goes to
     * [restored]; every refused medium is named with its reason, one line per reason ([State.said]), and the trash read anew.
     */
    suspend fun restore(mediaIds: List<String>) = write(mediaIds, Msg.MEMORY_RESTORE_REFUSED, door::restore) { went -> if (went.isNotEmpty()) restored(went) }

    /** The selection restored ([restore]). */
    suspend fun restoreSelected() = restore(selection())

    /** *Delete forever* of [mediaIds] asked first (it is irreversible); only listed media. */
    fun askPurge(mediaIds: List<String>) = _state.update { s ->
        val listed = mediaIds.filter { id -> s.rows?.any { it.mediaId == id } == true }
        if (listed.isEmpty()) s else s.copy(purging = listed)
    }

    /** *Delete forever* of the selection asked first. */
    fun askPurgeSelected() = askPurge(selection())

    fun cancelPurge() = _state.update { it.copy(purging = null) }

    /**
     * Media [mediaIds] erased for good — the ones the person confirmed, handed in rather than read back from
     * [State.purging], since a dialog may clear its question before its button's action runs (`TrashSheet.purge`'s
     * lesson) —, one call each: what went leaves the trash; every refused medium is named with its reason, and the trash
     * read anew. The question is over either way.
     */
    suspend fun purge(mediaIds: List<String>) {
        _state.update { it.copy(purging = null) }
        write(mediaIds, Msg.MEMORY_PURGE_REFUSED, door::purge) {}
    }

    /** What [State.said] said was seen: it goes. */
    fun seen() = _state.update { it.copy(said = emptyList()) }

    /** The grid's tier of trashed medium [mediaId], whole, for the platform to decode; null where it shows a glyph or did not read. */
    suspend fun tile(mediaId: String): ByteArray? {
        val row = current.rows?.firstOrNull { it.mediaId == mediaId }?.takeIf { it.tile != null } ?: return null
        val blob = row.item.gridBlob ?: return null
        return runCatching { door.read(row.item, blob) }.getOrNull()
    }

    /** The trashed row listed under [mediaId], for a host that names rows by id (the bridge); null once it left. */
    fun row(mediaId: String): Row? = current.rows?.firstOrNull { it.mediaId == mediaId }

    private suspend fun write(
        mediaIds: List<String>, refusedMsg: Msg, call: suspend (String) -> GalleryModel.Removal, went: (List<String>) -> Unit,
    ) = acting.withLock {
        val rows = current.rows ?: return@withLock
        val targets = mediaIds.distinct().mapNotNull { id -> rows.firstOrNull { it.mediaId == id } }
        if (targets.isEmpty()) return@withLock
        // named before they leave: a name by its place needs the grid as it was
        val names = targets.map { it.named }
        val ids = targets.mapTo(HashSet()) { it.mediaId }
        _state.update { s -> s.copy(busy = true, said = emptyList(), rows = s.rows?.filter { it.mediaId !in ids }, selected = s.selected - ids) }
        val permits = Semaphore(CONCURRENCY)
        val results = coroutineScope {
            targets.map { t -> async { permits.withPermit { runCatching { call(t.mediaId) }.getOrDefault(GalleryModel.Removal.FAILED) } } }.awaitAll()
        }
        went(targets.filterIndexed { i, _ -> results[i] == GalleryModel.Removal.DONE }.map { it.mediaId })
        val refused = results.indices.filter { results[it] != GalleryModel.Removal.DONE }.map { names[it] to results[it] }
        val lines = refused.groupBy({ it.second }, { it.first }).map { (why, named) -> Notice(refusedMsg, Joined(named, ", "), Notice(reasonOf(why))) }
        _state.update { it.copy(busy = false, said = lines) }
        if (refused.isNotEmpty()) load()
    }

    private fun reasonOf(r: GalleryModel.Removal): Msg = when (r) {
        GalleryModel.Removal.GONE -> Msg.MEMORY_REFUSED_GONE
        GalleryModel.Removal.SCOPE_DELETING -> Msg.MEMORY_REFUSED_SCOPE_DELETING
        GalleryModel.Removal.BLOCKED -> Msg.MEMORY_REFUSED_BLOCKED
        GalleryModel.Removal.DONE, GalleryModel.Removal.FAILED -> Msg.MEMORY_REFUSED_FAILED
    }

    companion object {
        /** How many media are written at once: a selection's calls go out together, bounded (as a capture-time shift's). */
        const val CONCURRENCY = 4
    }
}
