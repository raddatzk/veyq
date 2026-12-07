package me.raddatz.veyq.mobile.memories

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import me.raddatz.veyq.mobile.crypto.BouncyCastlePrimitives
import me.raddatz.veyq.mobile.media.ByteSource
import me.raddatz.veyq.mobile.media.Derivation
import me.raddatz.veyq.mobile.navigation.Hidden
import me.raddatz.veyq.mobile.navigation.Home
import me.raddatz.veyq.mobile.navigation.HeaderAction
import me.raddatz.veyq.mobile.navigation.NodeAt
import me.raddatz.veyq.mobile.navigation.ShellModel
import me.raddatz.veyq.mobile.session.LiveHttp
import me.raddatz.veyq.mobile.session.LiveRun
import me.raddatz.veyq.mobile.session.NodeTrash
import me.raddatz.veyq.mobile.session.Throwaway
import me.raddatz.veyq.mobile.session.VeyqAccount
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A Memory's media trash on a running dev instance as a throwaway (ADR 0163 decision 2; `VEYQ_LIVE`,
 * `VEYQ_LIVE_THROWAWAY_ENV`), through the shell's door (`ShellModel.mediaTrash`) over a gallery the owner opened: two
 * photos uploaded with their tiers and trashed — one through the gallery, one through `MemoryMedia.trash` — are listed by
 * the trash with when each was deleted and the server's `purgeAfter`, each tile read; the first restored (back in the
 * gallery's rows), the second asked about and purged (gone from the trash and the listing). The Memory is trashed and
 * purged however it ends; everything else goes with the throwaway's erasure. Reported skipped without the two variables.
 */
class LiveMediaTrashTest {
    init { me.raddatz.veyq.mobile.TestApplications.install(MemoriesKinds) }

    private var run: LiveRun? = null

    @AfterTest
    fun takeOffTheDevices() { run?.removeAll() }

    @Test
    fun aTrashedMediumIsListedRestoredAndPurged() {
        val origin = Throwaway.origin()
        val t = Throwaway.accounts()
        val domain = t.env.getValue("VEYQ_TENANT_DOMAIN")
        val root = File(System.getProperty("veyq.repoRoot"))
        runBlocking {
            val live = LiveRun("VEYQ", t.file).also { run = it }
            val account = VeyqAccount.signIn(BouncyCastlePrimitives, origin, t.email(), t.env.getValue("VEYQ_PASSWORD"), t.env.getValue("VEYQ_SECRET_KEY"), live.device()) { block -> LiveHttp.client(block) }
            val tenant = account.open(account.tenants.first { it.domain == domain })
            val shell = ShellModel(tenant, Hidden({}, emptySet())) { System.currentTimeMillis() }
            shell.load(openLastUsed = false)
            val scopeId = assertNotNull(Home.defaultSpace(shell.state.first { it != null }!!.lists.spaces)?.scopeId, "no space")
            val name = "App trash ${System.currentTimeMillis() % 100_000}"
            val memory = assertNotNull(shell.createMemory(scopeId, null, name).node, "the Memory was not made").nodeId
            val uploads = shell.mediaUploads(me.raddatz.veyq.mobile.blob.UploadQueue(), object : Derivation.Deriver {
                override fun derive(source: me.raddatz.veyq.mobile.blob.UploadSource, type: String, done: (Derivation.Derived) -> Unit) =
                    done(Derivation.Derived(null, null, null, null))
            }, left = {}) {}
            val gallery = shell.galleryModel(NodeAt(scopeId, memory, "MEMORY", name), uploads)
            try {
                val photo = File(root, "src/web/src/features/memories/__fixtures__/exif-sample.jpg").readBytes()
                val ids = (1..2).map { i ->
                    val up = MediaUpload.upload(
                        tenant, scopeId, memory,
                        MediaUpload.Original(ByteSource(photo.size.toLong()) { from, length -> photo.copyOfRange(from.toInt(), minOf(photo.size.toLong(), from + length).toInt()) }, "image/jpeg", "Trash photo $i.jpg", 1_000_000L * i),
                        Derivation.Derived(photo, photo, 4032, 3024), System.currentTimeMillis(),
                    )
                    assertEquals(MediaUpload.Outcome.DONE, up.outcome, up.code)
                    up.mediaId!!
                }
                gallery.reload()
                gallery.state.first { s -> s.rows?.map { it.mediaId }?.containsAll(ids) == true }
                assertTrue(HeaderAction.TRASH in gallery.headerActions, "the owner's header offers no trash")
                gallery.trash(ids[0])
                assertEquals(GalleryModel.Removal.DONE, MemoryMedia.trash(tenant, scopeId, ids[1]))

                val trash = assertNotNull(shell.mediaTrash(gallery), "the shell offers the owner no media trash")
                trash.load()
                val rows = assertNotNull(trash.current.rows, "the trash did not read")
                assertEquals(ids.toSet(), rows.map { it.mediaId }.toSet())
                for (r in rows) {
                    assertTrue(r.deletedAt != null && r.purgeAfter != null, "the server served no deletedAt or purgeAfter for ${r.mediaId}")
                    assertEquals(MediaTrash.Kind.PHOTO, r.kind)
                    assertTrue(r.restorable)
                    assertTrue(trash.tile(r.mediaId)?.isNotEmpty() == true, "a trashed photo's tile did not read")
                }

                trash.restore(listOf(ids[0]))
                assertTrue(trash.current.said.isEmpty(), "the restore was refused: ${trash.current.said}")
                assertEquals(listOf(ids[1]), trash.current.rows!!.map { it.mediaId }, "the restored photo stayed in the trash")
                gallery.state.first { s -> s.rows?.any { it.mediaId == ids[0] } == true }

                trash.askPurge(listOf(ids[1]))
                assertEquals(listOf(ids[1]), trash.current.purging)
                trash.purge(listOf(ids[1]))
                assertTrue(trash.current.said.isEmpty(), "the purge was refused: ${trash.current.said}")
                assertTrue(trash.current.empty, "the purged photo stayed in the trash")
                assertEquals(emptyList(), MemoryMedia.trashed(tenant, scopeId, memory)!!.map { it.item.mediaId }, "the server still lists the purged photo as trashed")
                assertEquals(listOf(ids[0]), MemoryMedia.list(tenant, scopeId, memory)!!.items.map { it.mediaId })
                println("[live] two trashed photos listed with deletedAt and purgeAfter and their tiles; one restored into the gallery, one purged")
            } finally {
                gallery.close()
                uploads.close()
                runCatching { NodeTrash.delete(tenant, scopeId, memory) }
                runCatching { NodeTrash.purge(tenant, scopeId, memory) }
            }
        }
    }
}
