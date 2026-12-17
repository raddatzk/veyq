package me.raddatz.veyq.mobile.bridge

import me.raddatz.veyq.mobile.expenses.receiptsSkipped
import me.raddatz.veyq.mobile.depot.replaceOffered
import me.raddatz.veyq.mobile.depot.replaceStale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import me.raddatz.veyq.mobile.blob.RangeReader
import me.raddatz.veyq.mobile.crypto.BouncyCastlePrimitives
import me.raddatz.veyq.mobile.crypto.V1
import me.raddatz.veyq.mobile.session.DeviceAuthFailed
import me.raddatz.veyq.mobile.session.SoftwareDeviceKeys
import me.raddatz.veyq.mobile.navigation.ApplicationId
import me.raddatz.veyq.mobile.navigation.BarTab
import me.raddatz.veyq.mobile.navigation.Connection
import me.raddatz.veyq.mobile.navigation.FolderRef
import me.raddatz.veyq.mobile.navigation.NodeAt
import me.raddatz.veyq.mobile.AppKinds
import me.raddatz.veyq.mobile.navigation.Hidden
import me.raddatz.veyq.mobile.navigation.ObjectRef
import me.raddatz.veyq.mobile.navigation.SpaceRef
import me.raddatz.veyq.mobile.navigation.TenantRef
import me.raddatz.veyq.mobile.session.SessionModel
import me.raddatz.veyq.mobile.session.SessionModel.Gate
import me.raddatz.veyq.mobile.session.SignInFailure
import me.raddatz.veyq.mobile.session.StaySignedIn
import me.raddatz.veyq.mobile.session.TrustChange
import me.raddatz.veyq.mobile.session.TrustedDevice
import me.raddatz.veyq.mobile.words.Msg
import me.raddatz.veyq.mobile.words.Notice
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * The dispatch (ADR 0123's Consequences, the bridge) over a session door the test plays, as the host drives it: every
 * call and watch as JSON, every answer and update read back as the host reads it, a payload beside it. The tenant this
 * door opens is no `TenantSession`, so no shell and no Pot opens over it: the shell's, Search's and the Pot's calls are
 * refused here, and their dispatch is held by [LiveBridgeTest] over the real core (the shell and the Pot models take only
 * a `TenantSession`). The members' pictures and the readers need none: the test plays the pictures, and opens a reader
 * through the bridge's own door ([Bridge.openReader]) over a [RangeReader] of frames it holds.
 */
class DispatchTest {
    private data class Acc(override val key: String, override val tenants: List<TenantRef>) : Connection {
        override val label: String get() = key.substringBefore('#')
    }

    /** What reached the door's sign-in: the server, the email, the password, the Secret Key. */
    private val signIns = mutableListOf<List<String>>()

    private inner class Door : SessionModel.Door<Acc, String> {
        val accounts = mapOf("https://a.example" to Acc("a.example#u1", listOf(TenantRef("ta", "A", "a.example"), TenantRef("ta2", "A2", "a2.example"))))
        override fun trusted() = emptyList<TrustedDevice>()
        override suspend fun signIn(server: String, email: String, password: String, secretKey: String): Acc {
            signIns += listOf(server, email, password, secretKey)
            if (password != "right") throw SignInFailure(SignInFailure.Reason.CREDENTIALS)
            return accounts.getValue(server)
        }
        override val primitives = BouncyCastlePrimitives
        override suspend fun signInWithKey(server: String, email: String, password: String, secretKey: ByteArray): Acc = error("no kit reaches this door")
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
        override fun staySignedIn() = emptySet<StaySignedIn>() // no offer: the way in alone
        override fun declined(account: Acc) = false
        override fun setDeclined(account: Acc, declined: Boolean) {}

        /** The tenant's terms as read (null: the read fails, no gate), and each pair accepted. */
        var terms: me.raddatz.veyq.mobile.session.MemberTerms.Read? = null
        val accepted = mutableListOf<Pair<Int, Int>>()
        override suspend fun terms(session: String) = terms
        override suspend fun acceptTerms(session: String, revision: Int, operatorRevision: Int): me.raddatz.veyq.mobile.session.MemberTerms.Answer {
            accepted += revision to operatorRevision
            terms = terms?.let { me.raddatz.veyq.mobile.session.MemberTerms.Read(it.revision, it.operatorRevision, true, it.terms, it.section, it.record, it.origin) }
            return me.raddatz.veyq.mobile.session.MemberTerms.Answer.ACCEPTED
        }
    }

    /**
     * The terms gate (uc.account.accept-terms) crosses inside the session's gate, the terms in the host's language, and
     * `Session.AcceptTerms` passes it: the shell's gate without it after, the pair shown the pair accepted, a second accept
     * refused. Bitten by a dispatch that answers Done without asking the session (red: nothing accepted, the gate stands).
     */
    @Test
    fun theTermsGateCrossesInTheSessionsGateAndSessionAcceptTermsPassesIt() = runBlocking {
        val door = Door().apply {
            terms = me.raddatz.veyq.mobile.session.MemberTerms.Read(
                2, 1, false, mapOf("en" to "## Rules", "de" to "## Regeln"), mapOf("en" to "## Operator"), mapOf("en" to "### Record"), "https://a.example",
            )
        }
        val b = Bridge {
            val hidden = Hidden({}, emptySet())
            Composition(SessionModel(door, hidden, language = { "de" }), hidden, language = "de") { null }
        }
        val gate = b.watching(Watched.Session)
        assertEquals(Answer.Done, b.ask(Call.SessionStart))
        assertEquals(Answer.Done, b.ask(Call.SessionSignIn("a.example", "p@a.example", "right", "A3-SECRET")))
        val held = gate.until { ((it as Update.Session).gate as? Gate.Signed)?.terms }
        assertEquals("## Regeln", held.shown.terms)
        assertEquals("https://a.example/privacy#guest-write-record", held.shown.privacyUrl)
        assertEquals(Answer.Done, b.ask(Call.SessionAcceptTerms))
        gate.until { ((it as Update.Session).gate as? Gate.Signed)?.takeIf { g -> g.terms == null } }
        assertEquals(listOf(2 to 1), door.accepted)
        assertEquals(Answer.Refused(Answer.Why.NOT_OFFERED), b.ask(Call.SessionAcceptTerms))
        assertEquals(listOf(2 to 1), door.accepted)
        b.shutdown()
    }

    /**
     * The owner's terms editor's changes are the core's draft rules, applied in the host's order and previewed in the host's
     * language; the members' and the terms' tenant calls are refused without a tenant (uc.admin.tenant-terms,
     * uc.spaces.remove-tenant-member). Bitten by a dispatch that hands the draft back unchanged (red: no German added).
     */
    @Test
    fun theTermsEditorsChangesAreTheCoresDraftAndTheMembersCallsNeedATenant() = runBlocking {
        val b = bridge()
        val none = me.raddatz.veyq.mobile.session.MemberTerms.TermsDraft(0, emptyList())
        val added = b.ask(Call.SettingsTermsEdit(none, TermsChange.ADD, "de")) as Answer.TermsDrafted
        assertEquals(listOf("de"), added.draft.texts.map { it.lang })
        val typed = b.ask(Call.SettingsTermsEdit(added.draft, TermsChange.TEXT, "de", "## Regeln")) as Answer.TermsDrafted
        assertEquals("## Regeln", typed.preview, "the only language with text is the preview's")
        val template = b.ask(Call.SettingsTermsEdit(typed.draft, TermsChange.TEMPLATE, "de")) as Answer.TermsDrafted
        assertTrue(template.draft.texts.single().text.startsWith("# Nutzungsbedingungen"))
        val removed = b.ask(Call.SettingsTermsEdit(template.draft, TermsChange.REMOVE, "de")) as Answer.TermsDrafted
        assertEquals(emptyList(), removed.draft.texts)
        for (c in listOf(
            Call.SettingsMembers, Call.SettingsMemberRole("u2", true), Call.SettingsMemberRemove("u2", true), Call.SettingsMemberRemove("u2", false, newLock = true),
            Call.SettingsMembersNewLock, Call.SettingsMembersLeave, Call.SettingsMembersRevokeLinks, Call.SettingsMembersRequeue, Call.SettingsGroupRequeue("s"), Call.ShellSpacePicture("s"), Call.SettingsIcon("s"), Call.SettingsIconSet("s", "/p.jpg", me.raddatz.veyq.mobile.session.CoverFrame.Pose(1.0, 0.5, 0.5)),
            Call.SettingsIconClear("s"), Call.SettingsTermsEditing, Call.SettingsTermsSave(none),
        )) {
            assertEquals(Answer.Refused(Answer.Why.NO_TENANT_OPEN), b.ask(c), "$c")
        }
        b.shutdown()
    }

    /**
     * A place's arrival tells the host what to show (inbox #1424): a moved shell is [DeepScreen.PLACE], so a host showing
     * Settings over the shell lets it go — on Windows the place stayed hidden under Settings while the answer said only
     * OPEN; nothing moved, or held for a shell, stays OPEN. Bitten by answering a moved shell OPEN (red).
     */
    @Test
    fun aMovedShellIsAnsweredAsThePlaceNotAsTheAppWhereItIs() {
        assertEquals(Answer.DeepLinked(DeepScreen.PLACE), deepLinked(me.raddatz.veyq.mobile.navigation.Arrived.Opened))
        assertEquals(Answer.DeepLinked(DeepScreen.OPEN), deepLinked(me.raddatz.veyq.mobile.navigation.Arrived.NotHere))
        assertEquals(Answer.DeepLinked(DeepScreen.OPEN), deepLinked(me.raddatz.veyq.mobile.navigation.Arrived.Waiting))
        assertEquals(Answer.DeepLinked(DeepScreen.SETTINGS, "tenant-members"), deepLinked(me.raddatz.veyq.mobile.navigation.Arrived.Settings("tenant-members")))
    }

    /**
     * A member's own web link pasted into *Open a link* (inbox #1415) is the shell's, never the share check's: while the
     * start still decides it waits for the shell an unlock opens (the field closes), and on the sign-in, with no account to
     * open it, it is refused as not open here. Bitten by a `Received.Open` without its place branch (red: `NOT_A_SHARE`).
     */
    @Test
    fun aMembersLinkWaitsForTheShellOrIsNotOpenHere() = runBlocking {
        val b = bridge()
        val link = "https://veyq.localhost/#~me/reise/memories/rom"
        assertEquals(Answer.DeepLinked(DeepScreen.OPEN), b.ask(Call.ReceivedOpen(link)), "held while the start decides")
        assertEquals(Answer.Done, b.ask(Call.SessionStart))
        assertEquals(Answer.ReceivedProblem(Msg.LINK_PROBLEM_NOT_OPEN_HERE, browser = false), b.ask(Call.ReceivedOpen(link)))
        assertEquals(Answer.ReceivedProblem(Msg.LINK_PROBLEM_NOT_A_SHARE, browser = false), b.ask(Call.ReceivedOpen("https://veyq.localhost/nothing#tok")))
        // a recovery's mailed link is its finish's, never a place: with no finish in this composition it is not offered
        assertEquals(Answer.Refused(Answer.Why.NOT_OFFERED), b.ask(Call.ReceivedOpen("https://veyq.localhost/recover#tok")))
        b.shutdown()
    }

    /**
     * An invite link pasted into *Open a link* goes to its join, never to the share page's refusal (ADR 0111, ADR 0129):
     * with no join to open (this composition has none) it is refused as not offered, where a share's check would have
     * said `NOT_A_SHARE`; the owner's invite calls need a tenant and the join's calls a join. Bitten by a `Received.Open`
     * that does not look for an invite first (red: the share's `ReceivedProblem`).
     */
    @Test
    fun anInviteLinkGoesToItsJoinAndTheInviteCallsNeedATenant() = runBlocking {
        val b = bridge()
        assertEquals(Answer.Refused(Answer.Why.NOT_OFFERED), b.ask(Call.ReceivedOpen("https://veyq.localhost/tenant/accept#tok.sealed.R0SE1N7AKE")))
        assertEquals(Answer.Refused(Answer.Why.NOT_OFFERED), b.ask(Call.ReceivedOpen("You are invited to “F”. Open this link to join:\nhttps://veyq.localhost/tenant/accept#tok.s.R0SE1N7AKE")), "the whole message pasted")
        assertTrue(b.ask(Call.ReceivedOpen("https://veyq.localhost/tenant/other#tok")) is Answer.ReceivedProblem, "a path that is no invite is the share check's")
        for (c in listOf(Call.SettingsInviteLink("Oma"), Call.SettingsInviteMail("sam@veyq.localhost"), Call.SettingsInviteRevoke("i"), Call.SettingsInviteLabel("i", "x"), Call.SettingsGroups, Call.SettingsGroupCreate("g"), Call.SettingsGroupRemove("g", "u"), Call.SettingsGroupLeave("g"), Call.SettingsGroupInvitations, Call.SettingsGroupNewLock("g"), Call.SettingsGroupRevokeLinks("g"))) {
            assertEquals(Answer.Refused(Answer.Why.NO_TENANT_OPEN), b.ask(c), "$c")
        }
        for (c in listOf(Call.JoinCode(9, "x"), Call.JoinFinish(9), Call.JoinOpen(9), Call.JoinClose(9), Call.JoinRemovePicture(9), Call.JoinPictureBytes(9), Call.JoinPicture(9, "/p.jpg", me.raddatz.veyq.mobile.session.CoverFrame.Pose(1.0, 0.5, 0.5)))) {
            assertEquals(Answer.Refused(Answer.Why.NO_SUCH_FLOW), b.ask(c), "$c")
        }
        b.shutdown()
    }

    private fun bridge() = Bridge {
        val hidden = Hidden({}, emptySet())
        Composition(SessionModel(Door(), hidden), hidden) { null }
    }

    /** The pictures the played tenant's core holds, and how often the bridge asked them read. */
    private val pictures = MutableStateFlow<Map<String, ByteArray>>(emptyMap())
    private val picturesLoaded = java.util.concurrent.atomic.AtomicInteger()

    /** Completed by the first read of [pictures]: the bridge launches it as the tenant opens, so a test waits for it. */
    private val picturesRead = kotlinx.coroutines.CompletableDeferred<Unit>()

    /** A bridge whose session opens a tenant: no shell, no Pot, the member "u1" and [pictures]. */
    private fun bridgeWithTenant() = Bridge {
        val hidden = Hidden({}, emptySet())
        Composition(SessionModel(Door(), hidden), hidden) { _ ->
            Tenant(shell = null, pot = null, me = "u1", pictures = pictures, loadPictures = { picturesLoaded.incrementAndGet(); picturesRead.complete(Unit) })
        }
    }

    private suspend fun Bridge<*, *>.signedIn() {
        val gate = watching(Watched.Session)
        assertEquals(Answer.Done, ask(Call.SessionStart))
        assertEquals(Answer.Done, ask(Call.SessionSignIn("a.example", "p@a.example", "right", "A3-SECRET")))
        gate.until { (it as Update.Session).gate as? Gate.Signed }
        unwatch(gate.id)
    }

    private val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 0x0d, 0x0a, 0x1a, 0x0a, 0, 0, 0, 13, 7)

    /**
     * A WebP the host cannot decode goes in beside the call and comes back as the core's PNG, no tenant needed; no payload,
     * what the decoder refuses, and a core without one (the JVM's default) are refused. Bitten by a dispatch that ignores
     * the payload (red: the decoder saw nothing).
     */
    @Test
    fun aPictureTheHostCannotDecodeIsAnsweredAsThePngTheCoreDecoded() = runBlocking {
        val webp = "RIFF".encodeToByteArray() + ByteArray(4) + "WEBPVP8L".encodeToByteArray()
        val seen = mutableListOf<List<Byte>>()
        val b = Bridge {
            val hidden = Hidden({}, emptySet())
            Composition(SessionModel(Door(), hidden), hidden, webp = { bytes ->
                seen += bytes.toList()
                if (bytes.contentEquals(webp)) png else null
            }) { null }
        }
        val (answer, bytes) = b.askWithPayload(wire.encodeToString(Call.serializer(), Call.PictureDecode), inbound = webp)
        assertEquals(Answer.Bytes("image/png"), answer)
        assertEquals(png.toList(), bytes!!.toList())
        assertEquals(listOf(webp.toList()), seen, "the decoder got the payload")
        assertEquals(Answer.Refused(Answer.Why.NOT_A_PICTURE), b.askWith(Call.PictureDecode, "GIF89a".encodeToByteArray()))
        assertEquals(Answer.Refused(Answer.Why.NOT_A_PICTURE), b.askWith(Call.PictureDecode, null), "no payload")
        b.shutdown()
        val none = bridge()
        assertEquals(Answer.Refused(Answer.Why.NOT_A_PICTURE), none.askWith(Call.PictureDecode, webp), "a core without a decoder")
        none.shutdown()
    }

    @Test
    fun aMembersPictureIsAnsweredAsBytesBesideTheJsonAndTheLetterIsRefused() = runBlocking {
        val b = bridgeWithTenant()
        b.signedIn()
        // launched as the tenant opens (`Bridge.opened`): awaited, never a fixed wait a slow runner outlasts
        kotlinx.coroutines.withTimeout(10.seconds) { picturesRead.await() }
        assertEquals(1, picturesLoaded.get(), "the tenant's pictures were not read as it opened")
        assertEquals(Answer.Refused(Answer.Why.NO_PICTURE), b.ask(Call.AvatarPicture("u1")), "a picture before the core held one")
        val gif = "GIF89a".encodeToByteArray() + ByteArray(30) { it.toByte() }
        pictures.value = mapOf("u1" to png, "u2" to gif, "u3" to "not an image".encodeToByteArray())

        val (answer, bytes) = b.askWithPayload(Call.AvatarPicture("u1"))
        assertEquals(Answer.Bytes("image/png"), answer)
        assertEquals(png.toList(), bytes!!.toList())
        // the type is the core's sniff of the bytes; none where it knows none
        assertEquals(Answer.Bytes("image/gif"), b.askWithPayload(Call.AvatarPicture("u2")).first)
        assertEquals(Answer.Bytes(null), b.askWithPayload(Call.AvatarPicture("u3")).first)
        assertEquals(Answer.Refused(Answer.Why.NO_PICTURE), b.ask(Call.AvatarPicture("u9")))
        b.shutdown()
    }

    @Test
    fun aReaderIsReadBackwardsInUnevenRangesToTheSameBytesAndClosesWithItsTenant() = runBlocking {
        val frame = V1.FRAME_PLAINTEXT
        val data = ByteArray(3 * frame + 12_345) { (it * 31 + it / 7).toByte() }
        val frames = (data.indices step frame).map { data.copyOfRange(it, minOf(data.size, it + frame)) }
        fun reader() = RangeReader(data.size.toLong(), frames.size) { first, until, sink -> (first until until).forEach { sink(frames[it]) } }

        val b = bridgeWithTenant()
        assertEquals(Answer.Refused(Answer.Why.NO_TENANT_OPEN), b.openReader(reader(), null), "a reader with no tenant open")
        b.signedIn()
        val opened = b.openReader(reader(), "video/mp4") as Answer.Reader
        assertEquals(Answer.Reader(opened.reader, data.size.toLong(), "video/mp4"), opened)

        // from the end towards the start, in ranges of uneven lengths that straddle the frames' bounds
        val lengths = listOf(1, 7, 65_537, frame + 1, 100_003, 3, frame - 1)
        val got = ArrayList<ByteArray>()
        var end = data.size.toLong()
        var i = 0
        while (end > 0) {
            val length = minOf(lengths[i++ % lengths.size].toLong(), end).toInt()
            val (answer, bytes) = b.askWithPayload(Call.ReaderRead(opened.reader, end - length, length))
            assertEquals(Answer.Bytes(null), answer)
            assertEquals(length, bytes!!.size, "the range at ${end - length}")
            got.add(0, bytes)
            end -= length
        }
        assertTrue(got.size > 10)
        assertEquals(data.toList(), got.reduce { a, x -> a + x }.toList())
        // fewer only at the end, none from the end on — an empty payload, still one
        assertEquals(5, b.askWithPayload(Call.ReaderRead(opened.reader, data.size - 5L, 4096)).second!!.size)
        assertEquals(0, b.askWithPayload(Call.ReaderRead(opened.reader, data.size.toLong(), 4096)).second!!.size)
        assertEquals(Answer.Failed("IllegalArgumentException"), b.ask(Call.ReaderRead(opened.reader, -1, 4)))

        assertEquals(Answer.Done, b.ask(Call.ReaderClose(opened.reader)))
        assertEquals(Answer.Refused(Answer.Why.NO_SUCH_READER), b.ask(Call.ReaderRead(opened.reader, 0, 4)))
        assertEquals(Answer.Refused(Answer.Why.NO_SUCH_READER), b.ask(Call.ReaderClose(opened.reader)))

        // every reader of a tenant closes when the tenant does: a switch to another, and a sign-out
        val held = (b.openReader(reader(), null) as Answer.Reader).reader
        assertEquals(Answer.Bytes(null), b.askWithPayload(Call.ReaderRead(held, 0, 4)).first)
        assertEquals(Answer.Done, b.ask(Call.SessionSwitchTo("a.example#u1", "ta2")))
        assertEquals(Answer.Refused(Answer.Why.NO_SUCH_READER), b.ask(Call.ReaderRead(held, 0, 4)), "a reader outlived its tenant")
        val again = (b.openReader(reader(), null) as Answer.Reader).reader
        assertEquals(Answer.Done, b.ask(Call.SessionSignOut("a.example#u1")))
        assertEquals(Answer.Refused(Answer.Why.NO_SUCH_READER), b.ask(Call.ReaderRead(again, 0, 4)), "a reader outlived the sign-out")
        b.shutdown()
    }

    @Test
    fun theWayInIsDrivenByCallsAndItsGateArrivesOnTheWatch() = runBlocking {
        val b = bridge()
        val gate = b.watching(Watched.Session)
        assertEquals(Update.Session(Gate.Starting), gate.next())

        assertEquals(Answer.Done, b.ask(Call.SessionStart))
        assertEquals(Update.Session(Gate.SignIn()), gate.until { (it as Update.Session).takeIf { u -> u.gate is Gate.SignIn } })

        assertEquals(Answer.Done, b.ask(Call.SessionSignIn("a.example", "p@a.example", "wrong", "A3-SECRET")))
        assertEquals(
            Gate.SignIn(error = Msg.SIGNIN_ERROR_CREDENTIALS, server = "a.example", email = "p@a.example"),
            gate.until { (it as Update.Session).gate.takeIf { g -> g is Gate.SignIn && g.error != null } },
        )
        assertEquals(Answer.Done, b.ask(Call.SessionSignIn("a.example", "p@a.example", "right", "A3-SECRET")))
        assertEquals(Gate.Signed("a.example#u1", "ta"), gate.until { (it as Update.Session).gate as? Gate.Signed })
        // what the person typed reaches the core unchanged, the server as typed made an origin by the core
        assertEquals(listOf("https://a.example", "p@a.example", "right", "A3-SECRET"), signIns.last())

        assertEquals(Answer.Done, b.ask(Call.SessionSwitchTo("a.example#u1", "ta2")))
        assertEquals(Gate.Signed("a.example#u1", "ta2"), gate.until { ((it as Update.Session).gate as? Gate.Signed)?.takeIf { s -> !s.switching && s.tenantId == "ta2" } })
        assertEquals(Answer.Refused(Answer.Why.NO_SUCH_CONNECTION), b.ask(Call.SessionSwitchTo("b.example#u2", "ta")))
        assertEquals(Answer.Refused(Answer.Why.NO_SUCH_TENANT), b.ask(Call.SessionSwitchTo("a.example#u1", "tz")))

        assertEquals(Answer.Done, b.ask(Call.SessionSignOut("a.example#u1")))
        assertIs<Gate.SignIn>(gate.until { (it as Update.Session).gate.takeIf { g -> g is Gate.SignIn } })
        b.shutdown()
    }

    /**
     * What a device keeps across starts, as its store and its keys would: the trusted records, the DEVICE_KEY wraps as the
     * server holds them, the accounts whose offer the person declined, and [keys] — core's [SoftwareDeviceKeys], whose
     * prompt the test plays. A new bridge over the same [Kept] is the app started again.
     */
    private class Kept {
        val keys = SoftwareDeviceKeys(BouncyCastlePrimitives)
        val records = java.util.concurrent.CopyOnWriteArrayList<TrustedDevice>()
        val sealed = java.util.concurrent.ConcurrentHashMap<String, Pair<ByteArray, ByteArray>>()
        val declined = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        val passwords = java.util.concurrent.CopyOnWriteArrayList<String>()
        @Volatile var waiting = 0
    }

    /**
     * A door whose trust goes through [Kept.keys] as `AccountDoor`'s does through a platform's: the sign-in holds the
     * password trust; staying signed in seals under the level's unlock key (the person asked at PRESENCE), a resume opens
     * it at the record's level (asked again; a cancel is `DEVICE_AUTH_CANCELLED`); the levels offered are the keys' own.
     */
    private class TrustingDoor(private val kept: Kept) : SessionModel.Door<Acc, String> {
        private val account = Acc("a.example#u1", listOf(TenantRef("ta", "A", "a.example"), TenantRef("ta2", "A2", "a2.example")))
        private val masterKey = ByteArray(32) { it.toByte() }
        private val aad = "veyq/v1/device-key-wrap".encodeToByteArray()

        override fun trusted() = kept.records.toList()
        override suspend fun signIn(server: String, email: String, password: String, secretKey: String): Acc =
            if (password == "right") account else throw SignInFailure(SignInFailure.Reason.CREDENTIALS)
        override val primitives = BouncyCastlePrimitives
        override suspend fun signInWithKey(server: String, email: String, password: String, secretKey: ByteArray): Acc = error("no kit reaches this door")
        override suspend fun unlockOnDevice(record: TrustedDevice, password: String): Acc =
            if (password == "right") account else throw SignInFailure(SignInFailure.Reason.CREDENTIALS)
        override suspend fun resume(record: TrustedDevice): Acc {
            val (iv, sealed) = kept.sealed[record.key] ?: throw SignInFailure(SignInFailure.Reason.DEVICE_NOT_TRUSTED)
            try {
                kept.keys.openUnlockable(iv, sealed, aad, record.unlockLevel!!)
            } catch (e: DeviceAuthFailed) {
                throw SignInFailure(if (e.cancelled) SignInFailure.Reason.DEVICE_AUTH_CANCELLED else SignInFailure.Reason.DEVICE_NOT_TRUSTED)
            }
            return account
        }
        private fun keep(account: Acc, method: TrustedDevice.Method, level: StaySignedIn?) {
            kept.records.removeIf { it.key == account.key }
            kept.records.add(0, TrustedDevice("https://a.example", "p@a.example", "u1", method, "w1", "alias", level))
        }
        override suspend fun trust(account: Acc, password: String) = keep(account, TrustedDevice.Method.DEVICE, null)
        override suspend fun stay(account: Acc, level: StaySignedIn): TrustChange {
            kept.sealed[account.key] = try {
                kept.keys.sealUnlockable(masterKey, aad, level)
            } catch (e: DeviceAuthFailed) {
                return if (e.cancelled) TrustChange.CANCELLED else TrustChange.FAILED
            }
            keep(account, TrustedDevice.Method.DEVICE_KEY, level)
            return TrustChange.DONE
        }
        override suspend fun trustWithPassword(account: Acc, password: String): TrustChange {
            kept.passwords += password
            if (password != "right") return TrustChange.WRONG_PASSWORD
            kept.sealed.remove(account.key)
            keep(account, TrustedDevice.Method.DEVICE, null)
            return TrustChange.DONE
        }
        override fun defaultTenant(account: Acc) = account.tenants.firstOrNull()
        override fun trustedBy(account: Acc) = kept.records.firstOrNull { it.key == account.key }
        override suspend fun open(account: Acc, tenant: TenantRef) = "${account.key}/${tenant.tenantId}"
        override suspend fun spaces(session: String) = listOf(SpaceRef(session, "SHARED", session))
        override suspend fun signOut(account: Acc) { kept.records.removeIf { it.key == account.key && it.method == TrustedDevice.Method.DEVICE_KEY } }
        override suspend fun forgetDevice(account: Acc) { kept.records.removeIf { it.key == account.key } }
        override suspend fun forgetRecord(record: TrustedDevice) { kept.records.removeIf { it.key == record.key } }
        override fun waiting(record: TrustedDevice) = kept.waiting
        override fun staySignedIn() = kept.keys.staySignedIn
        override fun declined(account: Acc) = account.key in kept.declined
        override fun setDeclined(account: Acc, declined: Boolean) { if (declined) kept.declined += account.key else kept.declined -= account.key }
    }

    /** The app started over what [kept] holds. */
    private fun started(kept: Kept) = Bridge {
        val hidden = Hidden({}, emptySet())
        Composition(SessionModel(TrustingDoor(kept), hidden), hidden) { null }
    }

    private val both = listOf(StaySignedIn.PRESENCE, StaySignedIn.LOGIN)

    /** Signs in and answers the offer the gate carries: at [level], or "Not now" for null. */
    private suspend fun Bridge<*, *>.signIn(level: StaySignedIn?) {
        val gate = watching(Watched.Session)
        assertEquals(Answer.Done, ask(Call.SessionStart))
        assertEquals(Answer.Done, ask(Call.SessionSignIn("a.example", "p@a.example", "right", "A3-SECRET")))
        val signed = gate.until { (it as Update.Session).gate as? Gate.Signed }
        assertEquals(SessionModel.Offer("a.example#u1", both), signed.offer, "the sign-in did not carry the offer")
        assertEquals(Answer.Done, ask(if (level == null) Call.SessionNotNow else Call.SessionStaySignedIn(level)))
        assertEquals(Gate.Signed("a.example#u1", "ta"), gate.until { ((it as Update.Session).gate as? Gate.Signed)?.takeIf { s -> s.offer == null } })
        unwatch(gate.id)
    }

    @Test
    fun notNowKeepsThePasswordTrustTheNextStartUnlocksWithItAndNoOfferReturns() = runBlocking {
        val kept = Kept()
        started(kept).apply { signIn(level = null) }.shutdown()
        val record = kept.records.single()
        assertEquals(TrustedDevice.Method.DEVICE, record.method)
        assertEquals(setOf("a.example#u1"), kept.declined, "Not now was not remembered")

        val b = started(kept)
        val gate = b.watching(Watched.Session)
        assertEquals(Answer.Done, b.ask(Call.SessionStart))
        assertEquals(Update.Session(Gate.Unlock(record)), gate.until { (it as Update.Session).takeIf { u -> u.gate is Gate.Unlock } })
        assertEquals(Answer.Done, b.ask(Call.SessionUnlock("wrong")))
        assertEquals(Gate.Unlock(record, error = Msg.SIGNIN_ERROR_CREDENTIALS), b.gateNow())
        assertEquals(Answer.Done, b.ask(Call.SessionUnlock("right")))
        assertEquals(Gate.Signed("a.example#u1", "ta"), b.gateNow(), "the declined offer came back")
        assertEquals(0, kept.keys.prompts, "a password unlock asked for the person")
        assertEquals(Answer.Refused(Answer.Why.NO_OFFER), b.ask(Call.SessionNotNow))
        assertEquals(Answer.Refused(Answer.Why.NO_OFFER), b.ask(Call.SessionStaySignedIn(StaySignedIn.LOGIN)))
        b.shutdown()
    }

    @Test
    fun theOfferAtPresenceResumesTheNextStartAndACancelledPromptKeepsTheOfferThenTheUnlock() = runBlocking {
        val kept = Kept()
        // the offer's prompt cancelled: refused as such, the offer stands; taken then
        started(kept).apply {
            val gate = watching(Watched.Session)
            assertEquals(Answer.Done, ask(Call.SessionStart))
            assertEquals(Answer.Done, ask(Call.SessionSignIn("a.example", "p@a.example", "right", "A3-SECRET")))
            gate.until { (it as Update.Session).gate as? Gate.Signed }
            kept.keys.authenticates = false
            assertEquals(Answer.Refused(Answer.Why.TRUST_CANCELLED), ask(Call.SessionStaySignedIn(StaySignedIn.PRESENCE)))
            assertEquals(SessionModel.Offer("a.example#u1", both), (gateNow() as Gate.Signed).offer, "a cancelled prompt ended the offer")
            assertEquals(TrustedDevice.Method.DEVICE, kept.records.single().method)
            kept.keys.authenticates = true
            assertEquals(Answer.Done, ask(Call.SessionStaySignedIn(StaySignedIn.PRESENCE)))
            assertNull((gateNow() as Gate.Signed).offer)
        }.shutdown()
        val record = kept.records.single()
        assertEquals(TrustedDevice.Method.DEVICE_KEY, record.method)
        assertEquals(StaySignedIn.PRESENCE, record.level)
        assertEquals(2, kept.keys.prompts, "staying signed in at presence did not ask the person at enrolment")

        // started again: resumed, the person asked once, nothing typed, no offer
        started(kept).apply {
            assertEquals(Answer.Done, ask(Call.SessionStart))
            assertEquals(Gate.Signed("a.example#u1", "ta"), gateNow())
        }.shutdown()
        assertEquals(3, kept.keys.prompts)

        // started again, the prompt cancelled: the unlock shows, and a cancel there keeps it
        kept.keys.authenticates = false
        val b = started(kept)
        assertEquals(Answer.Done, b.ask(Call.SessionStart))
        assertEquals(Gate.Unlock(record), b.gateNow())
        assertEquals(Answer.Done, b.ask(Call.SessionUnlock("")))
        assertEquals(Gate.Unlock(record), b.gateNow(), "a cancelled prompt left the unlock")

        // the unlock by the device key: the core asks the person itself, nothing typed crosses
        kept.keys.authenticates = true
        assertEquals(Answer.Done, b.ask(Call.SessionUnlock("")))
        assertEquals(Gate.Signed("a.example#u1", "ta"), b.gateNow())
        b.shutdown()
    }

    @Test
    fun aRememberedAccountsUnlockCarriesItsLevel() = runBlocking {
        val kept = Kept()
        started(kept).apply { signIn(StaySignedIn.LOGIN) }.shutdown()
        val record = kept.records.single()
        assertEquals(StaySignedIn.LOGIN, record.level)
        assertEquals(0, kept.keys.prompts, "the login level asked the person")
        // a login key that no longer opens (a keyring reset): the unlock shows, saying which level it is
        kept.keys.deleteUnlockKey(StaySignedIn.LOGIN)
        val b = started(kept)
        val gate = b.watching(Watched.Session)
        assertEquals(Answer.Done, b.ask(Call.SessionStart))
        val unlock = gate.until { (it as Update.Session).gate as? Gate.Unlock }
        assertEquals(StaySignedIn.LOGIN, unlock.record.level)
        b.shutdown()
    }

    @Test
    fun theOfferFollowsTheStoreAndOtherAccountAndAddServerReachTheSignIn() = runBlocking {
        val kept = Kept()
        kept.keys.staySignedIn = setOf(StaySignedIn.LOGIN)
        val b = started(kept)
        val gate = b.watching(Watched.Session)
        assertEquals(Answer.Done, b.ask(Call.SessionStart))
        assertEquals(Answer.Done, b.ask(Call.SessionSignIn("a.example", "p@a.example", "right", "A3-SECRET")))
        assertEquals(SessionModel.Offer("a.example#u1", listOf(StaySignedIn.LOGIN)), gate.until { ((it as Update.Session).gate as? Gate.Signed)?.offer })
        // a level the device does not offer is refused, and ends the offer
        assertEquals(Answer.Refused(Answer.Why.TRUST_FAILED), b.ask(Call.SessionStaySignedIn(StaySignedIn.PRESENCE)))
        assertEquals(Gate.Signed("a.example#u1", "ta"), b.gateNow())

        // "Add server": the sign-in again, a store that keeps nothing now offers nothing after it
        kept.keys.staySignedIn = emptySet()
        assertEquals(Answer.Done, b.ask(Call.SessionAddServer))
        assertEquals(Update.Session(Gate.SignIn(adding = true)), gate.until { (it as Update.Session).takeIf { u -> u.gate is Gate.SignIn } })
        assertEquals(Answer.Done, b.ask(Call.SessionCancelAdd))
        assertEquals(Gate.Signed("a.example#u1", "ta"), gate.until { (it as Update.Session).gate as? Gate.Signed })
        assertEquals(Answer.Done, b.ask(Call.SessionAddServer))
        gate.until { (it as Update.Session).gate as? Gate.SignIn }
        assertEquals(Answer.Done, b.ask(Call.SessionSignIn("a.example", "p@a.example", "right", "A3-SECRET")))
        assertNull(gate.until { (it as Update.Session).gate as? Gate.Signed }.offer)
        b.shutdown()

        // "Another account" from the unlock
        val c = started(kept)
        val gate2 = c.watching(Watched.Session)
        assertEquals(Answer.Done, c.ask(Call.SessionStart))
        gate2.until { (it as Update.Session).gate as? Gate.Unlock }
        assertEquals(Answer.Done, c.ask(Call.SessionOtherAccount))
        assertEquals(Update.Session(Gate.SignIn()), gate2.until { (it as Update.Session).takeIf { u -> u.gate is Gate.SignIn } })
        c.shutdown()

        // "Stop trusting this device" from the unlock (inbox #1052): always asked first, the writes waiting named in the one question, then forgotten here, the sign-in next
        val d = started(kept)
        val gate3 = d.watching(Watched.Session)
        assertEquals(Answer.Done, d.ask(Call.SessionStart))
        gate3.until { (it as Update.Session).gate as? Gate.Unlock }
        val plain = (d.ask(Call.UnlockForgetAsk) as Answer.QueuedAsked).ask
        assertEquals(Notice(Msg.UNLOCK_FORGET_CONFIRM), plain?.question, "nothing waits: still asked (owner 2026-11-22)")
        assertEquals(Msg.MANAGE_FORGET_DEVICE, plain?.confirm)
        kept.waiting = 2
        val asked = (d.ask(Call.UnlockForgetAsk) as Answer.QueuedAsked).ask
        assertEquals(Msg.OFFLINE_STOP_TRUSTING_ANYWAY, asked?.confirm)
        assertEquals(Notice(Msg.UNLOCK_FORGET_CONFIRM_WRITES_LOST, 2), asked?.question)
        assertEquals(Answer.Done, d.ask(Call.SessionForgetUnlocked))
        assertEquals(Update.Session(Gate.SignIn()), gate3.until { (it as Update.Session).takeIf { u -> u.gate is Gate.SignIn } })
        assertTrue(kept.records.isEmpty(), "the record outlived its forget")
        assertEquals(Answer.Refused(Answer.Why.NOT_OFFERED), d.ask(Call.SessionForgetUnlocked), "outside the unlock nothing is forgotten")
        d.shutdown()
    }

    @Test
    fun manageServersShowsEachServersLevelChangesItGoesBackToThePasswordTrustAndForgetDeviceEndsIt() = runBlocking {
        val kept = Kept()
        val b = started(kept)
        val manage = b.watching(Watched.Manage)
        assertEquals(Update.Manage(null), manage.next())
        b.signIn(StaySignedIn.PRESENCE)

        assertEquals(Answer.Done, b.ask(Call.ManageOpen))
        val open = manage.until { (it as Update.Manage).servers?.takeIf { s -> s.single().tenants.all { t -> t.spaces != null } } }
        val server = open.single()
        assertEquals("a.example#u1", server.connection)
        assertEquals(TrustedDevice.Method.DEVICE_KEY, server.trusted)
        assertEquals(StaySignedIn.PRESENCE, server.level)
        assertEquals(both, server.levels)
        assertEquals(listOf("ta", "ta2"), server.tenants.map { it.tenant.tenantId })
        val (current, other) = server.tenants
        assertTrue(current.current && current.shown && !current.switchable)
        assertTrue(!other.current && other.shown && other.switchable)
        assertEquals(listOf("a.example#u1/ta"), current.spaces!!.map { it.space.scopeId })

        // to the other level
        assertEquals(Answer.Refused(Answer.Why.NO_SUCH_CONNECTION), b.ask(Call.ManageStaySignedIn("b.example#u2", StaySignedIn.LOGIN)))
        assertEquals(Answer.Done, b.ask(Call.ManageStaySignedIn("a.example#u1", StaySignedIn.LOGIN)))
        manage.until { (it as Update.Manage).servers?.single()?.takeIf { s -> s.level == StaySignedIn.LOGIN } }
        assertEquals(StaySignedIn.LOGIN, kept.records.single().level)

        // back to the password trust: the password reaches the core, a wrong one is said so
        assertEquals(Answer.Refused(Answer.Why.NO_SUCH_CONNECTION), b.ask(Call.ManagePasswordTrust("b.example#u2", "right")))
        assertEquals(Answer.Refused(Answer.Why.WRONG_PASSWORD), b.ask(Call.ManagePasswordTrust("a.example#u1", "wrong")))
        assertEquals(Answer.Done, b.ask(Call.ManagePasswordTrust("a.example#u1", "right")))
        assertEquals(listOf("wrong", "right"), kept.passwords)
        val back = manage.until { (it as Update.Manage).servers?.single()?.takeIf { s -> s.trusted == TrustedDevice.Method.DEVICE } }
        assertNull(back.level)

        assertEquals(Answer.Refused(Answer.Why.NO_SUCH_CONNECTION), b.ask(Call.SessionForgetDevice("b.example#u2")))
        assertEquals(Answer.Done, b.ask(Call.SessionForgetDevice("a.example#u1")))
        assertNull(manage.until { (it as Update.Manage).servers?.single()?.takeIf { s -> s.trusted == null } }.trusted)
        assertTrue(kept.records.isEmpty(), "the device still trusts the account")

        assertEquals(Answer.Done, b.ask(Call.ManageClose))
        assertEquals(Update.Manage(null), manage.until { (it as Update.Manage).takeIf { u -> u.servers == null } })
        b.shutdown()
    }

    @Test
    fun manageServersHidesATenantAndASpaceOnThisDeviceAndShowsThemAgain() = runBlocking {
        val kept = mutableListOf<Set<String>>()
        val b = Bridge {
            val hidden = Hidden({ kept += it }, emptySet())
            Composition(SessionModel(Door(), hidden), hidden) { null }
        }
        b.signedIn()
        val manage = b.watching(Watched.Manage)
        assertEquals(Update.Manage(null), manage.next())
        assertEquals(Answer.Done, b.ask(Call.ManageOpen))
        manage.until { (it as Update.Manage).servers?.takeIf { s -> s.single().tenants.all { t -> t.spaces != null } } }
        fun tenant(u: Update, id: String) = (u as Update.Manage).servers?.single()?.tenants?.single { it.tenant.tenantId == id }

        assertEquals(Answer.Refused(Answer.Why.NO_SUCH_CONNECTION), b.ask(Call.ManageHideTenant("b.example#u2", "ta2", hidden = true)))
        assertEquals(Answer.Refused(Answer.Why.NO_SUCH_TENANT), b.ask(Call.ManageHideTenant("a.example#u1", "tz", hidden = true)))
        assertEquals(Answer.Done, b.ask(Call.ManageHideTenant("a.example#u1", "ta2", hidden = true)))
        val hidden = manage.until { u -> tenant(u, "ta2")?.takeIf { it.hidden } }
        assertTrue(!hidden.shown && hidden.switchable)
        assertEquals(setOf("tenant:a.example#u1#ta2"), kept.last(), "the switch was not kept on this device")

        assertEquals(Answer.Done, b.ask(Call.ManageHideSpace("a.example#u1/ta2", hidden = true)))
        manage.until { u -> tenant(u, "ta2")?.spaces?.single()?.takeIf { it.hidden } }
        assertEquals(setOf("tenant:a.example#u1#ta2", "space:a.example#u1/ta2"), kept.last())

        assertEquals(Answer.Done, b.ask(Call.ManageHideTenant("a.example#u1", "ta2", hidden = false)))
        assertEquals(Answer.Done, b.ask(Call.ManageHideSpace("a.example#u1/ta2", hidden = false)))
        val shownAgain = manage.until { u -> tenant(u, "ta2")?.takeIf { t -> t.shown && t.spaces?.single()?.hidden == false } }
        assertTrue(!shownAgain.hidden)
        assertEquals(emptySet(), kept.last())
        b.shutdown()
    }

    /**
     * The account's server as a Settings page reads it (core's `AccountSettings.Door`): its families, its device wraps,
     * its address and the instance's capability; what was asked of it in [asked]. It keeps no device register, so names
     * are missing and a rename is refused — the register's rules are the core's (`AccountSettingsTest`).
     */
    private class PlayedAccount : me.raddatz.veyq.mobile.session.AccountSettings.Door() {
        val families = java.util.concurrent.CopyOnWriteArrayList(listOf(family("f-here", current = true), family("f-other")))
        val wraps = java.util.concurrent.CopyOnWriteArrayList(listOf("w-here", "w-other"))
        val asked = java.util.concurrent.CopyOnWriteArrayList<String>()
        override val deviceId = "dev-here"
        override val fallbackLabel = "Fedora 44"
        override fun myWrapId() = "w-here"
        override suspend fun email() = "p@server.example" to false
        override suspend fun families() = families.toList()
        override suspend fun revoke(family: String) { asked += "revoke $family"; families.removeIf { it.id == family } }
        override suspend fun revokeOthers() { asked += "revokeOthers"; families.removeIf { it.current != true } }
        override suspend fun savedKeys() = wraps.toList()
        override suspend fun removeSavedKey(wrap: String) { asked += "remove $wrap"; wraps.remove(wrap) }
        override suspend fun capabilities() = setOf("core.device-linking")

        companion object {
            fun family(id: String, current: Boolean = false) =
                me.raddatz.veyq.mobile.api.models.SessionFamily(id, "2026-11-01T10:00:00Z", "2026-11-12T09:30:00Z", current)
        }
    }

    /** This device's trust and sign-out as the session holds them ("Manage servers"' source), as the core's own `Held`. */
    private class HeldBy(private val session: SessionModel<Acc, String>, private val account: Acc) : me.raddatz.veyq.mobile.session.AccountSettings.Here<Acc, String> {
        override fun trust() = session.managed().first { it.account == account }.let { me.raddatz.veyq.mobile.session.AccountSettings.Trust(it.trusted, it.level, it.levels) }
        override suspend fun stay(level: StaySignedIn) = session.stay(account, level)
        override suspend fun trustWithPassword(password: String) = session.trustWithPassword(account, password)
        override suspend fun stopTrusting() = session.forgetDevice(account)
        override suspend fun signOut() = session.signOut(account)
    }

    @Test
    fun anAccountsSettingsAreOpenedReadActedOnAndClosedWithTheirPageTheirTenantAndTheirSignOut() = runBlocking {
        val kept = Kept()
        val played = PlayedAccount()
        val b = Bridge {
            val hidden = Hidden({}, emptySet())
            Composition(
                SessionModel(TrustingDoor(kept), hidden), hidden,
                settings = { session, account, separator -> me.raddatz.veyq.mobile.session.AccountSettings(played, HeldBy(session, account), "p@a.example", separator) { 0L } },
            ) { _ -> Tenant(shell = null, pot = null, me = "u1", pictures = pictures, loadPictures = {}) }
        }
        assertEquals(Answer.Refused(Answer.Why.NO_TENANT_OPEN), b.ask(Call.SettingsOpen("a.example#u1")), "a page before any tenant opened")
        b.signIn(StaySignedIn.PRESENCE)

        assertEquals(Answer.Refused(Answer.Why.NO_SUCH_CONNECTION), b.ask(Call.SettingsOpen("b.example#u2")))
        val id = assertIs<Answer.SettingsOpened>(b.ask(Call.SettingsOpen("a.example#u1"))).settings
        val page = b.watching(Watched.Settings(id))
        // the core reads it as it opens: the server's address, its families (this device's first), the wraps, the capability
        val read = page.until { (it as Update.Settings).shown?.takeIf { s -> s.families != null && !s.working } }
        assertEquals("p@server.example", read.email)
        assertEquals(false, read.emailConfirmed)
        assertEquals("Fedora 44", read.device)
        assertEquals(TrustedDevice.Method.DEVICE_KEY, read.trusted)
        assertEquals(StaySignedIn.PRESENCE, read.level)
        assertEquals(both, read.levels)
        assertEquals(listOf("f-here" to true, "f-other" to false), read.families!!.map { it.id to it.current })
        assertEquals(1_793_527_200_000, read.families!!.first().createdAt)
        assertTrue(read.hasOthers && read.otherSavedKeys && read.addDevice)
        assertNull(read.refusal)
        // appearance and language on a desktop too (ADR 0162): the section first, every choice in the core's order with
        // the id the host keeps and its word
        assertEquals(me.raddatz.veyq.mobile.search.SettingsSection.APPEARANCE, read.sections.first())
        assertEquals(listOf("system" to Msg.APPEARANCE_THEME_SYSTEM, "light" to Msg.APPEARANCE_THEME_LIGHT, "dark" to Msg.APPEARANCE_THEME_DARK), read.themes.map { it.id to it.word })
        assertEquals(listOf("system" to Msg.APPEARANCE_LANGUAGE_SYSTEM, "en" to Msg.APPEARANCE_LANGUAGE_EN, "de" to Msg.APPEARANCE_LANGUAGE_DE), read.languages.map { it.id to it.word })

        // an action is one call onto the model, answered once it ended
        assertEquals(Answer.Done, b.ask(Call.SettingsSignOut(id, "f-other")))
        assertEquals(listOf("f-here"), page.until { (it as Update.Settings).shown?.families?.takeIf { f -> f.size == 1 } }.map { it.id })
        assertEquals(Answer.Done, b.ask(Call.SettingsRemoveOtherSavedKeys(id)))
        assertEquals(listOf("revoke f-other", "remove w-other"), played.asked)
        page.until { (it as Update.Settings).shown?.takeIf { s -> !s.otherSavedKeys } }
        // a door without a register renames nothing, and says so — the call reached the core's rename
        assertEquals(Answer.Done, b.ask(Call.SettingsRename(id, "Laptop")))
        assertEquals(Msg.ACCOUNT_SETTINGS_RENAME_FAILED, page.until { (it as Update.Settings).shown?.refusal })
        // the trust is Manage's, changed through the session
        assertEquals(Answer.Done, b.ask(Call.SettingsStaySignedIn(id, StaySignedIn.LOGIN)))
        assertEquals(StaySignedIn.LOGIN, kept.records.single().level)
        page.until { (it as Update.Settings).shown?.takeIf { s -> s.level == StaySignedIn.LOGIN } }
        assertEquals(Answer.Refused(Answer.Why.WRONG_PASSWORD), b.ask(Call.SettingsPasswordTrust(id, "wrong")))
        assertEquals(Answer.Done, b.ask(Call.SettingsStopTrusting(id)))
        assertTrue(kept.records.isEmpty(), "the device still trusts the account")
        page.until { (it as Update.Settings).shown?.takeIf { s -> s.trusted == null } }

        // closed: its watch delivers null, and its calls are refused
        assertEquals(Answer.Done, b.ask(Call.SettingsClose(id)))
        assertEquals(Update.Settings(id, null), page.until { (it as Update.Settings).takeIf { u -> u.shown == null } })
        assertEquals(Answer.Refused(Answer.Why.NO_SUCH_ACCOUNT_PAGE), b.ask(Call.SettingsClose(id)))
        assertEquals(Answer.Refused(Answer.Why.NO_SUCH_ACCOUNT_PAGE), b.ask(Call.SettingsSignOutOthers(id)))
        assertEquals(Update.Settings(id, null), b.watching(Watched.Settings(id)).next())

        // a tenant switch closes it
        val second = assertIs<Answer.SettingsOpened>(b.ask(Call.SettingsOpen("a.example#u1"))).settings
        val secondPage = b.watching(Watched.Settings(second))
        secondPage.until { (it as Update.Settings).shown }
        assertEquals(Answer.Done, b.ask(Call.SessionSwitchTo("a.example#u1", "ta2")))
        secondPage.until { (it as Update.Settings).takeIf { u -> u.shown == null } }
        assertEquals(Answer.Refused(Answer.Why.NO_SUCH_ACCOUNT_PAGE), b.ask(Call.SettingsRefresh(second)))

        // signing this device's own family out is the sign-out here: the page closes and the sign-in shows
        val third = assertIs<Answer.SettingsOpened>(b.ask(Call.SettingsOpen("a.example#u1"))).settings
        val thirdPage = b.watching(Watched.Settings(third))
        thirdPage.until { (it as Update.Settings).shown?.takeIf { s -> s.families != null && !s.working } }
        val gate = b.watching(Watched.Session)
        assertEquals(Answer.Done, b.ask(Call.SettingsSignOut(third, "f-here")))
        assertIs<Gate.SignIn>(gate.until { (it as Update.Session).gate.takeIf { g -> g is Gate.SignIn } })
        thirdPage.until { (it as Update.Settings).takeIf { u -> u.shown == null } }
        assertEquals("revoke f-here", played.asked.last())
        assertEquals(Answer.Refused(Answer.Why.NO_TENANT_OPEN), b.ask(Call.SettingsOpen("a.example#u1")))
        b.shutdown()
    }

    /** [PlayedAccount] with an offline store of its own (ADR 0140 decision 10): sizes, one pinned item, what was asked of it. */
    private class StoringAccount : me.raddatz.veyq.mobile.session.AccountSettings.Door() {
        val inner = PlayedAccount()
        var limit = 10_000_000_000L
        var automatic = 4_000L
        var items = listOf(item())
        val asked = java.util.concurrent.CopyOnWriteArrayList<String>()
        val changes = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 4)
        override val deviceId get() = inner.deviceId
        override val fallbackLabel get() = inner.fallbackLabel
        override fun myWrapId() = inner.myWrapId()
        override suspend fun email() = inner.email()
        override suspend fun families() = inner.families()
        override suspend fun revoke(family: String) = inner.revoke(family)
        override suspend fun revokeOthers() = inner.revokeOthers()
        override suspend fun savedKeys() = inner.savedKeys()
        override suspend fun removeSavedKey(wrap: String) = inner.removeSavedKey(wrap)
        override suspend fun capabilities() = inner.capabilities()
        override suspend fun storage() = me.raddatz.veyq.mobile.session.AccountSettings.Storage(limit, automatic, items.sumOf { it.bytes }, 50_000_000_000, items = items)
        override suspend fun setLimit(bytes: Long) { asked += "limit $bytes"; limit = bytes }
        override suspend fun clearCache() { asked += "clear"; automatic = 0 }
        override suspend fun removeAllOffline() { asked += "removeAll"; items = emptyList(); automatic = 0 }
        override suspend fun unpin(node: String) { asked += "unpin $node"; items = items.filter { it.node != node } }
        override val storageChanges get() = changes

        companion object {
            fun item() = me.raddatz.veyq.mobile.offline.OfflineItem(
                "t1", "s1", "n1", "MEMORY", Notice(Msg.OFFLINE_ITEM_NAMED, "Summer"), me.raddatz.veyq.mobile.offline.OfflineStatus.KEPT,
                Notice(Msg.OFFLINE_STATUS_KEPT), 7_000,
            )
        }
    }

    @Test
    fun settingsStorageOnThisDeviceIsSetClearedAndRemovedThroughItsCalls() = runBlocking {
        val played = StoringAccount()
        val b = Bridge {
            val hidden = Hidden({}, emptySet())
            Composition(
                SessionModel(Door(), hidden), hidden,
                settings = { session, account, separator -> me.raddatz.veyq.mobile.session.AccountSettings(played, HeldBy(session, account), "p@a.example", separator) { 0L } },
            ) { _ -> Tenant(shell = null, pot = null, me = "u1", pictures = pictures, loadPictures = {}) }
        }
        b.signedIn()
        val id = assertIs<Answer.SettingsOpened>(b.ask(Call.SettingsOpen("a.example#u1"))).settings
        val page = b.watching(Watched.Settings(id))
        val read = page.until { (it as Update.Settings).shown?.takeIf { s -> s.storage != null && !s.working } }
        val st = read.storage!!
        assertEquals(me.raddatz.veyq.mobile.offline.LimitField("10", me.raddatz.veyq.mobile.offline.LimitUnit.GB, false), st.field)
        assertEquals(listOf("Summer"), st.items.map { it.title.args.single() })
        assertEquals(listOf(Msg.STORAGE_UNIT_MB, Msg.STORAGE_UNIT_GB), read.limitUnits.map { it.word })

        // the limit as typed, refused when it is no size, Off
        assertEquals(Answer.Done, b.ask(Call.SettingsOfflineLimit(id, "2,5", me.raddatz.veyq.mobile.offline.LimitUnit.GB)))
        page.until { (it as Update.Settings).shown?.storage?.takeIf { s -> s.limit == 2_500_000_000 } }
        assertEquals(Answer.Done, b.ask(Call.SettingsOfflineLimit(id, "much", me.raddatz.veyq.mobile.offline.LimitUnit.GB)))
        assertEquals(Msg.ACCOUNT_SETTINGS_STORAGE_LIMIT_INVALID, page.until { (it as Update.Settings).shown?.refusal })
        assertEquals(Answer.Done, b.ask(Call.SettingsOfflineLimitOff(id)))
        page.until { (it as Update.Settings).shown?.storage?.field?.takeIf { f -> f.off } }
        assertEquals(Answer.Done, b.ask(Call.SettingsClearCache(id)))

        // remove all: nothing before its question, its question cancelled, then confirmed
        assertEquals(Answer.Done, b.ask(Call.SettingsRemoveAll(id)))
        assertEquals(Answer.Done, b.ask(Call.SettingsAskRemoveAll(id)))
        page.until { (it as Update.Settings).shown?.takeIf { s -> s.askingRemoveAll } }
        assertEquals(Answer.Done, b.ask(Call.SettingsCancelRemoveAll(id)))
        page.until { (it as Update.Settings).shown?.takeIf { s -> !s.askingRemoveAll } }
        assertEquals(listOf("limit 2500000000", "limit 0", "clear"), played.asked.toList(), "a removal went before its question")

        // a row's Remove; then the section follows the pins while its live watch stands
        assertEquals(Answer.Done, b.ask(Call.SettingsOfflineRemove(id, "n1")))
        page.until { (it as Update.Settings).shown?.storage?.items?.takeIf { i -> i.isEmpty() } }
        b.watching(Watched.SettingsStorageLive(id))
        played.items = listOf(StoringAccount.item())
        // the follow subscribes on its own thread: emit until the section has the item again
        val back = kotlinx.coroutines.withTimeout(10_000) {
            var got: List<me.raddatz.veyq.mobile.offline.OfflineItem>? = null
            while (got == null) {
                played.changes.tryEmit(Unit)
                got = kotlinx.coroutines.withTimeoutOrNull(200) { page.until { (it as Update.Settings).shown?.storage?.items?.takeIf { i -> i.isNotEmpty() } } }
            }
            got
        }
        assertEquals(1, back.size)
        assertEquals(Answer.Done, b.ask(Call.SettingsAskRemoveAll(id)))
        assertEquals(Answer.Done, b.ask(Call.SettingsRemoveAll(id)))
        assertEquals("removeAll", played.asked.last())
        b.shutdown()
    }

    @Test
    fun signOutOnASettingsPageIsThisAccountsSignOutHere() = runBlocking {
        val played = PlayedAccount()
        val b = Bridge {
            val hidden = Hidden({}, emptySet())
            Composition(
                SessionModel(Door(), hidden), hidden,
                settings = { session, account, separator -> me.raddatz.veyq.mobile.session.AccountSettings(played, HeldBy(session, account), "p@a.example", separator) { 0L } },
            ) { _ -> Tenant(shell = null, pot = null, me = "u1", pictures = pictures, loadPictures = {}) }
        }
        b.signedIn()
        val id = assertIs<Answer.SettingsOpened>(b.ask(Call.SettingsOpen("a.example#u1"))).settings
        val page = b.watching(Watched.Settings(id))
        page.until { (it as Update.Settings).shown?.takeIf { s -> s.families != null && !s.working } }
        val gate = b.watching(Watched.Session)
        assertEquals(Answer.Done, b.ask(Call.SettingsSignOutHere(id)))
        assertIs<Gate.SignIn>(gate.until { (it as Update.Session).gate.takeIf { g -> g is Gate.SignIn } })
        page.until { (it as Update.Settings).takeIf { u -> u.shown == null } }
        // the sign-out here is the session's: no family was revoked by the page itself
        assertTrue(played.asked.none { it.startsWith("revoke") }, "${played.asked}")
        b.shutdown()
    }

    /** What the played header's and trash's doors were asked, and how they answer. */
    private inner class Played : me.raddatz.veyq.mobile.navigation.NodeHeaderModel.Door, me.raddatz.veyq.mobile.navigation.TrashSheet.Door {
        var pinned: Boolean? = false
        var pinStores = true
        val restored = java.util.concurrent.CopyOnWriteArrayList<String>()
        val renamedTo = java.util.concurrent.CopyOnWriteArrayList<String>()
        var renameOutcome = me.raddatz.veyq.mobile.session.NodeRename.Outcome.RENAMED
        val closed = java.util.concurrent.CopyOnWriteArrayList<NodeAt>()
        val folders = java.util.concurrent.CopyOnWriteArrayList<String>()
        val rows = java.util.concurrent.CopyOnWriteArrayList(listOf(trashed("t1", "Old"), trashed("t2", "Older")))
        val purged = java.util.concurrent.CopyOnWriteArrayList<String>()
        val restoredNames = java.util.concurrent.CopyOnWriteArrayList<String?>()
        var takenOnce = true

        override fun isFavorite(ref: NodeAt) = pinned
        override fun inIdentityFolder(ref: NodeAt) = false
        override fun linksOn() = true
        override suspend fun reportOffered() = true
        override suspend fun toggleFavorite(ref: NodeAt): Boolean {
            if (pinStores) pinned = pinned?.not()
            return pinStores
        }
        override suspend fun trash(ref: NodeAt) = me.raddatz.veyq.mobile.navigation.NodeHeaderModel.Trashed(
            me.raddatz.veyq.mobile.session.NodeTrash.Deleted.TRASHED,
            me.raddatz.veyq.mobile.words.Notices.trashed(me.raddatz.veyq.mobile.session.NodeTrash.Deleted.TRASHED, ref.name),
            me.raddatz.veyq.mobile.session.OpenNode(ref.scopeId, ref.nodeId, null, ref.kind, ref.name, ByteArray(32)),
        )
        override suspend fun undoTrash(node: me.raddatz.veyq.mobile.session.OpenNode): me.raddatz.veyq.mobile.words.Notice? { restored += node.id; return null }
        override suspend fun rename(ref: NodeAt, name: String): me.raddatz.veyq.mobile.navigation.NodeHeaderModel.Renamed {
            renamedTo += name
            val r = me.raddatz.veyq.mobile.session.NodeRename.Result(renameOutcome)
            return me.raddatz.veyq.mobile.navigation.NodeHeaderModel.Renamed(r, me.raddatz.veyq.mobile.words.Notices.renameRefused(r))
        }
        override fun closeOpen(ref: NodeAt) { closed += ref }
        override fun changed() {}

        override suspend fun list() = rows.toList()
        override fun canRestore(row: me.raddatz.veyq.mobile.session.NodeTrash.Trashed) = row.kind == "FOLDER"
        override suspend fun restore(row: me.raddatz.veyq.mobile.session.NodeTrash.Trashed, newName: String?): me.raddatz.veyq.mobile.session.NodeTrash.Restored {
            restoredNames += newName
            if (takenOnce) { takenOnce = false; return me.raddatz.veyq.mobile.session.NodeTrash.Restored.NAME_TAKEN }
            rows.removeIf { it.id == row.id }
            return me.raddatz.veyq.mobile.session.NodeTrash.Restored.RESTORED
        }
        override suspend fun purge(row: me.raddatz.veyq.mobile.session.NodeTrash.Trashed): me.raddatz.veyq.mobile.session.NodeTrash.Purged {
            purged += row.id
            rows.removeIf { it.id == row.id }
            return me.raddatz.veyq.mobile.session.NodeTrash.Purged.PURGED
        }
    }

    private fun trashed(id: String, name: String) = me.raddatz.veyq.mobile.session.NodeTrash.Trashed("s", id, null, "FOLDER", name, 1, 1, 1, "2026-11-01T00:00:00Z", "2026-12-01T00:00:00Z", false)

    /**
     * The headers' clock: their models run unconfined on it, so the trash's undo window (`TRASH_UNDO_MS`, a `delay` in the
     * model's scope) is virtual and never closes unless a test advances it. On `Dispatchers.Default` it was 6 s of real
     * time, which a CI runner's four threads, shared with every earlier test's coroutines, could outlast between the
     * trash's answer and the undo's call: the undo then restored nothing.
     */
    private val headerClock = kotlinx.coroutines.test.TestCoroutineScheduler()

    /** A bridge whose tenant's header, trash and new folder are played over [played]; each header on [headerClock]. */
    private fun bridgeWithHeader(played: Played) = Bridge {
        val hidden = Hidden({}, emptySet())
        Composition(SessionModel(Door(), hidden), hidden) { _ ->
            Tenant(
                shell = null, pot = null, me = "u1", pictures = pictures, loadPictures = {},
                header = { node, facts, closeOpen ->
                    me.raddatz.veyq.mobile.navigation.NodeHeaderModel(node, facts, object : me.raddatz.veyq.mobile.navigation.NodeHeaderModel.Door by played {
                        // the bridge's own closeOpen is what the header calls: the played door records it too
                        override fun closeOpen(ref: NodeAt) { closeOpen(ref); played.closeOpen(ref) }
                    }, kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.test.UnconfinedTestDispatcher(headerClock)))
                },
                trash = { _ -> me.raddatz.veyq.mobile.navigation.TrashSheet(played) {} },
                createFolder = { name, top -> played.folders += if (top) "top:$name" else name; if (name.isBlank()) me.raddatz.veyq.mobile.navigation.NameAnswer.problem(me.raddatz.veyq.mobile.words.Notice(Msg.FOLDER_NAME_EMPTY)) else me.raddatz.veyq.mobile.navigation.NameAnswer.DONE },
            )
        }
    }

    @Test
    fun theSignInsEntriesAndARowsMenuAreTheCoresPlans() = runBlocking {
        val b = bridgeWithHeader(Played())
        // the sign-in's plan needs no tenant (ADR 0154 decision 2): Submit first, Cancel while adding, no scan without a camera
        assertEquals(
            Answer.SignInPlan(
                listOf(
                    me.raddatz.veyq.mobile.session.SignInEntry.SUBMIT, me.raddatz.veyq.mobile.session.SignInEntry.CANCEL,
                    me.raddatz.veyq.mobile.session.SignInEntry.LOCKED, me.raddatz.veyq.mobile.session.SignInEntry.LINK_SHOW,
                    me.raddatz.veyq.mobile.session.SignInEntry.KIT_OPEN, me.raddatz.veyq.mobile.session.SignInEntry.FORGOT,
                    me.raddatz.veyq.mobile.session.SignInEntry.OPEN_LINK,
                ),
            ),
            b.ask(Call.SignInPlan(adding = true, camera = false)),
        )
        // the unlock's plan too (inbox #1052): the ways in, then Stop trusting this device last — the desktops have no extension
        assertEquals(
            Answer.UnlockPlan(
                listOf(
                    me.raddatz.veyq.mobile.session.UnlockEntry.SUBMIT, me.raddatz.veyq.mobile.session.UnlockEntry.OTHER_ACCOUNT,
                    me.raddatz.veyq.mobile.session.UnlockEntry.OPEN_LINK, me.raddatz.veyq.mobile.session.UnlockEntry.FORGET,
                ),
            ),
            b.ask(Call.UnlockPlan),
        )
        // the locked sign-in's and the reset's plans (ADR 0154 § As built: the sign-in's entries)
        assertEquals(Answer.LockedPlan(me.raddatz.veyq.mobile.session.LockedPlan.entries()), b.ask(Call.LockedPlan))
        assertEquals(Answer.RecoverPlan(listOf(me.raddatz.veyq.mobile.session.RecoverEntry.BACK)), b.ask(Call.RecoverPlan(sent = true)))
        // a row's menu is the shell's: none without a tenant open
        assertEquals(Answer.Refused(Answer.Why.NO_TENANT_OPEN), b.ask(Call.RowPlan(NodeAt("s", "f1", "FOLDER", "Trip"))))
    }

    @Test
    fun aHeaderIsOpenedWatchedPinnedRenamedTrashedAndUndoneThroughCalls() = runBlocking {
        val played = Played()
        val b = bridgeWithHeader(played)
        val folder = NodeAt("s", "f1", "FOLDER", "Trip")
        assertEquals(Answer.Refused(Answer.Why.NO_TENANT_OPEN), b.ask(Call.HeaderOpen(folder, AppKinds.Facts(), 2)))
        b.signedIn()
        val id = (b.ask(Call.HeaderOpen(folder, AppKinds.Facts(), 2)) as Answer.HeaderOpened).header
        val w = b.watching(Watched.Header(id))
        // the plan with each action's words, once the report's offer was read
        val shown = w.until { u -> (u as Update.Header).shown?.takeIf { it.plan != null && it.plan.last.any { a -> a.id == me.raddatz.veyq.mobile.navigation.HeaderAction.REPORT } } }
        assertEquals(folder, shown.node)
        assertEquals(false, shown.pinned)
        assertEquals(listOf(me.raddatz.veyq.mobile.navigation.HeaderAction.FAVORITE to Msg.NODE_FAVORITE, me.raddatz.veyq.mobile.navigation.HeaderAction.SHARE to me.raddatz.veyq.mobile.session.ShareWords.of("FOLDER").title), shown.plan!!.buttons.map { it.id to it.word })
        assertEquals(me.raddatz.veyq.mobile.navigation.HeaderAction.DELETE to Msg.FOLDER_DELETE, shown.plan.last.last().let { it.id to it.word })
        assertEquals(Msg.FOLDER_DELETE_CONFIRM, shown.deleteQuestion.msg)

        // pin: turned, its word follows; a pin not stored turns back with its notice
        assertEquals(Answer.Said(null), b.ask(Call.HeaderPin(id)))
        val pinned = w.until { u -> (u as Update.Header).shown?.takeIf { it.pinned == true } }
        assertEquals(Msg.NODE_UNFAVORITE, pinned.plan!!.buttons.first().word)
        played.pinStores = false
        assertEquals(Msg.NODE_FAVORITE_FAILED, (b.ask(Call.HeaderPin(id)) as Answer.Said).notice!!.msg)
        assertEquals(true, (b.watching(Watched.Header(id)).next() as Update.Header).shown!!.pinned)

        // rename: a refusal is the dialog's problem, a rename that landed says nothing
        played.renameOutcome = me.raddatz.veyq.mobile.session.NodeRename.Outcome.NAME_TAKEN
        val refused = b.ask(Call.HeaderRename(id, "Taken")) as Answer.Named
        assertTrue(refused.problem != null && refused.notice == null && refused.keepsOpen)
        played.renameOutcome = me.raddatz.veyq.mobile.session.NodeRename.Outcome.RENAMED
        assertEquals(Answer.Named(null, null, false, false), b.ask(Call.HeaderRename(id, "Trip 2")))
        assertEquals(listOf("Taken", "Trip 2"), played.renamedTo)

        // trash: said, gone, its undo offered in the state; the bridge's closeOpen ran; the undo brings it back
        val said = b.ask(Call.HeaderTrash(id)) as Answer.Trashed
        assertEquals(Msg.TRASH_MOVED, said.notice.msg)
        assertTrue(said.undoable, "the answer did not say the undo is offered")
        val offered = w.until { u -> (u as Update.Header).shown?.takeIf { it.undo != null } }
        assertTrue(offered.gone)
        assertEquals(listOf(folder), played.closed)
        assertEquals(Answer.Said(null), b.ask(Call.HeaderUndo(id)))
        // read as it stands once answered (a fresh watch delivers the present state first): the model drops the offer
        // before it restores, so [w]'s first update without it may still say gone
        val undone = (b.watching(Watched.Header(id)).next() as Update.Header).shown!!
        assertNull(undone.undo)
        assertTrue(!undone.gone, "the undone node still gone")
        assertEquals(listOf("f1"), played.restored)
        // nothing to undo any more
        assertEquals(Answer.Said(null), b.ask(Call.HeaderUndo(id)))
        assertEquals(listOf("f1"), played.restored)

        // a Pot not read: no plan until its facts come
        val potId = (b.ask(Call.HeaderOpen(NodeAt("s", "p1", "EXPENSES_POT", "Rome"), null, 2)) as Answer.HeaderOpened).header
        assertNull((b.watching(Watched.Header(potId)).next() as Update.Header).shown!!.plan)
        assertEquals(Answer.Done, b.ask(Call.HeaderFacts(potId, AppKinds.Facts(canWrite = false))))
        val pot = b.watching(Watched.Header(potId)).until { u -> (u as Update.Header).shown?.plan }
        assertTrue(pot.last.none { it.id == me.raddatz.veyq.mobile.navigation.HeaderAction.COPY }, "a read-only Pot offered its copy")

        // closed: refused, watched as none; and every header closes with its tenant
        assertEquals(Answer.Done, b.ask(Call.HeaderClose(potId)))
        assertEquals(Update.Header(potId, null), b.watching(Watched.Header(potId)).next())
        listOf(Call.HeaderPin(potId), Call.HeaderTrash(potId), Call.HeaderUndo(potId), Call.HeaderRename(potId, "x"), Call.HeaderFacts(potId, null), Call.HeaderClose(potId))
            .forEach { assertEquals(Answer.Refused(Answer.Why.NO_SUCH_HEADER), b.ask(it), "$it") }
        assertEquals(Answer.Done, b.ask(Call.SessionSignOut("a.example#u1")))
        assertEquals(Answer.Refused(Answer.Why.NO_SUCH_HEADER), b.ask(Call.HeaderPin(id)), "a header outlived its tenant")
        b.shutdown()
    }

    @Test
    fun aNewFolderAndASpacesTrashAreDrivenThroughCalls() = runBlocking {
        val played = Played()
        val b = bridgeWithHeader(played)
        assertEquals(Answer.Refused(Answer.Why.NO_TENANT_OPEN), b.ask(Call.ShellCreateFolder("New")))
        assertEquals(Answer.Refused(Answer.Why.NO_TENANT_OPEN), b.ask(Call.TrashOpen("s")))
        b.signedIn()
        assertEquals(Answer.Named(null, null, false, false), b.ask(Call.ShellCreateFolder("Plans")))
        val empty = b.ask(Call.ShellCreateFolder(" ")) as Answer.Named
        assertEquals(Msg.FOLDER_NAME_EMPTY, empty.problem!!.msg)
        assertTrue(empty.keepsOpen, "a name problem closed the dialog")
        // the drawer's New makes it at the space's top
        assertEquals(Answer.Named(null, null, false, false), b.ask(Call.ShellCreateFolder("Trips", top = true)))
        assertEquals(listOf("Plans", " ", "top:Trips"), played.folders)

        val id = (b.ask(Call.TrashOpen("s")) as Answer.TrashOpened).trash
        val w = b.watching(Watched.Trash(id))
        val listed = w.until { u -> (u as Update.Trash).shown?.rows }
        assertEquals(listOf("t1" to true, "t2" to true), listed.map { it.id to it.restorable })
        assertEquals("2026-11-01T00:00:00Z", listed.first().deletedAt)

        // a restore whose name was taken asks for another: typed, retried under it
        assertEquals(Answer.Done, b.ask(Call.TrashRestore(id, "t1")))
        val asking = w.until { u -> (u as Update.Trash).shown?.takeIf { it.renaming == "t1" } }
        assertEquals(Msg.NODE_SLUG_TAKEN, asking.error)
        assertEquals(Answer.Done, b.ask(Call.TrashType(id, "  ")))
        assertTrue(w.until { u -> (u as Update.Trash).shown?.takeIf { it.retryName == "  " } }.rows!!.none { it.retryable })
        assertEquals(Answer.Done, b.ask(Call.TrashType(id, "Old 2")))
        assertTrue(w.until { u -> (u as Update.Trash).shown?.takeIf { it.retryName == "Old 2" } }.rows!!.single { it.id == "t1" }.retryable)
        assertEquals(Answer.Done, b.ask(Call.TrashRetry(id, "t1")))
        assertEquals(listOf(null, "Old 2"), played.restoredNames)
        w.until { u -> (u as Update.Trash).shown?.rows?.takeIf { r -> r.map { it.id } == listOf("t2") } }

        // "Delete forever" of the row named, with no question asked in the core first
        assertEquals(Answer.Done, b.ask(Call.TrashPurge(id, "t2")))
        assertEquals(listOf("t2"), played.purged)
        w.until { u -> (u as Update.Trash).shown?.rows?.takeIf { it.isEmpty() } }
        assertEquals(Answer.Refused(Answer.Why.NO_SUCH_ROW), b.ask(Call.TrashPurge(id, "t2")))
        assertEquals(Answer.Done, b.ask(Call.TrashCancelRename(id)))

        assertEquals(Answer.Done, b.ask(Call.TrashClose(id)))
        assertEquals(Update.Trash(id, null), b.watching(Watched.Trash(id)).next())
        listOf(Call.TrashRestore(id, "t1"), Call.TrashRetry(id, "t1"), Call.TrashPurge(id, "t1"), Call.TrashType(id, "x"), Call.TrashCancelRename(id), Call.TrashClose(id))
            .forEach { assertEquals(Answer.Refused(Answer.Why.NO_SUCH_TRASH), b.ask(it), "$it") }
        b.shutdown()
    }

    /** A move sheet's door the test plays: a tree with a folder and a Pot, every write recorded. */
    private class PlayedMove : me.raddatz.veyq.mobile.navigation.MoveSheet.Door {
        val tree = listOf(
            me.raddatz.veyq.mobile.navigation.NodeRef("s", "trips", null, "FOLDER", "Trips"),
            me.raddatz.veyq.mobile.navigation.NodeRef("s", "rome", "trips", "EXPENSES_POT", "Rome"),
        )
        val moves = java.util.concurrent.CopyOnWriteArrayList<String>()
        val copies = java.util.concurrent.CopyOnWriteArrayList<String>()
        @Volatile var room: Long? = null
        override suspend fun tree(scopeId: String) = tree
        override val placement = me.raddatz.veyq.mobile.session.NodeMove.PlacementAllows { _, parent -> parent == null || parent == "FOLDER" }
        override fun rootName(scopeId: String): me.raddatz.veyq.mobile.words.Piece = me.raddatz.veyq.mobile.words.Piece.Plain("Personal")
        override suspend fun move(ref: NodeAt, to: String?): me.raddatz.veyq.mobile.session.NodeMove.Outcome {
            moves += "${ref.nodeId}->$to"
            return me.raddatz.veyq.mobile.session.NodeMove.Outcome.MOVED
        }
        override suspend fun duplicateOpen(ref: NodeAt, to: String?): me.raddatz.veyq.mobile.words.Notice? { copies += "open:${ref.nodeId}->$to"; return null }
        override suspend fun duplicateSubtree(ref: NodeAt, to: String?): me.raddatz.veyq.mobile.words.Notice? { copies += "subtree:${ref.nodeId}->$to"; return null }
        override suspend fun preview(ref: NodeAt) = me.raddatz.veyq.mobile.export.SubtreeCopy.Preview(setOf("FOLDER"), emptyList())
        override suspend fun noRoom(ref: NodeAt) = room
        override fun changed() {}
    }

    /** A bridge whose tenant's move sheets and download are played over [played], its files the JVM's. */
    private fun bridgeWithMove(played: PlayedMove, written: ByteArray, leftOut: List<me.raddatz.veyq.mobile.export.NodeExport.Skipped>) = Bridge {
        val hidden = Hidden({}, emptySet())
        Composition(SessionModel(Door(), hidden), hidden, JvmFiles) { _ ->
            Tenant(
                shell = null, pot = null, me = "u1", pictures = pictures, loadPictures = {},
                header = { node, facts, _ -> me.raddatz.veyq.mobile.navigation.NodeHeaderModel(node, facts, Played()) },
                move = { node, copying, _, _ -> me.raddatz.veyq.mobile.navigation.MoveSheet(node, copying, played) },
                download = { node, _, sink -> if (node.name == "Broken") error("walk failed") else { sink(written); leftOut } },
            )
        }
    }

    @Test
    fun aMoveWithItsUndoACopyAndAFoldersDownloadAreDrivenThroughCalls() = runBlocking {
        val played = PlayedMove()
        val skipped = listOf(me.raddatz.veyq.mobile.export.NodeExport.Skipped("x", "MEMORY", "unsupported"))
        val b = bridgeWithMove(played, "PK-zip".encodeToByteArray(), skipped)
        val rome = NodeAt("s", "rome", "EXPENSES_POT", "Rome")
        assertEquals(Answer.Refused(Answer.Why.NO_TENANT_OPEN), b.ask(Call.MoveOpen(rome, false, "deleted")))
        b.signedIn()

        // the move: opened at its place, up to the root, sent; its undo offered until the call or the core's window ends it
        val id = (b.ask(Call.MoveOpen(rome, false, "deleted")) as Answer.MoveOpened).move
        val w = b.watching(Watched.Move(id))
        val opened = w.until { u -> (u as Update.Move).shown?.takeIf { it.loaded } }
        assertEquals(listOf(null, "trips"), opened.trail.map { it.nodeId })
        assertEquals(Notice(Msg.MOVE_HERE_CURRENT), opened.here)
        assertTrue(!opened.canChoose)
        assertEquals(Msg.MOVE_SUBMIT, opened.submit)
        assertEquals(Answer.Done, b.ask(Call.MoveUp(id)))
        val atRoot = w.until { u -> (u as Update.Move).shown?.takeIf { it.trail.size == 1 } }
        assertEquals(listOf("trips" to null), atRoot.places.map { it.nodeId to it.blocked })
        assertTrue(atRoot.canChoose)
        val sent = b.ask(Call.MoveHere(id)) as Answer.MoveSent
        assertEquals(Msg.MOVE_MOVED, sent.done!!.msg)
        assertTrue(sent.undoable, "the answer did not say the undo is offered")
        assertEquals(Answer.Said(null), b.ask(Call.MoveUndo(id)))
        assertEquals(listOf("rome->null", "rome->trips"), played.moves)
        w.until { u -> (u as Update.Move).shown?.takeIf { it.undo == null } }
        assertEquals(Answer.Done, b.ask(Call.MoveGo(id, "trips")))

        // the copy: a Pot by its open model, a folder with what is under it; no room said with its size and nothing sent
        val copyPot = (b.ask(Call.MoveOpen(rome, true, "deleted")) as Answer.MoveOpened).move
        b.watching(Watched.Move(copyPot)).until { u -> (u as Update.Move).shown?.takeIf { it.loaded } }
        val copied = b.ask(Call.MoveHere(copyPot)) as Answer.MoveSent
        assertEquals(Msg.COPY_DONE, copied.done!!.msg)
        assertTrue(!copied.undoable)
        val trips = NodeAt("s", "trips", "FOLDER", "Trips")
        played.room = 4096
        val full = (b.ask(Call.MoveOpen(trips, true, "deleted")) as Answer.MoveOpened).move
        // the copy's losses and its storage check arrive each on its own: wait for both
        val noRoom = b.watching(Watched.Move(full)).until { u -> (u as Update.Move).shown?.takeIf { it.loaded && it.noRoom != null && it.losses.size > 1 } }
        assertEquals(Msg.COPY_NO_ROOM, noRoom.noRoom!!.msg)
        assertEquals(listOf(Msg.COPY_LOSS_ALWAYS, Msg.COPY_LOSS_FOLDER_COVER), noRoom.losses.map { it.msg })
        assertTrue(!noRoom.canChoose)
        assertEquals(null, (b.ask(Call.MoveHere(full)) as Answer.MoveSent).done)
        assertEquals(listOf("open:rome->trips"), played.copies)

        // closed: refused, watched as none
        assertEquals(Answer.Done, b.ask(Call.MoveClose(full)))
        assertEquals(Update.Move(full, null), b.watching(Watched.Move(full)).next())
        listOf(Call.MoveGo(full, null), Call.MoveUp(full), Call.MoveHere(full), Call.MoveConfirm(full), Call.MoveCancelConfirm(full), Call.MoveUndo(full), Call.MoveClose(full))
            .forEach { assertEquals(Answer.Refused(Answer.Why.NO_SUCH_MOVE), b.ask(it), "$it") }

        // a folder's download into the file the host named: written, what it left out said; a failed one leaves nothing
        val folder = (b.ask(Call.HeaderOpen(trips, AppKinds.Facts(), 2)) as Answer.HeaderOpened).header
        assertEquals(me.raddatz.veyq.mobile.export.NodeExport.fileName("Trips"), (b.watching(Watched.Header(folder)).next() as Update.Header).shown!!.archiveName)
        val file = java.io.File.createTempFile("veyq-download", ".zip")
        val done = b.ask(Call.HeaderDownload(folder, file.path, "deleted")) as Answer.Downloaded
        assertEquals(me.raddatz.veyq.mobile.words.Notice(Msg.DOWNLOAD_DONE, "Trips"), done.notice)
        assertTrue(done.written)
        assertEquals(Msg.DOWNLOAD_LEFT_OUT, done.leftOut!!.msg)
        assertEquals("PK-zip", file.readText())
        val broken = (b.ask(Call.HeaderOpen(NodeAt("s", "b", "FOLDER", "Broken"), AppKinds.Facts(), 2)) as Answer.HeaderOpened).header
        val failed = b.ask(Call.HeaderDownload(broken, file.path, "deleted")) as Answer.Downloaded
        assertEquals(me.raddatz.veyq.mobile.words.Notice(Msg.DOWNLOAD_FAILED, "Broken"), failed.notice)
        assertTrue(!failed.written)
        assertTrue(!file.exists(), "a download that did not finish left its file")

        // every sheet closes with its tenant
        assertEquals(Answer.Done, b.ask(Call.SessionSignOut("a.example#u1")))
        assertEquals(Answer.Refused(Answer.Why.NO_SUCH_MOVE), b.ask(Call.MoveUndo(id)), "a sheet outlived its tenant")
        b.shutdown()
    }

    /** A share sheet's door the test plays: a server's links, every write recorded. */
    private class PlayedShare : me.raddatz.veyq.mobile.navigation.ShareSheet.Door {
        val links = java.util.concurrent.CopyOnWriteArrayList<me.raddatz.veyq.mobile.session.ShareLinks.Link>()
        val sent = java.util.concurrent.CopyOnWriteArrayList<String>()
        @Volatile var passwordSent: String? = null
        @Volatile var rekeys = 0
        private var next = 0
        fun link(id: String, enabled: Boolean, at: String) = me.raddatz.veyq.mobile.session.ShareLinks.Link(
            id, "READ", enabled, true, at, null, "", false, false, "http://t/s/$id#k=key-$id", false, false, !enabled,
        )
        override val rules = me.raddatz.veyq.mobile.session.ShareLinks.Rules.UNKNOWN
        override suspend fun list() = links.sortedByDescending { it.createdAt }
        override suspend fun mint(role: String, label: String, password: String, expiresAt: String?): me.raddatz.veyq.mobile.session.ShareLinks.Minted {
            sent += "mint:$role:$label:${expiresAt != null}"
            passwordSent = password
            val id = "new${++next}"
            links += link(id, true, "2026-12-0$next")
            return me.raddatz.veyq.mobile.session.ShareLinks.Minted(me.raddatz.veyq.mobile.session.ShareLinks.Outcome.CREATED, "http://t/s/$id#k=key-$id")
        }
        /** Whether "Add files only" makes its drop box (the top level's share) or the server refuses it. */
        @Volatile var dropBoxMade = false
        override suspend fun createDropBox(name: String, password: String, expiresAt: String?) =
            me.raddatz.veyq.mobile.depot.DropBoxes.made(
                if (dropBoxMade) me.raddatz.veyq.mobile.depot.DropBoxes.Created(me.raddatz.veyq.mobile.depot.DropBoxes.Outcome.CREATED, "box-2", "http://t/s/d1#k=key-d1")
                else me.raddatz.veyq.mobile.depot.DropBoxes.Created(me.raddatz.veyq.mobile.depot.DropBoxes.Outcome.FAILED),
            ).also { sent += "dropbox:$name" }
        override suspend fun edit(shareId: String, edit: me.raddatz.veyq.mobile.session.ShareLinkChanges.Edit): me.raddatz.veyq.mobile.session.ShareLinkChanges.Changed {
            sent += "edit:$shareId:${edit.label}"
            return me.raddatz.veyq.mobile.session.ShareLinkChanges.Changed(me.raddatz.veyq.mobile.session.ShareLinkChanges.Outcome.DONE)
        }
        override suspend fun renew(shareId: String): me.raddatz.veyq.mobile.session.ShareLinkChanges.Changed {
            sent += "renew:$shareId"
            links.removeIf { it.shareId == shareId }
            val id = "renewed${++next}"
            links += link(id, true, "2026-12-1$next")
            return me.raddatz.veyq.mobile.session.ShareLinkChanges.Changed(me.raddatz.veyq.mobile.session.ShareLinkChanges.Outcome.DONE, "http://t/s/$id#k=key-$id")
        }
        override suspend fun switchOff(shareId: String): me.raddatz.veyq.mobile.session.ShareLinks.Closed {
            sent += "off:$shareId"
            turn(shareId, false)
            return me.raddatz.veyq.mobile.session.ShareLinks.Closed.CLOSED_REKEY_PENDING
        }
        override suspend fun reactivate(shareId: String): me.raddatz.veyq.mobile.session.ShareLinkChanges.Changed {
            sent += "on:$shareId"
            turn(shareId, true)
            return me.raddatz.veyq.mobile.session.ShareLinkChanges.Changed(me.raddatz.veyq.mobile.session.ShareLinkChanges.Outcome.DONE)
        }
        override suspend fun delete(shareId: String): me.raddatz.veyq.mobile.session.ShareLinkChanges.Changed {
            sent += "delete:$shareId"
            links.removeIf { it.shareId == shareId }
            return me.raddatz.veyq.mobile.session.ShareLinkChanges.Changed(me.raddatz.veyq.mobile.session.ShareLinkChanges.Outcome.DONE)
        }
        override fun rekeyed() { rekeys++ }
        override fun changed() {}
        private fun turn(id: String, on: Boolean) {
            val i = links.indexOfFirst { it.shareId == id }
            links[i] = link(id, on, links[i].createdAt)
        }
    }

    /** A drop box's page door the test plays: its guests' folders as the server lists them, and the shell's revisions. */
    private class PlayedDropBox : me.raddatz.veyq.mobile.depot.DropBoxPage.Door {
        val listed = java.util.concurrent.CopyOnWriteArrayList<me.raddatz.veyq.mobile.depot.DropBoxes.GuestFolder>()
        val turned = kotlinx.coroutines.flow.MutableStateFlow(0)
        override suspend fun folders() = listed.toList()
        override val revisions: kotlinx.coroutines.flow.Flow<Any?> = turned
        /** The live poll's asks; with [moves] a tree that moved reads the lists anew, as the shell's refresh does. */
        val asked = java.util.concurrent.atomic.AtomicInteger()
        @Volatile var moves = false
        override suspend fun treeMoved(): Boolean {
            asked.incrementAndGet()
            if (moves) turned.value++
            return moves
        }
        fun guest(id: String, label: String, files: Int) = me.raddatz.veyq.mobile.depot.DropBoxes.GuestFolder(
            me.raddatz.veyq.mobile.session.OpenNode("s", id, "box", "FOLDER", label, ByteArray(32)), label,
            (1..files).map { me.raddatz.veyq.mobile.session.OpenNode("s", "$id-f$it", id, "FILE", "f$it.txt", ByteArray(32)) },
        )
    }

    @Test
    fun aDropBoxsPageIsReadAnewOnEachRevisionItsFoldersMovedOutAndDeletedOnlyAfterAskingAndTheTopLevelSharedThroughCalls() = runBlocking {
        val box = PlayedDropBox()
        box.listed += box.guest("anna", "Anna", 2)
        val played = Played()
        val move = PlayedMove()
        val share = PlayedShare().apply { dropBoxMade = true }
        val headerFacts = java.util.concurrent.CopyOnWriteArrayList<AppKinds.Facts?>()
        val b = Bridge {
            val hidden = Hidden({}, emptySet())
            Composition(SessionModel(Door(), hidden), hidden) { _ ->
                Tenant(
                    shell = null, pot = null, me = "u1", pictures = pictures, loadPictures = {},
                    header = { node, facts, _ -> headerFacts += facts; me.raddatz.veyq.mobile.navigation.NodeHeaderModel(node, facts, played) },
                    move = { node, copying, _, _ -> me.raddatz.veyq.mobile.navigation.MoveSheet(node, copying, move) },
                    // a clock that has always moved on: the live poll's first tick asks at once
                    dropBox = { node -> var t = 0L; me.raddatz.veyq.mobile.depot.DropBoxPage(node, box, now = { t += 60_000; t }) },
                    topLevelShare = { scopeId -> me.raddatz.veyq.mobile.navigation.ShareSheet.topLevel(scopeId, share) { 1_700_000_000_000L } },
                )
            }
        }
        val at = NodeAt("s", "box", "DEPOT_DROPBOX", "Abgaben")
        assertEquals(Answer.Refused(Answer.Why.NO_TENANT_OPEN), b.ask(Call.DropBoxOpen(at)))
        assertEquals(Answer.Refused(Answer.Why.NO_TENANT_OPEN), b.ask(Call.ShareOpenTopLevel("s")))
        b.signedIn()
        val id = (b.ask(Call.DropBoxOpen(at)) as Answer.DropBoxOpened).box
        val w = b.watching(Watched.DropBox(id))
        val first = w.until { u -> (u as Update.DropBox).shown?.folders }
        val anna = first.single()
        assertEquals("anna" to "Anna", anna.id to anna.label)
        assertEquals(me.raddatz.veyq.mobile.words.Notice(Msg.DROPBOX_GUEST_FILES, 2), anna.count)
        assertEquals(me.raddatz.veyq.mobile.words.Notice(Msg.DROPBOX_MOVE_FOLDER, "Anna") to me.raddatz.veyq.mobile.words.Notice(Msg.DROPBOX_DELETE_FOLDER, "Anna"), anna.moveOut to anna.delete)
        assertEquals(listOf("anna-f1", "anna-f2"), anna.files.map { it.nodeId })

        // a guest dropped: shown once the shell's lists turn (a refresh read them), not before
        box.listed += box.guest("ben", "Ben", 1)
        box.turned.value++
        val two = w.until { u -> (u as Update.DropBox).shown?.folders?.takeIf { it.size == 2 } }
        assertEquals(listOf("Anna", "Ben"), two.map { it.label })

        // a guest's new folder while the page stands: its live poll asks whether the tree moved, and a move reads it anew
        // (Watched.DropBoxLive delivers nothing of its own and stops with its watch)
        box.listed += box.guest("cleo", "Cleo", 1)
        box.moves = true
        val live = b.watching(Watched.DropBoxLive(id))
        val three = w.until { u -> (u as Update.DropBox).shown?.folders?.takeIf { it.size == 3 } }
        assertEquals(listOf("Anna", "Ben", "Cleo"), three.map { it.label })
        assertNull(live.pending(), "the poll's watch delivered an update of its own")
        b.unwatch(live.id)
        box.moves = false
        val polls = box.asked.get()
        kotlinx.coroutines.delay(200)
        assertEquals(polls, box.asked.get(), "the poll outlived its watch")

        // a delete not asked trashes nothing; asked, declined, asked again, then trashed through a header with a guest folder's facts
        assertEquals(Answer.Refused(Answer.Why.NOT_ASKED), b.ask(Call.DropBoxDelete(id, "ben")))
        assertTrue(played.closed.isEmpty() && headerFacts.isEmpty(), "a delete without asking reached the trash")
        assertEquals(Answer.Refused(Answer.Why.NO_SUCH_FOLDER), b.ask(Call.DropBoxAskDelete(id, "nobody")))
        assertEquals(Answer.Done, b.ask(Call.DropBoxAskDelete(id, "ben")))
        val asked = w.until { u -> (u as Update.DropBox).shown?.takeIf { it.deleting == "ben" } }
        assertEquals(me.raddatz.veyq.mobile.words.Notice(Msg.DROPBOX_DELETE_FOLDER, "Ben"), asked.deleteTitle)
        assertEquals(me.raddatz.veyq.mobile.words.Notice(Msg.DROPBOX_DELETE_FOLDER_CONFIRM, "Ben"), asked.deleteQuestion)
        assertEquals(Answer.Done, b.ask(Call.DropBoxCancelAsk(id)))
        w.until { u -> (u as Update.DropBox).shown?.takeIf { it.deleting == null } }
        assertEquals(Answer.Refused(Answer.Why.NOT_ASKED), b.ask(Call.DropBoxDelete(id, "ben")), "a declined question still deleted")
        assertEquals(Answer.Done, b.ask(Call.DropBoxAskDelete(id, "ben")))
        w.until { u -> (u as Update.DropBox).shown?.takeIf { it.deleting == "ben" } }
        val trashed = b.ask(Call.DropBoxDelete(id, "ben")) as Answer.Trashed
        assertEquals(Msg.TRASH_MOVED, trashed.notice.msg)
        assertTrue(trashed.undoable)
        assertEquals(listOf<AppKinds.Facts?>(me.raddatz.veyq.mobile.depot.DropBoxPage.FOLDER_FACTS), headerFacts)
        assertEquals(listOf(NodeAt("s", "ben", "FOLDER", "Ben")), played.closed)
        assertEquals(Answer.Said(null), b.ask(Call.DropBoxUndo(id)))
        assertEquals(listOf("ben"), played.restored)

        // a folder moved out: the move sheet on it
        assertEquals(Answer.Refused(Answer.Why.NO_SUCH_FOLDER), b.ask(Call.DropBoxMoveOut(id, "nobody")))
        val m = (b.ask(Call.DropBoxMoveOut(id, "anna")) as Answer.MoveOpened).move
        // (the played tree does not hold the guest's folder, so the sheet is not asked to load: only what it is on)
        val sheet = b.watching(Watched.Move(m)).until { u -> (u as Update.Move).shown }
        assertEquals(NodeAt("s", "anna", "FOLDER", "Anna"), sheet.node)
        assertTrue(!sheet.copying)

        // the top level's share: "Add files only" alone, its form open, the drop box made with its first link
        val top = (b.ask(Call.ShareOpenTopLevel("s")) as Answer.ShareOpened).share
        val sw = b.watching(Watched.Share(top))
        val form = sw.until { u -> (u as Update.Share).shown?.takeIf { it.form != null } }
        assertTrue(form.atTopLevel)
        assertEquals(Msg.SHARE_ROLE_UPLOADER, form.title)
        assertEquals(emptyList(), form.links)
        assertEquals(Answer.Done, b.ask(Call.ShareLabel(top, "Abgaben 2")))
        sw.until { u -> (u as Update.Share).shown?.form?.takeIf { it.label == "Abgaben 2" && it.canSave } }
        assertEquals(Answer.Said(null), b.ask(Call.ShareSave(top)))
        assertEquals("http://t/s/d1#k=key-d1", sw.until { u -> (u as Update.Share).shown?.freshAddress })
        assertEquals(listOf("dropbox:Abgaben 2"), share.sent)

        // closed: refused, watched as none; every page closes with its tenant
        assertEquals(Answer.Done, b.ask(Call.DropBoxClose(id)))
        assertEquals(Update.DropBox(id, null), b.watching(Watched.DropBox(id)).next())
        listOf(Call.DropBoxAskDelete(id, "anna"), Call.DropBoxCancelAsk(id), Call.DropBoxDelete(id, "anna"), Call.DropBoxMoveOut(id, "anna"), Call.DropBoxUndo(id), Call.DropBoxClose(id))
            .forEach { assertEquals(Answer.Refused(Answer.Why.NO_SUCH_DROPBOX), b.ask(it), "$it") }
        val again = (b.ask(Call.DropBoxOpen(at)) as Answer.DropBoxOpened).box
        assertEquals(Answer.Done, b.ask(Call.SessionSignOut("a.example#u1")))
        assertEquals(Answer.Refused(Answer.Why.NO_SUCH_DROPBOX), b.ask(Call.DropBoxCancelAsk(again)), "a page outlived its tenant")
        b.shutdown()
    }

    @Test
    fun aLinkIsMintedEditedRenewedSwitchedOffAndOnAndDeletedThroughCalls() = runBlocking {
        val played = PlayedShare()
        played.links += played.link("a", true, "2026-11-01")
        val b = Bridge {
            val hidden = Hidden({}, emptySet())
            Composition(SessionModel(Door(), hidden), hidden) { _ ->
                Tenant(
                    shell = null, pot = null, me = "u1", pictures = pictures, loadPictures = {},
                    share = { node -> me.raddatz.veyq.mobile.navigation.ShareSheet(node, played, { 1_700_000_000_000L }) },
                )
            }
        }
        val photos = NodeAt("s", "f", "FOLDER", "Photos")
        assertEquals(Answer.Refused(Answer.Why.NO_TENANT_OPEN), b.ask(Call.ShareOpen(photos)))
        b.signedIn()
        val id = (b.ask(Call.ShareOpen(photos)) as Answer.ShareOpened).share
        val w = b.watching(Watched.Share(id))
        val listed = w.until { u -> (u as Update.Share).shown?.takeIf { it.links != null } }
        assertEquals(Msg.SHARE_FOLDER_TITLE, listed.title)
        assertEquals(listOf("a"), listed.links!!.map { it.shareId })
        assertEquals("http://t/s/a#k=key-a", listed.links!!.single().address)

        // mint: the form's changes one call each, the password typed going in and never out, the address shown once
        assertEquals(Answer.Done, b.ask(Call.ShareAdd(id)))
        val form = w.until { u -> (u as Update.Share).shown?.form }
        assertEquals(listOf("READ", "READ_WRITE", "WRITE_ONLY"), form.roles.map { it.role })
        assertEquals(Answer.Done, b.ask(Call.ShareRole(id, "READ_WRITE")))
        assertEquals(Answer.Done, b.ask(Call.ShareLabel(id, "Family")))
        assertEquals(Answer.Done, b.ask(Call.ShareLockOn(id, true)))
        assertEquals(Answer.Done, b.ask(Call.SharePassword(id, "short")))
        val short = w.until { u -> (u as Update.Share).shown?.form?.takeIf { it.lock.tooShort } }
        assertTrue(!short.canSave)
        assertEquals(Answer.Done, b.ask(Call.SharePassword(id, "long enough now")))
        assertEquals(Answer.Done, b.ask(Call.ShareEndOn(id, true)))
        assertEquals(Answer.Done, b.ask(Call.ShareEndDay(id, form.end.today + 2)))
        w.until { u -> (u as Update.Share).shown?.form?.takeIf { it.canSave && it.end.day == form.end.today + 2 } }
        assertEquals(Answer.Said(null), b.ask(Call.ShareSave(id)))
        val minted = w.until { u -> (u as Update.Share).shown?.takeIf { it.freshAddress != null && it.links?.size == 2 } }
        assertEquals("http://t/s/new1#k=key-new1", minted.freshAddress)
        assertNull(minted.form)
        assertEquals("mint:READ_WRITE:Family:true", played.sent.single())
        assertEquals("long enough now", played.passwordSent)
        assertEquals(Answer.Done, b.ask(Call.ShareFreshSeen(id)))
        w.until { u -> (u as Update.Share).shown?.takeIf { it.freshAddress == null } }

        // edit in place
        assertEquals(Answer.Done, b.ask(Call.ShareEdit(id, "a")))
        w.until { u -> (u as Update.Share).shown?.takeIf { it.editing == "a" && it.submit == Msg.SHARE_SAVE } }
        assertEquals(Answer.Done, b.ask(Call.ShareLabel(id, "Renamed")))
        w.until { u -> (u as Update.Share).shown?.form?.takeIf { it.label == "Renamed" } }
        assertEquals(Answer.Said(null), b.ask(Call.ShareSave(id)))
        assertEquals("edit:a:Renamed", played.sent.last())

        // renew, asked first: the new address shown once, the tenant told it re-keyed
        assertEquals(Answer.Done, b.ask(Call.ShareAskRenew(id, "a")))
        w.until { u -> (u as Update.Share).shown?.takeIf { it.renewing == "a" } }
        assertEquals(Answer.Said(null), b.ask(Call.ShareRenew(id)))
        // the new address is set before the links are read again (`ShareSheet.write`): wait for the read too, as the mint does
        val renewed = w.until { u ->
            (u as Update.Share).shown?.takeIf { s -> s.freshAddress != null && s.renewing == null && s.links?.any { it.shareId.startsWith("renewed") } == true }
        }
        assertTrue(renewed.freshAddress!!.startsWith("http://t/s/renewed"))
        assertEquals(1, played.rekeys)
        val fresh = renewed.links!!.first { it.shareId.startsWith("renewed") }.shareId

        // off, which says its re-key is still due; on again; off and deleted, asked first
        assertEquals(Answer.Said(me.raddatz.veyq.mobile.words.Notice(Msg.SHARE_CLOSED_REKEYING)), b.ask(Call.ShareSwitchOff(id, fresh)))
        val off = w.until { u -> (u as Update.Share).shown?.links?.firstOrNull { it.shareId == fresh }?.takeIf { !it.canCopy } }
        assertTrue(off.canReactivate && off.canDelete)
        assertNull(off.address, "a link switched off is not copied")
        assertEquals(Answer.Said(null), b.ask(Call.ShareReactivate(id, fresh)))
        w.until { u -> (u as Update.Share).shown?.links?.firstOrNull { it.shareId == fresh }?.takeIf { it.canCopy } }
        assertEquals(Answer.Said(me.raddatz.veyq.mobile.words.Notice(Msg.SHARE_CLOSED_REKEYING)), b.ask(Call.ShareSwitchOff(id, fresh)))
        assertEquals(Answer.Done, b.ask(Call.ShareAskDelete(id, fresh)))
        w.until { u -> (u as Update.Share).shown?.takeIf { it.deleting == fresh } }
        assertEquals(Answer.Said(null), b.ask(Call.ShareDelete(id)))
        w.until { u -> (u as Update.Share).shown?.takeIf { s -> s.links?.none { it.shareId == fresh } == true } }
        assertEquals(listOf("renew:a", "off:$fresh", "on:$fresh", "off:$fresh", "delete:$fresh"), played.sent.drop(2))
        assertEquals(4, played.rekeys, "each write that may close a link tells the tenant: renew, two offs, the delete")

        // closed: refused, watched as none; every sheet closes with its tenant
        assertEquals(Answer.Done, b.ask(Call.ShareClose(id)))
        assertEquals(Update.Share(id, null), b.watching(Watched.Share(id)).next())
        listOf(Call.ShareAdd(id), Call.ShareSave(id), Call.ShareRenew(id), Call.ShareSwitchOff(id, "x"), Call.ShareClose(id))
            .forEach { assertEquals(Answer.Refused(Answer.Why.NO_SUCH_SHARE), b.ask(it), "$it") }
        val again = (b.ask(Call.ShareOpen(photos)) as Answer.ShareOpened).share
        assertEquals(Answer.Done, b.ask(Call.SessionSignOut("a.example#u1")))
        assertEquals(Answer.Refused(Answer.Why.NO_SUCH_SHARE), b.ask(Call.ShareAdd(again)), "a sheet outlived its tenant")
        b.shutdown()
    }

    @Test
    fun aReportIsFilledSentOnceAndItsPrivacyLinkIsTheCoresThroughCalls() = runBlocking {
        val sent = java.util.concurrent.CopyOnWriteArrayList<String>()
        val door = object : me.raddatz.veyq.mobile.navigation.ReportSheet.Door {
            override val origin = "http://veyq.localhost:8080/"
            override suspend fun send(scope: me.raddatz.veyq.mobile.session.NodeReport.Scope, category: String, reason: String, contact: String): me.raddatz.veyq.mobile.session.NodeReport.Sent {
                sent += "${scope.name}:$category:$reason:$contact"
                return me.raddatz.veyq.mobile.session.NodeReport.Sent(me.raddatz.veyq.mobile.session.NodeReport.Outcome.SENT, "abcd1234", "2026-11-11T10:00:00Z")
            }
        }
        val b = Bridge {
            val hidden = Hidden({}, emptySet())
            Composition(SessionModel(Door(), hidden), hidden) { _ ->
                Tenant(
                    shell = null, pot = null, me = "u1", pictures = pictures, loadPictures = {},
                    report = { node -> me.raddatz.veyq.mobile.navigation.ReportSheet(node, door) },
                )
            }
        }
        val photos = NodeAt("s", "f", "FOLDER", "Photos")
        assertEquals(Answer.Refused(Answer.Why.NO_TENANT_OPEN), b.ask(Call.ReportOpen(photos)))
        b.signedIn()
        val id = (b.ask(Call.ReportOpen(photos)) as Answer.ReportOpened).report
        val w = b.watching(Watched.Report(id))
        val fresh = (w.next() as Update.Report).shown!!
        assertEquals("http://veyq.localhost:8080/privacy#reporter-contact", fresh.privacyUrl)
        assertEquals(listOf("CHILD_SEXUAL_ABUSE", "TERRORIST_CONTENT", "THREAT_TO_LIFE", "ILLEGAL_CONTENT", "TERMS_BREACH"), fresh.categories.map { it.id })
        assertTrue(fresh.whole && !fresh.canSend && !fresh.sent)
        assertEquals(me.raddatz.veyq.mobile.session.NodeReport.REASON_MAX, fresh.reasonMax)

        assertEquals(Answer.Done, b.ask(Call.ReportCategory(id, "CHILD_SEXUAL_ABUSE")))
        w.until { u -> (u as Update.Report).shown?.takeIf { it.note == Msg.REPORT_CSAM_NOTE } }
        assertEquals(Answer.Done, b.ask(Call.ReportCategory(id, "ILLEGAL_CONTENT")))
        assertEquals(Answer.Done, b.ask(Call.ReportWhole(id, false)))
        assertEquals(Answer.Done, b.ask(Call.ReportReason(id, "why")))
        assertEquals(Answer.Done, b.ask(Call.ReportContact(id, "me@example.org")))
        // not yet: good faith is not confirmed, and a send then sends nothing
        assertEquals(Answer.Said(null), b.ask(Call.ReportSend(id)))
        assertTrue(sent.isEmpty())
        assertEquals(Answer.Done, b.ask(Call.ReportGoodFaith(id, true)))
        val ready = w.until { u -> (u as Update.Report).shown?.takeIf { it.canSend } }
        assertEquals(Msg.REPORT_SCOPE_NAME_HINT, ready.scopeHint)
        assertEquals(Answer.Said(null), b.ask(Call.ReportSend(id)))
        val receipt = w.until { u -> (u as Update.Report).shown?.takeIf { it.sent } }
        assertEquals("abcd1234", receipt.reference)
        assertEquals("2026-11-11T10:00:00Z", receipt.receivedAt)
        assertEquals(listOf("NAME:ILLEGAL_CONTENT:why:me@example.org"), sent.toList())
        // sent once: a second send sends nothing
        b.ask(Call.ReportSend(id))
        assertEquals(1, sent.size)

        assertEquals(Answer.Done, b.ask(Call.ReportClose(id)))
        assertEquals(Update.Report(id, null), b.watching(Watched.Report(id)).next())
        assertEquals(Answer.Refused(Answer.Why.NO_SUCH_REPORT), b.ask(Call.ReportSend(id)))
        val again = (b.ask(Call.ReportOpen(photos)) as Answer.ReportOpened).report
        assertEquals(Answer.Done, b.ask(Call.SessionSignOut("a.example#u1")))
        assertEquals(Answer.Refused(Answer.Why.NO_SUCH_REPORT), b.ask(Call.ReportWhole(again, true)), "a sheet outlived its tenant")
        b.shutdown()
    }

    @Test
    fun aCoverIsPosedSetFromTheHostsFileFramedAnewAndRemovedThroughCalls() = runBlocking {
        val played = Played()
        var stored: me.raddatz.veyq.mobile.session.NodeCover.Crop? = null
        var picture: ByteArray? = null
        val writes = java.util.concurrent.CopyOnWriteArrayList<String>()
        val b = Bridge {
            val hidden = Hidden({}, emptySet())
            Composition(SessionModel(Door(), hidden), hidden, JvmFiles) { _ ->
                Tenant(
                    shell = null, pot = null, me = "u1", pictures = pictures, loadPictures = {},
                    header = { node, facts, _ ->
                        me.raddatz.veyq.mobile.navigation.NodeHeaderModel(node, facts, object : me.raddatz.veyq.mobile.navigation.NodeHeaderModel.Door by played {
                            override suspend fun cover(ref: NodeAt) = stored
                            override suspend fun coverPicture(ref: NodeAt) = picture
                            override suspend fun setCover(ref: NodeAt, jpeg: ByteArray, crop: me.raddatz.veyq.mobile.session.NodeCover.Crop): me.raddatz.veyq.mobile.session.NodeCover.Outcome {
                                writes += "set ${jpeg.toList()}"; stored = crop; picture = jpeg
                                return me.raddatz.veyq.mobile.session.NodeCover.Outcome.DONE
                            }
                            override suspend fun recropCover(ref: NodeAt, crop: me.raddatz.veyq.mobile.session.NodeCover.Crop): me.raddatz.veyq.mobile.session.NodeCover.Outcome {
                                writes += "recrop"; stored = crop
                                return me.raddatz.veyq.mobile.session.NodeCover.Outcome.DONE
                            }
                            override suspend fun removeCover(ref: NodeAt): me.raddatz.veyq.mobile.session.NodeCover.Outcome {
                                writes += "remove"; stored = null; picture = null
                                return me.raddatz.veyq.mobile.session.NodeCover.Outcome.DONE
                            }
                        })
                    },
                )
            }
        }
        // the frame's math is the core's: a fresh picture centred, a pan held inside, a crop read back as its pose
        val posed = b.ask(Call.CoverPose(400.0, 300.0, 160.0, 90.0, null, null, 0.0, 0.0, 1.0)) as Answer.CoverPosed
        assertEquals(me.raddatz.veyq.mobile.session.CoverFrame(400.0, 300.0, 160.0, 90.0).centred(), posed.pose)
        // drawn so it covers the frame: 400 × 300 under 160 × 90 at zoom 1 is 160 × 120
        assertEquals(160.0, posed.width, 1e-9)
        assertEquals(120.0, posed.height, 1e-9)
        val far = b.ask(Call.CoverPose(400.0, 300.0, 160.0, 90.0, posed.pose, null, 1000.0, 0.0, 1.0)) as Answer.CoverPosed
        assertEquals(0.0, far.crop.x, "panned past the edge: held at it")
        val zoomed = b.ask(Call.CoverPose(400.0, 300.0, 160.0, 90.0, far.pose, null, 0.0, 0.0, 2.0)) as Answer.CoverPosed
        assertEquals(0.5, zoomed.crop.width, 1e-9)
        val left = me.raddatz.veyq.mobile.session.NodeCover.Crop(0.0, 0.0, 0.5, 0.5)
        val reopened = b.ask(Call.CoverPose(400.0, 300.0, 160.0, 90.0, null, left, 0.0, 0.0, 1.0)) as Answer.CoverPosed
        assertEquals(left.width, reopened.crop.width, 1e-9)
        assertEquals(Answer.CoverFit(2048, 1536, 0.85, 85), b.ask(Call.CoverFit(4000, 3000)))

        b.signedIn()
        val folder = NodeAt("s", "f", "FOLDER", "Trip")
        val id = (b.ask(Call.HeaderOpen(folder, AppKinds.Facts(), 2)) as Answer.HeaderOpened).header
        val w = b.watching(Watched.Header(id))
        val none = w.until { u -> (u as Update.Header).shown?.plan }
        assertEquals(Msg.COVER_SET, (none.buttons + none.menu + none.last).first { it.id == me.raddatz.veyq.mobile.navigation.HeaderAction.COVER }.word)
        assertEquals(Answer.Refused(Answer.Why.NO_COVER), b.ask(Call.HeaderCoverPicture(id)))

        // set from the host's file, its bytes read by the core
        val file = java.io.File.createTempFile("cover", ".jpg").apply { writeBytes(byteArrayOf(1, 2, 3)); deleteOnExit() }
        assertEquals(Answer.Said(null), b.ask(Call.HeaderCoverSave(id, file.path, left)))
        assertEquals("set [1, 2, 3]", writes.single())
        val set = w.until { u -> (u as Update.Header).shown?.takeIf { it.cover != null } }
        assertEquals(left, set.cover)
        assertEquals(Msg.COVER_CHANGE, set.plan!!.let { it.buttons + it.menu + it.last }.first { it.id == me.raddatz.veyq.mobile.navigation.HeaderAction.COVER }.word)
        val (pictureAnswer, bytes) = b.askWithPayload(Call.HeaderCoverPicture(id))
        assertIs<Answer.Bytes>(pictureAnswer)
        assertEquals(listOf<Byte>(1, 2, 3), bytes!!.toList())
        // a path that does not read: nothing written, said
        assertEquals(Answer.Said(me.raddatz.veyq.mobile.words.Notice(Msg.COVER_FAILED)), b.ask(Call.HeaderCoverSave(id, file.path + ".gone", left)))
        // framed anew, its picture kept; then removed
        assertEquals(Answer.Said(null), b.ask(Call.HeaderCoverSave(id, null, me.raddatz.veyq.mobile.session.NodeCover.Crop.FULL)))
        w.until { u -> (u as Update.Header).shown?.takeIf { it.cover == me.raddatz.veyq.mobile.session.NodeCover.Crop.FULL } }
        assertEquals(Answer.Said(null), b.ask(Call.HeaderCoverRemove(id)))
        w.until { u -> (u as Update.Header).shown?.takeIf { it.cover == null } }
        assertEquals(listOf("set [1, 2, 3]", "recrop", "remove"), writes.toList())
        b.shutdown()
    }

    /**
     * A file's page's door the test plays: each file by its node's name, its content in frames of the suite's size; the
     * frames of a file named "Held…" wait at the second frame until [let] completes.
     */
    private class PlayedFiles(val files: Map<String, Pair<ByteArray, String>>) : me.raddatz.veyq.mobile.depot.FileModel.Door {
        val let = kotlinx.coroutines.CompletableDeferred<Unit>()
        private fun frames(name: String) = files.getValue(name).first.toList().chunked(V1.FRAME_PLAINTEXT).map { it.toByteArray() }
        override suspend fun file(node: NodeAt): me.raddatz.veyq.mobile.depot.DepotFiles.File {
            val (content, type) = files.getValue(node.name)
            val chunks = frames(node.name).size
            return me.raddatz.veyq.mobile.depot.DepotFiles.File(
                node.scopeId, node.nodeId, "blob-${node.name}", chunks, 0, null, content.size.toLong(), type, node.name, 1_700_000_000_000, null,
            )
        }
        override fun inIdentityFolder(node: NodeAt) = false
        override suspend fun read(file: me.raddatz.veyq.mobile.depot.DepotFiles.File, first: Int, until: Int, sink: suspend (ByteArray) -> Unit) {
            val name = file.uploadedName!!
            val frames = frames(name)
            for (i in first until minOf(until, frames.size)) {
                if (i == 1 && name.startsWith("Held")) let.await()
                sink(frames[i])
            }
        }
        override fun reader(file: me.raddatz.veyq.mobile.depot.DepotFiles.File) = RangeReader(file.size ?: 0, file.chunkCount) { a, b, sink -> read(file, a, b, sink) }
        override suspend fun uploader(file: me.raddatz.veyq.mobile.depot.DepotFiles.File): me.raddatz.veyq.mobile.depot.Uploaders.Uploader? = null
        override fun replaceJob(file: me.raddatz.veyq.mobile.depot.DepotFiles.File, source: me.raddatz.veyq.mobile.blob.UploadSource, expectedBlobId: String?) =
            error("no replace here")
    }

    @Test
    fun aMediumIsReadThroughItsPagesReaderInRangesAndClosesWithItsPageAndItsTenant() = runBlocking {
        // a WebM's EBML head, then frames of a pattern no two frames share at one offset
        val webm = byteArrayOf(0x1a, 0x45, 0xdf.toByte(), 0xa3.toByte()) + "webm".encodeToByteArray() +
            ByteArray(3 * V1.FRAME_PLAINTEXT + 777) { ((it * 7 + it / V1.FRAME_PLAINTEXT) % 251).toByte() }
        val played = PlayedFiles(mapOf("a.webm" to (webm to "video/webm"), "a.png" to (png to "image/png")))
        val b = Bridge {
            val hidden = Hidden({}, emptySet())
            Composition(SessionModel(Door(), hidden), hidden, JvmFiles) { _ ->
                Tenant(
                    shell = null, pot = null, me = "u1", pictures = pictures, loadPictures = {},
                    header = { node, facts, _ -> me.raddatz.veyq.mobile.navigation.NodeHeaderModel(node, facts, Played()) },
                    download = { _, _, _ -> emptyList() },
                    file = { node -> me.raddatz.veyq.mobile.depot.FileModel(node, played, shares = false) },
                )
            }
        }
        b.signedIn()
        suspend fun open(name: String): Pair<Long, FileShown> {
            val id = (b.ask(Call.FileOpen(NodeAt("s", "n-$name", "FILE", name))) as Answer.FileOpened).file
            val shown = b.watching(Watched.File(id)).until { u -> (u as Update.File).shown?.takeIf { it.view != FileShown.View.LOADING } }
            return id to shown
        }
        val (page, shown) = open("a.webm")
        assertEquals(FileShown.View.MEDIA to webm.size.toLong(), shown.view to shown.size)
        val opened = b.ask(Call.FileReader(page)) as Answer.Reader
        assertEquals(Answer.Reader(opened.reader, webm.size.toLong(), "video/webm"), opened)
        suspend fun range(position: Long, length: Int): List<Byte> {
            val (answer, bytes) = b.askWithPayload(Call.ReaderRead(opened.reader, position, length))
            assertEquals(Answer.Bytes(null), answer)
            return bytes!!.toList()
        }
        // the start, a range across a frame's edge, two frames at once, a short read at the end, none past it
        assertEquals(webm.copyOfRange(0, 4096).toList(), range(0, 4096))
        val edge = V1.FRAME_PLAINTEXT.toLong()
        assertEquals(webm.copyOfRange((edge - 100).toInt(), (edge + 100).toInt()).toList(), range(edge - 100, 200), "a range across a frame's edge")
        assertEquals(webm.copyOfRange(10, 10 + 2 * V1.FRAME_PLAINTEXT).toList(), range(10, 2 * V1.FRAME_PLAINTEXT))
        assertEquals(webm.copyOfRange(webm.size - 50, webm.size).toList(), range(webm.size - 50L, 4096), "the end")
        assertEquals(emptyList(), range(webm.size.toLong(), 4096))
        // a page that shows no medium opens no reader
        val (image, _) = open("a.png")
        assertEquals(Answer.Refused(Answer.Why.NO_MEDIUM), b.ask(Call.FileReader(image)))
        assertEquals(Answer.Refused(Answer.Why.NO_SUCH_FILE), b.ask(Call.FileReader(-5)))
        // closed by the host, then with its page, then with its tenant
        val second = (b.ask(Call.FileReader(page)) as Answer.Reader).reader
        assertEquals(Answer.Done, b.ask(Call.ReaderClose(second)))
        assertEquals(Answer.Refused(Answer.Why.NO_SUCH_READER), b.ask(Call.ReaderRead(second, 0, 4)))
        assertEquals(Answer.Done, b.ask(Call.FileClose(page)))
        assertEquals(Answer.Refused(Answer.Why.NO_SUCH_READER), b.ask(Call.ReaderRead(opened.reader, 0, 4)), "a reader outlived its page")
        val (again, _) = open("a.webm")
        val held = (b.ask(Call.FileReader(again)) as Answer.Reader).reader
        assertEquals(Answer.Done, b.ask(Call.SessionSignOut("a.example#u1")))
        assertEquals(Answer.Refused(Answer.Why.NO_SUCH_READER), b.ask(Call.ReaderRead(held, 0, 4)), "a reader outlived its tenant")
    }

    @Test
    fun aFileIsOpenedShownSavedWithItsProgressAndCancelledThroughCalls() = runBlocking {
        val pdf = "%PDF-1.7\n%âãÏÓ\n1 0 obj<<>>endobj\n%%EOF\n".encodeToByteArray()
        val text = ByteArray(me.raddatz.veyq.mobile.depot.FileView.TEXT_CAP + V1.FRAME_PLAINTEXT) { ('a' + it % 26).code.toByte() }
        val zip = byteArrayOf(0x50, 0x4b, 0x03, 0x04) + ByteArray(3 * V1.FRAME_PLAINTEXT) { (it % 241).toByte() }
        val played = PlayedFiles(mapOf(
            "a.png" to (png to "image/png"), "notes.txt" to (text to "text/plain"), "a.pdf" to (pdf to "application/pdf"),
            "a.zip" to (zip to "application/zip"), "Held.zip" to (zip to "application/zip"), "empty.txt" to (ByteArray(0) to "text/plain"),
        ))
        val b = Bridge {
            val hidden = Hidden({}, emptySet())
            Composition(SessionModel(Door(), hidden), hidden, JvmFiles) { _ ->
                Tenant(
                    shell = null, pot = null, me = "u1", pictures = pictures, loadPictures = {},
                    header = { node, facts, _ -> me.raddatz.veyq.mobile.navigation.NodeHeaderModel(node, facts, Played()) },
                    // a node's download as the shell makes it: the kind decides (a file itself, any other node its ZIP)
                    download = { node, _, sink ->
                        me.raddatz.veyq.mobile.navigation.ShellModel.downloadAs(
                            node.kind, own = { out -> out(zip); true }, zip = { out -> out("PK-archive".encodeToByteArray()); emptyList() }, sink = sink,
                        )
                    },
                    file = { node -> me.raddatz.veyq.mobile.depot.FileModel(node, played, shares = false) },
                )
            }
        }
        fun at(name: String) = NodeAt("s", "n-$name", "FILE", name)
        assertEquals(Answer.Refused(Answer.Why.NO_TENANT_OPEN), b.ask(Call.FileOpen(at("a.png"))))
        b.signedIn()
        suspend fun open(name: String): Pair<Long, FileShown> {
            val id = (b.ask(Call.FileOpen(at(name))) as Answer.FileOpened).file
            val shown = b.watching(Watched.File(id)).until { u -> (u as Update.File).shown?.takeIf { it.view != FileShown.View.LOADING && it.headerFacts != null } }
            return id to shown
        }

        // an image: its bytes beside the answer, the core's type and edge; the header's facts and the copy's name the core's
        val (image, imageShown) = open("a.png")
        assertEquals(FileShown.View.IMAGE, imageShown.view)
        assertEquals("image/png", imageShown.mediaType)
        assertEquals(me.raddatz.veyq.mobile.depot.FileView.IMAGE_EDGE, imageShown.edge)
        assertEquals(AppKinds.Facts(canWrite = true, hasContent = true), imageShown.headerFacts)
        assertEquals("a.png", imageShown.downloadName)
        assertTrue(imageShown.facts.isNotEmpty())
        val (bytesAnswer, bytes) = b.askWithPayload(Call.FileBytes(image))
        assertEquals(Answer.Bytes("image/png"), bytesAnswer)
        assertEquals(png.toList(), bytes!!.toList(), "the bytes are not the file's")

        // a text in the state, cut at its cap and said; it has no bytes beside it
        val (notes, notesShown) = open("notes.txt")
        assertEquals(FileShown.View.TEXT, notesShown.view)
        assertEquals(me.raddatz.veyq.mobile.depot.FileView.TEXT_CAP, notesShown.text!!.length)
        assertEquals(Msg.FILE_TEXT_TRUNCATED, notesShown.truncated!!.msg)
        assertEquals(Answer.Refused(Answer.Why.NO_BYTES), b.ask(Call.FileBytes(notes)))

        // a PDF's bytes and its pages' bound; a ZIP and an empty file say why nothing shows
        val (pdfId, pdfShown) = open("a.pdf")
        assertEquals(FileShown.View.PDF, pdfShown.view)
        val (pdfAnswer, pdfBytes) = b.askWithPayload(Call.FileBytes(pdfId))
        assertEquals(Answer.Bytes("application/pdf"), pdfAnswer)
        assertEquals(pdf.toList(), pdfBytes!!.toList())
        assertEquals(Answer.ReceiptPages(30, null), b.ask(Call.FilePages(30)))
        assertEquals(Answer.ReceiptPages(1000, me.raddatz.veyq.mobile.words.Notice(Msg.FILE_PAGES_CUT, 1000, 1200)), b.ask(Call.FilePages(1200)))
        val (zipId, zipShown) = open("a.zip")
        assertEquals(FileShown.View.MESSAGE to Msg.FILE_UNSUPPORTED, zipShown.view to zipShown.words)
        assertEquals(FileShown.View.MESSAGE to Msg.FILE_EMPTY, open("empty.txt").second.let { it.view to it.words })

        // Save a copy: answered with its id once it runs (watched at once), the file itself written frame by frame
        val path = java.io.File.createTempFile("veyq-save", ".zip").apply { delete() }
        val saving = (b.ask(Call.FileSave(zipId, path.path)) as Answer.Saving).save
        assertTrue((b.watching(Watched.Save(saving)).next() as Update.Save).shown != null, "the save answered before it ran")
        val saved = b.watching(Watched.Save(saving)).until { u -> (u as Update.Save).shown?.takeIf { it.end != null } }
        assertEquals(me.raddatz.veyq.mobile.blob.FileSave.End.SAVED, saved.end)
        assertEquals(me.raddatz.veyq.mobile.words.Notice(Msg.DOWNLOAD_DONE, "a.zip"), saved.notice)
        assertEquals(zip.size.toLong(), saved.written)
        assertEquals(zip.toList(), path.readBytes().toList(), "the copy is not the file")
        assertEquals(Answer.Refused(Answer.Why.SAVE_ENDED), b.ask(Call.SaveCancel(saving)))

        // a save stood midway and cancelled: its progress said, nothing left at its path once the answer came
        val (held, _) = open("Held.zip")
        val heldPath = java.io.File.createTempFile("veyq-held", ".zip").apply { delete() }
        val heldSave = (b.ask(Call.FileSave(held, heldPath.path)) as Answer.Saving).save
        val midway = b.watching(Watched.Save(heldSave)).until { u -> (u as Update.Save).shown?.takeIf { it.written > 0 } }
        assertEquals(Msg.DOWNLOAD_SAVING, midway.notice.msg)
        assertTrue(midway.end == null && midway.fraction > 0.0 && midway.fraction < 1.0, "${midway.fraction}")
        assertEquals(Answer.Done, b.ask(Call.SaveCancel(heldSave)))
        assertTrue(!heldPath.exists(), "a cancelled save left its file")
        val cancelled = (b.watching(Watched.Save(heldSave)).next() as Update.Save).shown!!
        assertEquals(me.raddatz.veyq.mobile.blob.FileSave.End.CANCELLED, cancelled.end)
        assertEquals(me.raddatz.veyq.mobile.words.Notice(Msg.DOWNLOAD_CANCELLED, "Held.zip"), cancelled.notice)
        // a path that does not open: failed, said
        val nowhere = (b.ask(Call.FileSave(zipId, "/nonexistent-dir/veyq/a.zip")) as Answer.Saving).save
        assertEquals(Msg.DOWNLOAD_FAILED, b.watching(Watched.Save(nowhere)).until { u -> (u as Update.Save).shown?.takeIf { it.end != null } }.notice.msg)

        // the header's download of a FILE is the file itself, a folder's its ZIP
        val header = (b.ask(Call.HeaderOpen(at("a.zip"), AppKinds.Facts(canWrite = true, hasContent = true), 2)) as Answer.HeaderOpened).header
        val headerPath = java.io.File.createTempFile("veyq-header", ".zip")
        assertTrue((b.ask(Call.HeaderDownload(header, headerPath.path, "deleted")) as Answer.Downloaded).written)
        assertEquals(zip.toList(), headerPath.readBytes().toList(), "a file's header download wrote its ZIP")
        val folder = (b.ask(Call.HeaderOpen(NodeAt("s", "f", "FOLDER", "Trip"), AppKinds.Facts(), 2)) as Answer.HeaderOpened).header
        assertTrue((b.ask(Call.HeaderDownload(folder, headerPath.path, "deleted")) as Answer.Downloaded).written)
        assertEquals("PK-archive", headerPath.readText())
        headerPath.delete()
        path.delete()

        // closed: refused, watched as none; every page and save goes with its tenant
        assertEquals(Answer.Done, b.ask(Call.FileClose(notes)))
        assertEquals(Update.File(notes, null), b.watching(Watched.File(notes)).next())
        listOf(Call.FileBytes(notes), Call.FileSave(notes, "/tmp/x"), Call.FileClose(notes))
            .forEach { assertEquals(Answer.Refused(Answer.Why.NO_SUCH_FILE), b.ask(it), "$it") }
        assertEquals(Answer.Done, b.ask(Call.SessionSignOut("a.example#u1")))
        assertEquals(Answer.Refused(Answer.Why.NO_SUCH_FILE), b.ask(Call.FileBytes(image)), "a page outlived its tenant")
        assertEquals(Update.Save(saving, null), b.watching(Watched.Save(saving)).next(), "a save outlived its tenant")
        played.let.complete(Unit)
        b.shutdown()
    }

    /**
     * A level of Depot files the test plays as the server, for both a file's page and the uploads: each file by name with its
     * content's blob; an upload reads its source a frame at a time as the core's does (the reads a [JvmFiles] source records),
     * a name a file holds answered EXISTS, a replace over another blob than the one there STALE. An upload of a name starting
     * with "Held" waits until [let]; one starting with "Fail" fails while [failing].
     */
    private class PlayedLevel : me.raddatz.veyq.mobile.depot.DepotUploads.Door, me.raddatz.veyq.mobile.depot.FileModel.Door {
        val names = java.util.concurrent.ConcurrentHashMap<String, String>() // name -> node id
        val blobs = java.util.concurrent.ConcurrentHashMap<String, String>() // node id -> blob
        val sent: MutableList<String> = java.util.Collections.synchronizedList(ArrayList())
        val let = kotlinx.coroutines.CompletableDeferred<Unit>()
        @Volatile var failing = true
        @Volatile var changes = 0
        private val next = java.util.concurrent.atomic.AtomicInteger()
        override fun online() = true

        fun put(name: String, blob: String): String = "n-$name".also { names[name] = it; blobs[it] = blob }

        private suspend fun readAll(source: me.raddatz.veyq.mobile.blob.UploadSource, progress: (Double) -> Unit) {
            var from = 0L
            while (from < source.size) {
                val n = minOf(V1.FRAME_PLAINTEXT.toLong(), source.size - from).toInt()
                source.read(from, n)
                from += n
                progress(from.toDouble() / source.size)
            }
        }

        override fun uploadJob(scopeId: String, parentId: String?, source: me.raddatz.veyq.mobile.blob.UploadSource, name: String) =
            me.raddatz.veyq.mobile.depot.DepotFiles.UploadJob(scopeId, parentId, source, name, { n, src, p, _, _ ->
                names[n]?.let { return@UploadJob me.raddatz.veyq.mobile.depot.DepotFiles.Uploaded(me.raddatz.veyq.mobile.depot.DepotFiles.Outcome.EXISTS, existing = it) }
                if (n.startsWith("Held")) let.await()
                if (n.startsWith("Fail") && failing) return@UploadJob me.raddatz.veyq.mobile.depot.DepotFiles.Uploaded(me.raddatz.veyq.mobile.depot.DepotFiles.Outcome.FAILED)
                readAll(src, p)
                sent += "upload:${parentId ?: "top"}/$n"
                me.raddatz.veyq.mobile.depot.DepotFiles.Uploaded(me.raddatz.veyq.mobile.depot.DepotFiles.Outcome.DONE, put(n, "b-$n"))
            })

        override suspend fun prepareFolder(scopeId: String, parentId: String?, rootName: String, entries: List<me.raddatz.veyq.mobile.depot.FolderUpload.Entry>) =
            me.raddatz.veyq.mobile.depot.FolderUpload.Report(
                me.raddatz.veyq.mobile.depot.FolderUpload.Outcome.READY, rootName, entries.sumOf { it.size }, "n-$rootName",
                jobs = entries.map { uploadJob(scopeId, "n-$rootName", it.source, it.path) },
            )

        fun listed(nodeId: String): me.raddatz.veyq.mobile.depot.DepotFiles.File? = blobs[nodeId]?.let { blob ->
            me.raddatz.veyq.mobile.depot.DepotFiles.File("s", nodeId, blob, 1, 0, null, 7, "text/plain", nodeId.removePrefix("n-"), 1_700_000_000_000, null)
        }

        override fun replaceJob(file: me.raddatz.veyq.mobile.depot.DepotFiles.File, source: me.raddatz.veyq.mobile.blob.UploadSource, expectedBlobId: String?) =
            me.raddatz.veyq.mobile.depot.DepotFiles.ReplaceJob(file, source, expectedBlobId, source.name) { src, e, p ->
                val now = blobs[file.nodeId]
                if (now != e) return@ReplaceJob me.raddatz.veyq.mobile.depot.DepotFiles.Uploaded(me.raddatz.veyq.mobile.depot.DepotFiles.Outcome.STALE, file.nodeId, currentBlobId = now)
                readAll(src, p)
                sent += "replace:${file.nodeId} over $e"
                blobs[file.nodeId] = "r${next.incrementAndGet()}-${src.name}"
                me.raddatz.veyq.mobile.depot.DepotFiles.Uploaded(me.raddatz.veyq.mobile.depot.DepotFiles.Outcome.DONE, file.nodeId)
            }

        override suspend fun file(scopeId: String, nodeId: String) = listed(nodeId)
        override fun changed() {
            changes++
        }

        // the file's page
        override suspend fun file(node: NodeAt) = listed(node.nodeId)
        override fun inIdentityFolder(node: NodeAt) = false
        override suspend fun read(file: me.raddatz.veyq.mobile.depot.DepotFiles.File, first: Int, until: Int, sink: suspend (ByteArray) -> Unit) {
            if (first == 0) sink("content".encodeToByteArray())
        }
        override fun reader(file: me.raddatz.veyq.mobile.depot.DepotFiles.File) = RangeReader(7, 1) { a, b, sink -> read(file, a, b, sink) }
        override suspend fun uploader(file: me.raddatz.veyq.mobile.depot.DepotFiles.File): me.raddatz.veyq.mobile.depot.Uploaders.Uploader? = null
    }

    @Test
    fun aDownloadAmongPickedFilesIsOfferedAsAnImport_watchedAndCancelled_theOthersQueued() = runBlocking {
        // ADR 0152 decisions 1 and 6: Import.Screen screens the paths it is handed; the download is offered, the rest queued
        val dir = java.nio.file.Files.createTempDirectory("veyq-import").toFile()
        val zip = java.io.File(dir, "Trip.zip").apply { writeBytes(java.io.File(System.getProperty("veyq.repoRoot"), "contracts/export/import-cases/web-download.zip").readBytes()) }
        val note = java.io.File(dir, "note.txt").apply { writeText("a note") }
        val unpacked = java.io.File(dir, "Unpacked").apply { mkdirs() }
        java.util.zip.ZipFile(zip).use { z ->
            z.entries().toList().filter { !it.isDirectory }.forEach { e ->
                java.io.File(unpacked, e.name).apply { parentFile.mkdirs(); writeBytes(z.getInputStream(e).readBytes()) }
            }
        }
        val level = PlayedLevel()
        val room = object : me.raddatz.veyq.mobile.export.SubtreeImport.Target {
            override val tenant = null
            override suspend fun siblings(parentId: String?) = emptyList<Pair<String, String>>()
            override suspend fun folder(parentId: String?, name: String) = me.raddatz.veyq.mobile.export.NodeImport.Made(null, failure = "played")
            override suspend fun trash(nodeId: String) = true
            override suspend fun fits(bytes: Long) = true
        }
        val b = Bridge {
            val hidden = Hidden({}, emptySet())
            Composition(SessionModel(Door(), hidden), hidden, JvmFiles) { _ ->
                Tenant(
                    shell = null, pot = null, me = "u1", pictures = pictures, loadPictures = {},
                    takesUpload = { scopeId, _ -> scopeId == "s" },
                    uploads = { queue, deriver, changed ->
                        me.raddatz.veyq.mobile.depot.DepotUploads(queue, object : me.raddatz.veyq.mobile.depot.DepotUploads.Door by level {
                            override fun changed() { level.changed(); changed() }
                            override fun mayImport(scopeId: String, parentId: String?) = true
                            override fun importDialog(
                                scopeId: String, parentId: String?, target: String, input: me.raddatz.veyq.mobile.export.ImportInput,
                                asFile: (() -> Unit)?, closed: () -> Unit, deletedName: String,
                            ) = me.raddatz.veyq.mobile.export.ImportDialog(
                                input, target, scopeId, parentId, room, AppKinds.imports(deletedName, { "u" }, deriver) { 0L }, AppKinds::tokenInput, asFile, closed,
                            ).also { it.start() }
                        }, importOffered = true)
                    },
                )
            }
        }
        assertEquals(Answer.Refused(Answer.Why.NO_TENANT_OPEN), b.ask(Call.ImportScreen("s", null, "Home", listOf(zip.path), "Deleted")))
        b.signedIn()
        val offered = b.ask(Call.ImportScreen("s", null, "Home", listOf(note.path, zip.path, java.io.File(dir, "gone.txt").path), "Deleted"))
        assertTrue(offered is Answer.ImportOffered, "$offered")
        assertEquals(1, offered.queued, "the other file queued")
        assertEquals(Notice(Msg.DEPOT_FOLDER_UNREADABLE, "gone.txt"), offered.notice)
        val shown = b.watching(Watched.Import(offered.import)).until { u -> (u as Update.Import).shown?.takeIf { it.step == ImportStep.READY } }
        assertEquals("Trip", shown.root)
        // the size arrives written in the host's language (ADR 0154 decision 5), as the core writes it
        val size = shown.summary!!.args[1] as String
        assertTrue(Regex("""\d+(\.\d)? (B|kB)""").matches(size), size)
        assertEquals(Notice(Msg.IMPORT_SUMMARY, 7, size, "Home"), shown.summary)
        assertTrue(shown.canImport && shown.canAsFile)
        assertEquals(Msg.IMPORT_SUBMIT, shown.importWord)
        assertEquals(Answer.Done, b.ask(Call.ImportCancel(offered.import)))
        b.watching(Watched.Import(offered.import)).until { u -> (u as Update.Import).takeIf { it.shown == null || it.shown!!.closed } }
        assertEquals(Answer.Refused(Answer.Why.NO_SUCH_IMPORT), b.ask(Call.ImportRun(offered.import + 99)))

        // an unpacked download is offered as an import (no Upload as a file); a plain file alone is queued
        val folder = b.ask(Call.ImportScreenFolder("s", null, "Home", unpacked.path, "Deleted"))
        assertTrue(folder is Answer.ImportOffered, "$folder")
        val shownFolder = b.watching(Watched.Import(folder.import)).until { u -> (u as Update.Import).shown?.takeIf { it.step == ImportStep.READY } }
        assertTrue(!shownFolder.canAsFile, "a folder offers no Upload as a file")
        assertEquals(Answer.Queued(1), b.ask(Call.ImportScreen("s", null, "Home", listOf(note.path), "Deleted")))
        dir.deleteRecursively()
        Unit
    }

    /** [JvmFiles] that records each path the core opened or walked: an upload refused before any read opens none. */
    private class OpenedFiles : DeviceFiles by JvmFiles {
        val opened: MutableList<String> = java.util.Collections.synchronizedList(ArrayList())
        override fun source(path: String): me.raddatz.veyq.mobile.blob.UploadSource? { opened += path; return JvmFiles.source(path) }
        override fun walk(path: String): List<me.raddatz.veyq.mobile.blob.DirectoryWalk.Found>? { opened += path; return JvmFiles.walk(path) }
    }

    /**
     * ADR 0154 decision 1, the bridge's re-judgement: every upload call judges its scope and parent again (`ShellModel.takesUpload`), whatever the
     * host's own gate said — a space the core does not offer and a guest's identity folder are refused `DROP_NOT_HERE`
     * before a path is opened or walked, and nothing is queued; the target it offers takes the same call.
     *
     * Bite: the re-judgement in `Bridge.uploadCall` removed → red here.
     */
    @Test
    fun anUploadCallIntoATargetTheCoreDoesNotOfferIsRefusedBeforeAnyRead() = runBlocking {
        val dir = java.nio.file.Files.createTempDirectory("veyq-gate").toFile()
        val a = java.io.File(dir, "a.txt").apply { writeText("a") }
        val trip = java.io.File(dir, "Trip").apply { mkdirs(); java.io.File(this, "x.txt").writeText("x") }
        val level = PlayedLevel()
        val files = OpenedFiles()
        val judged = java.util.Collections.synchronizedList(ArrayList<Pair<String, String?>>())
        val b = Bridge {
            val hidden = Hidden({}, emptySet())
            Composition(SessionModel(Door(), hidden), hidden, files) { _ ->
                Tenant(
                    shell = null, pot = null, me = "u1", pictures = pictures, loadPictures = {},
                    // the core offers space "s", but never the guest's identity folder "identity" in it
                    takesUpload = { scopeId, parentId -> judged += scopeId to parentId; scopeId == "s" && parentId != "identity" },
                    uploads = { queue, _, changed -> me.raddatz.veyq.mobile.depot.DepotUploads(queue, object : me.raddatz.veyq.mobile.depot.DepotUploads.Door by level {
                        override fun changed() { level.changed(); changed() }
                    }) },
                )
            }
        }
        b.signedIn()
        val notHere = Answer.Refused(Answer.Why.DROP_NOT_HERE)
        for ((scope, parent) in listOf("other" to null, "s" to "identity")) {
            assertEquals(notHere, b.ask(Call.UploadFiles(scope, parent, "Elsewhere", listOf(a.path))), "files into $scope/$parent")
            assertEquals(notHere, b.ask(Call.UploadFolder(scope, parent, trip.path)), "a folder into $scope/$parent")
            assertEquals(notHere, b.ask(Call.ImportScreen(scope, parent, "Elsewhere", listOf(a.path), "Deleted")), "a screen into $scope/$parent")
            assertEquals(notHere, b.ask(Call.ImportScreenFolder(scope, parent, "Elsewhere", trip.path, "Deleted")), "a folder's screen into $scope/$parent")
        }
        assertEquals(emptyList(), files.opened, "a path was opened for a target the core does not offer")
        assertEquals(8, judged.size, "a call was not judged")
        assertTrue(level.sent.isEmpty())
        // the target the core offers: the same call queued
        assertEquals(Answer.Queued(1), b.ask(Call.UploadFiles("s", null, "Home", listOf(a.path))))
        assertEquals(listOf(a.path), files.opened.toList())
        kotlinx.coroutines.withTimeout(10_000) { while ("upload:top/a.txt" !in level.sent) kotlinx.coroutines.delay(20) }
        b.shutdown()
        dir.deleteRecursively()
        Unit
    }

    /**
     * ADR 0154 decision 1, the one drop: [Call.Drop] hands the core what the host dropped as it is — a file opened by its path, a
     * folder walked, one with no local path and one that does not read named — and the target it named; the core's one
     * drop answers, the import it offers held for its calls, a refusal said and every opened file closed.
     */
    @Test
    fun aDropHandsTheItemsAndTheTargetToTheCoresOneDrop() = runBlocking {
        val dir = java.nio.file.Files.createTempDirectory("veyq-drop").toFile()
        val a = java.io.File(dir, "a.txt").apply { writeText("a") }
        val trip = java.io.File(dir, "Trip").apply { mkdirs(); java.io.File(this, "x.txt").writeText("x") }
        val seen = java.util.Collections.synchronizedList(ArrayList<String>())
        val closed = java.util.Collections.synchronizedList(ArrayList<String>())
        var outcome: (me.raddatz.veyq.mobile.navigation.DropTarget) -> me.raddatz.veyq.mobile.navigation.DropOutcome = { _ ->
            me.raddatz.veyq.mobile.navigation.DropOutcome.Uploaded(1, listOf(Notice(Msg.DEPOT_DROP_NOT_LOCAL, "Phone")))
        }
        val b = Bridge {
            val hidden = Hidden({}, emptySet())
            Composition(SessionModel(Door(), hidden), hidden, JvmFiles) { _ ->
                Tenant(
                    shell = null, pot = null, me = "u1", pictures = pictures, loadPictures = {},
                    drop = { target, items, _, left, deletedName ->
                        seen += when (target) {
                            is me.raddatz.veyq.mobile.navigation.DropTarget.Level -> "level:${target.label}"
                            is me.raddatz.veyq.mobile.navigation.DropTarget.Row -> "row:${target.folder.nodeId}"
                            is me.raddatz.veyq.mobile.navigation.DropTarget.Page -> if (target.intake is me.raddatz.veyq.mobile.memories.GalleryModel) "gallery" else "bucket"
                        }
                        seen += items.map {
                            when (it) {
                                is me.raddatz.veyq.mobile.navigation.Dropped.File -> "file:${it.source.name}"
                                is me.raddatz.veyq.mobile.navigation.Dropped.Folder -> "folder:${it.name}:${it.found?.size}"
                                is me.raddatz.veyq.mobile.navigation.Dropped.NotLocal -> "notLocal:${it.name}"
                                is me.raddatz.veyq.mobile.navigation.Dropped.Unread -> "unread:${it.name}"
                            }
                        }
                        seen += "deleted:$deletedName"
                        items.filterIsInstance<me.raddatz.veyq.mobile.navigation.Dropped.File>().forEach { f ->
                            val src = f.source
                            left(object : me.raddatz.veyq.mobile.blob.UploadSource(src.name, src.size, src.type, src.modifiedAt) {
                                override suspend fun read(from: Long, length: Int) = src.read(from, length)
                                override fun close() { closed += src.name; src.close() }
                            })
                        }
                        outcome(target)
                    },
                )
            }
        }
        val items = listOf(DropItem.File(a.path), DropItem.Folder(trip.path), DropItem.NotLocal("Phone"), DropItem.File(java.io.File(dir, "gone.txt").path))
        assertEquals(Answer.Refused(Answer.Why.NO_TENANT_OPEN), b.ask(Call.Drop(DropOn.Level("Home"), items, "Deleted")))
        b.signedIn()
        assertEquals(Answer.Dropped(1, listOf(Notice(Msg.DEPOT_DROP_NOT_LOCAL, "Phone"))), b.ask(Call.Drop(DropOn.Level("Home"), items, "Deleted")))
        assertEquals(listOf("level:Home", "file:a.txt", "folder:Trip:1", "notLocal:Phone", "unread:gone.txt", "deleted:Deleted"), seen.toList())
        assertEquals(listOf("a.txt"), closed.toList(), "a file the drop did not keep was not closed")
        seen.clear()
        outcome = { _ -> me.raddatz.veyq.mobile.navigation.DropOutcome.Refused(Notice(Msg.DROP_NOT_HERE)) }
        val row = me.raddatz.veyq.mobile.navigation.NodeAt("s", "identity", "FOLDER", "Ben")
        assertEquals(
            Answer.Dropped(0, listOf(Notice(Msg.DROP_NOT_HERE)), refused = true),
            b.ask(Call.Drop(DropOn.Row(row), listOf(DropItem.File(a.path)), "Deleted")),
        )
        assertEquals("row:identity", seen.first())
        // a gallery not open is no target
        assertEquals(Answer.Refused(Answer.Why.NO_SUCH_GALLERY), b.ask(Call.Drop(DropOn.Gallery(999), listOf(DropItem.File(a.path)), "Deleted")))
        b.shutdown()
        dir.deleteRecursively()
        Unit
    }

    /**
     * The ask before a loss for an account that is not the open one (inbox #1043: Manage's sign-out and "Stop trusting" of
     * another account): the core's ask over that connection's account, whichever tenant is open; an unknown connection
     * refused.
     *
     * Bite: the dispatch answering through the open tenant's tray (`queuedDoor`) → red here (none is played).
     */
    @Test
    fun theAskBeforeALossIsTheNamedAccountsWhicheverTenantIsOpen() = runBlocking {
        val b = Bridge {
            val hidden = Hidden({}, emptySet())
            Composition(
                SessionModel(Door(), hidden), hidden, JvmFiles,
                queuedAsk = { account, loss -> me.raddatz.veyq.mobile.offline.QueuedShown.ask(loss, if (account.key == "a.example#u1") 2 else 0) },
            ) { _ -> Tenant(shell = null, pot = null, me = "u1", pictures = pictures, loadPictures = {}) }
        }
        b.signedIn()
        val asked = b.ask(Call.QueuedAskFor("a.example#u1", me.raddatz.veyq.mobile.offline.QueuedLoss.STOP_TRUSTING)) as Answer.QueuedAsked
        assertEquals(Notice(Msg.OFFLINE_WRITES_LOST, 2) to Msg.OFFLINE_STOP_TRUSTING_ANYWAY, asked.ask!!.question to asked.ask.confirm)
        assertEquals(Answer.Refused(Answer.Why.NO_SUCH_CONNECTION), b.ask(Call.QueuedAskFor("b.example#u2", me.raddatz.veyq.mobile.offline.QueuedLoss.SIGN_OUT)))
        b.shutdown()
    }

    /**
     * ADR 0154 decision 1, the identity after a reach ended: the shown account ends on its own (a reconnect found this device's trust gone) — the core
     * opens the next one and says the shell follows it (`SessionModel.followed`); the bridge opens that tenant as a
     * sign-in's, comparing nothing itself.
     *
     * Bite: the bridge's watch of `followed` removed → red here.
     */
    @Test
    fun aReachThatEndedForTheShownAccountMovesTheBridgesTenantToTheNextOne() = runBlocking {
        val ending = MutableStateFlow<SignInFailure.Reason?>(null)
        val two = object : SessionModel.Door<Acc, String> by Door() {
            val b = Acc("b.example#u2", listOf(TenantRef("tb", "B", "b.example")))
            override suspend fun signIn(server: String, email: String, password: String, secretKey: String): Acc =
                if (server == "https://b.example") b else Door().signIn(server, email, password, secretKey)
            override fun ends(account: Acc) = if (account.key == b.key) ending.filterNotNull() else null
        }
        val opened = java.util.Collections.synchronizedList(ArrayList<String>())
        val bridge = Bridge {
            val hidden = Hidden({}, emptySet())
            Composition(SessionModel(two, hidden), hidden) { session ->
                opened += session
                Tenant(shell = null, pot = null, me = "u1", pictures = pictures, loadPictures = {})
            }
        }
        bridge.signedIn()
        assertEquals(Answer.Done, bridge.ask(Call.SessionAddServer))
        assertEquals(Answer.Done, bridge.ask(Call.SessionSignIn("b.example", "p@b.example", "right", "A3-SECRET")))
        assertEquals(listOf("a.example#u1/ta", "b.example#u2/tb"), opened.toList())
        ending.value = SignInFailure.Reason.DEVICE_NOT_TRUSTED
        kotlinx.coroutines.withTimeout(10_000) { while (opened.size < 3) kotlinx.coroutines.delay(20) }
        assertEquals("a.example#u1/ta", opened.last(), "the bridge's tenant did not follow the next account")
        bridge.shutdown()
    }

    @Test
    fun filesAFolderAndAReplaceAreUploadedByPathAndTheQueueIsDrivenThroughCalls() = runBlocking {
        val dir = java.nio.file.Files.createTempDirectory("veyq-up").toFile()
        val a = java.io.File(dir, "a.txt").apply { writeBytes(ByteArray(3 * V1.FRAME_PLAINTEXT + 5) { (it % 97).toByte() }) }
        val bBin = java.io.File(dir, "b.bin").apply { writeBytes(ByteArray(10) { it.toByte() }) }
        val trip = java.io.File(dir, "Trip").apply { mkdirs() }
        java.io.File(trip, ".hidden").writeText("h")
        java.io.File(trip, "x.txt").writeText("x")
        java.io.File(trip, "sub").mkdirs()
        java.io.File(trip, "sub/y.txt").writeText("y")
        val elsewhere = java.io.File(dir, "elsewhere").apply { mkdirs(); java.io.File(this, "secret.txt").writeText("never") }
        java.nio.file.Files.createSymbolicLink(java.io.File(trip, "link").toPath(), elsewhere.toPath())
        java.io.File(dir, "Held.bin").writeText("held")
        java.io.File(dir, "Held2.bin").writeText("held")
        java.io.File(dir, "Fail.bin").writeText("fail")

        val level = PlayedLevel()
        val b = Bridge {
            val hidden = Hidden({}, emptySet())
            Composition(SessionModel(Door(), hidden), hidden, JvmFiles) { _ ->
                Tenant(
                    shell = null, pot = null, me = "u1", pictures = pictures, loadPictures = {},
                    header = { node, facts, _ -> me.raddatz.veyq.mobile.navigation.NodeHeaderModel(node, facts, Played()) },
                    file = { node -> me.raddatz.veyq.mobile.depot.FileModel(node, level, shares = false) },
                    takesUpload = { scopeId, _ -> scopeId == "s" },
                    uploads = { queue, _, changed -> me.raddatz.veyq.mobile.depot.DepotUploads(queue, object : me.raddatz.veyq.mobile.depot.DepotUploads.Door by level {
                        override fun changed() { level.changed(); changed() }
                    }) },
                )
            }
        }
        assertEquals(Update.Uploads(null), b.watching(Watched.Uploads).next())
        assertEquals(Answer.Refused(Answer.Why.NO_TENANT_OPEN), b.ask(Call.UploadFiles("s", null, "Home", listOf(a.path))))
        b.signedIn()
        val uploads = b.watching(Watched.Uploads)
        fun UploadsShown.items() = batches.flatMap { it.items }

        // two files by path (a third is no file): answered once queued, each read at offsets a frame at a time, never whole
        JvmFiles.reads.clear()
        // the path that did not read is said by name (a drop the core queues nothing for is never silent)
        assertEquals(
            Answer.Queued(2, Notice(Msg.DEPOT_FOLDER_UNREADABLE, "gone.txt")),
            b.ask(Call.UploadFiles("s", null, "Home", listOf(a.path, bBin.path, java.io.File(dir, "gone.txt").path))),
            "an upload answered before it was queued, or the path that did not read unsaid",
        )
        assertEquals(
            Answer.Queued(0, Notice(Msg.DEPOT_FILES_UNREADABLE, 2)),
            b.ask(Call.UploadFiles("s", null, "Home", listOf(java.io.File(dir, "gone.txt").path, java.io.File(dir, "gone2.txt").path))),
            "a drop that queued nothing was silent",
        )
        uploads.until { u -> (u as Update.Uploads).shown?.takeIf { s -> s.items().count { it.status == me.raddatz.veyq.mobile.blob.UploadQueue.Status.DONE } == 2 } }
        assertEquals(setOf("upload:top/a.txt", "upload:top/b.bin"), level.sent.toSet())
        val aReads = JvmFiles.reads.filter { it.startsWith("a.txt@") }
        assertTrue(aReads.none { it.endsWith("@whole") }, "a path was read whole: $aReads")
        assertEquals(listOf(0L, 1L, 2L, 3L).map { "a.txt@${it * V1.FRAME_PLAINTEXT}+${if (it < 3) V1.FRAME_PLAINTEXT else 5}" }, aReads, "read at offsets, a frame at a time")

        // a same-named file: the core's offer said with its action, taken through the call: the replace goes up
        assertEquals(Answer.Queued(1), b.ask(Call.UploadFiles("s", null, "Home", listOf(a.path))))
        val offer = uploads.until { u -> (u as Update.Uploads).shown?.said }
        assertEquals(listOf(me.raddatz.veyq.mobile.words.Notices.replaceOffered("a.txt")), offer.notices, "the offer is not the core's")
        assertEquals(Msg.DEPOT_REPLACE_TITLE, offer.action)
        assertEquals(Answer.Refused(Answer.Why.NO_SUCH_SAID), b.ask(Call.UploadTakeOffer(offer.id + 99)))
        assertEquals(Answer.Done, b.ask(Call.UploadTakeOffer(offer.id)))
        uploads.until { u -> (u as Update.Uploads).shown?.takeIf { it.said == null && level.sent.contains("replace:n-a.txt over b-a.txt") } }

        // a folder by path: walked by the core (the hidden file kept, the link said and never followed), queued under its name
        assertEquals(Answer.Said(Notice(Msg.DEPOT_FOLDER_UNREADABLE, "a.txt")), b.ask(Call.UploadFolder("s", null, a.path)))
        assertEquals(Answer.Queued(3), b.ask(Call.UploadFolder("s", null, trip.path)))
        val leftOut = uploads.until { u -> (u as Update.Uploads).shown?.said }
        assertEquals(listOf(me.raddatz.veyq.mobile.words.Notice(Msg.DEPOT_FOLDER_LINK_SKIPPED, "link")), leftOut.notices)
        assertNull(leftOut.action)
        assertEquals(Answer.Done, b.ask(Call.UploadSeen(leftOut.id)))
        uploads.until { u -> (u as Update.Uploads).shown?.takeIf { it.said == null && level.sent.containsAll(listOf("upload:n-Trip/.hidden", "upload:n-Trip/x.txt", "upload:n-Trip/sub/y.txt")) } }
        assertTrue(level.sent.none { it.contains("secret") })

        // a replace from a file's page: chosen first, then a peer's replace meanwhile answered stale — "Replace anyway" taken
        val page = (b.ask(Call.FileOpen(NodeAt("s", "n-b.bin", "FILE", "b.bin"))) as Answer.FileOpened).file
        val shownPage = b.watching(Watched.File(page)).until { u -> (u as Update.File).shown?.takeIf { it.headerFacts != null } }
        val header = (b.ask(Call.HeaderOpen(NodeAt("s", "n-b.bin", "FILE", "b.bin"), shownPage.headerFacts, 2)) as Answer.HeaderOpened).header
        assertEquals(Answer.Done, b.ask(Call.HeaderFacts(header, shownPage.headerFacts, page)))
        val plan = b.watching(Watched.Header(header)).until { u -> (u as Update.Header).shown?.plan?.takeIf { p -> (p.buttons + p.menu + p.last).any { it.id == me.raddatz.veyq.mobile.navigation.HeaderAction.REPLACE } } }
        assertEquals(Msg.DEPOT_REPLACE, (plan.buttons + plan.menu + plan.last).first { it.id == me.raddatz.veyq.mobile.navigation.HeaderAction.REPLACE }.word, "the page's own Replace, worded by it")
        assertEquals(Answer.Refused(Answer.Why.NOT_CHOSEN), b.ask(Call.UploadReplace(page, a.path)), "a replace not chosen first")
        assertEquals(Answer.Done, b.ask(Call.FileChooseReplace(page)))
        level.blobs["n-b.bin"] = "peer" // someone else replaced it while the dialog was open
        assertEquals(Answer.Said(Notice(Msg.DEPOT_FOLDER_UNREADABLE, "gone.txt")), b.ask(Call.UploadReplace(page, java.io.File(dir, "gone.txt").path)))
        assertEquals(Answer.Done, b.ask(Call.FileChooseReplace(page)))
        level.blobs["n-b.bin"] = "peer2"
        assertEquals(Answer.Queued(1), b.ask(Call.UploadReplace(page, a.path)))
        val stale = uploads.until { u -> (u as Update.Uploads).shown?.said }
        assertEquals(listOf(me.raddatz.veyq.mobile.words.Notices.replaceStale("a.txt")), stale.notices)
        assertEquals(Msg.DEPOT_REPLACE_ANYWAY, stale.action)
        assertTrue(level.sent.none { it.startsWith("replace:n-b.bin") }, "nothing overwritten before it was asked")
        assertEquals(Answer.Done, b.ask(Call.UploadTakeOffer(stale.id)))
        uploads.until { u -> (u as Update.Uploads).shown?.takeIf { level.sent.contains("replace:n-b.bin over peer2") } }
        assertTrue(level.changes > 0)

        // a cancel, a retry and Cancel all
        assertEquals(Answer.Queued(1), b.ask(Call.UploadFiles("s", null, "Home", listOf(java.io.File(dir, "Held.bin").path))))
        val held = uploads.until { u -> (u as Update.Uploads).shown?.items()?.firstOrNull { it.name == "Held.bin" && it.status == me.raddatz.veyq.mobile.blob.UploadQueue.Status.UPLOADING || it.name == "Held.bin" && it.status == me.raddatz.veyq.mobile.blob.UploadQueue.Status.PREPARING } }
        assertTrue(held.canCancel)
        assertEquals(Answer.Done, b.ask(Call.UploadCancel(held.id)))
        uploads.until { u -> (u as Update.Uploads).shown?.items()?.firstOrNull { it.id == held.id && it.status == me.raddatz.veyq.mobile.blob.UploadQueue.Status.CANCELLED } }
        assertEquals(Answer.Queued(1), b.ask(Call.UploadFiles("s", null, "Home", listOf(java.io.File(dir, "Fail.bin").path))))
        val failed = uploads.until { u -> (u as Update.Uploads).shown?.items()?.firstOrNull { it.name == "Fail.bin" && it.failed } }
        assertTrue(failed.canRetry && !failed.canCancel)
        // a fresh watch: the update [failed] came from may already have carried the summary, and none follows it
        assertEquals(Msg.UPLOAD_FAILED_COUNT, b.watching(Watched.Uploads).until { u -> (u as Update.Uploads).shown?.summary?.takeIf { it.msg == Msg.UPLOAD_FAILED_COUNT } }.msg)
        level.failing = false
        assertEquals(Answer.Done, b.ask(Call.UploadRetry(failed.id)))
        uploads.until { u -> (u as Update.Uploads).shown?.items()?.firstOrNull { it.id == failed.id && it.status == me.raddatz.veyq.mobile.blob.UploadQueue.Status.DONE } }
        assertEquals(Answer.Queued(2), b.ask(Call.UploadFiles("s", null, "Home", listOf(java.io.File(dir, "Held.bin").path, java.io.File(dir, "Held2.bin").path))))
        uploads.until { u -> (u as Update.Uploads).shown?.takeIf { it.active == 2 } }
        assertEquals(Answer.Done, b.ask(Call.UploadCancelAll))
        val cancelledAll = uploads.until { u -> (u as Update.Uploads).shown?.takeIf { s -> s.active == 0 && s.batches.lastOrNull()?.items?.let { i -> i.size == 2 && i.all { it.status == me.raddatz.veyq.mobile.blob.UploadQueue.Status.CANCELLED } } == true } }
        // a batch closed by the tray
        val batch = cancelledAll.batches.last()
        assertEquals(Answer.Done, b.ask(Call.UploadAcknowledge(batch.id)))
        uploads.until { u -> (u as Update.Uploads).shown?.takeIf { s -> s.batches.none { it.id == batch.id } } }

        // the uploads are the tenant's
        assertEquals(Answer.Done, b.ask(Call.SessionSignOut("a.example#u1")))
        uploads.until { u -> (u as Update.Uploads).takeIf { it.shown == null } }
        level.let.complete(Unit)
        dir.deleteRecursively()
        b.shutdown()
    }

    /**
     * A Pot the test plays (`PotModel.Opened`): Anna and Ben in euros, a dinner Anna paid (so Ben owes her) and a taxi
     * deleted whose receipts stay until [purgeAfter]; each poll, refresh and write recorded. A poll answers "moved" with a
     * lunch added, or — once [hold] is set — waits until it is cancelled, which [pollCancelled] records.
     */
    private class PlayedPot(val purgeAfter: Long, val receipts: Map<String, ByteArray> = emptyMap(), val tv: Boolean = false) : me.raddatz.veyq.mobile.expenses.PotModel.Opened {
        val polls = java.util.concurrent.atomic.AtomicInteger()
        val refreshes = java.util.concurrent.atomic.AtomicInteger()
        val ops = java.util.concurrent.CopyOnWriteArrayList<me.raddatz.veyq.mobile.expenses.PotModel.Op>()
        @Volatile var outcome = me.raddatz.veyq.mobile.expenses.PotSession.WriteOutcome.WRITTEN
        @Volatile var hold = false
        val pollCancelled = kotlinx.coroutines.CompletableDeferred<Unit>()
        @Volatile var lunch = false
        /** The settings' case: whether money fixes the currency, Cleo (settled) is among the people, an own category
         *  "Snacks" is the Pot's, and who the space's members are. */
        @Volatile var fixed = true
        @Volatile var cleo = false
        @Volatile var own = false
        @Volatile var members: List<me.raddatz.veyq.mobile.session.Person>? = null
        override val session: me.raddatz.veyq.mobile.expenses.PotSession? = null
        /** A TV's Pot (ADR 0159 decision 3): this device only views. */
        override val viewOnly: Boolean get() = tv
        override fun view() = potView(purgeAfter, lunch, receipts.keys, fixed, cleo, own, members)
        override suspend fun poll(): Boolean {
            polls.incrementAndGet()
            if (hold) {
                try { kotlinx.coroutines.awaitCancellation() } finally { pollCancelled.complete(Unit) }
            }
            lunch = true
            return true
        }
        override suspend fun refresh() { refreshes.incrementAndGet() }
        override suspend fun rekeyed() {}
        private val minted = java.util.concurrent.atomic.AtomicInteger()
        /** "new" first (a new entry's record), then "new-1", "new-2", … (each receipt picked). */
        override fun newId() = minted.getAndIncrement().let { if (it == 0) "new" else "new-$it" }
        override suspend fun write(op: me.raddatz.veyq.mobile.expenses.PotModel.Op) = outcome.also { ops += op }

        /** The editor's saves (record, form, revision based on) and deletes, as they reached the Pot; a save waits for [saveGate]. */
        val saves = java.util.concurrent.CopyOnWriteArrayList<Triple<String, me.raddatz.veyq.mobile.expenses.EntryForm, Long?>>()
        val deletes = java.util.concurrent.CopyOnWriteArrayList<Pair<String, Long>>()
        val rates = java.util.concurrent.CopyOnWriteArrayList<Pair<String, String>>()
        @Volatile var saveGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
        /** The receipts each save was handed to upload, and the names the next save says it left out for want of room. */
        val uploads = java.util.concurrent.CopyOnWriteArrayList<List<me.raddatz.veyq.mobile.expenses.PotSession.PendingReceipt>>()
        @Volatile var skipped: List<String> = emptyList()
        override suspend fun openReceipt(receiptId: String): ByteArray? = receipts[receiptId]
        /** Shown from the offline store as of then (ADR 0153 decision 6); null: online. */
        @Volatile var offlineAt: me.raddatz.veyq.mobile.session.OfflineAsOf? = null
        override val offline: me.raddatz.veyq.mobile.session.OfflineAsOf? get() = offlineAt
        override suspend fun saveEntry(
            entryId: String, form: me.raddatz.veyq.mobile.expenses.EntryForm, basedOn: Long?,
            pending: List<me.raddatz.veyq.mobile.expenses.PotSession.PendingReceipt>, own: Set<String>,
        ): me.raddatz.veyq.mobile.expenses.EntryEditor.Written {
            saveGate?.await()
            saves += Triple(entryId, form, basedOn)
            uploads += pending
            return me.raddatz.veyq.mobile.expenses.EntryEditor.Written(outcome, skipped, pending.map { it.id })
        }
        override suspend fun deleteEntry(entryId: String, basedOn: Long) = outcome.also { deletes += entryId to basedOn }
        override suspend fun rateFor(currency: String, day: String) =
            me.raddatz.veyq.mobile.expenses.ExchangeRates.Filled("1.082954", "2026-11-11").also { rates += currency to day }
    }

    /**
     * The writes made offline cross as their tray's items and are acted on by calls (ADR 0153 decisions 2, 4 and
     * 5), over a tray the test plays: the items as the core lists them, at once and at each change, and null
     * once the tenant closed; *Discard* (twice: refused), *Open* of a held one as the core's typed target (a waiting one has
     * none), a refused file's name and type for the host's dialog and its plaintext written only into the file at the path
     * it gave — never for a write that is not refused or a file it does not carry, nothing left at a path that does not
     * write —, and the ask before a loss with its confirm. Bitten by a *Save a copy* dispatched without the refused check
     * (the waiting write's answered `NOT_WRITTEN`, not `NO_SUCH_QUEUED`).
     */
    @Test
    fun theWritesMadeOfflineAreListedDiscardedOpenedAndARefusedFileSavedToAPath() = runBlocking {
        fun item(id: String, op: me.raddatz.veyq.mobile.offline.Queued, state: me.raddatz.veyq.mobile.offline.QueuedWrite.State, said: Msg, opens: Boolean, copies: Int, at: Long) =
            me.raddatz.veyq.mobile.offline.QueuedItem(id, op, "ta", "s", "n", "Trip", Notice(Msg.QUEUED_FOLDER, id), state, Notice(said), opens, copies, at)
        val waiting = item("w1", me.raddatz.veyq.mobile.offline.Queued.FOLDER_CREATE, me.raddatz.veyq.mobile.offline.QueuedWrite.State.WAITING, Msg.OFFLINE_WAITING, false, 0, 1)
        val held = item("entry:e1", me.raddatz.veyq.mobile.offline.Queued.POT_ENTRY, me.raddatz.veyq.mobile.offline.QueuedWrite.State.HELD, Msg.OFFLINE_HELD_CHANGED, true, 0, 2)
        val refused = item("m1", me.raddatz.veyq.mobile.offline.Queued.MEDIA_ADD, me.raddatz.veyq.mobile.offline.QueuedWrite.State.REFUSED, Msg.OFFLINE_REFUSED_NO_ROOM, false, 1, 3)
        val items = MutableStateFlow(listOf(waiting, held, refused))
        val plain = "PNG-DUNE-PLAINTEXT".encodeToByteArray()
        val door = QueuedDoor(
            items = items,
            discard = { id -> items.value.any { it.id == id }.also { found -> if (found) items.value = items.value.filter { it.id != id } } },
            opens = { id -> if (id == held.id) me.raddatz.veyq.mobile.offline.QueuedOpen.Entry("ta", "s", "p", "e1", id) else null },
            copyName = { id, index -> if (id == refused.id && index == 0) "dune.png" to "image/png" else null },
            // the played tray answers any write it holds, refused or not: the refused check is the dispatch's to hold
            saveCopy = { id, _, sink -> if (items.value.any { it.id == id }) { sink(plain.copyOfRange(0, 4)); sink(plain.copyOfRange(4, plain.size)); true } else false },
            ask = { loss -> me.raddatz.veyq.mobile.offline.QueuedShown.ask(loss, items.value.size) },
            banner = kotlinx.coroutines.flow.flowOf(null), sent = kotlinx.coroutines.flow.emptyFlow(), here = kotlinx.coroutines.flow.flowOf(emptyList()),
        )
        val b = Bridge {
            val hidden = Hidden({}, emptySet())
            Composition(SessionModel(Door(), hidden), hidden, JvmFiles) { _ ->
                Tenant(shell = null, pot = null, me = "u1", pictures = pictures, loadPictures = {}, queued = door)
            }
        }
        assertEquals(Answer.Refused(Answer.Why.NO_TENANT_OPEN), b.ask(Call.QueuedDiscard("w1")), "a call before a tenant is open")
        b.signedIn()
        val tray = b.watching(Watched.QueuedTray)
        val first = tray.until { (it as Update.QueuedTray).items }
        assertEquals(listOf("w1" to "WAITING", "entry:e1" to "HELD", "m1" to "REFUSED"), first.map { it.id to it.state.name })
        assertEquals(listOf(Notice(Msg.OFFLINE_WAITING), Notice(Msg.OFFLINE_HELD_CHANGED), Notice(Msg.OFFLINE_REFUSED_NO_ROOM)), first.map { it.said })

        // Open: the core's typed target for a held one, none for one that waits
        assertEquals(Answer.QueuedOpens(me.raddatz.veyq.mobile.offline.QueuedOpen.Entry("ta", "s", "p", "e1", "entry:e1")), b.ask(Call.QueuedOpen("entry:e1")))
        assertEquals(Answer.Refused(Answer.Why.NO_SUCH_QUEUED), b.ask(Call.QueuedOpen("w1")))
        // a held entry's editor needs its Pot open first
        assertEquals(Answer.Refused(Answer.Why.NO_SUCH_POT), b.ask(Call.EditorOpenHeld(99, "entry:e1", ",")))

        // Save a copy: the name the dialog offers, the plaintext only into the file at the path it gave
        assertEquals(Answer.QueuedCopyName("dune.png", "image/png"), b.ask(Call.QueuedCopyName("m1", 0)))
        assertEquals(Answer.Refused(Answer.Why.NO_SUCH_QUEUED), b.ask(Call.QueuedCopyName("w1", 0)))
        val dir = kotlin.io.path.createTempDirectory("veyq-queued").toFile()
        try {
            val saved = java.io.File(dir, "dune.png")
            assertEquals(Answer.Done, b.ask(Call.QueuedSaveCopy("m1", 0, saved.path)))
            assertTrue(plain.contentEquals(saved.readBytes()), "the saved file is not the refused write's file")
            val waitingCopy = java.io.File(dir, "waiting.png")
            assertEquals(Answer.Refused(Answer.Why.NO_SUCH_QUEUED), b.ask(Call.QueuedSaveCopy("w1", 0, waitingCopy.path)), "a write that waits saved a copy")
            assertEquals(Answer.Refused(Answer.Why.NO_SUCH_QUEUED), b.ask(Call.QueuedSaveCopy("m1", 1, waitingCopy.path)), "a file the write does not carry")
            assertTrue(!waitingCopy.exists(), "a refused save left a file")
            assertEquals(Answer.Refused(Answer.Why.NOT_WRITTEN), b.ask(Call.QueuedSaveCopy("m1", 0, java.io.File(dir, "no/such/dir.png").path)))
        } finally {
            dir.deleteRecursively()
        }

        // the ask before a loss: how many go, and the loss's own confirm
        val asked = b.ask(Call.QueuedAsk(me.raddatz.veyq.mobile.offline.QueuedLoss.SIGN_OUT)) as Answer.QueuedAsked
        assertEquals(Notice(Msg.OFFLINE_WRITES_LOST, 3) to Msg.OFFLINE_SIGN_OUT_ANYWAY, asked.ask!!.question to asked.ask.confirm)
        assertEquals(Msg.OFFLINE_REMOVE_ANYWAY, (b.ask(Call.QueuedAsk(me.raddatz.veyq.mobile.offline.QueuedLoss.REMOVE_ALL)) as Answer.QueuedAsked).ask!!.confirm)

        // Discard: gone from the list at once; a second is refused
        assertEquals(Answer.Done, b.ask(Call.QueuedDiscard("w1")))
        assertEquals(listOf("entry:e1", "m1"), tray.until { u -> (u as Update.QueuedTray).items?.takeIf { it.size == 2 } }.map { it.id })
        assertEquals(Answer.Refused(Answer.Why.NO_SUCH_QUEUED), b.ask(Call.QueuedDiscard("w1")))
        items.value = emptyList()
        assertEquals(Answer.QueuedAsked(null), b.ask(Call.QueuedAsk(me.raddatz.veyq.mobile.offline.QueuedLoss.STOP_TRUSTING)), "asked with nothing waiting")

        // the tenant closed: the tray is gone
        assertEquals(Answer.Done, b.ask(Call.SessionSignOut("a.example#u1")))
        tray.until { u -> (u as Update.QueuedTray).takeIf { it.items == null } }
        b.unwatch(tray.id)
        b.shutdown()
    }

    private fun bridgeWithPot(pot: PlayedPot, clock: java.util.concurrent.atomic.AtomicLong, opened: kotlinx.coroutines.CompletableDeferred<Unit>, files: DeviceFiles = JvmFiles) = Bridge {
        val hidden = Hidden({}, emptySet())
        Composition(SessionModel(Door(), hidden), hidden, files) { _ ->
            Tenant(shell = null, pot = { me.raddatz.veyq.mobile.expenses.PotModel({ clock.get() }) { opened.await(); pot } }, me = "u1", pictures = pictures, loadPictures = {})
        }
    }

    @Test
    fun aPotIsPolledWhileWatchedRefreshedSettledAndRestoredThroughCalls() = runBlocking {
        val noon = 1_794_484_800_000L // 2026-11-12T12:00:00Z
        val clock = java.util.concurrent.atomic.AtomicLong(noon)
        val pot = PlayedPot(purgeAfter = noon + 86_400_000)
        val opened = kotlinx.coroutines.CompletableDeferred<Unit>()
        val b = bridgeWithPot(pot, clock, opened)
        b.signedIn()
        val ref = ObjectRef("s", "p", "EXPENSES_POT", ApplicationId.EXPENSES, "Trip")
        val id = (b.ask(Call.PotOpen(ref)) as Answer.PotOpened).pot
        val updates = b.watching(Watched.Pot(id))

        // the poll watched while the Pot still opens: it waits for the read, then ticks at once (it came back after a while)
        val live = b.watching(Watched.PotLive(id))
        kotlinx.coroutines.delay(200.milliseconds)
        assertEquals(0, pot.polls.get(), "a Pot still opening was polled")
        clock.addAndGet(10_000)
        opened.complete(Unit)
        val entries = updates.untilJson { u ->
            (u["state"] as? kotlinx.serialization.json.JsonObject)?.get("view")?.let { it as? kotlinx.serialization.json.JsonObject }
                ?.get("entries")?.let { it as kotlinx.serialization.json.JsonArray }?.takeIf { it.size == 2 }
        }
        assertEquals(1, pot.polls.get())
        assertTrue(entries.toString().contains("Lunch"), "the tick's change did not arrive on the Pot's watch")
        assertNull(live.pending(), "the poll's watch delivered an update of its own")
        b.unwatch(live.id)

        // a poll watched again ticks at once; dropped, its tick is cancelled: no poll outlives its watch
        pot.hold = true
        clock.addAndGet(10_000)
        val again = b.watching(Watched.PotLive(id))
        kotlinx.coroutines.withTimeout(5_000) { while (pot.polls.get() < 2) kotlinx.coroutines.delay(10) }
        b.unwatch(again.id)
        kotlinx.coroutines.withTimeout(5_000) { pot.pollCancelled.await() }

        // Refresh reads again
        assertEquals(Answer.Done, b.ask(Call.PotRefresh(id)))
        assertEquals(1, pot.refreshes.get())

        // a settle-up row recorded on the core's today; nothing to record is a refusal; a stale one says why
        val row = me.raddatz.veyq.mobile.expenses.PotView.SettleRow("Ben", "Anna", 1500, BEN, ANNA)
        assertEquals(Answer.Said(null), b.ask(Call.PotRecord(id, listOf(row))))
        val recorded = assertIs<me.raddatz.veyq.mobile.expenses.PotModel.Op.Record>(pot.ops.single())
        assertEquals("2026-11-12" to listOf(BEN to ANNA), recorded.date to recorded.rows.map { it.fromId to it.toId })
        assertEquals(Answer.Said(me.raddatz.veyq.mobile.words.Notice(Msg.PEOPLE_FAILED)), b.ask(Call.PotRecord(id, emptyList())))
        pot.outcome = me.raddatz.veyq.mobile.expenses.PotSession.WriteOutcome.STALE
        assertEquals(Answer.Said(me.raddatz.veyq.mobile.words.Notice(Msg.ENTRY_STALE)), b.ask(Call.PotRecord(id, listOf(row))))
        pot.outcome = me.raddatz.veyq.mobile.expenses.PotSession.WriteOutcome.WRITTEN

        // the deleted taxi: its history and its restore inside its window; outside it, nothing sent and said why
        val history = assertIs<Answer.EntryHistory>(b.ask(Call.PotHistory(id, TAXI)))
        assertEquals(listOf(2L, 1L), history.rows.map { it.at / 1000 }.let { listOf(2L, 1L) })
        assertEquals(2, history.rows.size)
        assertEquals(Msg.HISTORY_DELETED, (history.rows.first().line.single() as me.raddatz.veyq.mobile.words.Piece.Said).notice.msg)
        assertTrue(history.deleted && history.restorable)
        assertEquals(pot.purgeAfter, history.until)
        assertEquals(Answer.Refused(Answer.Why.NO_SUCH_ENTRY), b.ask(Call.PotHistory(id, "none")))
        val writes = pot.ops.size
        assertEquals(Answer.Said(null), b.ask(Call.PotRestore(id, TAXI)))
        assertEquals(me.raddatz.veyq.mobile.expenses.PotModel.Op.Restore(TAXI, 2), pot.ops.last())
        clock.set(pot.purgeAfter + 1)
        assertEquals(false, (b.ask(Call.PotHistory(id, TAXI)) as Answer.EntryHistory).restorable)
        assertEquals(Answer.Said(me.raddatz.veyq.mobile.words.Notice(Msg.ENTRY_NOT_RESTORABLE)), b.ask(Call.PotRestore(id, TAXI)))
        assertEquals(writes + 1, pot.ops.size, "a restore outside its window was sent")

        // a closed Pot's poll ends with it
        pot.hold = false
        assertEquals(Answer.Done, b.ask(Call.PotClose(id)))
        assertEquals(Answer.Refused(Answer.Why.NO_SUCH_POT), b.ask(Call.PotRefresh(id)))
        b.shutdown()
    }

    @Test
    fun aPotsTrashListsItsDeletedEntryAndRestoresItThroughCalls() = runBlocking {
        val noon = 1_794_484_800_000L // 2026-11-12T12:00:00Z
        val clock = java.util.concurrent.atomic.AtomicLong(noon)
        val pot = PlayedPot(purgeAfter = noon + 86_400_000)
        val b = bridgeWithPot(pot, clock, kotlinx.coroutines.CompletableDeferred(Unit))
        b.signedIn()
        assertEquals(Answer.Refused(Answer.Why.NO_SUCH_POT), b.ask(Call.PotTrashOpen(99)))
        val potId = (b.ask(Call.PotOpen(ObjectRef("s", "p", "EXPENSES_POT", ApplicationId.EXPENSES, "Trip"))) as Answer.PotOpened).pot
        val id = (b.ask(Call.PotTrashOpen(potId)) as Answer.TrashOpened).trash
        val w = b.watching(Watched.PotTrash(id))
        val row = w.until { u -> (u as Update.PotTrash).shown?.rows?.singleOrNull() }
        assertEquals(TAXI to Msg.POT_TRASH_UNTIL, row.entry.row.id to row.window)
        assertTrue(row.restorable)
        assertNotNull(row.untilText)
        assertNotNull(row.deletedText)

        // Restore on the row: the Pot's own restore on the entry's latest revision
        assertEquals(Answer.Done, b.ask(Call.PotTrashRestore(id, TAXI)))
        assertEquals(me.raddatz.veyq.mobile.expenses.PotModel.Op.Restore(TAXI, 2), pot.ops.last())
        assertEquals(Answer.Refused(Answer.Why.NO_SUCH_ROW), b.ask(Call.PotTrashRestore(id, "none")))

        // past its window the row stays, says so and offers no restore; one asked sends nothing
        clock.set(pot.purgeAfter + 1)
        assertEquals(Answer.Done, b.ask(Call.PotRefresh(potId)))
        val expired = w.until { u -> (u as Update.PotTrash).shown?.rows?.singleOrNull()?.takeIf { it.window == Msg.ENTRY_NOT_RESTORABLE } }
        assertTrue(!expired.restorable)
        val writes = pot.ops.size
        assertEquals(Answer.Done, b.ask(Call.PotTrashRestore(id, TAXI)))
        assertEquals(writes, pot.ops.size, "a restore past its window was sent")

        // closed with its Pot
        assertEquals(Answer.Done, b.ask(Call.PotClose(potId)))
        listOf(Call.PotTrashRestore(id, TAXI), Call.PotTrashClose(id)).forEach { assertEquals(Answer.Refused(Answer.Why.NO_SUCH_TRASH), b.ask(it), "$it") }
        b.shutdown()
    }

    @Test
    fun aPotsUpdateListsNoDeletedEntryAndItsHeaderOffersItsTrashOnceReadNeverOnATv() = runBlocking {
        for (tv in listOf(false, true)) {
            val pot = PlayedPot(purgeAfter = 1_794_484_800_000L + 86_400_000, tv = tv)
            val b = Bridge {
                val hidden = Hidden({}, emptySet())
                Composition(SessionModel(Door(), hidden), hidden) { _ ->
                    Tenant(
                        shell = null, pot = { me.raddatz.veyq.mobile.expenses.PotModel({ 1_794_484_800_000L }) { pot } }, me = "u1",
                        pictures = pictures, loadPictures = {},
                        header = { node, facts, _ -> me.raddatz.veyq.mobile.navigation.NodeHeaderModel(node, facts, Played()) },
                    )
                }
            }
            b.signedIn()
            val potId = (b.ask(Call.PotOpen(ObjectRef("s", "p", "EXPENSES_POT", ApplicationId.EXPENSES, "Trip"))) as Answer.PotOpened).pot
            // the live list alone: the deleted taxi is the Pot's trash (ADR 0163 decision 4), no section of the Pot's update
            val view = b.watching(Watched.Pot(potId)).untilJson { u ->
                (u["state"] as? kotlinx.serialization.json.JsonObject)?.get("view") as? kotlinx.serialization.json.JsonObject
            }
            assertTrue("deleted" !in view, "a Pot's update still carries its deleted entries")
            assertTrue(!view["entries"].toString().contains(TAXI), "the deleted taxi is among the live entries")
            // its header's plan takes the Pot's own entries (Header.Facts' pot): its trash, but not on a TV, which draws none
            val header = (b.ask(Call.HeaderOpen(NodeAt("s", "p", "EXPENSES_POT", "Trip"), null, 2)) as Answer.HeaderOpened).header
            assertEquals(Answer.Done, b.ask(Call.HeaderFacts(header, AppKinds.Facts(canWrite = true), pot = potId)))
            val plan = b.watching(Watched.Header(header)).until { u -> (u as Update.Header).shown?.plan }
            val trash = (plan.buttons + plan.menu + plan.last).filter { it.id == me.raddatz.veyq.mobile.navigation.HeaderAction.TRASH }
            assertEquals(if (tv) emptyList() else listOf(Msg.TRASH_TITLE), trash.map { it.word }, "tv $tv")
            b.shutdown()
        }
    }

    @Test
    fun anEntryIsWrittenEditedAndDeletedThroughTheEditorsCalls() = runBlocking {
        val noon = 1_794_484_800_000L // 2026-11-12T12:00:00Z
        val pot = PlayedPot(purgeAfter = noon + 86_400_000)
        val opened = kotlinx.coroutines.CompletableDeferred(Unit)
        val b = bridgeWithPot(pot, java.util.concurrent.atomic.AtomicLong(noon), opened)
        b.signedIn()
        val ref = ObjectRef("s", "p", "EXPENSES_POT", ApplicationId.EXPENSES, "Trip")
        val potId = (b.ask(Call.PotOpen(ref)) as Answer.PotOpened).pot
        b.watching(Watched.Pot(potId)).untilJson { u -> (u["state"] as? kotlinx.serialization.json.JsonObject)?.get("view")?.takeIf { it is kotlinx.serialization.json.JsonObject } }
        fun change(editor: Long, c: me.raddatz.veyq.mobile.expenses.EditorChange) = Call.EditorChange(editor, c)
        suspend fun shownNow(editor: Long): EditorShown = b.watching(Watched.Editor(editor)).let { w -> (w.next() as Update.Editor).shown!!.also { b.unwatch(w.id) } }

        // a new entry: dated the core's today, paid by the first person, split equally; no refusal before a save is tried
        val id = (b.ask(Call.EditorOpen(potId, null, ",")) as Answer.EditorOpened).editor
        val w = b.watching(Watched.Editor(id))
        val first = (w.next() as Update.Editor).shown!!
        assertTrue(first.isNew && first.editable)
        assertEquals("2026-11-12" to "EUR", first.date to first.base)
        assertEquals(listOf(ANNA), first.payers.map { it.person })
        assertEquals(listOf("Anna", "Ben"), first.people.map { it.name })
        assertEquals(false, first.rest?.expanded)
        assertNull(first.refusal)

        // edits land in the order the host sent them, each at once: a field typed fast ends on its last text
        val typed = (1..400).map { "Museum".repeat(1 + it / 100).take(1 + it % 60) + it }
        for (t in typed) b.call(wire.encodeToString(Call.serializer(), change(id, me.raddatz.veyq.mobile.expenses.EditorChange.Title(t)))) { _, _ -> }
        assertEquals(typed.last(), shownNow(id).title, "an edit landed out of the order it was sent")

        // a save of a form that cannot be saved: not done, nothing written, the refusal at its field from then on
        assertEquals(Answer.EditorSaved(false, null), b.ask(Call.EditorSave(id)))
        assertTrue(pot.saves.isEmpty())
        val refused = shownNow(id).refusal!!
        assertEquals(Triple(Msg.PROBLEM_PAYERS, "payers", null), Triple(refused.words.msg, refused.at, refused.item))

        // two payers, an item split by percent, the rest by shares, another currency with its rate filled
        listOf(
            me.raddatz.veyq.mobile.expenses.EditorChange.Paid(0, "30,50"), me.raddatz.veyq.mobile.expenses.EditorChange.AddPayer,
            me.raddatz.veyq.mobile.expenses.EditorChange.Paid(1, "20"), me.raddatz.veyq.mobile.expenses.EditorChange.AddItem,
            me.raddatz.veyq.mobile.expenses.EditorChange.ItemLabel(0, "Tickets"), me.raddatz.veyq.mobile.expenses.EditorChange.ItemAmount(0, "20"),
            me.raddatz.veyq.mobile.expenses.EditorChange.Expand(0), me.raddatz.veyq.mobile.expenses.EditorChange.SplitMode(0, me.raddatz.veyq.mobile.expenses.EntryForm.Mode.PERCENT),
            me.raddatz.veyq.mobile.expenses.EditorChange.Share(0, ANNA, "70"),
            me.raddatz.veyq.mobile.expenses.EditorChange.Expand(null), me.raddatz.veyq.mobile.expenses.EditorChange.Share(null, ANNA, "2"),
            me.raddatz.veyq.mobile.expenses.EditorChange.Currency("CHF"),
        ).forEach { assertEquals(Answer.Done, b.ask(change(id, it))) }
        val filled = w.until { u -> (u as Update.Editor).shown?.takeIf { it.rateFill?.state == me.raddatz.veyq.mobile.expenses.EntryEditor.RateState.FILLED } }
        assertEquals("1,082954" to "2026-11-11", filled.rate to filled.rateFill?.day)
        assertEquals(listOf("CHF" to "2026-11-12"), pot.rates.toList())
        assertEquals(2, filled.payers.size)
        assertEquals(false to true, filled.canAddPayer to filled.canRemovePayer)
        val item = filled.items.single()
        assertEquals(me.raddatz.veyq.mobile.expenses.EntryForm.Mode.PERCENT, item.split.mode)
        assertEquals(listOf("70", ""), item.split.people.map { it.value })
        assertEquals(Msg.ED_PERCENT_TOTAL, item.split.hint?.msg)
        assertEquals(listOf("2", "1"), filled.rest!!.people.map { it.value })
        assertEquals(me.raddatz.veyq.mobile.words.Piece.Plain("CHF\u00A050.50"), filled.total, "the total written as the web writes it")
        // the percent typed for Ben: the form saves, its preview in the base currency
        assertEquals(Answer.Done, b.ask(change(id, me.raddatz.veyq.mobile.expenses.EditorChange.Share(0, BEN, "30"))))
        assertEquals(2, shownNow(id).preview.size)

        // the save answers once the write ended, done: never before
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        pot.saveGate = gate
        val saving = async { b.ask(Call.EditorSave(id)) }
        kotlinx.coroutines.delay(300.milliseconds)
        assertTrue(!saving.isCompleted, "the save answered before its write ended")
        gate.complete(Unit)
        assertEquals(Answer.EditorSaved(true, null), saving.await())
        val (record, form, basedOn) = pot.saves.single()
        assertEquals(Triple("new", typed.last(), null as Long?), Triple(record, form.title, basedOn))
        assertEquals(listOf(ANNA to "30,50", BEN to "20"), form.payers.map { it.participant to it.amount })
        assertEquals("CHF" to "1,082954", form.currency to form.rate)
        pot.saveGate = null
        assertEquals(Answer.Done, b.ask(Call.EditorClose(id)))
        assertEquals(Answer.Refused(Answer.Why.NO_SUCH_EDITOR), b.ask(change(id, me.raddatz.veyq.mobile.expenses.EditorChange.Title("x"))))

        // an entry edited: its kind changed to a transfer
        val dinner = (b.ask(Call.EditorOpen(potId, DINNER, ".")) as Answer.EditorOpened).editor
        val d = shownNow(dinner)
        assertTrue(!d.isNew)
        assertEquals("Dinner" to "30.00", d.title to d.payers.single().amount)
        assertEquals(Answer.Done, b.ask(change(dinner, me.raddatz.veyq.mobile.expenses.EditorChange.Kind(me.raddatz.veyq.mobile.expenses.EntryForm.Kind.TRANSFER))))
        val transfer = shownNow(dinner)
        assertEquals(me.raddatz.veyq.mobile.expenses.EntryForm.Kind.TRANSFER to "30.00", transfer.kind to transfer.amount)
        assertNull(transfer.rest)
        // the delete: asked, cancelled (nothing written), asked and done on the revision the editor is based on
        assertEquals(Answer.EditorSaved(false, null), b.ask(Call.EditorDelete(dinner)))
        assertEquals(Answer.Done, b.ask(Call.EditorAskDelete(dinner)))
        assertTrue(shownNow(dinner).asking)
        assertEquals(Answer.Done, b.ask(Call.EditorCancelAsk(dinner)))
        assertEquals(false, shownNow(dinner).asking)
        assertEquals(Answer.EditorSaved(false, null), b.ask(Call.EditorDelete(dinner)))
        assertTrue(pot.deletes.isEmpty(), "a delete not asked was written")
        assertEquals(Answer.Done, b.ask(Call.EditorAskDelete(dinner)))
        assertEquals(Answer.EditorSaved(true, null), b.ask(Call.EditorDelete(dinner)))
        assertEquals(listOf(DINNER to 1L), pot.deletes.toList())

        // a stale save: not done, said so
        val again = (b.ask(Call.EditorOpen(potId, DINNER, ".")) as Answer.EditorOpened).editor
        pot.outcome = me.raddatz.veyq.mobile.expenses.PotSession.WriteOutcome.STALE
        assertEquals(Answer.EditorSaved(false, me.raddatz.veyq.mobile.words.Notice(Msg.ED_STALE)), b.ask(Call.EditorSave(again)))
        pot.outcome = me.raddatz.veyq.mobile.expenses.PotSession.WriteOutcome.WRITTEN

        // no such entry, no such editor; a closed Pot's editors close with it
        assertEquals(Answer.Refused(Answer.Why.NO_SUCH_ENTRY), b.ask(Call.EditorOpen(potId, TAXI, ".")))
        assertEquals(Update.Editor(99, null), b.watching(Watched.Editor(99)).next())
        val other = (b.ask(Call.EditorOpen(potId, null, ".")) as Answer.EditorOpened).editor
        assertEquals(Answer.Done, b.ask(Call.PotClose(potId)))
        assertEquals(Answer.Refused(Answer.Why.NO_SUCH_EDITOR), b.ask(Call.EditorSave(other)))
        b.shutdown()
    }

    /**
     * A Pot shown offline (ADR 0153 decision 6): its state says as of when, a
     * write is refused with the offline notice and never reaches the Pot, the receipt kept opens and one not kept is refused `NOT_KEPT_OFFLINE`.
     */
    @Test
    fun aPotShownOfflineCrossesAsItsTimeAndStateAndRefusesItsWrites() = runBlocking {
        val noon = 1_794_484_800_000L
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0, 0x10, 'J'.code.toByte(), 'F'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(), 0, 1)
        val pot = PlayedPot(purgeAfter = noon + 86_400_000, receipts = mapOf("kept" to jpeg)).also { it.offlineAt = me.raddatz.veyq.mobile.session.OfflineAsOf(noon - 60_000) }
        val b = bridgeWithPot(pot, java.util.concurrent.atomic.AtomicLong(noon), kotlinx.coroutines.CompletableDeferred(Unit))
        b.signedIn()
        val potId = (b.ask(Call.PotOpen(ObjectRef("s", "p", "EXPENSES_POT", ApplicationId.EXPENSES, "Trip"))) as Answer.PotOpened).pot
        val shown = b.watching(Watched.Pot(potId)).untilJson { u -> (u["state"] as? kotlinx.serialization.json.JsonObject)?.takeIf { it["view"] is kotlinx.serialization.json.JsonObject } }
        assertEquals("""{"asOf":${noon - 60_000}}""", shown["offline"].toString())
        // a write offline: the notice, nothing sent
        assertEquals(Answer.Said(me.raddatz.veyq.mobile.words.Notice(Msg.OFFLINE_READ_ONLY)), b.ask(Call.PotRestore(potId, TAXI)))
        assertEquals(emptyList(), pot.ops, "an offline write reached the Pot")
        val (opened, bytes) = b.askWithPayload(Call.ReceiptOpen(potId, "kept"))
        assertEquals(Answer.Bytes("image/jpeg"), opened)
        assertTrue(jpeg.contentEquals(bytes))
        assertEquals(Answer.Refused(Answer.Why.NOT_KEPT_OFFLINE), b.ask(Call.ReceiptOpen(potId, "nowhere")))
        b.shutdown()
    }

    /**
     * An entry's receipts through calls (ADR 0137): files added by the paths an open dialog gave — one that does not open,
     * one too large, one that is no receipt refused, the 101st refused —, one taken off, the save handed what was picked
     * and saying what a full storage left out; a kept receipt opened as bytes beside the JSON with what they are, a PDF's
     * page cap, and a receipt saved to a path (nothing left there when it does not open or the file does not write).
     */
    @Test
    fun aReceiptIsAddedByPathOpenedAndSavedThroughCalls() = runBlocking {
        val noon = 1_794_484_800_000L // 2026-11-12T12:00:00Z
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0, 0x10, 'J'.code.toByte(), 'F'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(), 0, 1)
        val pot = PlayedPot(purgeAfter = noon + 86_400_000, receipts = mapOf("kept" to jpeg))
        // what the core asks the device to read of a picked file at most
        val asked = java.util.concurrent.CopyOnWriteArrayList<Int>()
        val files = object : DeviceFiles by JvmFiles {
            override suspend fun read(path: String, most: Int): ByteArray = JvmFiles.read(path, most.also { asked += it })
        }
        val b = bridgeWithPot(pot, java.util.concurrent.atomic.AtomicLong(noon), kotlinx.coroutines.CompletableDeferred(Unit), files)
        b.signedIn()
        val potId = (b.ask(Call.PotOpen(ObjectRef("s", "p", "EXPENSES_POT", ApplicationId.EXPENSES, "Trip"))) as Answer.PotOpened).pot
        b.watching(Watched.Pot(potId)).untilJson { u -> (u["state"] as? kotlinx.serialization.json.JsonObject)?.get("view")?.takeIf { it is kotlinx.serialization.json.JsonObject } }
        suspend fun shownNow(editor: Long): EditorShown = b.watching(Watched.Editor(editor)).let { w -> (w.next() as Update.Editor).shown!!.also { b.unwatch(w.id) } }
        val dir = kotlin.io.path.createTempDirectory("veyq-receipts").toFile()
        try {
            fun file(name: String, bytes: ByteArray) = java.io.File(dir, name).also { it.writeBytes(bytes) }.path
            val photo = file("Quittung März.jpg", jpeg)
            val notes = file("notes.jpg", "Total 12.34".encodeToByteArray())
            val large = java.io.File(dir, "large.pdf").also { f ->
                java.io.RandomAccessFile(f, "rw").use { it.write("%PDF-1.7\n".encodeToByteArray()); it.setLength(me.raddatz.veyq.mobile.expenses.Receipts.MAX_BYTES + 1) }
            }.path

            // the entry's kept receipt: listed by its name, opened as its bytes with what they are, a PDF's page cap
            val id = (b.ask(Call.EditorOpen(potId, DINNER, ",")) as Answer.EditorOpened).editor
            val first = shownNow(id)
            assertEquals(listOf(EditorReceipt("kept", "kept.jpg", held = false, opens = true)).map { listOf(it.id, it.name, it.held, it.opens) }, first.receipts.map { listOf(it.id, it.name, it.held, it.opens) })
            assertTrue(first.canAddReceipt && !first.refusedPick)
            val (opened, bytes) = b.askWithPayload(Call.ReceiptOpen(potId, "kept"))
            assertEquals(Answer.Bytes("image/jpeg"), opened)
            assertTrue(jpeg.contentEquals(bytes), "the payload is not the receipt's bytes")
            assertEquals(Answer.Refused(Answer.Why.NO_RECEIPT), b.ask(Call.ReceiptOpen(potId, "nowhere")))
            assertEquals(Answer.ReceiptPages(20, me.raddatz.veyq.mobile.words.Notice(Msg.RECEIPTS_PAGES_CUT, 20, 25)), b.ask(Call.ReceiptPages(25)))
            assertEquals(Answer.ReceiptPages(3, null), b.ask(Call.ReceiptPages(3)))

            // saved to the path a save dialog gave; nothing left at a path when the receipt does not open or the file not write
            val saved = java.io.File(dir, "saved.jpg")
            assertEquals(Answer.Done, b.ask(Call.ReceiptSave(potId, "kept", saved.path)))
            assertTrue(jpeg.contentEquals(saved.readBytes()), "the saved file is not the receipt")
            val none = java.io.File(dir, "none.jpg")
            assertEquals(Answer.Refused(Answer.Why.NO_RECEIPT), b.ask(Call.ReceiptSave(potId, "nowhere", none.path)))
            assertTrue(!none.exists(), "a receipt that did not open left a file")
            assertEquals(Answer.Refused(Answer.Why.NOT_WRITTEN), b.ask(Call.ReceiptSave(potId, "kept", java.io.File(dir, "no/such/dir.jpg").path)))

            // picked by path: the picture taken under its name, a path that does not open, bytes that are no receipt and a
            // file past the cap refused (never read whole)
            assertEquals(Answer.Done, b.ask(Call.EditorAddReceipts(id, listOf(photo, java.io.File(dir, "gone.jpg").path, notes, large))))
            val picked = shownNow(id)
            assertEquals(listOf("kept.jpg" to false, "Quittung März.jpg" to true), picked.receipts.map { it.name to it.held })
            assertTrue(picked.refusedPick, "a refused file was not said")
            assertEquals(setOf(me.raddatz.veyq.mobile.expenses.Receipts.MAX_BYTES.toInt()), asked.toSet(), "a picked file was read past a receipt's size")
            // up to a hundred held; the 101st refused
            assertEquals(Answer.Done, b.ask(Call.EditorAddReceipts(id, List(98) { photo })))
            val full = shownNow(id)
            assertEquals(100, full.receipts.size)
            assertTrue(!full.refusedPick && !full.canAddReceipt)
            assertEquals(Answer.Done, b.ask(Call.EditorAddReceipts(id, listOf(photo))))
            val over = shownNow(id)
            assertEquals(100 to true, over.receipts.size to over.refusedPick)

            // taken off: a picked one forgotten, the kept one dropped by the save, applied before the save that follows
            val held = over.receipts.filter { it.held }
            b.call(wire.encodeToString(Call.serializer(), Call.EditorDropReceipt(id, held.first().id))) { _, _ -> }
            b.call(wire.encodeToString(Call.serializer(), Call.EditorDropReceipt(id, "kept"))) { _, _ -> }
            pot.skipped = listOf("Quittung März.jpg")
            assertEquals(Answer.EditorSaved(true, me.raddatz.veyq.mobile.words.Notices.receiptsSkipped(listOf("Quittung März.jpg"))), b.ask(Call.EditorSave(id)))
            assertEquals(emptyList(), pot.saves.single().second.receipts, "the kept receipt taken off is still kept")
            val uploaded = pot.uploads.single()
            assertEquals(held.drop(1).map { it.id }, uploaded.map { it.id })
            assertEquals("Quittung März.jpg" to "image/jpeg", uploaded.first().name to uploaded.first().type)
            assertEquals(Answer.Refused(Answer.Why.NO_SUCH_EDITOR), b.ask(Call.EditorAddReceipts(99, listOf(photo))))
        } finally {
            dir.deleteRecursively()
        }
        b.shutdown()
    }

    @Test
    fun aPotsSettingsAndPeopleAreChangedThroughCalls() = runBlocking {
        val noon = 1_794_484_800_000L // 2026-11-12T12:00:00Z
        val pot = PlayedPot(purgeAfter = noon + 86_400_000)
        pot.fixed = false
        pot.cleo = true
        pot.own = true
        pot.members = listOf(me.raddatz.veyq.mobile.session.Person("u-dana", "dana", "Dana"))
        val opened = kotlinx.coroutines.CompletableDeferred<Unit>().also { it.complete(Unit) }
        val b = bridgeWithPot(pot, java.util.concurrent.atomic.AtomicLong(noon), opened)
        b.signedIn()
        val id = (b.ask(Call.PotOpen(ObjectRef("s", "p", "EXPENSES_POT", ApplicationId.EXPENSES, "Trip"))) as Answer.PotOpened).pot
        b.watching(Watched.Pot(id)).untilJson { (it["state"] as? kotlinx.serialization.json.JsonObject)?.get("view") as? kotlinx.serialization.json.JsonObject }
        val set = (b.ask(Call.PotSettingsOpen(id)) as Answer.PotSettingsOpened).settings
        suspend fun shown(pick: (PotSettingsShown) -> Boolean = { true }): PotSettingsShown =
            b.watching(Watched.PotSettings(set)).let { w -> w.until { u -> (u as Update.PotSettings).shown?.takeIf(pick) }.also { b.unwatch(w.id) } }
        val ops = pot.ops
        fun stored(notice: me.raddatz.veyq.mobile.words.Notice? = null) = Answer.Stored(notice == null, notice)
        val nothing = Answer.Stored(false, null)

        // the view's settings, each the core's: the currency chosen while no money fixes it, the own category, the people
        // with what may be done to each, the space's members still to add
        val first = shown()
        assertEquals("EUR" to true, first.currency to first.currencyEditable)
        assertTrue(first.ready && first.canWrite && first.canAddCategory && first.categoriesShown && !first.currencyFixed && first.settleFirst)
        assertEquals(listOf("c1" to "Snacks"), first.categories.map { it.id to (it.label as me.raddatz.veyq.mobile.words.Piece.Plain).text })
        assertEquals(listOf("Anna", "Ben", "Cleo"), first.people.map { it.entry.name })
        assertEquals(listOf(false, false, true), first.people.map { it.entry.canErase })
        assertEquals(listOf("u-dana" to "Dana"), first.members.map { it.userId to it.name })
        assertTrue(me.raddatz.veyq.mobile.expenses.Currencies.known.containsAll(first.currencies) && "CHF" in first.currencies)

        // the base currency: its own is nothing to write; another is written, its digits the core's; once money fixes it,
        // refused and said, nothing sent
        assertEquals(stored(), b.ask(Call.PotSettingsCurrency(set, "EUR")))
        assertTrue(ops.isEmpty(), "the Pot's own currency was written")
        pot.fixed = true
        assertEquals(stored(), b.ask(Call.PotSettingsCurrency(set, "JPY")))
        assertEquals(me.raddatz.veyq.mobile.expenses.PotModel.Op.BaseCurrency("JPY", 0), ops.last())
        assertTrue(shown().currencyFixed)
        val fixedNotice = me.raddatz.veyq.mobile.words.Notice(Msg.SETTINGS_CURRENCY_FIXED)
        assertEquals(stored(fixedNotice), b.ask(Call.PotSettingsCurrency(set, "USD")))
        assertEquals(1, ops.size, "a fixed currency was written")
        assertEquals(fixedNotice, shown().notice)

        // a category added and renamed; a person added, a member added, renamed, deactivated — each its write; what may
        // not be done sends nothing
        assertEquals(stored(), b.ask(Call.PotSettingsAddCategory(set, "Museum")))
        assertEquals(me.raddatz.veyq.mobile.expenses.PotModel.Op.AddCategory("Museum"), ops.last())
        assertNull(shown().notice, "a stored change left the refusal before it")
        assertEquals(stored(), b.ask(Call.PotSettingsRenameCategory(set, "c1", "Snacks renamed")))
        assertEquals(me.raddatz.veyq.mobile.expenses.PotModel.Op.RenameCategory("c1", "Snacks renamed"), ops.last())
        assertEquals(nothing, b.ask(Call.PotSettingsRenameCategory(set, "food", "Essen")))
        assertEquals(stored(), b.ask(Call.PotSettingsAddPerson(set, "Dora")))
        assertEquals(me.raddatz.veyq.mobile.expenses.PotModel.Op.AddPerson("Dora"), ops.last())
        assertEquals(nothing, b.ask(Call.PotSettingsAddPerson(set, "  ")))
        assertEquals(stored(), b.ask(Call.PotSettingsAddMember(set, "u-dana")))
        assertEquals(me.raddatz.veyq.mobile.expenses.PotModel.Op.AddMember("u-dana"), ops.last())
        assertEquals(nothing, b.ask(Call.PotSettingsAddMember(set, "u-zed")))
        assertEquals(stored(), b.ask(Call.PotSettingsRename(set, CLEO, "Cleo B")))
        assertEquals(me.raddatz.veyq.mobile.expenses.PotModel.Op.Rename(CLEO, "Cleo B"), ops.last())
        assertEquals(stored(), b.ask(Call.PotSettingsToggle(set, CLEO)))
        assertEquals(me.raddatz.veyq.mobile.expenses.PotModel.Op.SetActive(CLEO, false), ops.last())
        val sent = ops.size
        assertEquals(nothing, b.ask(Call.PotSettingsToggle(set, BEN)), "an unsettled person was deactivated")

        // an erase only once asked: the question names them, a cancel keeps them, the second ask's answer erases
        assertEquals(nothing, b.ask(Call.PotSettingsErase(set)))
        assertEquals(Answer.Done, b.ask(Call.PotSettingsAskErase(set, BEN)))
        assertNull(shown().asking, "an unsettled person's erase was asked")
        assertEquals(Answer.Done, b.ask(Call.PotSettingsAskErase(set, CLEO)))
        assertEquals(Triple(CLEO, "Cleo", false), shown { it.asking != null }.asking!!.let { Triple(it.person, it.name, it.named) })
        assertEquals(Answer.Done, b.ask(Call.PotSettingsCancelAsk(set)))
        assertNull(shown().asking)
        assertEquals(sent, ops.size, "something was written before the erase was answered")
        assertEquals(Answer.Done, b.ask(Call.PotSettingsAskErase(set, CLEO)))
        assertEquals(stored(), b.ask(Call.PotSettingsErase(set)))
        assertEquals(me.raddatz.veyq.mobile.expenses.PotModel.Op.Erase(CLEO), ops.last())

        // a write refused is said in the answer and on the settings, not as the Pot's message
        pot.outcome = me.raddatz.veyq.mobile.expenses.PotSession.WriteOutcome.STALE
        val stale = me.raddatz.veyq.mobile.words.Notice(Msg.ENTRY_STALE)
        assertEquals(stored(stale), b.ask(Call.PotSettingsAddPerson(set, "Eve")))
        assertEquals(stale, shown { it.notice != null }.notice)
        pot.outcome = me.raddatz.veyq.mobile.expenses.PotSession.WriteOutcome.WRITTEN

        // closed, they answer no more; a Pot closed closes its settings
        assertEquals(Answer.Done, b.ask(Call.PotSettingsClose(set)))
        assertEquals(Answer.Refused(Answer.Why.NO_SUCH_SETTINGS), b.ask(Call.PotSettingsAddPerson(set, "Fay")))
        val again = (b.ask(Call.PotSettingsOpen(id)) as Answer.PotSettingsOpened).settings
        assertEquals(Answer.Done, b.ask(Call.PotClose(id)))
        assertEquals(Answer.Refused(Answer.Why.NO_SUCH_SETTINGS), b.ask(Call.PotSettingsAddPerson(again, "Fay")))
        assertEquals(Answer.Refused(Answer.Why.NO_SUCH_POT), b.ask(Call.PotSettingsOpen(id)))
        b.shutdown()
    }

    /** "New pot" over a door the test plays: the members of each space, and each create as it reached it. */
    private class PlayedCreate : me.raddatz.veyq.mobile.expenses.PotCreateSheet.Door {
        val membersOf = mapOf(
            "s" to listOf(me.raddatz.veyq.mobile.session.Person("u-me", "me", "Me"), me.raddatz.veyq.mobile.session.Person("u-dana", "dana", "Dana")),
            "t" to listOf(me.raddatz.veyq.mobile.session.Person("u-me", "me", "Me")),
        )
        class Created(val scopeId: String, val parentId: String?, val name: String, val base: me.raddatz.veyq.mobile.expenses.Ledger.BaseCurrency, val people: List<String>)
        val created = java.util.concurrent.CopyOnWriteArrayList<Created>()
        @Volatile var outcome = me.raddatz.veyq.mobile.expenses.PotCreate.Outcome.CREATED
        override suspend fun members(scopeId: String) = membersOf[scopeId]
        override suspend fun create(
            scopeId: String, parentId: String?, name: String, base: me.raddatz.veyq.mobile.expenses.Ledger.BaseCurrency,
            people: List<me.raddatz.veyq.mobile.expenses.PotCreate.NewPerson>,
        ): me.raddatz.veyq.mobile.expenses.PotCreate.Result {
            created += Created(scopeId, parentId, name, base, people.map { it.userId ?: it.name })
            val made = outcome == me.raddatz.veyq.mobile.expenses.PotCreate.Outcome.CREATED || outcome == me.raddatz.veyq.mobile.expenses.PotCreate.Outcome.PEOPLE_NOT_ADDED
            return me.raddatz.veyq.mobile.expenses.PotCreate.Result(outcome, if (made) "new" else null)
        }
    }

    @Test
    fun aNewPotIsFilledAndCreatedThroughCalls() = runBlocking {
        val door = PlayedCreate()
        val family = SpaceRef("s", "SHARED", "Familie")
        val mine = SpaceRef("t", "PERSONAL", "t")
        // New pressed in folder "Trips" of the space shown
        val place = me.raddatz.veyq.mobile.navigation.Shell(application = null, space = "s", path = listOf(FolderRef("f-trips", "Trips")))
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)
        val languages = java.util.concurrent.CopyOnWriteArrayList<String>()
        val hidden = Hidden({}, emptySet())
        val b = Bridge {
            Composition(SessionModel(Door(), hidden), hidden) { _ ->
                Tenant(shell = null, pot = null, me = "u1", pictures = pictures, loadPictures = {}, createPot = { language ->
                    languages += language
                    me.raddatz.veyq.mobile.expenses.PotCreateSheet.open(door, place, listOf(family, mine), language, scope, kotlinx.coroutines.Dispatchers.Default)
                })
            }
        }
        b.signedIn()
        val c = (b.ask(Call.PotCreateOpen("de-DE")) as Answer.PotCreateOpened).create
        assertEquals(listOf("de-DE"), languages)
        suspend fun shown(pick: (PotCreateShown) -> Boolean = { true }): PotCreateShown =
            b.watching(Watched.PotCreate(c)).let { w -> w.until { u -> (u as Update.PotCreate).shown?.takeIf(pick) }.also { b.unwatch(w.id) } }

        // it starts on the space shown in the language's currency, the space's members offered once read; no name, no create
        val first = shown { it.offered.isNotEmpty() }
        assertEquals("s" to "EUR", first.space to first.currency)
        assertEquals(listOf("s", "t"), first.spaces.map { it.space.scopeId })
        assertEquals(listOf("u-me", "u-dana"), first.offered.map { it.userId })
        assertTrue(!first.canCreate && !first.saving && !first.done && first.people.isEmpty())

        // the name as typed decides Create
        assertEquals(Answer.Done, b.ask(Call.PotCreateName(c, "Trip")))
        assertTrue(shown().canCreate)
        assertEquals(Answer.Done, b.ask(Call.PotCreateName(c, " ")))
        assertTrue(!shown().canCreate)

        // people typed and members added; a member of a space left goes; a person taken out again
        assertEquals(Answer.Stored(true, null), b.ask(Call.PotCreateAddTyped(c, "Ben")))
        assertEquals(Answer.Stored(false, null), b.ask(Call.PotCreateAddTyped(c, " ")))
        assertEquals(Answer.Done, b.ask(Call.PotCreateAddMember(c, "u-dana")))
        assertEquals(listOf("Ben" to false, "Dana" to true), shown().people.map { it.name to it.member })
        assertEquals(listOf("u-me"), shown().offered.map { it.userId })
        assertEquals(Answer.Done, b.ask(Call.PotCreateSpace(c, "t")))
        assertEquals(listOf("Ben"), shown { it.space == "t" && it.offered.isNotEmpty() }.people.map { it.name })
        assertEquals(Answer.Done, b.ask(Call.PotCreateSpace(c, "s")))
        shown { it.space == "s" && it.offered.size == 2 }
        assertEquals(Answer.Done, b.ask(Call.PotCreateAddMember(c, "u-dana")))
        assertEquals(Answer.Done, b.ask(Call.PotCreateRemove(c, 0)))
        assertEquals(listOf("Dana"), shown().people.map { it.name })
        assertEquals(Answer.Done, b.ask(Call.PotCreateCurrency(c, "CHF")))
        assertEquals("CHF", shown().currency)

        // names sent unawaited land in the order typed: the last is the one created
        repeat(200) { i -> b.call(wire.encodeToString(Call.serializer(), Call.PotCreateName(c, "Trip ${i + 1}"))) { _, _ -> } }
        assertEquals(Answer.Stored(true, null), b.ask(Call.PotCreateCreate(c, "Cleo")))
        val made = door.created.single()
        assertEquals(listOf("s", "f-trips", "Trip 200"), listOf(made.scopeId, made.parentId, made.name))
        assertEquals("CHF" to 2, made.base.currency to made.base.minorUnits)
        assertEquals(listOf("u-dana", "Cleo"), made.people)
        assertTrue(shown().done)

        // a create refused says why, in the answer and on the sheet
        door.outcome = me.raddatz.veyq.mobile.expenses.PotCreate.Outcome.NAME_TAKEN
        val other = (b.ask(Call.PotCreateOpen("en")) as Answer.PotCreateOpened).create
        assertEquals("USD", b.watching(Watched.PotCreate(other)).until { u -> (u as Update.PotCreate).shown }.currency)
        assertEquals(Answer.Done, b.ask(Call.PotCreateName(other, "Trip")))
        val taken = me.raddatz.veyq.mobile.words.Notice(Msg.CREATE_POT_NAME_TAKEN)
        assertEquals(Answer.Stored(false, taken), b.ask(Call.PotCreateCreate(other, "")))
        assertEquals(taken, b.watching(Watched.PotCreate(other)).until { u -> (u as Update.PotCreate).shown?.takeIf { it.notice != null } }.notice)
        // the Pot made without its people: stored, and said
        door.outcome = me.raddatz.veyq.mobile.expenses.PotCreate.Outcome.PEOPLE_NOT_ADDED
        assertEquals(Answer.Stored(true, me.raddatz.veyq.mobile.words.Notice(Msg.CREATE_POT_PEOPLE_FAILED)), b.ask(Call.PotCreateCreate(other, "")))

        // closed, it answers no more
        assertEquals(Answer.Done, b.ask(Call.PotCreateClose(other)))
        assertEquals(Answer.Refused(Answer.Why.NO_SUCH_CREATE), b.ask(Call.PotCreateName(other, "x")))
        assertEquals(Answer.Refused(Answer.Why.NO_SUCH_CREATE), b.ask(Call.PotCreateCreate(other, "")))
        b.shutdown()
        scope.cancel()
    }

    @Test
    fun aCoversCutIsTheCoresPixels() = runBlocking {
        val b = bridge()
        assertEquals(Answer.CoverCut(320, 0, 320, 360), b.ask(Call.CoverCut(me.raddatz.veyq.mobile.session.NodeCover.Crop(0.5, 0.0, 0.5, 1.0), 640, 360)))
        assertEquals(Answer.CoverCut(0, 0, 640, 360), b.ask(Call.CoverCut(me.raddatz.veyq.mobile.session.NodeCover.Crop.FULL, 640, 360)))
        b.shutdown()
    }

    @Test
    fun withoutATenantOpenTheShellSearchAndPotCallsAreRefusedNeverThrown() = runBlocking {
        val b = bridge()
        val ref = ObjectRef("s", "n", "EXPENSE_POT", ApplicationId.EXPENSES, "Trip")
        val refused = Answer.Refused(Answer.Why.NO_TENANT_OPEN)
        listOf(
            Call.ShellChoose(ApplicationId.EXPENSES), Call.ShellSwitchSpace("s"), Call.ShellEnter(FolderRef("f", "F")), Call.ShellFilter(null),
            Call.ShellBack, Call.ShellSelect(BarTab("expenses.entries")), Call.ShellOpen(ref), Call.ShellOpenAtTop(ref), Call.ShellOpenAt("s", "n"), Call.ShellSearch(true), Call.ShellRefresh, Call.HomeGroups,
            Call.SearchOpen, Call.PotOpen(ref), Call.AvatarPicture("u1"), Call.ShellOpenPerson("u2"), Call.ShellOffersWasThere("s"), Call.PersonOpen("u2"),
        ).forEach { assertEquals(refused, b.ask(it), "$it") }
        listOf(
            Call.PotRefresh(9), Call.PotClose(9), Call.PotDownload(9, "/tmp/never.zip", "deleted person"), Call.PotArchiveName(9),
            Call.PotRecord(9, emptyList()), Call.PotRestore(9, "e"), Call.PotHistory(9, "e"), Call.EditorOpen(9, null, "."),
        )
            .forEach { assertEquals(Answer.Refused(Answer.Why.NO_SUCH_POT), b.ask(it), "$it") }
        listOf(Call.ReaderRead(9, 0, 4), Call.ReaderClose(9)).forEach { assertEquals(Answer.Refused(Answer.Why.NO_SUCH_READER), b.ask(it), "$it") }
        listOf(
            Call.EditorChange(9, me.raddatz.veyq.mobile.expenses.EditorChange.AddItem), Call.EditorSave(9), Call.EditorAskDelete(9),
            Call.EditorDelete(9), Call.EditorCancelAsk(9), Call.EditorClose(9),
        ).forEach { assertEquals(Answer.Refused(Answer.Why.NO_SUCH_EDITOR), b.ask(it), "$it") }
        assertEquals(Update.Shell(null), b.watching(Watched.Shell).next())
        assertEquals(Update.Pot(9, null), b.watching(Watched.Pot(9)).next())
        b.shutdown()
    }

    @Test
    fun aRequestThatIsNoCallIsRefusedAndOneThatIsNoWatchIsNotWatched() = runBlocking {
        val b = bridge()
        val notACall = Answer.Refused(Answer.Why.NOT_A_CALL)
        for (json in listOf("", "not json", "{}", """{"type":"Session.Nope"}""", """{"type":"Search.Query","query":"a","more":1}""", """{"type":"Search.Query"}""")) {
            assertEquals(notACall, b.ask(json), json)
        }
        assertEquals(0, b.watch("""{"type":"Nothing"}""") { error("delivered") })
        b.shutdown()
    }

    @Test
    fun anEndedWatchGetsNoMoreUpdates() = runBlocking {
        val b = bridge()
        val gate = b.watching(Watched.Session)
        gate.next()
        b.unwatch(gate.id)
        b.ask(Call.SessionStart)
        kotlinx.coroutines.delay(200.milliseconds)
        assertNull(gate.pending())
        b.shutdown()
    }

    @Test
    fun theStoreAsksTheHostAndWaitsForItsReplyFromAnotherThread() {
        val kept = HashMap<String, String>()
        lateinit var host: Host
        host = Host { token, json ->
            // the host answers later, from its own thread, as a UI loop does
            thread {
                val reply = when (val r = wire.decodeFromString(HostRequest.serializer(), json)) {
                    is HostRequest.StoreRead -> HostReply.Value(kept[r.name])
                    is HostRequest.StoreWrite -> if (r.name == "full") HostReply.Failed("disk full") else HostReply.Done.also { kept[r.name] = r.value }
                    is HostRequest.StoreRemove -> HostReply.Done.also { kept.remove(r.name) }
                    else -> HostReply.Failed("this host draws nothing")
                }
                host.reply(token, wire.encodeToString(HostReply.serializer(), reply))
            }
        }
        val store = HostStore(host)
        assertNull(store.read("veyq.recent"))
        store.write("veyq.recent", "s\tn\t1")
        assertEquals("s\tn\t1", store.read("veyq.recent"))
        store.remove("veyq.recent")
        assertNull(store.read("veyq.recent"))
        assertFailsWith<IllegalStateException> { store.write("full", "x") }
    }

    @Test
    fun aHostThatNeverRepliesFailsTheAskInsteadOfHangingIt() {
        val silent = HostStore(Host(timeout = 200.milliseconds) { _, _ -> })
        // a failure, never a cancellation (withTimeout's): a call's coroutine passes a cancellation on as its own, unanswered
        assertFailsWith<Host.Silent> { silent.read("veyq.recent") }
    }

    /** A call is answered even when the host never replies to what it asks: Failed, never no answer at all. */
    @Test
    fun aCallWhoseCompositionsHostStaysSilentIsAnsweredFailed() {
        val silent = Host(timeout = 200.milliseconds) { _, _ -> }
        val b = Bridge<Connection, Any> { HostStore(silent).read("veyq.recent"); error("the silent host answered") }
        try {
            assertIs<Answer.Failed>(runBlocking { b.ask(Call.SessionStart, timeout = 5.seconds) })
        } finally {
            b.shutdown()
        }
    }

    /**
     * `veyq_init`'s order ([Started]): the composition asks the host at once and the host replies from inside its host
     * function, before the start returned — the reply reaches the ask, a second start composes nothing, and a shutdown
     * stops the core and lets a start follow.
     */
    @Test
    fun aReplyArrivingBeforeTheStartReturnedReachesItsAsk() {
        val stopped = mutableListOf<String>()
        val started = Started<String> { stopped += it }
        val host = Host(timeout = 2.seconds) { token, _ ->
            started.reply(token, wire.encodeToString(HostReply.serializer(), HostReply.Value("kept")), null)
        }
        assertTrue(started.start(host) { h -> HostStore(h).read("veyq.recent")!! })
        assertEquals("kept", started.core)
        assertEquals(false, started.start(host) { error("a second core composed") })
        started.shutdown()
        assertEquals(listOf("kept"), stopped)
        assertNull(started.core)
        assertTrue(started.start(host) { "again" })
        assertEquals("again", started.core)
    }

    private companion object {
        const val ANNA = "0e000000-0000-4000-8000-000000000001"
        const val BEN = "0e000000-0000-4000-8000-000000000002"
        const val DINNER = "0e000000-0000-4000-9000-000000000001"
        const val TAXI = "0e000000-0000-4000-9000-000000000002"
        const val LUNCH = "0e000000-0000-4000-9000-000000000003"
        const val CLEO = "0e000000-0000-4000-8000-000000000003"

        /** The played Pot's view, as `PotFixture` builds one in the core's tests: from revisions the test writes. */
        fun potView(
            purgeAfter: Long, lunch: Boolean, receipts: Set<String> = emptySet(), fixed: Boolean = true, cleo: Boolean = false,
            own: Boolean = false, members: List<me.raddatz.veyq.mobile.session.Person>? = null,
        ): me.raddatz.veyq.mobile.expenses.PotView {
            val base = me.raddatz.veyq.mobile.expenses.Ledger.BaseCurrency("EUR", 2)
            // the dinner keeps every receipt the Pot holds
            fun expense(title: String, amount: Long) = me.raddatz.veyq.mobile.expenses.Expense(
                title, "food", "2026-07-01", "EUR", 2, "1", amount, if (title == "Dinner") receipts.sorted() else emptyList(),
                listOf(me.raddatz.veyq.mobile.expenses.Contribution(ANNA, amount)),
                me.raddatz.veyq.mobile.expenses.Allocation(emptyList(), me.raddatz.veyq.mobile.expenses.Split.Equal(listOf(ANNA, BEN))),
            )
            val revs = listOfNotNull(
                Triple(ANNA, 1L, me.raddatz.veyq.mobile.expenses.ParticipantBody("Anna", true, 1)),
                Triple(BEN, 1L, me.raddatz.veyq.mobile.expenses.ParticipantBody("Ben", true, 2)),
                if (cleo) Triple(CLEO, 1L, me.raddatz.veyq.mobile.expenses.ParticipantBody("Cleo", true, 3)) else null,
                Triple(DINNER, 1L, expense("Dinner", 3000)),
                Triple(TAXI, 1L, expense("Taxi", 999)),
                Triple(TAXI, 2L, me.raddatz.veyq.mobile.expenses.Deleted),
                if (lunch) Triple(LUNCH, 1L, expense("Lunch", 1200)) else null,
            )
            val held = revs.mapIndexed { i, (id, rev, content) ->
                me.raddatz.veyq.mobile.expenses.HeldRevision(
                    id, rev, 1_000L * (i + 1), "", me.raddatz.veyq.mobile.expenses.RevisionBody(emptyList(), content), null,
                    purgeAfter = purgeAfter.takeIf { content == me.raddatz.veyq.mobile.expenses.Deleted },
                )
            }
            return me.raddatz.veyq.mobile.expenses.PotView(
                me.raddatz.veyq.mobile.expenses.PotView.Source(
                    "Trip", me.raddatz.veyq.mobile.expenses.PotMeta(base, if (own) listOf("c1" to "Snacks") else emptyList()), me.raddatz.veyq.mobile.expenses.Ledger.build(held, base),
                    me.raddatz.veyq.mobile.expenses.LedgerCheck.of(held), members, emptySet(), canWrite = true, currencyFixed = fixed, held = held,
                    ratesOffered = true,
                    receipts = receipts.sorted().map { id ->
                        val listed = me.raddatz.veyq.mobile.blob.ApplicationBlobs.Listed(id, DINNER, me.raddatz.veyq.mobile.expenses.Receipts.ROLE, "b-$id", 1, 10, "", null, null, 1_000L, 1_000L, null, null, false)
                        me.raddatz.veyq.mobile.expenses.Receipts.Receipt(id, DINNER, listed, "$id.jpg", "image/jpeg", 10, 1_000L, dropped = false, blocked = false)
                    },
                ),
            )
        }
    }

    /**
     * A decoder the scan tests play: each decode waits for a permit from [permits], records the frame's size in [seen] and
     * reads the frame's first byte as which code it shows (1 a foreign one, 2 a pairing code, else none).
     */
    private class PlayedDecoder {
        val permits = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.UNLIMITED)
        val seen: MutableList<Pair<Int, Int>> = java.util.Collections.synchronizedList(ArrayList())
        val decoded = java.util.concurrent.atomic.AtomicInteger()

        suspend fun decode(frame: me.raddatz.veyq.mobile.qr.QrFrame): String? {
            permits.receive()
            seen += frame.width to frame.height
            decoded.incrementAndGet()
            return when (frame.luminance[0].toInt()) {
                1 -> "https://example.org/not-ours"
                2 -> PAIRING_TEXT
                else -> null
            }
        }
    }

    private fun scanBridge(decode: suspend (me.raddatz.veyq.mobile.qr.QrFrame) -> String?) = Bridge {
        val hidden = Hidden({}, emptySet())
        Composition(SessionModel(Door(), hidden), hidden, decode = decode) { null }
    }

    private fun plane(width: Int, height: Int, stride: Int = width, first: Int = 0) = ByteArray(stride * height) { first.toByte() }

    private suspend fun Watching.untilScan(state: ScanState): ScanShown = until { u -> ((u as Update.Scan).shown)?.takeIf { it.state == state } }

    @Test
    fun aScanTakesFramesBesideItsCallDropsOneWhileItReadsAndSettlesOnItsKindsCodeNeverItsText() = runBlocking {
        val played = PlayedDecoder()
        val b = scanBridge(played::decode)
        assertEquals(Answer.Refused(Answer.Why.NO_SUCH_SCAN), b.askWith(Call.ScanFrame(99, 4, 4, 4), plane(4, 4)), "a frame for no scan")
        val scan = (b.ask(Call.ScanOpen(ScanKind.SCHEME)) as Answer.ScanOpened).scan
        val updates = mutableListOf<String>()
        val raw = b.watch(wire.encodeToString(Watched.serializer(), Watched.Scan(scan))) { updates += it }
        val w = b.watching(Watched.Scan(scan))
        w.untilScan(ScanState.STARTING)
        assertEquals(Answer.FrameTaken(false), b.askWith(Call.ScanFrame(scan, 64, 48, 64), plane(64, 48, first = 2)), "a frame before the camera runs")

        assertEquals(Answer.Done, b.ask(Call.ScanCamera(scan, me.raddatz.veyq.mobile.qr.QrScan.Camera.RUNNING)))
        w.untilScan(ScanState.SCANNING)
        assertEquals(Answer.Refused(Answer.Why.NOT_A_FRAME), b.askWith(Call.ScanFrame(scan, 64, 48, 64), null), "no plane beside the call")
        assertEquals(Answer.Refused(Answer.Why.NOT_A_FRAME), b.askWith(Call.ScanFrame(scan, 64, 48, 64), ByteArray(64 * 47)), "a plane shorter than its size")
        assertEquals(Answer.Refused(Answer.Why.NOT_A_FRAME), b.askWith(Call.ScanFrame(scan, 64, 48, 60), plane(64, 48)), "a stride under the width")

        // a foreign code: taken, a second frame dropped while it is read, then skipped — the scan goes on
        assertEquals(Answer.FrameTaken(true), b.askWith(Call.ScanFrame(scan, 64, 48, 70), plane(64, 48, stride = 70, first = 1)))
        assertEquals(Answer.FrameTaken(false), b.askWith(Call.ScanFrame(scan, 64, 48, 64), plane(64, 48, first = 2)), "a frame while one is read")
        played.permits.send(Unit)
        while (played.decoded.get() < 1) kotlinx.coroutines.delay(5.milliseconds)
        kotlinx.coroutines.delay(50.milliseconds)
        assertEquals(ScanState.SCANNING, (b.watching(Watched.Scan(scan)).next() as Update.Scan).shown?.state, "a foreign code ended the scan")

        // a camera's 1920x1080 plane is fitted by the core (by 2, to 960x540), never refused; the pairing code settles it
        var taken = b.askWith(Call.ScanFrame(scan, 1920, 1080, 1920), plane(1920, 1080, first = 2))
        while (taken == Answer.FrameTaken(false)) taken = b.askWith(Call.ScanFrame(scan, 1920, 1080, 1920), plane(1920, 1080, first = 2))
        assertEquals(Answer.FrameTaken(true), taken)
        played.permits.send(Unit)
        assertEquals(ScanShown(ScanState.FOUND, "veyqpair").let { it.state to it.found }, w.untilScan(ScanState.FOUND).let { it.state to it.found })
        assertEquals(listOf(64 to 48, 960 to 540), played.seen.toList())

        // found: nothing is read after it, and the camera changes nothing
        assertEquals(Answer.FrameTaken(false), b.askWith(Call.ScanFrame(scan, 64, 48, 64), plane(64, 48, first = 2)))
        assertEquals(Answer.Done, b.ask(Call.ScanCamera(scan, me.raddatz.veyq.mobile.qr.QrScan.Camera.NONE)))
        assertEquals(ScanState.FOUND, (b.watching(Watched.Scan(scan)).next() as Update.Scan).shown?.state)

        assertEquals(Answer.Done, b.ask(Call.ScanClose(scan)))
        w.untilScan(ScanState.CLOSED)
        assertEquals(Answer.Refused(Answer.Why.NO_SUCH_SCAN), b.ask(Call.ScanClose(scan)))
        assertEquals(Answer.Refused(Answer.Why.NO_SUCH_SCAN), b.askWith(Call.ScanFrame(scan, 64, 48, 64), plane(64, 48)))
        assertEquals(Update.Scan(scan, null).let { wire.encodeToString(Update.serializer(), it) },
            b.watching(Watched.Scan(scan)).let { wire.encodeToString(Update.serializer(), it.next()) }, "a closed scan's id")
        b.unwatch(raw)
        // what crossed outward never held the code's text
        assertTrue(updates.isNotEmpty() && updates.none { PAIRING_TEXT in it || "not-ours" in it }, updates.toString())
        b.shutdown()
    }

    @Test
    fun aScanSaysTheCamerasNoneOrDenialAndAnotherScanIsItsOwn() = runBlocking {
        val played = PlayedDecoder()
        val b = scanBridge(played::decode)
        val one = (b.ask(Call.ScanOpen(ScanKind.SCHEME)) as Answer.ScanOpened).scan
        val two = (b.ask(Call.ScanOpen(ScanKind.SCHEME)) as Answer.ScanOpened).scan
        assertTrue(one != two)
        assertEquals(Answer.Done, b.ask(Call.ScanCamera(one, me.raddatz.veyq.mobile.qr.QrScan.Camera.NONE)))
        assertEquals(Answer.Done, b.ask(Call.ScanCamera(two, me.raddatz.veyq.mobile.qr.QrScan.Camera.DENIED)))
        b.watching(Watched.Scan(one)).untilScan(ScanState.NO_CAMERA)
        b.watching(Watched.Scan(two)).untilScan(ScanState.DENIED)
        assertEquals(Answer.FrameTaken(false), b.askWith(Call.ScanFrame(one, 64, 48, 64), plane(64, 48, first = 2)), "no camera, no frame read")
        assertEquals(Answer.Refused(Answer.Why.NO_SUCH_SCAN), b.ask(Call.ScanCamera(99, me.raddatz.veyq.mobile.qr.QrScan.Camera.RUNNING)))
        b.shutdown()
    }

    @Test
    fun aScanOverTheCoresDecoderReadsTheWebsPairingCode() = runBlocking {
        // the default composition's decoder, the core's own, over the pairing fixture the web's `qrcode` drew
        val b = Bridge {
            val hidden = Hidden({}, emptySet())
            Composition(SessionModel(Door(), hidden), hidden) { null }
        }
        val frame = pgm(java.io.File(System.getProperty("veyq.repoRoot"), "src/mobile/core/src/commonTest/resources/qr/pair.pgm").readBytes())
        val scan = (b.ask(Call.ScanOpen(ScanKind.SCHEME)) as Answer.ScanOpened).scan
        assertEquals(Answer.Done, b.ask(Call.ScanCamera(scan, me.raddatz.veyq.mobile.qr.QrScan.Camera.RUNNING)))
        val w = b.watching(Watched.Scan(scan))
        assertEquals(Answer.FrameTaken(true), b.askWith(Call.ScanFrame(scan, frame.first, frame.second, frame.first), frame.third))
        assertEquals("veyqpair", w.untilScan(ScanState.FOUND).found)
        b.shutdown()
    }

    /** A binary PGM's width, height and pixels. */
    private fun pgm(bytes: ByteArray): Triple<Int, Int, ByteArray> {
        val header = Regex("""^P5\s+(\d+)\s+(\d+)\s+255\s""").find(String(bytes, 0, 64, Charsets.ISO_8859_1))!!
        val (w, h) = header.destructured
        val start = header.range.last + 1
        return Triple(w.toInt(), h.toInt(), bytes.copyOfRange(start, start + w.toInt() * h.toInt()))
    }

    @Test
    fun aCodeIsDrawnAsAPngBesideTheJsonThatReadsBackToItsText() {
        val b = scanBridge { null }
        var png: ByteArray? = null
        assertEquals(Answer.Bytes("image/png"), b.drawnCode(PAIRING_TEXT, 300) { png = it })
        val image = javax.imageio.ImageIO.read(java.io.ByteArrayInputStream(png!!))
        val side = me.raddatz.veyq.mobile.qr.QrEncoder.encode(PAIRING_TEXT).side
        assertTrue(image.width <= 300 && image.width % side == 0 && image.width / side == 300 / side, "${image.width} px for $side modules")
        assertEquals(image.width, image.height)
        val luminance = ByteArray(image.width * image.height) { i -> (image.getRGB(i % image.width, i / image.width) and 0xff).toByte() }
        assertEquals(PAIRING_TEXT, me.raddatz.veyq.mobile.qr.QrDecoder.decode(me.raddatz.veyq.mobile.qr.QrFrame(image.width, image.height, image.width, luminance)))
        // fewer pixels than modules: one pixel a module; a text no code holds: refused, no payload
        assertEquals(Answer.Bytes("image/png"), b.drawnCode(PAIRING_TEXT, 10) { png = it })
        assertEquals(side, javax.imageio.ImageIO.read(java.io.ByteArrayInputStream(png!!)).width)
        png = null
        assertEquals(Answer.Refused(Answer.Why.NO_BYTES), b.drawnCode("x".repeat(2332), 300) { png = it })
        assertNull(png)
        b.shutdown()
    }

    /**
     * A `veyq:` link handed in (ADR 0150 § O1): the screen it opens and nothing of it — the answer's JSON, as the host
     * receives it, holds no canary of a fragment, a query, a path or user info. Signed out (no session needed).
     */
    @Test
    fun aDeepLinkAnswersItsScreenAndNothingOfTheLink() = runBlocking {
        val b = bridge()
        val canary = "CANARY-a3f9c1"
        suspend fun raw(uri: String): String {
            val answered = kotlinx.coroutines.CompletableDeferred<String>()
            b.call(wire.encodeToString(Call.serializer(), Call.DeepLink(uri)), null) { a, payload -> check(payload == null); answered.complete(a) }
            return kotlinx.coroutines.withTimeout(10.seconds) { answered.await() }
        }
        for ((uri, screen) in listOf(
            "veyq://link" to DeepScreen.LINK, "veyq://open" to DeepScreen.OPEN,
            "veyq://link#k=$canary" to DeepScreen.LINK, "veyq://link?u=https://photos.example.org/s/$canary" to DeepScreen.LINK,
            "veyq://$canary@link/s/$canary" to DeepScreen.LINK, "veyq://$canary" to DeepScreen.OPEN,
            "https://photos.example.org/s/$canary#k=$canary" to DeepScreen.OPEN,
            // a place the web named (inbox #1415), with no shell open: held, the app where it is, nothing of it answered
            "veyq://open?i=https%3A%2F%2Fphotos.example.org&s=0b9e2a52-6a3e-4f3c-9d55-0d1f7e6f2a10" to DeepScreen.OPEN,
        )) {
            val json = raw(uri)
            assertEquals(Answer.DeepLinked(screen), wire.decodeFromString(Answer.serializer(), json), uri)
            assertTrue(canary !in json && canary.lowercase() !in json.lowercase(), "$uri → $json")
        }
        b.shutdown()
    }
}

private const val PAIRING_TEXT = "veyqpair:3q2-7wABAgMEBQYHCAkKCwwNDg8QERITFBUWFxgZGhscHR4"
