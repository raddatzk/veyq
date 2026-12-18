package me.raddatz.veyq.mobile.session

import me.raddatz.veyq.mobile.PlatformApi
import kotlin.native.HiddenFromObjC
import io.ktor.client.HttpClient
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.HttpHeaders
import io.ktor.http.Url
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.raddatz.veyq.mobile.navigation.RecentUses
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import me.raddatz.veyq.mobile.api.apis.AccountApi
import me.raddatz.veyq.mobile.api.apis.AccountDeviceRegisterApi
import me.raddatz.veyq.mobile.api.apis.AccountWrapsApi
import me.raddatz.veyq.mobile.api.apis.AccountIdentityPinsApi
import me.raddatz.veyq.mobile.api.apis.KeyChainApi
import me.raddatz.veyq.mobile.api.apis.ContentApi
import me.raddatz.veyq.mobile.api.apis.FavoritesApi
import me.raddatz.veyq.mobile.api.apis.LoginApi
import me.raddatz.veyq.mobile.api.apis.ScopesApi
import me.raddatz.veyq.mobile.api.apis.SessionApi
import me.raddatz.veyq.mobile.api.apis.SetupApi
import me.raddatz.veyq.mobile.api.apis.TenantsApi
import me.raddatz.veyq.mobile.api.apis.TokenApi
import me.raddatz.veyq.mobile.api.infrastructure.ApiClient
import me.raddatz.veyq.mobile.api.infrastructure.HttpResponse
import io.ktor.client.request.get
import io.ktor.client.request.put
import kotlinx.coroutines.CancellationException
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.readRawBytes
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.utils.io.discard
import io.ktor.client.statement.bodyAsText
import kotlinx.serialization.json.JsonObject
import me.raddatz.veyq.mobile.api.models.AccountKeyMaterial
import me.raddatz.veyq.mobile.api.models.AddWrapRequest
import me.raddatz.veyq.mobile.api.models.PinUnlockRequest
import me.raddatz.veyq.mobile.api.models.DeviceRegister
import me.raddatz.veyq.mobile.api.models.DeviceRegisterUpdate
import me.raddatz.veyq.mobile.api.models.IdentityPinEntryPage
import me.raddatz.veyq.mobile.api.models.SessionResponse
import me.raddatz.veyq.mobile.api.models.IdentityPins
import me.raddatz.veyq.mobile.api.models.IdentityPinsWrite
import me.raddatz.veyq.mobile.api.models.KeyChain
import me.raddatz.veyq.mobile.api.models.LoginChallengeRequest
import me.raddatz.veyq.mobile.api.models.LoginVerifyRequest
import me.raddatz.veyq.mobile.api.models.MasterKeyWrap
import me.raddatz.veyq.mobile.api.models.RefreshRequest
import me.raddatz.veyq.mobile.api.models.ScopeMember
import me.raddatz.veyq.mobile.api.models.ScopeSummary
import me.raddatz.veyq.mobile.api.models.NodeSummary
import me.raddatz.veyq.mobile.crypto.JoinRecords
import me.raddatz.veyq.mobile.crypto.Context
import me.raddatz.veyq.mobile.crypto.IdentityPrivate
import me.raddatz.veyq.mobile.crypto.OpenRefused
import me.raddatz.veyq.mobile.crypto.PairingGrant
import me.raddatz.veyq.mobile.crypto.PairingMarks
import me.raddatz.veyq.mobile.crypto.b64
import me.raddatz.veyq.mobile.crypto.Primitives
import me.raddatz.veyq.mobile.crypto.SecretKeyText
import me.raddatz.veyq.mobile.crypto.Trust
import me.raddatz.veyq.mobile.crypto.V1
import me.raddatz.veyq.mobile.crypto.XWingKey
import me.raddatz.veyq.mobile.crypto.unb64
import me.raddatz.veyq.mobile.crypto.utf8
import me.raddatz.veyq.mobile.navigation.Connection
import me.raddatz.veyq.mobile.navigation.Library
import me.raddatz.veyq.mobile.navigation.NodeRef
import me.raddatz.veyq.mobile.navigation.ObjectRef
import me.raddatz.veyq.mobile.navigation.SpaceRef
import me.raddatz.veyq.mobile.navigation.TenantRef
import me.raddatz.veyq.mobile.offline.AccountOffline
import me.raddatz.veyq.mobile.offline.EntryKey
import me.raddatz.veyq.mobile.offline.KeptRead
import me.raddatz.veyq.mobile.api.models.MyTenant
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.builtins.ListSerializer

/** Why a sign-in did not complete, in words a member can act on (the platform localizes by [reason]). */
/** A wrong PIN on a TV (ADR 0160 decision 3): the server counted it; [attemptsLeft] remain before the account leaves this TV. */
class PinRefused(val attemptsLeft: Int) : Exception("PIN refused, $attemptsLeft left")

class SignInFailure(
    val reason: Reason,
    detail: String? = null,
    /**
     * [Reason.UNREACHABLE] because the platform keeps the app off the local network the server is on (Android 17's
     * `ACCESS_LOCAL_NETWORK`, [LocalNetwork]): nothing was sent, and the person can allow it.
     */
    val localNetwork: Boolean = false,
) : Exception(detail ?: reason.name) {
    enum class Reason {
        UNREACHABLE, INCOMPATIBLE, CREDENTIALS, SECRET_KEY, NO_TENANT, PROTOCOL,
        /** This device's trust in the account is gone (its wrap not served, its key lost): sign in with the Secret Key. */
        DEVICE_NOT_TRUSTED,
        /** The person did not authenticate for the unlock key. */
        DEVICE_AUTH_CANCELLED,
        /** A remembered session the server ended (a revoke, a password change): sign in again. */
        SESSION_ENDED,
        /**
         * The server's per-address budget for the login and the session's renewal is spent (`429 rate_limited`, ADR 0051's
         * `veyq.ratelimit.auth.*`): wait, then try again. Nothing is forgotten or ended on it (inbox #1190).
         */
        RATE_LIMITED,
    }

    companion object {
        internal const val TOO_MANY_REQUESTS = 429

        /** A request that never reached the server: [Reason.UNREACHABLE], marked where the local network was withheld. */
        internal fun unreachable(e: Throwable): SignInFailure =
            SignInFailure(Reason.UNREACHABLE, e.message, localNetwork = LocalNetwork.withheld(e))

        /** A login step's refusal that is not the password's: [Reason.RATE_LIMITED] on a `429`, else [Reason.PROTOCOL]. */
        internal fun refused(step: String, status: Int): SignInFailure =
            SignInFailure(if (status == TOO_MANY_REQUESTS) Reason.RATE_LIMITED else Reason.PROTOCOL, "$step $status")
    }
}

/**
 * A signed-in, unlocked account on one server (ADR 0123): the session tokens, the Master Key, the identity, and the
 * tenants the account belongs to there. A session is the account's, not a tenant's (ADR 0004), so one account opens
 * every tenant of its server ([open]); another server is another account. Built only by [signIn]; nothing in it is
 * written to disk.
 *
 * The flow is the web client's (`src/web/src/features/account/login`, `unlock`), call for call: `/api/setup`, the login
 * challenge and its Ed25519 answer from the Argon2id auth seed, the PASSWORD wrap opened with password and Secret Key,
 * the identity.
 */
class VeyqAccount private constructor(
    @PlatformApi
    @HiddenFromObjC
    val suite: V1,
    @PlatformApi
    @HiddenFromObjC
    val primitives: Primitives,
    @PlatformApi
    @HiddenFromObjC
    val http: HttpClient,
    /**
     * A client for a request to anyone but this server — an external service the tenant names (the day's exchange
     * rates): no bearer, no cookie, no header of the app's own. [http] puts this account's bearer on every request it
     * sends, so a request to a third party never goes through it.
     */
    internal val outside: HttpClient,
    /** The origin the account signed in at: its scheme and port are every tenant's on this server. */
    val server: String,
    private val tokens: Tokens,
    val userId: String,
    /** The email the account signed in with: what a trusted device's record names it by. */
    val email: String,
    masterKey: ByteArray,
    identity: IdentityPrivate,
    kem: XWingKey,
    myPublic: ByteArray,
    mySignPublic: ByteArray,
    override val tenants: List<TenantRef>,
    private val device: ThisDevice,
    /** The `key-material` answer this account opened with (wraps and the sealed identity: what the store keeps of it). */
    material: AccountKeyMaterial,
    /** The `listMyTenants` answer as the server sent it, kept for an offline unlock; null where it came from the store. */
    private val tenantsBody: ByteArray?,
    /**
     * Opened from the offline store with the server unreachable (ADR 0140 decision 4): it holds no access token and sends
     * nothing until the probe reached the server and the resume steps ran ([reconnect]).
     */
    openedOffline: Boolean = false,
    /** A password-trusted account opened offline: its login key, derived at the unlock, to sign in at [reconnect]; zeroed then. */
    private var authSeed: ByteArray? = null,
) : Connection {
    internal class Tokens(var access: String, var refresh: String?) {
        val lock = Mutex()
    }

    // The account's keys: replaced in place once a rotation this device made committed ([swapKeys], ADR 0148 decision 7).
    @PlatformApi
    @HiddenFromObjC
    var masterKey: ByteArray = masterKey
        private set
    private var identity: IdentityPrivate = identity
    internal var kem: XWingKey = kem
        private set
    internal var myPublic: ByteArray = myPublic
        private set
    internal var mySignPublic: ByteArray = mySignPublic
        private set
    private var material: AccountKeyMaterial = material

    private val trust = Trust(suite)
    private var marks = TrustMarks(device.store, primitives, masterKey)

    // ---- reachability and the offline store (ADR 0140 decisions 4 and 5)

    private val _reach = MutableStateFlow<Reach>(Reach.Online)

    /** Whether the server is reached: the core's, from what the requests came to ([Reach]). */
    val reach: StateFlow<Reach> = _reach.asStateFlow()

    /** Sends nothing until [reconnect] ran: the account was opened offline and holds no session yet. */
    private var sendsNothing = openedOffline

    /** When the server last answered (epoch ms): what a screen offline says its content is as of. */
    private var lastAnswer: Long? = null

    /** This account's offline store on this device, open while the account is (none where the device keeps no trust in it,
     *  or the host named no directory). */
    @PlatformApi
    @HiddenFromObjC
    var offline: AccountOffline? = null
        private set

    private var pinsHeld: me.raddatz.veyq.mobile.offline.OfflinePins? = null

    /**
     * This account's writes made offline on this device (ADR 0153 decisions 1 and 2); null where it keeps no offline store
     * — no store, no queue: offline stays read-only there.
     */
    val outbox: me.raddatz.veyq.mobile.offline.Outbox?
        get() = offline?.outbox(suite)

    /**
     * Whether a write of [q] made now is queued rather than refused (ADR 0153 decision 3): wherever this device keeps the
     * account's store — no store, no queue. What [me.raddatz.veyq.mobile.offline.Queued] does not name is never queued.
     */
    fun queues(q: me.raddatz.veyq.mobile.offline.Queued): Boolean = offline != null

    private val sendingLock = Mutex()
    private var sendJob: kotlinx.coroutines.Job? = null

    /**
     * The outbox sent (ADR 0153 decision 4, [me.raddatz.veyq.mobile.offline.OutboxSender]): one run at a time, each tenant
     * opened once for it. Null where there is no outbox or the account is not online.
     */
    @PlatformApi
    @HiddenFromObjC
    suspend fun sendQueued(go: () -> Boolean = { true }): me.raddatz.veyq.mobile.offline.OutboxSender.Report? = sendingLock.withLock {
        val box = outbox ?: return@withLock null
        if (_reach.value != Reach.Online || sendsNothing || closed) return@withLock null
        if (box.count() == 0) return@withLock me.raddatz.veyq.mobile.offline.OutboxSender.Report(0, 0, 0, 0)
        me.raddatz.veyq.mobile.offline.OutboxSender(
            box,
            tenantOf = { id -> tenants.firstOrNull { it.tenantId == id }?.let { open(it) } },
            online = { _reach.value == Reach.Online && !closed },
            senderOf = me.raddatz.veyq.mobile.AppKinds::queuedSender,
            go = go,
        ).run()
    }

    private val _queuedReports = kotlinx.coroutines.flow.MutableSharedFlow<me.raddatz.veyq.mobile.offline.OutboxSender.Report>(extraBufferCapacity = 8)

    /**
     * What each background run of the outbox came to (ADR 0153 decision 5: the reconnect's notice, `QueuedShown.report`):
     * one per run that had writes to send.
     */
    val queuedReports: kotlinx.coroutines.flow.SharedFlow<me.raddatz.veyq.mobile.offline.OutboxSender.Report> = _queuedReports

    /**
     * How many writes made offline wait, are held or refused: what a sign-out, a "Stop trusting" and a "Remove all
     * offline content" ask about first (`QueuedShown.lost`, ADR 0153 decision 2); 0 without a store.
     */
    suspend fun queuedCount(): Int = outbox?.count() ?: 0

    /** [sendQueued] in the background, where writes wait: after a reconnect and when an account opened online finds some. */
    private fun startSending() {
        if (closed) return
        sendJob = background.launch {
            runCatching { if ((outbox?.count() ?: 0) > 0) sendQueued()?.let { _queuedReports.tryEmit(it) } }
                .onFailure { if (it is CancellationException) throw it else println("veyq: the outbox was not sent: $it") }
        }
    }

    /** The background run [startSending] began, awaited (a test's). */
    @PlatformApi
    @HiddenFromObjC
    suspend fun awaitSending() { sendJob?.join() }

    /** This account's pins on this device and their sync (ADR 0140 decision 9); null where it keeps no offline store. */
    val offlinePins: me.raddatz.veyq.mobile.offline.OfflinePins?
        get() {
            val o = offline ?: return null
            pinsHeld?.takeIf { it.offline === o }?.let { return it }
            return me.raddatz.veyq.mobile.offline.OfflinePins(this, o, background, ::now).also { pinsHeld = it }
        }

    private val background = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)
    private var probing: kotlinx.coroutines.Job? = null
    private val reconnecting = Mutex()

    /**
     * The store opened (where this device trusts the account and the host named a directory) and the opening answers kept;
     * writes waiting from before go at once where [send] (a scheduled run sends them itself, within its time: `BackgroundRun`).
     */
    internal suspend fun ensureOffline(send: Boolean = true) {
        if (offline != null || trusted == null) return
        val stores = device.offline ?: return
        val o = runCatching { stores.openShared(key, masterKey, server, device.offlineLimit) }
            .onFailure { println("veyq: the offline store did not open: $it") }.getOrNull() ?: return
        offline = o
        keepOpening(o)
        runCatching { o.store.sweep() }
        // an account opened online with writes waiting from before (a reconnect never came): they go now
        if (send && _reach.value == Reach.Online && !sendsNothing) startSending()
    }

    // ---- the drawer's Recent (ADR 0122 decision 6, inbox #1423)

    private val recentLock = Mutex()
    private val recentWrites = Mutex()
    private val recents = HashMap<String, RecentUses>()

    /**
     * This account's Recent in [tenant] on this device, one per tenant for as long as this account is open: what its offline
     * store keeps (merged in each time a store is open, so a store opened after the first shell joins in), and every use
     * then kept there sealed — no id in clear on disk, wiped with the store, carried by a rotation. An account without a
     * store on the device (not trusted, a TV) holds it in memory only, for this session. Never another account's.
     */
    @PlatformApi
    @HiddenFromObjC
    suspend fun recentUses(tenant: String): RecentUses = recentLock.withLock {
        val held = recents.getOrPut(tenant) {
            lateinit var r: RecentUses
            r = RecentUses(persist = { keepRecent(tenant, r) }, initial = emptyList())
            r
        }
        offline?.let { o -> runCatching { o.recent(tenant) }.getOrNull()?.let(held::merge) }
        held
    }

    /** [uses] as they stand when the write runs (a later use's write keeps the latest), into the store open then; none: nothing. */
    private fun keepRecent(tenant: String, uses: RecentUses) {
        background.launch {
            recentWrites.withLock { runCatching { offline?.keepRecent(tenant, uses.kept) } }
        }
    }

    /** The answers an offline unlock opens with: the key material (its wraps and sealed identity only) and the tenants. */
    private suspend fun keepOpening(o: AccountOffline) {
        val kept = AccountKeyMaterial(material.userId, material.suiteId, material.wraps, material.wrappedIdentityPrivateKey)
        o.keep(o.key(KeptRead.KEY_MATERIAL), listOf(KEPT_JSON.encodeToString(AccountKeyMaterial.serializer(), kept).encodeToByteArray()), null)
        tenantsBody?.let { o.keep(o.key(KeptRead.MY_TENANTS), listOf(it), null) }
        o.sweep()
    }

    /** The object store did not answer a presigned read: the account is offline, as for a request to the server. */
    internal fun storeUnreachable() = wentOffline()

    /** The server answered: it is reached. */
    private fun answered() {
        lastAnswer = now()
    }

    /** A request did not reach the server: the account is offline, and the probe starts. */
    private fun wentOffline() {
        if (_reach.value != Reach.Online) return
        _reach.value = Reach.Offline(lastAnswer)
        startProbe()
    }

    /**
     * The probe while offline: `GET /api/setup` after 5 s, then doubling up to 60 s ([LivePoll.next] at [PROBE]), until
     * [reconnect] ran — or the trust ended.
     */
    private fun startProbe() {
        if (probing?.isActive == true) return
        probing = background.launch {
            val poll = LivePoll(PROBE, ::now)
            var wait = poll.next(LivePoll.Tick.SKIP)
            while (_reach.value is Reach.Offline) {
                kotlinx.coroutines.delay(wait)
                poll.started()
                if (reconnect()) break
                wait = poll.next(LivePoll.Tick.FAILED)
            }
        }
    }

    /**
     * Back online: the server's answer to `/api/setup`, then the resume's own steps (ADR 0140 decision 4) — the session
     * (a remembered account's refresh, a password-trusted one's login with the key its offline unlock derived) and the
     * `key-material` read for this device's wrap. A refused refresh or login, or a wrap the server no longer serves, ends
     * the account here ([Reach.Ended]): the store is wiped (a refused refresh forgets the record too, as the resume does),
     * the person signs in again. True once online; false while the server does not answer.
     */
    @PlatformApi
    @HiddenFromObjC
    suspend fun reconnect(): Boolean = reconnecting.withLock {
        when (_reach.value) {
            Reach.Online -> return@withLock true
            is Reach.Ended -> return@withLock false
            is Reach.Offline -> Unit
        }
        try {
            if (!SetupApi(server, http).getSetupStatus().success) return@withLock false
            val refresh = tokens.refresh
            val seed = authSeed
            if (refresh != null) {
                val r = TokenApi(server, http).refreshSession(RefreshRequest(refresh))
                // the rate limit refuses no session: still offline, the next reconnect asks again (inbox #1190)
                if (r.status == SignInFailure.TOO_MANY_REQUESTS) return@withLock false
                if (r.status in 400..499) return@withLock false.also { end(SignInFailure.Reason.SESSION_ENDED, forgetRecord = trusted?.method == TrustedDevice.Method.DEVICE_KEY) }
                if (!r.success) return@withLock false
                val pair = r.body()
                tokens.access = pair.accessToken
                tokens.refresh = pair.refreshToken
                val kept = trusted
                if (kept?.keepsRefresh == true && pair.refreshToken != null) device.keepRefresh(kept.refreshAlias, pair.refreshToken)
            } else if (seed != null) {
                val login = LoginApi(server, http)
                val challenge = login.requestLoginChallenge(LoginChallengeRequest(email)).takeIf { it.success }?.body() ?: return@withLock false
                val signature = primitives.ed25519Sign(seed, unb64(challenge.nonce))
                val session = login.verifyLogin(LoginVerifyRequest(email = email, nonce = challenge.nonce, signature = b64(signature)))
                if (session.status == 401) return@withLock false.also { end(SignInFailure.Reason.CREDENTIALS, forgetRecord = false) }
                if (!session.success) return@withLock false
                session.body().let { tokens.access = it.accessToken; tokens.refresh = it.refreshToken }
            } else {
                return@withLock false.also { end(SignInFailure.Reason.SESSION_ENDED, forgetRecord = false) }
            }
            val r = AccountApi(server, http).getAccountKeyMaterial()
            if (!r.success) return@withLock false
            val now = r.body()
            val record = trusted
            if (record != null) {
                val method = when (record.method) {
                    TrustedDevice.Method.DEVICE_KEY -> MasterKeyWrap.Method.DEVICE_KEY
                    TrustedDevice.Method.DEVICE_PIN -> MasterKeyWrap.Method.DEVICE_PIN
                    TrustedDevice.Method.DEVICE -> MasterKeyWrap.Method.DEVICE
                }
                val wrap = now.wraps.firstOrNull { it.method == method && it.id == record.wrapId }
                    ?: return@withLock false.also { end(SignInFailure.Reason.DEVICE_NOT_TRUSTED, forgetRecord = false) }
                device.keepWrap(key, ThisDevice.KeptWrap(record.wrapId, wrap.wrappedKey, wrap.kdfParams))
            }
            sendsNothing = false
            authSeed?.fill(0)
            authSeed = null
            answered()
            _reach.value = Reach.Online
            // back online is an unlock too: the rotation's finish runs now, not 45 s later
            rotations.nudge()
            // and what the person made offline is sent (ADR 0153 decision 4)
            startSending()
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
    }

    /**
     * This device's trust in the account gone, found at a reconnect: the store closed and wiped, the local wrap copy
     * removed, the record forgotten where [forgetRecord] (a refused refresh, as the resume forgets it) — then
     * [Reach.Ended], on which the way in signs the account out.
     */
    private suspend fun end(reason: SignInFailure.Reason, forgetRecord: Boolean) {
        val record = trusted
        if (forgetRecord && record != null) {
            device.keys.deleteSecret(record.refreshAlias)
            device.forget(record.key)
            trusted = null
        } else {
            device.dropWrap(key)
        }
        wipeOffline()
        _reach.value = Reach.Ended(reason)
    }

    /** This device's own store: what an application keeps per device and not per account (the day's exchange rates). */
    @PlatformApi
    @HiddenFromObjC
    val deviceStore: DeviceStore get() = device.store

    /** Which Emergency Kit the account has, read once per unlock (ADR 0157; [readKitLayout]). */
    val kitStatus: me.raddatz.veyq.mobile.account.KitStatus by lazy { me.raddatz.veyq.mobile.account.KitStatus { readKitLayout() } }

    /** This installation as the account's device register names it: its id there and the label it starts with. */
    @PlatformApi
    @HiddenFromObjC
    val thisDevice: ThisDevice get() = device

    /** A presigned `PUT` of [bytes] to the object store through the [outside] client: exactly `Content-Type:
     *  application/octet-stream` (it is part of the signature) and no bearer; the status, or 0 when the store was not
     *  reached. The answer's body is read to its end. */
    internal suspend fun putToStore(url: String, bytes: ByteArray): Int = runCatching {
        val r = outside.put(url) {
            contentType(ContentType.Application.OctetStream)
            setBody(bytes)
        }
        r.bodyAsChannel().discard()
        r.status.value
    }.getOrDefault(0)

    /** A presigned `GET` from the object store through the [outside] client: the status and, on a 2xx, the bytes; status
     *  0 when the store was not reached. */
    internal suspend fun getFromStore(url: String): Pair<Int, ByteArray?> = runCatching {
        val r = outside.get(url)
        r.status.value to (if (r.status.value in 200..299) r.readRawBytes() else null)
    }.getOrDefault(0 to null)

    /** The body of a plain `GET` of [url] through the [outside] client (no bearer, no cookie), or null for anything but
     *  a 2xx answer or a failure to reach it. */
    @PlatformApi
    @HiddenFromObjC
    suspend fun fetchOutside(url: String): String? = runCatching {
        val r = outside.get(url)
        if (r.status.value in 200..299) r.bodyAsText() else null
    }.getOrNull()

    /** How this device trusts the account, if it does: what the next start unlocks with. */
    var trusted: TrustedDevice? = device.trusted("${Url(server).host}#$userId")
        private set

    /** The server calls of the key check, on the account's own origin (the pin store and key chains are the account's). */
    private val trustApi = object : TrustApi {
        override suspend fun pinHead(): IdentityPins = call { AccountIdentityPinsApi(server, http).getIdentityPins() }
        override suspend fun pinEntries(after: String?, limit: Int): IdentityPinEntryPage =
            call { AccountIdentityPinsApi(server, http).listIdentityPinEntries(after, limit) }
        override suspend fun writePins(write: IdentityPinsWrite): Boolean {
            val r = respond { AccountIdentityPinsApi(server, http).writeIdentityPins(write) }
            if (r.success) return true
            if (r.status == 409 && errorCode(r) == "stale_revision") return false
            throw SignInFailure(SignInFailure.Reason.PROTOCOL, "identity-pins write ${r.status}")
        }
        override suspend fun keyChain(userId: String): KeyChain? {
            val r = respond { KeyChainApi(server, http).getKeyChain(userId) }
            if (r.success) return r.body()
            if (r.status == 404) return null
            throw SignInFailure(SignInFailure.Reason.PROTOCOL, "key-chain ${r.status}")
        }
    }

    private var pins = PinStore(suite, trust, trustApi, marks, masterKey)

    @OptIn(kotlin.time.ExperimentalTime::class)
    private fun anchoringOver(pins: PinStore) = Anchoring(suite, trust, trustApi, pins) { kotlin.time.Clock.System.now().toEpochMilliseconds() }

    private var anchoring = anchoringOver(pins)

    /**
     * A rotation this device made committed (ADR 0148 decision 7, the web's `setUnlocked` after the publish): the account
     * takes the published Master Key and identity in place — the old ones zeroed —, and the marks, the pin store and the
     * anchoring move to the new key's slot. The offline store was sealed under the old key: what it kept is wiped, its
     * outbox carried under a fresh `K_off` the new key wraps ([rekeyOffline], ADR 0153 decision 2), and it is opened anew
     * under the new one. [newMaterial] is the key material as the server now serves
     * it (what an offline unlock opens with). Open tenants hold scope keys opened with the old identity: the host opens
     * its tenant again.
     */
    @PlatformApi
    @HiddenFromObjC
    suspend fun swapKeys(newMasterKey: ByteArray, newIdentity: IdentityPrivate, newMaterial: AccountKeyMaterial) {
        rekeyOffline(newMasterKey)
        val oldMk = masterKey
        val oldIdentity = identity
        masterKey = newMasterKey
        identity = newIdentity
        kem = suite.xwingKey(newIdentity.kemSeed)
        val mine = suite.identityPublic(newIdentity)
        myPublic = mine.serialize()
        mySignPublic = mine.sign
        material = newMaterial
        marks = TrustMarks(device.store, primitives, newMasterKey)
        pins = PinStore(suite, trust, trustApi, marks, newMasterKey)
        anchoring = anchoringOver(pins)
        oldMk.fill(0)
        oldIdentity.kemSeed.fill(0)
        oldIdentity.signSeed.fill(0)
        ensureOffline()
    }

    /** The pin store re-sealed under a rotation's new Master Key ([PinStore.resealed]). */
    internal suspend fun resealedPins(newMasterKey: ByteArray): IdentityPinsWrite = pins.resealed(newMasterKey)

    /** The device register re-sealed under a rotation's new Master Key ([DeviceRegisterStore.resealed]). */
    internal suspend fun resealedRegister(newMasterKey: ByteArray): DeviceRegisterUpdate = register().resealed(newMasterKey)

    /** This device's marks object for the account (the rotation carries them to the new key's slot). */
    internal val trustMarks: TrustMarks get() = marks

    /** The identity's private halves, copied (the rotation's outgoing identity; the caller zeroes them). */
    internal fun identityCopy(): IdentityPrivate = IdentityPrivate(identity.kemSeed.copyOf(), identity.signSeed.copyOf())

    // ---- what the account's trust flows read (ADR 0148: `PersonTrust`, `ProfileModel`) ----

    internal val anchoringOfAccount: Anchoring get() = anchoring
    internal val trustOfAccount: Trust get() = trust

    /** A person's key chain as the server serves it; null where it serves none. */
    internal suspend fun keyChainOf(userId: String): KeyChain? = trustApi.keyChain(userId)

    /** This account's pin of [userId], as the sealed pin store holds it. */
    internal suspend fun pinOf(userId: String): Trust.Pin? = pins.load().pins[userId]

    /** Every pin of this account, the store read once (Who's who reads them for all its members at one go). */
    internal suspend fun pinsOfAccount(): Map<String, Trust.Pin> = pins.load().pins

    /** A signature by this account's identity — the verification statement's (ADR 0111 decision 12). The private key
     *  stays in this account; only the signature leaves. */
    internal fun identitySign(message: ByteArray): ByteArray = primitives.ed25519Sign(identity.signSeed, message)

    /**
     * Scope [scopeId] of [tenant] opened anew — its current grant read and verified as at the tenant's opening — for a
     * write the server answered `409 stale_epoch` (a rotation replaced the key in between): its key and epoch, or null
     * where it does not open. The caller zeroes the key.
     */
    @PlatformApi
    @HiddenFromObjC
    suspend fun reopenScope(tenant: TenantRef, scopeId: String): Pair<ByteArray, Long>? {
        val base = originOf(tenant)
        val r = respond { ScopesApi(base, http).listMyScopes() }
        if (!r.success) return null
        val s = r.body().firstOrNull { it.id == scopeId && it.deletedAt == null } ?: return null
        return when (val o = grants(base).open(s, null)) {
            is GrantOutcome.Opened -> o.key to s.grantedEpoch.toLong()
            is GrantOutcome.Refused -> null
        }
    }

    private fun grants(base: String) = GrantOpener(suite, trust, primitives, userId, myPublic, mySignPublic, kem, marks, anchoring) { scopeId ->
        val r = respond { ScopesApi(base, http).listScopeEpochs(scopeId) }
        when {
            r.success -> r.body()
            r.status == 404 || r.status == 403 -> null
            else -> throw SignInFailure(SignInFailure.Reason.PROTOCOL, "scope epochs ${r.status}")
        }
    }

    // ---- what an account rotation's finish reads (ADR 0148 decision 7, `session/rotation/`) ----

    /** The origin a scope of [tenantId] is reached at: its tenant's, else the account's own (a tenant it no longer lists). */
    internal fun originOfTenant(tenantId: String): String = tenants.firstOrNull { it.tenantId == tenantId }?.let(::originOf) ?: server

    /** [s]'s own grant opened as at the tenant's opening ([GrantOpener]); [lagging] for a rotation built on a lagging grant. */
    internal suspend fun openOwnGrant(s: ScopeSummary, view: TenantView?, lagging: Boolean): GrantOutcome =
        grants(originOfTenant(s.tenantId)).open(s, view, lagging)

    /** This device made epoch [epoch] of [scopeId] with [key] (a rotation it committed): the floor and the held key rise to it. */
    internal suspend fun holdEpochKey(scopeId: String, epoch: Long, key: ByteArray) {
        val (pk, seed) = trust.successionKeyPair(key)
        seed.fill(0)
        marks.hold(scopeId, epoch, b64(pk))
    }

    /** This account's identity public bundle, base64: what its own re-grant is sealed to. */
    internal val identityPublicB64: String get() = b64(myPublic)

    /**
     * [scopeKey] sealed to [toUserId]'s identity bundle [toIdentityB64] at ([scopeId], [epoch]) and the grant statement
     * signed by this account (the web's `sealGrant`): the wrapped grant, its signature and the recipient's digest, base64.
     */
    internal fun sealGrant(scopeKey: ByteArray, scopeId: String, scopeKind: String, epoch: Long, toUserId: String, toIdentityB64: String): SelfGrant {
        val to = unb64(toIdentityB64)
        val wrapped = suite.sealTo(Context("scope-grant", "scopeId" to scopeId, "epoch" to epoch), suite.deserializeIdentityPublic(to).kem, scopeKey)
        val statement = suite.grantStatement(scopeId, scopeKind, epoch, toUserId, to, wrapped)
        return SelfGrant(b64(wrapped), b64(primitives.ed25519Sign(identity.signSeed, statement)), b64(primitives.sha256(to)))
    }

    /** Whether this account is closed: its keys zeroed, nothing sent any more. */
    internal val isClosed: Boolean get() = closed

    /** Whether this account's background work may send now: online, not opened offline with nothing sent yet, not closed. */
    internal val works: Boolean get() = reach.value == Reach.Online && !sendsNothing && !closed

    /**
     * The account rotation's finish (`finishRotation`): run once at every unlock — every path that hands out an account
     * online ([finish]) and every reconnect after an offline unlock — and every [RotationFinisher.EVERY] while the account is
     * open and online, in its own background scope, cancelled at close. A failed pass is silent: the next one retries.
     */
    @PlatformApi
    @HiddenFromObjC
    val rotations = me.raddatz.veyq.mobile.session.rotation.RotationFinisher(background, { works }) {
        me.raddatz.veyq.mobile.session.rotation.finishOnce(this)
    }

    /** One account per user per server: signing in to the same one twice is the same connection. */
    override val key: String get() = "${Url(server).host}#$userId"

    override val address: String get() = email

    /** The server's name as the switcher shows it: its host, without a scheme or a port. */
    override val label: String get() = Url(server).host

    /** The tenant the account opens on: the one whose domain the sign-in went to, else its first. */
    val defaultTenant: TenantRef? get() = tenants.firstOrNull { it.domain.equals(Url(server).host, ignoreCase = true) } ?: tenants.firstOrNull()

    /** A tenant's own origin: the server picks the tenant from the Host it is called by, so each tenant is its domain. */
    fun originOf(tenant: TenantRef): String {
        val u = Url(server)
        val port = if (u.port != u.protocol.defaultPort) ":${u.port}" else ""
        return "${u.protocol.name}://${tenant.domain}$port"
    }

    /**
     * Opens one tenant: its scopes, each grant verified before it is opened ([GrantOpener]), and its switched-off
     * applications. The TENANT scope opens first: its member list is what a group's granter is judged against
     * ([TenantView]). A scope that stays closed is listed in [TenantSession.closed] with its reason.
     */
    suspend fun open(tenant: TenantRef): TenantSession {
        val base = originOf(tenant)
        val scopesRead = kept(KeptRead.MY_SCOPES, tenant.tenantId, "", "") { fetched(respond { ScopesApi(base, http).listMyScopes() }, null) }
        val summaries = KEPT_JSON.decodeFromString(ListSerializer(ScopeSummary.serializer()), scopesRead.pages.single().decodeToString())
            .filter { it.deletedAt == null }
        // offline (ADR 0140 decision 4): only the scope keys this device held when it last verified them open — no
        // granter's chain can be read, so nothing new is judged —, and no members, capabilities or services
        if (scopesRead.offline != null) return openOffline(tenant, base, summaries)
        val capabilities = runCatching { call { TenantsApi(base, http).getTenantCapabilities(tenant.tenantId) }.capabilities }.getOrNull()
        val on = capabilities?.map { it.id }?.toSet()
        // The external services' addresses the tenant's set names (ADR 0088 decision 7): none when the set did not read.
        val services = capabilities.orEmpty().mapNotNull { c -> c.serviceUrl?.let { c.id to it } }.toMap()
        // the tile provider's attribution beside its address (`memories.map`, shown on every map: ADR 0018)
        val attributions = capabilities.orEmpty().mapNotNull { c -> c.serviceAttribution?.let { c.id to it } }.toMap()
        val off = on?.let { KNOWN_APPLICATIONS - it } ?: emptySet()
        val opened = openScopes(tenant, base, summaries)
        return TenantSession(
            this, tenant, base, opened.open, off, opened.closed, opened.people.orEmpty(), services, ShareLinks.Rules.of(capabilities),
            attributions = attributions, servicesRead = capabilities != null, closedKinds = opened.closedKinds, on = on, view = opened.view,
        )
    }

    /** A tenant's scopes as [openScopes] opened them: the open ones, the closed ones with why and their kinds, the view a
     *  GROUP's granter was judged against, and the members named — null where the TENANT scope was [held] as it was. */
    internal class OpenedScopes(
        val open: List<TenantSession.OpenScope>,
        val closed: Map<String, GrantOutcome.Reason>,
        val closedKinds: Map<String, String>,
        val view: TenantView,
        val people: Map<String, Person>?,
    )

    /**
     * [summaries] of [tenant] opened, each grant verified before it is opened ([GrantOpener]). The TENANT scope opens first:
     * its member list is what a group's granter is judged against ([TenantView]). A scope of [held] whose grant the list
     * serves as it was (the same epochs, the same wrapped grant and signature) keeps its key unopened again — a re-read of
     * the list after the tenant opened ([TenantSession.reopenMoved], inbox #1021) re-opens only what moved; [heldView] is
     * then the view kept while the TENANT scope did not move.
     */
    internal suspend fun openScopes(
        tenant: TenantRef, base: String, summaries: List<ScopeSummary>,
        held: List<TenantSession.OpenScope> = emptyList(), heldView: TenantView? = null,
    ): OpenedScopes {
        val grants = grants(base)
        val kept = held.associateBy { it.summary.id }
        val open = mutableListOf<TenantSession.OpenScope>()
        val closed = mutableMapOf<String, GrantOutcome.Reason>()
        suspend fun openOne(s: ScopeSummary, view: TenantView?) {
            val same = kept[s.id]?.takeIf { sameGrant(it.summary, s) }
            if (same != null) {
                open += TenantSession.OpenScope(s, same.key, scopeName(s, tenant, same.key, suite))
                return
            }
            when (val o = grants.open(s, view)) {
                is GrantOutcome.Opened -> open += opened(o.key).let { k -> TenantSession.OpenScope(s, k, scopeName(s, tenant, k, suite)) }
                is GrantOutcome.Refused -> closed[s.id] = o.reason
            }
        }
        val (tenantScopes, others) = summaries.partition { it.kind.value == "TENANT" }
        tenantScopes.forEach { openOne(it, null) }
        val tenantScope = open.firstOrNull { it.summary.kind.value == "TENANT" && it.summary.id == tenant.tenantId }
        val tenantHeld = heldView != null && tenantScope != null && kept[tenantScope.summary.id]?.key === tenantScope.key
        val members = if (tenantHeld) null else tenantScope?.let { members(base, tenant.tenantId, tenant.tenantId) }
        val view = when {
            tenantHeld -> heldView!!
            tenantScope == null || members == null -> TenantView.unavailable(tenant.tenantId, suite)
            else -> TenantView.of(tenant.tenantId, members, tenantScope.key, tenantScope.summary.grantedEpoch.toLong(), suite, anchoring)
        }
        others.forEach { openOne(it, view) }
        val people = when {
            tenantHeld -> null
            tenantScope == null || members == null -> emptyMap()
            else -> People.of(JoinRecords(suite), tenant.tenantId, tenantScope.key, tenantScope.summary.grantedEpoch.toLong(), members)
        }
        return OpenedScopes(open, closed, kindsOf(summaries, closed), view, people)
    }

    /** Whether [now] serves the very grant [was] was opened from: the same epochs, the same wrapped grant, granter and signature. */
    private fun sameGrant(was: ScopeSummary, now: ScopeSummary): Boolean =
        was.grantedEpoch == now.grantedEpoch && was.currentEpoch == now.currentEpoch && was.wrappedGrant == now.wrappedGrant &&
            was.granterUserId == now.granterUserId && was.grantSignature == now.grantSignature

    private suspend fun openOffline(tenant: TenantRef, base: String, summaries: List<ScopeSummary>): TenantSession {
        val grants = grants(base)
        val open = mutableListOf<TenantSession.OpenScope>()
        val closed = mutableMapOf<String, GrantOutcome.Reason>()
        for (s in summaries) when (val o = grants.openHeld(s)) {
            is GrantOutcome.Opened -> open += opened(o.key).let { k -> TenantSession.OpenScope(s, k, scopeName(s, tenant, k, suite)) }
            is GrantOutcome.Refused -> closed[s.id] = o.reason
        }
        // the tenant's directory as kept (ADR 0144 decision 7): offline a participant and an uploader are named as online, never judged
        val tenantScope = open.firstOrNull { it.summary.kind.value == "TENANT" && it.summary.id == tenant.tenantId }
        val members = tenantScope?.let { members(base, tenant.tenantId, tenant.tenantId) }
        val people = if (tenantScope == null || members == null) emptyMap()
        else People.of(JoinRecords(suite), tenant.tenantId, tenantScope.key, tenantScope.summary.grantedEpoch.toLong(), members)
        return TenantSession(this, tenant, base, open, emptySet(), closed, people, closedKinds = kindsOf(summaries, closed))
    }

    /**
     * Scope [scopeId]'s member list (`listScopeMembers`) of tenant [tenantId], a kept read (ADR 0144 decision 7): the server's answer
     * while it is reached, the store's while not; null where it did not read (refused, or offline and not kept).
     */
    @PlatformApi
    @HiddenFromObjC
    suspend fun members(base: String, tenantId: String, scopeId: String): List<ScopeMember>? {
        val r = runCatching {
            kept(KeptRead.MEMBERS, tenantId, scopeId, scopeId) { fetched(respond { ScopesApi(base, http).listScopeMembers(scopeId) }, null) }
        }.getOrElse { e -> if (e is CancellationException) throw e else return null }
        return runCatching { KEPT_JSON.decodeFromString(ListSerializer(ScopeMember.serializer()), r.pages.single().decodeToString()) }.getOrNull()
    }

    private fun kindsOf(summaries: List<ScopeSummary>, closed: Map<String, GrantOutcome.Reason>): Map<String, String> =
        summaries.filter { it.id in closed }.associate { it.id to it.kind.value }

    /** A grant of a scope key to this account itself, as a scope's birth posts it (ADR 0028 decision 6), all base64. */
    class SelfGrant(val wrappedGrant: String, val grantSignature: String, val recipientIdentityDigest: String)

    /**
     * Seals [scopeKey] to this account's own identity at ([scopeId], [epoch]) and signs the grant statement with its
     * signing key: the grant a member posts for a scope it creates (the web's `sealGrant` to itself).
     */
    fun sealSelfGrant(scopeKey: ByteArray, scopeId: String, scopeKind: String, epoch: Long): SelfGrant {
        val wrapped = suite.sealTo(Context("scope-grant", "scopeId" to scopeId, "epoch" to epoch), kem.publicKey, scopeKey)
        val statement = suite.grantStatement(scopeId, scopeKind, epoch, userId, myPublic, wrapped)
        return SelfGrant(b64(wrapped), b64(primitives.ed25519Sign(identity.signSeed, statement)), b64(primitives.sha256(myPublic)))
    }

    /**
     * Signs out of this server. A remembered account (DEVICE_KEY) is forgotten first: its wrap deleted on the server, its
     * refresh token and record here, since staying signed in is what the person leaves. A password-trusted account
     * (DEVICE) stays trusted, as on the web (`uc.account.sign-out`): the next sign-in needs only the password.
     */
    suspend fun signOut() {
        // a TV's PIN trust is how the account stays on it: signing out of it there is leaving (ADR 0159 decision 4)
        trusted?.takeIf { it.method == TrustedDevice.Method.DEVICE_KEY || it.method == TrustedDevice.Method.DEVICE_PIN }?.let { forget(it) }
        wipeOffline()
        close()
    }

    /**
     * Ends this connection only, as the duplicate of a connection of the same account held already (`SessionModel`'s add),
     * or one whose trust a reconnect found gone (its store wiped already): its server session logged out (but see below)
     * and its keys zeroed — nothing on the device changes: the record, the wrap copy and the offline store stay with the
     * account, which stays on this device (ADR 0140 decision 11: the store goes only when the account leaves this device).
     *
     * A remembered account's session stays where it is the one this device keeps the refresh token of: a logout revokes
     * the whole session family (`/api/logout`), so it would refuse the very token the next start resumes with — the
     * resume, or an unlock offline at its reconnect, would forget the trust (`QueuedTest`, the 2026-11-20 live case).
     */
    suspend fun retire() {
        pinsHeld?.stop()
        pinsHeld = null
        offline?.close()
        offline = null
        close(logout = !holdsKeptSession())
    }

    /** Whether this connection's session is the one this device keeps for its remembered record (its refresh token). */
    private fun holdsKeptSession(): Boolean {
        val record = trusted?.takeIf { it.method == TrustedDevice.Method.DEVICE_KEY || it.method == TrustedDevice.Method.DEVICE_PIN } ?: return false
        val refresh = tokens.refresh ?: return false
        return runCatching { device.keys.secret(record.refreshAlias) }.getOrNull() == refresh
    }

    private suspend fun close(logout: Boolean = true) {
        if (closed) return
        closed = true
        probing?.cancel()
        background.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        if (logout && !sendsNothing) runCatching { call { SessionApi(server, http).logout() } }
        masterKey.fill(0)
        identity.kemSeed.fill(0)
        identity.signSeed.fill(0)
        authSeed?.fill(0)
        scopeKeys.value.forEach { it.fill(0) }
        OpenAccounts.closed(this)
        http.close()
        outside.close()
    }

    /** What enrolling this device came to: password-trusted, remembered, or not offered by this server (switched off). */
    enum class TrustOutcome { TRUSTED, REMEMBERED, NOT_OFFERED }

    /**
     * Trusts this device with the account (ADR 0005, ADR 0123 decision 8), replacing how it trusted it before (one device
     * wrap per account per device, ADR 0005 §9): a [level] enrols a DEVICE_KEY wrap under that level's unlock key (which,
     * at [StaySignedIn.PRESENCE], asks the person to authenticate) and keeps the refresh token; null a DEVICE wrap under
     * Argon2id(device factor, [password]), so the next start needs the password and no Secret Key. Only after the new wrap
     * is recorded is the old one deleted, and with it an unlock key no remembered account uses any more. A failure
     * before that leaves the trust it had untouched.
     */
    suspend fun trustThisDevice(password: String?, level: StaySignedIn?): TrustOutcome {
        val previous = trusted
        val alias = device.newAlias()
        val record = if (level != null) {
            val refresh = tokens.refresh ?: throw SignInFailure(SignInFailure.Reason.PROTOCOL, "no refresh token to keep")
            val (iv, sealed) = device.keys.sealUnlockable(masterKey, DEVICE_KEY_AAD, level)
            // a key the seal created for a level nothing ends up using goes again, whatever stopped the enrolment
            val id = try { addWrap(AddWrapRequest.Method.DEVICE_KEY, sealed, iv) } catch (e: Exception) { releaseUnlockKeys(); throw e }
                ?: return TrustOutcome.NOT_OFFERED.also { releaseUnlockKeys() }
            // a TV's picker name stays with the account through a change of how it is kept (null elsewhere)
            TrustedDevice(server, email, userId, TrustedDevice.Method.DEVICE_KEY, id, alias, level, label = previous?.label).also {
                device.keepWrap(it.key, ThisDevice.KeptWrap(id, b64(sealed), b64(iv)))
                try {
                    device.keys.putSecret(it.refreshAlias, refresh)
                } catch (e: Exception) {
                    // a store that cannot keep the token cannot resume: the wrap just added would open nothing, ever, so
                    // it goes before the caller falls back to the password trust (`RememberEnrolTest`)
                    runCatching { respond { AccountWrapsApi(server, http).deleteAccountWrap(id) } }
                    releaseUnlockKeys()
                    throw e
                }
            }
        } else {
            requireNotNull(password) { "a password-trusted device needs the password" }
            device.keys.createBindKey(alias)
            val factor = device.keys.bindHmac(alias, DEVICE_BIND) ?: throw IllegalStateException("bind key not created")
            val salt = primitives.randomBytes(16)
            val kek = suite.kekDevicePassword(factor, password, salt)
            factor.fill(0)
            val wrapped = try { suite.seal(Context("master-key"), kek, masterKey) } finally { kek.fill(0) }
            val kdf = suite.encodeKdfParams(V1.ARGON, salt)
            val id = addWrap(AddWrapRequest.Method.DEVICE, wrapped, kdf)
            if (id == null) {
                device.keys.deleteBindKey(alias)
                return TrustOutcome.NOT_OFFERED
            }
            TrustedDevice(server, email, userId, TrustedDevice.Method.DEVICE, id, alias).also {
                device.keepWrap(it.key, ThisDevice.KeptWrap(id, b64(wrapped), b64(kdf)))
            }
        }
        device.remember(record)
        trusted = record
        previous?.let { drop(it) }
        releaseUnlockKeys()
        ensureOffline()
        runCatching { register().remember(device.id, device.label, null, record.wrapId, now()) }
        return if (level != null) TrustOutcome.REMEMBERED else TrustOutcome.TRUSTED
    }

    /**
     * Whether [password] is this account's: a login with it on this server (ADR 0003), whose new session is revoked at
     * once. The password trust a remembered account goes back to is keyed by the password, which nothing else can check:
     * a DEVICE wrap under a mistyped one would open nothing at the next start. False only where the server refused the
     * password; a server that cannot be asked throws.
     */
    suspend fun isPassword(password: String): Boolean {
        val login = LoginApi(server, http)
        val challenge = login.requestLoginChallenge(LoginChallengeRequest(email)).let {
            if (!it.success) throw SignInFailure.refused("challenge", it.status)
            it.body()
        }
        val seed = suite.authSeed(password, suite.authSalt(unb64(challenge.instanceSalt), email))
        val signature = try { primitives.ed25519Sign(seed, unb64(challenge.nonce)) } finally { seed.fill(0) }
        val session = login.verifyLogin(LoginVerifyRequest(email = email, nonce = challenge.nonce, signature = b64(signature)))
        if (session.status == 401) return false
        if (!session.success) throw SignInFailure.refused("verify", session.status)
        // the check's own session is not this one: it ends here (best effort — it expires unused otherwise)
        runCatching { respond { SessionApi(server, http).revokeSessionFamily(session.body().family.id) } }
        return true
    }

    /**
     * Keeps this account on a TV behind [pin] (ADR 0160 decisions 1-2): a DEVICE_PIN wrap whose KEK is
     * Argon2id(PIN, HKDF(F ‖ S)) — `F` this device's hardware factor under a key of its own, `S` 32 random bytes the server
     * keeps with the PIN's verifier `V = HKDF(F, PIN)` and releases only to a matching one — and the refresh token kept as a
     * remembered account keeps it. `S`, the salt, the KEK and the PIN are forgotten here. Replaces how this device trusted
     * the account (the new wrap recorded before the old one is deleted, ADR 0160 decision 7). [label] is the picker's name
     * for it. NOT_OFFERED where the server switched password-less trust off; throws where the device has no hardware factor.
     */
    suspend fun trustWithPin(pin: String, label: String? = null): TrustOutcome {
        require(PIN.matches(pin)) { "a PIN is six digits" }
        val pins = device.keys.pinFactors ?: throw IllegalStateException("this device keeps no PIN")
        val refresh = tokens.refresh ?: throw SignInFailure(SignInFailure.Reason.PROTOCOL, "no refresh token to keep")
        val previous = trusted
        val alias = device.newAlias()
        pins.create(alias)
        val factor = pins.factor(alias) ?: throw IllegalStateException("PIN key not created")
        val share = primitives.randomBytes(32)
        val salt = suite.pinSalt(factor, share)
        val verifier = suite.pinVerifier(factor, pin)
        factor.fill(0)
        val kek = suite.kekPin(pin, salt)
        salt.fill(0)
        val wrapped = try { suite.seal(Context("master-key"), kek, masterKey) } finally { kek.fill(0) }
        val kdf = suite.encodePinKdfParams()
        val id = try {
            addWrap(AddWrapRequest.Method.DEVICE_PIN, wrapped, kdf, share, verifier)
        } catch (e: Exception) {
            pins.delete(alias)
            throw e
        } finally {
            share.fill(0)
            verifier.fill(0)
        } ?: return TrustOutcome.NOT_OFFERED.also { pins.delete(alias) }
        val record = TrustedDevice(server, email, userId, TrustedDevice.Method.DEVICE_PIN, id, alias, label = label ?: previous?.label)
        try {
            device.keys.putSecret(record.refreshAlias, refresh)
        } catch (e: Exception) {
            // a store that cannot keep the token cannot unlock again: the wrap just added would open nothing
            runCatching { respond { AccountWrapsApi(server, http).deleteAccountWrap(id) } }
            pins.delete(alias)
            throw e
        }
        device.remember(record)
        trusted = record
        previous?.let { drop(it) }
        releaseUnlockKeys()
        runCatching { register().remember(device.id, device.label, null, record.wrapId, now()) }
        return TrustOutcome.REMEMBERED
    }

    /** What changing a PIN came to: [CHANGED]; the old PIN was [WRONG] ([attemptsLeft] remain) or the wrap is [GONE]. */
    class PinChange(val outcome: Outcome, val attemptsLeft: Int? = null) {
        enum class Outcome { CHANGED, WRONG, GONE, FAILED }
    }

    /**
     * A TV's PIN changed (ADR 0160 decision 7): [old] asked first, through the server's same count — a wrong one counts, the
     * tenth deletes the wrap — then the wrap replaced under [new] with a new share and verifier.
     */
    suspend fun changePin(old: String, new: String): PinChange {
        val record = trusted?.takeIf { it.method == TrustedDevice.Method.DEVICE_PIN } ?: return PinChange(PinChange.Outcome.FAILED)
        checkPin(record, old)?.let { return it }
        return if (trustWithPin(new, record.label) == TrustOutcome.REMEMBERED) PinChange(PinChange.Outcome.CHANGED)
        else PinChange(PinChange.Outcome.FAILED)
    }

    /**
     * A TV's account kept on without its PIN from now on (owner 2026-11-26, ADR 0160 § Staying signed in without a PIN):
     * [old] asked first through the server's count, as a change of PIN asks it — whoever finds the account open must not
     * take its PIN away unasked —, then the DEVICE_PIN wrap replaced by a DEVICE_KEY one at [StaySignedIn.LOGIN], the
     * picker's name kept. The way back is [trustWithPin], which asks nothing old: it adds a check.
     */
    suspend fun keepWithoutPin(old: String): PinChange {
        val record = trusted?.takeIf { it.method == TrustedDevice.Method.DEVICE_PIN } ?: return PinChange(PinChange.Outcome.FAILED)
        checkPin(record, old)?.let { return it }
        return if (trustThisDevice(null, StaySignedIn.LOGIN) == TrustOutcome.REMEMBERED) PinChange(PinChange.Outcome.CHANGED)
        else PinChange(PinChange.Outcome.FAILED)
    }

    /** [pin] checked through the server's count (ADR 0160 decision 3): null where it matched, else what it came to. */
    private suspend fun checkPin(record: TrustedDevice, pin: String): PinChange? {
        val factor = device.keys.pinFactors?.factor(record.alias) ?: return PinChange(PinChange.Outcome.FAILED)
        val verifier = try { suite.pinVerifier(factor, pin) } finally { factor.fill(0) }
        return when (val answer = askShare(server, http, record.wrapId, verifier)) {
            is ShareAnswer.Released -> { answer.share.fill(0); null }
            is ShareAnswer.Wrong -> PinChange(PinChange.Outcome.WRONG, answer.attemptsLeft)
            ShareAnswer.Gone -> { forget(record); PinChange(PinChange.Outcome.GONE) }
        }
    }

    /**
     * The picker's name for this account on this TV changed (ADR 0159 decision 4); nothing where the TV does not keep it —
     * behind a PIN or, chosen deliberately, without one (owner 2026-11-26).
     */
    fun renameOnPicker(label: String) {
        val record = trusted?.takeIf {
            it.method == TrustedDevice.Method.DEVICE_PIN || (it.method == TrustedDevice.Method.DEVICE_KEY && device.form == DeviceForm.TV)
        } ?: return
        val renamed = record.copy(label = label.trim().ifEmpty { null })
        device.remember(renamed)
        trusted = renamed
    }

    /**
     * Each level's unlock key that no DEVICE_KEY record on this device uses any more is deleted (one per level, shared by
     * every account remembered at it): after a sign-out, a stop, or a change of level.
     */
    private fun releaseUnlockKeys() = device.releaseUnlockKeys()

    /** Ends this device's trust in the account: its wrap deleted on the server, its keys and record here. */
    suspend fun forgetThisDevice() {
        trusted?.let { forget(it) }
    }

    /**
     * Takes this device off the account for good, then signs out: its own trust forgotten (its wrap deleted), every other
     * device wrap the register joins to it deleted, every session family the register joins to it revoked (the current
     * one by the sign-out), and its entry taken out of the register with every row naming it — its own entry only, so
     * the register's one-writer rule holds ([DeviceRegisterStore.leave]). Each step is best effort and the next runs
     * whatever the last answered. No screen offers it yet: the live tests end every device they sign in with through it
     * (`LiveRun`), so a run leaves the account as it found it.
     */
    suspend fun removeThisDevice() {
        val id = device.id
        trusted?.let { forget(it) }
        val plain = runCatching { register().read() }.getOrNull()
        for (wrap in plain?.wraps.orEmpty().filterValues { it == id }.keys) {
            runCatching { respond { AccountWrapsApi(server, http).deleteAccountWrap(wrap) } }
        }
        val current = runCatching { call { SessionApi(server, http).listSessionFamilies() }.firstOrNull { it.current == true }?.id }.getOrNull()
        for (family in plain?.families.orEmpty().filterValues { it == id }.keys - setOfNotNull(current)) {
            runCatching { respond { SessionApi(server, http).revokeSessionFamily(family) } }
        }
        runCatching { register().leave(id) }
        signOut()
    }

    private suspend fun forget(record: TrustedDevice) {
        drop(record)
        device.forget(record.key)
        trusted = null
        releaseUnlockKeys()
        wipeOffline()
    }

    /**
     * This account's offline store on this device removed (ADR 0140 decision 11): at its sign-out (both trusts), "Stop
     * trusting this device" and removing the device. Best effort: a wipe a crash interrupted finishes at the next start.
     */
    private suspend fun wipeOffline() {
        pinsHeld?.stop()
        pinsHeld = null
        offline?.let { runCatching { it.closeForWipe() } }
        offline = null
        device.offline?.let { o -> runCatching { o.wipe(key) }.onFailure { println("veyq: the offline store was not wiped: $it") } }
    }

    /**
     * This account's store at a Master Key rotation this device holds both keys of (ADR 0153 decision 2 — its own rotation,
     * or one made elsewhere taken while this account still holds the old key): the waiting writes (and where the shell stood and Recent, #1415, #1423) carried under a fresh
     * `K_off` wrapped by [newMasterKey], everything kept beside them gone as ADR 0140 decision 2 has it. Where the carry fails
     * (or no store is open) the store is wiped, as before the outbox. The caller opens it anew ([ensureOffline]).
     */
    private suspend fun rekeyOffline(newMasterKey: ByteArray) {
        val o = offline
        val stores = device.offline
        if (o == null || stores == null) return wipeOffline()
        pinsHeld?.stop()
        pinsHeld = null
        val carried = runCatching { stores.rekey(key, o.store, newMasterKey) { it.kind in KeptRead.QUEUED || it.kind in KeptRead.SHELL } }
            .onFailure { println("veyq: the outbox was not carried across the rotation: $it") }.isSuccess
        runCatching { o.closeForWipe() }
        offline = null
        if (!carried) runCatching { stores.wipe(key) }.onFailure { println("veyq: the offline store was not wiped: $it") }
    }

    /** The wrap deleted on the server (best effort: a wrap left behind opens only with this device's key, now gone) and
     *  this device's key and token for it. */
    private suspend fun drop(record: TrustedDevice) {
        runCatching { respond { AccountWrapsApi(server, http).deleteAccountWrap(record.wrapId) } }
        device.keys.deleteBindKey(record.alias)
        runCatching { device.keys.pinFactors?.delete(record.alias) }
        device.keys.deleteSecret(record.refreshAlias)
    }

    /** `POST /api/account/wraps`: the new wrap's id, or null while the server switched this kind of trust off. */
    private suspend fun addWrap(
        method: AddWrapRequest.Method,
        wrappedKey: ByteArray,
        kdfParams: ByteArray,
        pinShare: ByteArray? = null,
        pinVerifier: ByteArray? = null,
    ): String? {
        val request = AddWrapRequest(
            method, b64(wrappedKey), b64(kdfParams), pinShare = pinShare?.let(::b64), pinVerifier = pinVerifier?.let(::b64),
        )
        val r = respond { AccountWrapsApi(server, http).addAccountWrap(request) }
        if (r.success) return r.body().id
        if (r.status == 422 && errorCode(r) == "capability_disabled") return null
        throw SignInFailure(SignInFailure.Reason.PROTOCOL, "add wrap ${r.status}")
    }

    internal fun register() = DeviceRegisterStore(suite, object : RegisterApi {
        override suspend fun get(): DeviceRegister = call { AccountDeviceRegisterApi(server, http).getDeviceRegister() }
        override suspend fun put(update: DeviceRegisterUpdate): Boolean {
            val r = respond { AccountDeviceRegisterApi(server, http).putDeviceRegister(update) }
            if (r.success) return true
            if (r.status == 409 && errorCode(r) == "stale_revision") return false
            throw SignInFailure(SignInFailure.Reason.PROTOCOL, "device register ${r.status}")
        }
    }, marks, masterKey)

    /** Write moment 1 of the device register: this device, the session family its login created, the wrap it holds.
     *  Never on the unlock path: a failure leaves the device unnamed in the sessions list, nothing else. */
    internal suspend fun recordThisDevice(familyId: String?, label: String = device.label) {
        runCatching { register().remember(device.id, label, familyId, trusted?.wrapId, now()) }
    }

    /** This device's trust-state marks for the account, as a link hands them over (ADR 0059, ADR 0028 Decision 7). */
    internal suspend fun linkMarks(): PairingMarks = marks.forLink()

    private val _trustRefused = MutableStateFlow(false)

    /**
     * Whether one of this account's lists — the pin store, the device register — is refused on this device, as last
     * checked ([trustRefusedNow], a [TrustReset]'s read): *Start a list over*'s section is offered while it is (the web's
     * `trustRefused` gate of `features/settings/sections.ts`).
     */
    val trustRefused: StateFlow<Boolean> get() = _trustRefused.asStateFlow()

    /** Why [document] does not open on this device, or null where it does; a failure that is no refusal is thrown. */
    internal suspend fun trustRefusal(document: TrustDocument): TrustStateRefused.Code? = try {
        when (document) {
            TrustDocument.PINS -> pins.load()
            TrustDocument.REGISTER -> register().read()
        }
        null
    } catch (e: TrustStateRefused) {
        e.code
    }

    /** Both lists checked now ([trustRefused] set): true where one is refused. */
    suspend fun trustRefusedNow(): Boolean = TrustDocument.entries.any { trustRefusal(it) != null }.also { _trustRefused.value = it }

    /** *Start a list over* (ADR 0028 decision 7) over this account's two lists. */
    fun trustReset(): TrustReset = TrustReset(object : TrustReset.Door {
        override suspend fun refusal(document: TrustDocument) = trustRefusal(document)
        override suspend fun startOver(document: TrustDocument): StartOver = when (document) {
            TrustDocument.PINS -> pins.startOver()
            TrustDocument.REGISTER -> register().startOver()
        }
        override fun checked(refused: Boolean) {
            _trustRefused.value = refused
        }
    })

    /** The account's device register as this device opens it (for a check of what [recordThisDevice] wrote). */
    internal suspend fun readRegister(): DeviceRegisterStore.Plain = register().read()

    // ---- the account's credential flows (ADR 0148 decisions 6 and 8): what [AccountCredentialDoor] reads and writes

    /** Closed: [close] ran, the Master Key is zeroed. */
    private var closed = false

    /** Every scope key this account opened ([openScopes], [openOffline]): zeroed when it closes — nothing reads them after. */
    private val scopeKeys = MutableStateFlow<List<ByteArray>>(emptyList())

    /** The scope keys [scopeKeys] holds (a test's look that they are zeroed at the close). */
    @PlatformApi
    @HiddenFromObjC
    val openedScopeKeys: List<ByteArray> get() = scopeKeys.value

    private fun opened(key: ByteArray): ByteArray = key.also { k -> scopeKeys.update { if (it.any { held -> held === k }) it else it + k } }

    /** A copy of the Master Key the caller zeroes, null once the account closed. */
    @PlatformApi
    @HiddenFromObjC
    fun masterKeyCopy(): ByteArray? = if (closed) null else masterKey.copyOf()

    /** `getAccountKeyMaterial`, read now (the cold proof reads the floor as the server holds it). */
    internal suspend fun keyMaterialNow(): AccountKeyMaterial = call { AccountApi(server, http).getAccountKeyMaterial() }

    /** A login challenge for [address] on this server: its instance salt and a nonce. */
    internal suspend fun challenge(address: String): me.raddatz.veyq.mobile.api.models.LoginChallenge =
        call { LoginApi(server, http).requestLoginChallenge(LoginChallengeRequest(address.trim())) }

    /**
     * After a password change: the server deleted every wrap but PASSWORD and RECOVERY, this device's with them. Its
     * record, keys and kept wrap go as *Stop trusting* forgets them — but the offline store stays (the Master Key is the
     * same) and nothing is deleted on the server (it is gone already). The trust row then offers the levels and the password
     * trust ([trustChanges]).
     */
    internal fun forgetSavedKeyKeepStore() {
        val record = trusted ?: return
        runCatching { device.keys.deleteBindKey(record.alias) }
        runCatching { device.keys.deleteSecret(record.refreshAlias) }
        device.forget(record.key)
        trusted = null
        releaseUnlockKeys()
    }

    /**
     * The account was erased (ADR 0101 decision 4, the web's `forgetThisBrowser`): every session of it ended, so nothing
     * more is sent — no logout, no wrap deleted (the server's go with the purge). This device's records of it go: the
     * offline store wiped, the saved key and its record, the "Not now", the trust marks; then the keys are zeroed. The
     * server's instance salt kept by its host goes too where no other account this device keeps names that host: public,
     * but it would still name the erased account's tenant host (inbox #971).
     */
    internal suspend fun forgetErased() {
        sendsNothing = true
        trusted?.let { record ->
            runCatching { device.keys.deleteBindKey(record.alias) }
            runCatching { device.keys.deleteSecret(record.refreshAlias) }
        }
        device.forget(key)
        device.setDeclined(key, false)
        device.forgetAddressChange(key)
        val host = Url(server).host
        if (device.trusted().none { Url(it.server).host == host }) device.dropInstanceSalt(host)
        trusted = null
        releaseUnlockKeys()
        runCatching { marks.forget() }
        wipeOffline()
        close()
    }

    /** The address this account signed in with before [readdress] found this session's other one — the record this
     *  device keeps, or a change this device requested ([ThisDevice.rememberAddressChange]): set once a change confirmed
     *  on the web reached this device, which then offers the new kit (ADR 0148 decision 6). */
    internal var readdressedFrom: String? = null
        private set

    /** A change of the address was requested from this one: remembered for the sign-in that takes the new one. */
    internal fun addressChangeRequested() = device.rememberAddressChange(key, email)

    /**
     * The record this device keeps of the account, re-addressed where the account signed in with another address than
     * the record names (an address change confirmed on the web, ADR 0148 decision 6): the record is the account's by its
     * id, so the sign-in with the new address finds it, and from then on it names the new one.
     */
    internal fun readdress() {
        // a change this device requested, now confirmed: this sign-in took another address than it was asked from
        device.addressChangeFrom(key)?.takeIf { !it.equals(email.trim(), ignoreCase = true) }?.let { from ->
            readdressedFrom = from
            device.forgetAddressChange(key)
        }
        val record = trusted ?: return
        if (record.email == email) return
        readdressedFrom = readdressedFrom ?: record.email
        val moved = record.copy(email = email)
        device.remember(moved)
        trusted = moved
    }

    @OptIn(kotlin.time.ExperimentalTime::class)
    private fun now(): Long = kotlin.time.Clock.System.now().toEpochMilliseconds()

    /** One API call with the current access token; a 401 refreshes once (single-flight, ADR 0004) and retries. */
    @PlatformApi
    @HiddenFromObjC
    suspend fun <T : Any> call(f: suspend () -> HttpResponse<T>): T {
        val r = respond(f)
        if (!r.success) throw SignInFailure(SignInFailure.Reason.PROTOCOL, "HTTP ${r.status}")
        return r.body()
    }

    /**
     * [call]'s refresh, the response handed back whatever its status, for a caller that tells statuses apart. A request
     * that does not reach the server throws [Unreachable] and turns the account offline ([reach]); an account opened
     * offline sends nothing until it reconnected.
     */
    @PlatformApi
    @HiddenFromObjC
    suspend fun <T : Any> respond(f: suspend () -> HttpResponse<T>): HttpResponse<T> {
        val first = sent(f)
        if (first.status != 401 || tokens.refresh == null) return first
        refresh(tokens.access)
        return sent(f)
    }

    /** One request: [Unreachable] where it did not reach the server, which turns the account offline. */
    private suspend fun <T : Any> sent(f: suspend () -> HttpResponse<T>): HttpResponse<T> {
        if (sendsNothing) throw Unreachable("opened offline")
        return try {
            f().also { answered() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: SignInFailure) {
            throw e
        } catch (e: Unreachable) {
            throw e
        } catch (e: Exception) {
            wentOffline()
            throw Unreachable(e.message, e)
        }
    }

    /** What a kept read's fetch came to: its pages as the server sent them and its revision, a `304`, or a refusal. */
    @PlatformApi
    @HiddenFromObjC
    sealed class Fetched {
        class Pages(val pages: List<ByteArray>, val revision: String?) : Fetched()
        object NotModified : Fetched()
        class Refused(val status: Int, val code: String?) : Fetched()
    }

    /**
     * A kept read's answer: its pages, and — where they came from the store with the server unreachable — as of when;
     * [revision] the answer's (the kept one's on a `304` or offline), null where it has none.
     */
    @PlatformApi
    @HiddenFromObjC
    class Read(val pages: List<ByteArray>, val offline: OfflineAsOf?, val revision: String? = null)

    /** A read the server refused ([status], its error [code]); what was kept of it is gone. */
    class Refused(val status: Int, val code: String?) : Exception("HTTP $status${code?.let { " $it" } ?: ""}")

    /**
     * A [KeptRead] for [tenant], [scope] and [id] (ADR 0140 decision 5): the server first while it is reached — sent the
     * kept revision where the read is [conditional], a `304` marking the kept answer current, a newer answer **replacing**
     * it, never merged, a `403`/`404` dropping it ([Refused]) — and the store's answer while it is not. After a replace or a
     * drop the store is swept of what no current answer reaches ([settle]: a caller that reads many settles once). Without
     * a store it is the server's answer alone.
     */
    @PlatformApi
    @HiddenFromObjC
    suspend fun kept(
        read: KeptRead, tenant: String, scope: String, id: String, conditional: Boolean = false, settle: Boolean = true,
        fetch: suspend (ifNoneMatch: String?) -> Fetched,
    ): Read {
        val o = offline
        val key = o?.key(read, tenant, scope, id)
        if (o != null && _reach.value != Reach.Online) {
            val kept = o.answer(key!!) ?: throw Unreachable("not kept")
            return Read(kept.pages, OfflineAsOf(kept.asOf), kept.revision)
        }
        val kept = if (o != null && conditional) o.answer(key!!) else null
        val fetched = try {
            fetch(kept?.revision)
        } catch (e: Unreachable) {
            val stored = kept ?: o?.answer(key!!) ?: throw e
            return Read(stored.pages, OfflineAsOf(stored.asOf), stored.revision)
        }
        return when (fetched) {
            is Fetched.NotModified -> {
                val k = kept ?: throw IllegalStateException("a 304 with no kept answer")
                o!!.confirm(key!!)
                Read(k.pages, null, k.revision)
            }
            is Fetched.Pages -> {
                if (o != null) {
                    o.keep(key!!, fetched.pages, fetched.revision)
                    sweepDue = true
                    if (settle) settle()
                    // a pinned listing's revision moved (decision 9): the pins' sync fetches what is new
                    if (conditional && kept != null && kept.revision != fetched.revision && o.store.entry(key)?.pins?.isNotEmpty() == true) pinsHeld?.wake()
                }
                Read(fetched.pages, null, fetched.revision)
            }
            is Fetched.Refused -> {
                if (o != null && (fetched.status == 403 || fetched.status == 404)) {
                    if (fetched.code == "tenant_suspended" && tenant.isNotEmpty()) o.suspend(tenant) else o.drop(key!!)
                    sweepDue = true
                    if (settle) settle()
                }
                throw Refused(fetched.status, fetched.code)
            }
        }
    }

    private var sweepDue = false

    /** The store swept, where a read replaced or dropped an answer since the last sweep. */
    @PlatformApi
    @HiddenFromObjC
    suspend fun settle() {
        val o = offline ?: return
        if (!sweepDue) return
        sweepDue = false
        runCatching { o.sweep() }.onFailure { println("veyq: the offline store was not swept: $it") }
    }

    /** [r]'s body as the server sent it, its pages' one page; or its refusal with the error's code. */
    @PlatformApi
    @HiddenFromObjC
    suspend fun <T : Any> fetched(r: HttpResponse<T>, revision: String? = r.response.headers[HttpHeaders.ETag]): Fetched = when {
        r.status == 304 -> Fetched.NotModified
        r.success -> Fetched.Pages(listOf(r.response.readRawBytes()), revision)
        else -> Fetched.Refused(r.status, errorCode(r))
    }

    /**
     * One rotation of the session (ADR 0004, single-flight): the access token [seen] is replaced unless another call
     * replaced it meanwhile. A refusal is [SignInFailure.Reason.CREDENTIALS].
     */
    internal suspend fun refresh(seen: String = tokens.access) {
        tokens.lock.withLock {
            if (tokens.access == seen) {
                val token = tokens.refresh ?: throw SignInFailure(SignInFailure.Reason.CREDENTIALS, "no refresh token")
                val r = sent { TokenApi(server, http).refreshSession(RefreshRequest(token)) }
                if (!r.success) throw SignInFailure(SignInFailure.Reason.CREDENTIALS, "refresh ${r.status}")
                val pair = r.body()
                tokens.access = pair.accessToken
                tokens.refresh = pair.refreshToken
                val kept = trusted
                if (kept?.keepsRefresh == true && pair.refreshToken != null) {
                    device.keepRefresh(kept.refreshAlias, pair.refreshToken)
                }
            }
        }
    }

    /** The `code` of an error response's body (`ErrorResponse`), or null. */
    @PlatformApi
    @HiddenFromObjC
    suspend fun errorCode(r: HttpResponse<*>): String? = runCatching {
        (Json.parseToJsonElement(r.response.bodyAsText()) as? JsonObject)?.get("code")?.jsonPrimitive?.content
    }.getOrNull()

    companion object {
        /** The platform major this app speaks (ADR 0085): the one hard gate before sign-in. */
        const val MAJOR: Int = PLATFORM_MAJOR

        private val KNOWN_APPLICATIONS = setOf("memories", "depot", "expenses")

        private fun scopeName(s: ScopeSummary, tenant: TenantRef, key: ByteArray, suite: V1): String = when (s.kind.value) {
            "TENANT" -> tenant.name
            "PERSONAL" -> "Personal"
            // a group's name opens on the device, under its value key the scope key wraps (ADR 0115); unnamed where it does not
            else -> GroupNames.open(suite, s, key) ?: ""
        }

        /** The DEVICE factor's message (`deviceKey.ts`: HMAC-SHA256(device key, "veyq/v1/device-bind")). */
        private val DEVICE_BIND = utf8("veyq/v1/device-bind")

        /** How long a connection to the server may take to open. */
        const val CONNECT_MS = 30_000L

        /** How long the server may work on a call without sending a byte (a large file's completion). */
        const val SERVER_WORK_MS = 10L * 60 * 1000

        /** The DEVICE_KEY wrap's associated data, the web's (`deviceKeyWrap.ts`); only this device ever opens it. */
        internal val DEVICE_KEY_AAD = utf8("veyq/v1/device-key-wrap")

        /** The probe's cadence while offline (ADR 0140 decision 5): 5 s, doubling to 60 s. */
        internal val PROBE = LivePoll.Cadence(intervalMs = 5_000, maxBackoffMs = 60_000, jitter = 0.2, minGapMs = 0)

        /** How a kept answer is read back: as the generated client reads the server's. */
        @PlatformApi
        @HiddenFromObjC
        val KEPT_JSON = Json { ignoreUnknownKeys = true; isLenient = true }

        /** An HTTP client with the bearer of [tokens], and the server checked for its major and suite. */
        private class Connected(val suite: V1, val base: String, val tokens: Tokens, val http: HttpClient, val outside: HttpClient)

        private suspend fun connect(
            primitives: Primitives,
            server: String,
            client: (block: io.ktor.client.HttpClientConfig<*>.() -> Unit) -> HttpClient,
            device: ThisDevice? = null,
        ): Connected {
            val c = clients(primitives, server, client)
            try {
                val setup = try {
                    SetupApi(c.base, c.http).getSetupStatus()
                } catch (e: Exception) {
                    throw SignInFailure.unreachable(e)
                }
                if (!setup.success) throw SignInFailure(SignInFailure.Reason.UNREACHABLE, "setup ${setup.status}")
                val status = setup.body()
                if (!ClientWindow.speaks(status.version.major)) throw SignInFailure(SignInFailure.Reason.INCOMPATIBLE, "server major ${status.version.major}, app $MAJOR")
                if ("v1" !in status.suites) throw SignInFailure(SignInFailure.Reason.INCOMPATIBLE, "no v1 suite")
                // kept here, at every sign-in, not only at an online unlock: a password-trusted device signed in and closed
                // before its first unlock otherwise had no salt and opened nothing offline (ADR 0140's Linux pass)
                device?.keepInstanceSalt(Url(c.base).host, status.instanceSalt)
                return c
            } catch (e: Throwable) {
                c.http.close()
                c.outside.close()
                throw e
            }
        }

        /** The account's two HTTP clients, nothing sent yet: [connect]'s, and an offline unlock's (which cannot ask the server). */
        private fun clients(
            primitives: Primitives,
            server: String,
            client: (block: io.ktor.client.HttpClientConfig<*>.() -> Unit) -> HttpClient,
        ): Connected {
            val tokens = Tokens(access = "", refresh = null)
            val bearer = createClientPlugin("VeyqBearer") {
                onRequest { request, _ -> if (tokens.access.isNotEmpty()) request.headers[HttpHeaders.Authorization] = "Bearer ${tokens.access}" }
            }
            val json = Json { ignoreUnknownKeys = true; isLenient = true }
            val http = client {
                expectSuccess = false
                install(ContentNegotiation) { json(json) }
                install(bearer)
                // the server answers some calls only after work that grows with a blob: a file's `completeFile` stats every
                // chunk it holds (8,193 for 2 GiB; measured 2026-11-12: past OkHttp's default 10 s read timeout, the upload
                // failed). A browser waits; so does the app, up to SERVER_WORK_MS without a byte, never a total bound.
                install(io.ktor.client.plugins.HttpTimeout) {
                    connectTimeoutMillis = CONNECT_MS
                    socketTimeoutMillis = SERVER_WORK_MS
                }
            }
            return Connected(V1(primitives), server.trimEnd('/'), tokens, http, client { expectSuccess = false })
        }

        /** Login (ADR 0003): the Ed25519 key of Argon2id(password, authSalt) answers the server's nonce. The refresh token
         *  comes in the body (no `sessionScope`): the app keeps it itself, never in a cookie. */
        private suspend fun login(primitives: Primitives, c: Connected, email: String, password: String): SessionResponse {
            val login = LoginApi(c.base, c.http)
            val challenge = login.requestLoginChallenge(LoginChallengeRequest(email.trim())).let {
                if (!it.success) throw SignInFailure.refused("challenge", it.status)
                it.body()
            }
            val seed = c.suite.authSeed(password, c.suite.authSalt(unb64(challenge.instanceSalt), email))
            val signature = primitives.ed25519Sign(seed, unb64(challenge.nonce))
            seed.fill(0)
            val session = login.verifyLogin(LoginVerifyRequest(email = email.trim(), nonce = challenge.nonce, signature = b64(signature)))
            if (session.status == 401) throw SignInFailure(SignInFailure.Reason.CREDENTIALS)
            if (!session.success) throw SignInFailure.refused("verify", session.status)
            return session.body().also { c.tokens.access = it.accessToken; c.tokens.refresh = it.refreshToken }
        }

        private suspend fun keyMaterial(c: Connected): AccountKeyMaterial =
            AccountApi(c.base, c.http).getAccountKeyMaterial().let {
                if (!it.success) throw SignInFailure(SignInFailure.Reason.PROTOCOL, "key-material ${it.status}")
                it.body()
            }

        /** The identity under the opened Master Key, the account's tenants, and write moment 1 of the device register. */
        private suspend fun finish(
            c: Connected,
            primitives: Primitives,
            email: String,
            material: AccountKeyMaterial,
            masterKey: ByteArray,
            device: ThisDevice,
            familyId: String?,
            label: String = device.label,
            send: Boolean = true,
        ): VeyqAccount {
            val suite = c.suite
            val identity = suite.deserializeIdentityPrivate(suite.open(Context("identity-priv"), masterKey, unb64(material.wrappedIdentityPrivateKey)))
            val kem = suite.xwingKey(identity.kemSeed)
            val mine = suite.identityPublic(identity)
            // Every tenant the account belongs to on this server (answered whatever Host it is asked at).
            // Every tenant the account belongs to on this server (answered whatever Host it is asked at), as sent: an offline
            // unlock reads it back from the store.
            val tenantsBody = ScopesApi(c.base, c.http).listMyTenants().let {
                if (!it.success) throw SignInFailure(SignInFailure.Reason.PROTOCOL, "my-tenants ${it.status}")
                it.response.readRawBytes()
            }
            val tenants = tenantsOf(tenantsBody)
            if (tenants.isEmpty()) throw SignInFailure(SignInFailure.Reason.NO_TENANT)
            val account = VeyqAccount(
                suite, primitives, c.http, c.outside, c.base, c.tokens, material.userId, email.trim(), masterKey, identity, kem,
                mine.serialize(), mine.sign, tenants, device, material, tenantsBody,
            )
            account.answered()
            account.readdress()
            account.trusted?.let { device.touch(it.key) }
            account.ensureOffline(send)
            account.recordThisDevice(familyId, label)
            account.rotations.start()
            OpenAccounts.opened(account)
            return account
        }

        private fun tenantsOf(body: ByteArray): List<TenantRef> =
            KEPT_JSON.decodeFromString(ListSerializer(MyTenant.serializer()), body.decodeToString()).map { TenantRef(it.tenantId, it.name, it.domain) }

        /**
         * An account opened from its offline store with the server unreachable (ADR 0140 decision 4): [masterKey] from this
         * device's kept wrap, the identity from the kept `key-material`, the tenants from the kept `listMyTenants`; no
         * session — it sends nothing until its probe reached the server and [reconnect] ran ([refresh]: the remembered
         * account's kept token; [authSeed]: a password-trusted one's login key). Null where this device keeps no store of
         * the account or the store holds no opening answers: then the unlock fails as unreachable.
         */
        private suspend fun openedOffline(
            primitives: Primitives,
            record: TrustedDevice,
            device: ThisDevice,
            client: (block: io.ktor.client.HttpClientConfig<*>.() -> Unit) -> HttpClient,
            masterKey: ByteArray,
            refresh: String?,
            authSeed: ByteArray?,
        ): VeyqAccount? {
            val stores = device.offline
            if (stores == null || !stores.has(record.key)) return null
            val o = runCatching { stores.openShared(record.key, masterKey, record.server, device.offlineLimit) }.getOrNull() ?: return null
            val material = o.answer(o.key(KeptRead.KEY_MATERIAL))?.pages?.singleOrNull()
                ?.let { runCatching { KEPT_JSON.decodeFromString(AccountKeyMaterial.serializer(), it.decodeToString()) }.getOrNull() }
            val tenantsAnswer = o.answer(o.key(KeptRead.MY_TENANTS))
            val tenants = tenantsAnswer?.pages?.singleOrNull()?.let { runCatching { tenantsOf(it) }.getOrNull() }
            if (material == null || material.userId != record.userId || tenants.isNullOrEmpty()) {
                o.close()
                return null
            }
            val c = clients(primitives, record.server, client)
            c.tokens.refresh = refresh
            return try {
                val suite = c.suite
                val identity = suite.deserializeIdentityPrivate(suite.open(Context("identity-priv"), masterKey, unb64(material.wrappedIdentityPrivateKey)))
                val kem = suite.xwingKey(identity.kemSeed)
                val mine = suite.identityPublic(identity)
                VeyqAccount(
                    suite, primitives, c.http, c.outside, c.base, c.tokens, material.userId, record.email, masterKey, identity, kem,
                    mine.serialize(), mine.sign, tenants, device, material, null, openedOffline = true, authSeed = authSeed,
                ).also {
                    it.offline = o
                    // the pins read now: offline no sync reads them, and a pinned node's toggle and Settings' items
                    // showed none until the next online open (phase 6's Linux pass)
                    runCatching { o.loaded() }
                    it._reach.value = Reach.Offline(tenantsAnswer.asOf)
                    it.startProbe()
                    // its passes wait for the reconnect, which runs one at once ([reconnect])
                    it.rotations.start()
                    OpenAccounts.opened(it)
                }
            } catch (e: Exception) {
                o.close()
                c.http.close()
                c.outside.close()
                null
            }
        }

        /** Every failure of a sign-in as a [SignInFailure] (or a [PinRefused], [asSignInFailure]), the HTTP client closed. */
        private suspend fun <T> guarded(c: Connected, f: suspend () -> T): T = try {
            f()
        } catch (e: Throwable) {
            c.http.close()
            c.outside.close()
            throw asSignInFailure(e)
        }

        /**
         * What a sign-in throws for [e]: a [SignInFailure] as it is, a wrong PIN as it is — the server counted it and the
         * TV says how many attempts remain (ADR 0160 decision 3; wrapped, it read as a failed sign-in, found in the tvOS
         * pass 2026-11-26) —, anything else a PROTOCOL failure.
         */
        internal fun asSignInFailure(e: Throwable): Throwable =
            if (e is SignInFailure || e is PinRefused) e else SignInFailure(SignInFailure.Reason.PROTOCOL, e.message)

        /**
         * Signs in and unlocks with the password and the Secret Key: the PASSWORD wrap under Argon2id(lp(secretKey) ‖
         * lp(password), salt). [server] is an origin of the server (`https://family.example`); any tenant's domain on it
         * serves sign-in. [client] builds the platform's HTTP client from a configuration.
         */
        suspend fun signIn(
            primitives: Primitives,
            server: String,
            email: String,
            password: String,
            secretKey: String,
            device: ThisDevice,
            client: (block: io.ktor.client.HttpClientConfig<*>.() -> Unit) -> HttpClient,
        ): VeyqAccount = signIn(primitives, server, email, password, device, client) {
            SecretKeyText.read(primitives, secretKey) ?: throw SignInFailure(SignInFailure.Reason.SECRET_KEY)
        }

        /**
         * [signIn] with the Secret Key's 32 bytes, as an Emergency Kit carries them (`SessionModel`'s held kit): the
         * same sign-in, [secretKey] this call's — zeroed once the key-encryption key is derived, or when it fails.
         */
        suspend fun signInWithKey(
            primitives: Primitives,
            server: String,
            email: String,
            password: String,
            secretKey: ByteArray,
            device: ThisDevice,
            client: (block: io.ktor.client.HttpClientConfig<*>.() -> Unit) -> HttpClient,
        ): VeyqAccount = try {
            signIn(primitives, server, email, password, device, client) { secretKey }
        } finally {
            secretKey.fill(0)
        }

        /** The sign-in itself: [secretKey] asked for once the password wrap is read, after the login, and zeroed after use. */
        private suspend fun signIn(
            primitives: Primitives,
            server: String,
            email: String,
            password: String,
            device: ThisDevice,
            client: (block: io.ktor.client.HttpClientConfig<*>.() -> Unit) -> HttpClient,
            secretKey: () -> ByteArray,
        ): VeyqAccount {
            // the device kept: its instance salt, which a password-trusted unlock offline derives the login key from
            val c = connect(primitives, server, client, device)
            return guarded(c) {
                val session = login(primitives, c, email, password)
                val material = keyMaterial(c)
                val wrap = material.wraps.firstOrNull { it.method == MasterKeyWrap.Method.PASSWORD }
                    ?: throw SignInFailure(SignInFailure.Reason.PROTOCOL, "no password wrap")
                val sk = secretKey()
                val (params, salt) = c.suite.decodeKdfParams(unb64(wrap.kdfParams ?: throw SignInFailure(SignInFailure.Reason.PROTOCOL, "no kdfParams")))
                val kek = c.suite.kekPasswordSecret(sk, password, salt, params)
                sk.fill(0)
                val masterKey = try {
                    c.suite.open(Context("master-key"), kek, unb64(wrap.wrappedKey))
                } catch (e: OpenRefused) {
                    throw SignInFailure(SignInFailure.Reason.SECRET_KEY)
                } finally {
                    kek.fill(0)
                }
                finish(c, primitives, email, material, masterKey, device, session.family.id)
            }
        }

        /**
         * Signs in on a device that trusts the account with the password alone (the DEVICE wrap, ADR 0005): the login,
         * then the wrap this device enrolled, found by its id, under Argon2id(lp(device factor) ‖ lp(password)). Fails with
         * DEVICE_NOT_TRUSTED when the server does not serve that wrap or this device lost its key: the person then signs
         * in with the Secret Key. The record is kept on a wrap the server withholds (a server must not be able to make a
         * device forget its trust by one answer).
         */
        suspend fun unlockOnDevice(
            primitives: Primitives,
            record: TrustedDevice,
            password: String,
            device: ThisDevice,
            client: (block: io.ktor.client.HttpClientConfig<*>.() -> Unit) -> HttpClient,
        ): VeyqAccount = try {
            unlockOnDeviceOnline(primitives, record, password, device, client)
        } catch (e: SignInFailure) {
            // a local network the platform withholds is no missing network: the person can allow it now, so it is said
            // and asked for, never covered by the kept content (inbox #1441)
            if (e.reason != SignInFailure.Reason.UNREACHABLE || e.localNetwork) throw e
            unlockOnDeviceOffline(primitives, record, password, device, client) ?: throw e
        }

        private suspend fun unlockOnDeviceOnline(
            primitives: Primitives,
            record: TrustedDevice,
            password: String,
            device: ThisDevice,
            client: (block: io.ktor.client.HttpClientConfig<*>.() -> Unit) -> HttpClient,
        ): VeyqAccount {
            require(record.method == TrustedDevice.Method.DEVICE) { "not a password-trusted record" }
            val c = connect(primitives, record.server, client, device)
            return guarded(c) {
                val session = login(primitives, c, record.email, password)
                val material = keyMaterial(c)
                val wrap = material.wraps.firstOrNull { it.method == MasterKeyWrap.Method.DEVICE && it.id == record.wrapId }
                    ?: throw SignInFailure(SignInFailure.Reason.DEVICE_NOT_TRUSTED, "wrap not served").also { notServed(device, record) }
                device.keepWrap(record.key, ThisDevice.KeptWrap(record.wrapId, wrap.wrappedKey, wrap.kdfParams))
                val factor = device.keys.bindHmac(record.alias, DEVICE_BIND) ?: run {
                    device.forget(record.key)
                    throw SignInFailure(SignInFailure.Reason.DEVICE_NOT_TRUSTED, "bind key gone")
                }
                val masterKey = try {
                    val (params, salt) = c.suite.decodeKdfParams(unb64(wrap.kdfParams ?: throw OpenRefused("no kdfParams")))
                    val kek = c.suite.kekDevicePassword(factor, password, salt, params)
                    try {
                        c.suite.open(Context("master-key"), kek, unb64(wrap.wrappedKey))
                    } finally {
                        kek.fill(0)
                    }
                } catch (e: Exception) {
                    throw SignInFailure(SignInFailure.Reason.DEVICE_NOT_TRUSTED, "wrap does not open")
                } finally {
                    factor.fill(0)
                }
                finish(c, primitives, record.email, material, masterKey, device, session.family.id)
            }
        }

        /**
         * A password-trusted account opened with the server unreachable: the kept DEVICE wrap opened as the online unlock
         * opens the served one, and the login key for [reconnect] derived from [password] and the server's kept instance
         * salt. Null where nothing is kept to open; a wrong password is DEVICE_NOT_TRUSTED, as online.
         */
        private suspend fun unlockOnDeviceOffline(
            primitives: Primitives,
            record: TrustedDevice,
            password: String,
            device: ThisDevice,
            client: (block: io.ktor.client.HttpClientConfig<*>.() -> Unit) -> HttpClient,
        ): VeyqAccount? {
            val kept = device.keptWrap(record.key)?.takeIf { it.wrapId == record.wrapId } ?: return null
            val salt = device.instanceSalt(Url(record.server).host) ?: return null
            if (device.offline?.has(record.key) != true) return null
            val suite = V1(primitives)
            val factor = device.keys.bindHmac(record.alias, DEVICE_BIND) ?: return null
            val masterKey = try {
                val (params, kdfSalt) = suite.decodeKdfParams(unb64(kept.kdfParams ?: throw OpenRefused("no kdfParams")))
                val kek = suite.kekDevicePassword(factor, password, kdfSalt, params)
                try { suite.open(Context("master-key"), kek, unb64(kept.wrappedKey)) } finally { kek.fill(0) }
            } catch (e: Exception) {
                throw SignInFailure(SignInFailure.Reason.DEVICE_NOT_TRUSTED, "wrap does not open")
            } finally {
                factor.fill(0)
            }
            val seed = suite.authSeed(password, suite.authSalt(unb64(salt), record.email))
            return openedOffline(primitives, record, device, client, masterKey, null, seed) ?: run {
                masterKey.fill(0)
                seed.fill(0)
                null
            }
        }

        /**
         * The server no longer serves this device's wrap (another device's "Sign out and remove saved key", ADR 0058
         * decision 2): the local copy goes and the store is wiped (ADR 0140 decision 4). The record stays — one answer of a
         * server never makes a device forget its trust.
         */
        private fun notServed(device: ThisDevice, record: TrustedDevice) {
            device.dropWrap(record.key)
            device.offline?.let { o -> runCatching { o.wipe(record.key) } }
        }

        /**
         * The new device's sign-in from a link's grant (ADR 0059 §2, ADR 0004 § Transport): the linker's marks raised
         * first, then the handed-over refresh token spent **once** at `POST /api/token/refresh` with the token in the body —
         * the rotation adoption itself runs; an app keeps no cookie, so adoption is the browser's verb — and the family it
         * belongs to read from `listSessionFamilies`' `current` mark; then the identity under the granted Master Key, and
         * write moment 1 under the name the grant gave this device (§9). No trust is enrolled here: a linked device enrols at
         * most a DEVICE_KEY wrap, by the offer that follows (§10). [grant] stays the caller's; its key is copied.
         *
         * The token is never presented twice: a second presentation is ADR 0004's clone case, which revokes the family of
         * the device standing here. A refusal of it is [SignInFailure.Reason.SESSION_ENDED].
         */
        suspend fun linked(
            primitives: Primitives,
            server: String,
            grant: PairingGrant,
            device: ThisDevice,
            client: (block: io.ktor.client.HttpClientConfig<*>.() -> Unit) -> HttpClient,
        ): VeyqAccount {
            val c = connect(primitives, server, client)
            return guarded(c) {
                val masterKey = grant.masterKey.copyOf()
                try {
                    grant.marks?.let { TrustMarks(device.store, primitives, masterKey).raise(it) }
                    val r = try {
                        redeemOnce(c.base, grant.refreshToken, client)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        throw SignInFailure.unreachable(e)
                    }
                    if (r.status in 400..499) throw SignInFailure(SignInFailure.Reason.SESSION_ENDED, "handed token ${r.status}")
                    if (r.status !in 200..299) throw SignInFailure(SignInFailure.Reason.PROTOCOL, "refresh ${r.status}")
                    c.tokens.access = r.access ?: throw SignInFailure(SignInFailure.Reason.PROTOCOL, "no access token")
                    c.tokens.refresh = r.refresh ?: throw SignInFailure(SignInFailure.Reason.PROTOCOL, "no body token")
                    val familyId = runCatching { SessionApi(c.base, c.http).listSessionFamilies() }.getOrNull()
                        ?.takeIf { it.success }?.body()?.firstOrNull { it.current == true }?.id
                    finish(c, primitives, grant.email, keyMaterial(c), masterKey, device, familyId, grant.label)
                } catch (e: Throwable) {
                    masterKey.fill(0)
                    throw e
                }
            }
        }

        /**
         * The login alone (uc.account.sessions E3, the web's `LoginView.enterLocked`): the challenge answered as [signIn]
         * answers it, and nothing after — no key material read, no wrap opened, no trust enrolled, nothing kept on [device]
         * or anywhere on this device (the server is connected without the device, so not even its instance salt is kept).
         * The tokens live in the returned session's memory only. Fails as [signIn] does: [SignInFailure.Reason.CREDENTIALS]
         * on a wrong password or an unknown address, alike.
         */
        suspend fun signInLocked(
            primitives: Primitives,
            server: String,
            email: String,
            password: String,
            client: (block: io.ktor.client.HttpClientConfig<*>.() -> Unit) -> HttpClient,
        ): SessionModel.LockedSession {
            val c = connect(primitives, server, client)
            return guarded(c) {
                login(primitives, c, email, password)
                LockedLogin(c.base, c.tokens, c.http, c.outside, client)
            }
        }

        /** A session of [signInLocked]: its two calls, each renewed once over the refresh token where its access token expired. */
        private class LockedLogin(
            private val base: String,
            private val tokens: Tokens,
            private val http: HttpClient,
            private val outside: HttpClient,
            private val client: (block: io.ktor.client.HttpClientConfig<*>.() -> Unit) -> HttpClient,
        ) : SessionModel.LockedSession {
            override suspend fun revokeOthers() = sent("revoke others") { SessionApi(base, http).revokeOtherSessionFamilies() }

            override suspend fun logout() = sent("logout") { SessionApi(base, http).logout() }

            override fun drop() {
                tokens.access = ""
                tokens.refresh = null
                http.close()
                outside.close()
            }

            private suspend fun sent(what: String, f: suspend () -> HttpResponse<Unit>) {
                var r = f()
                if (r.status == 401) {
                    val refresh = tokens.refresh ?: throw SignInFailure(SignInFailure.Reason.SESSION_ENDED, "$what 401")
                    val renewed = redeemOnce(base, refresh, client)
                    tokens.access = renewed.access ?: throw SignInFailure(SignInFailure.Reason.SESSION_ENDED, "refresh ${renewed.status}")
                    tokens.refresh = renewed.refresh
                    r = f()
                }
                if (!r.success) throw SignInFailure(SignInFailure.Reason.PROTOCOL, "$what ${r.status}")
            }
        }

        /**
         * The recovery link asked for [email] at [server] (uc.account.recover-access step 1, the web's `requestRecovery`):
         * `POST /api/recovery/request`, no session, through a client of its own, closed after. 202 is
         * [SessionModel.RecoveryAsked.SENT] — the same for every address —, a 503 [SessionModel.RecoveryAsked.MAIL_UNAVAILABLE]
         * (the contract gives it one meaning), anything else and a server not reached [SessionModel.RecoveryAsked.FAILED].
         */
        suspend fun requestRecovery(
            server: String,
            email: String,
            client: (block: io.ktor.client.HttpClientConfig<*>.() -> Unit) -> HttpClient,
        ): SessionModel.RecoveryAsked {
            val once = client {
                expectSuccess = false
                install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
            }
            return try {
                val r = me.raddatz.veyq.mobile.api.apis.RecoveryApi(server.trimEnd('/'), once)
                    .requestPasswordRecovery(me.raddatz.veyq.mobile.api.models.RecoveryRequest(email))
                when {
                    r.success -> SessionModel.RecoveryAsked.SENT
                    r.status == 503 -> SessionModel.RecoveryAsked.MAIL_UNAVAILABLE
                    else -> SessionModel.RecoveryAsked.FAILED
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                SessionModel.RecoveryAsked.FAILED
            } finally {
                once.close()
            }
        }

        /** What [redeemOnce] was answered: the status and, on a 2xx, the two tokens. */
        internal class Redeemed(val status: Int, val access: String?, val refresh: String?)

        /**
         * `POST /api/token/refresh` with [token] in the body, sent **once** — a handed-over token presented twice is ADR
         * 0004's clone case — through a client of its own, closed after: no pooled connection, so OkHttp (the Android app's
         * engine and the JVM tests') has no stale connection to re-send it on; the one retry it is left with is a connect
         * that failed, which never reached the server. A request the server read and whose answer it dropped is sent once
         * (measured, `OneShotRedeemTest`). A lost answer is a failure here, never a second try.
         */
        internal suspend fun redeemOnce(
            base: String,
            token: String,
            client: (block: io.ktor.client.HttpClientConfig<*>.() -> Unit) -> HttpClient,
        ): Redeemed {
            val once = client {
                expectSuccess = false
                install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
            }
            try {
                val r = TokenApi(base.trimEnd('/'), once).refreshSession(RefreshRequest(token))
                if (!r.success) return Redeemed(r.status, null, null)
                val pair = r.body()
                return Redeemed(r.status, pair.accessToken, pair.refreshToken)
            } finally {
                once.close()
            }
        }

        /** A PIN: six digits, digits only (ADR 0160 decision 1). */
        val PIN = Regex("[0-9]{6}")

        /** What the server answered a verifier (`POST /api/account/wraps/{id}/pin-unlock`, ADR 0160 decision 3). */
        internal sealed class ShareAnswer {
            class Released(val share: ByteArray) : ShareAnswer()
            class Wrong(val attemptsLeft: Int) : ShareAnswer()
            object Gone : ShareAnswer()
        }

        internal suspend fun askShare(base: String, http: HttpClient, wrapId: String, verifier: ByteArray): ShareAnswer {
            val r = try {
                AccountWrapsApi(base, http).unlockAccountWrapWithPin(wrapId, PinUnlockRequest(b64(verifier)))
            } catch (e: Exception) {
                throw SignInFailure.unreachable(e)
            }
            return when {
                r.success -> ShareAnswer.Released(unb64(r.body().pinShare))
                r.status == 403 -> ShareAnswer.Wrong(attemptsLeft(r) ?: 1)
                r.status == 404 -> ShareAnswer.Gone
                r.status == SignInFailure.TOO_MANY_REQUESTS -> throw SignInFailure.refused("pin-unlock", r.status)
                r.status in 500..599 -> throw SignInFailure(SignInFailure.Reason.UNREACHABLE, "pin-unlock ${r.status}")
                else -> throw SignInFailure(SignInFailure.Reason.PROTOCOL, "pin-unlock ${r.status}")
            }
        }

        private suspend fun attemptsLeft(r: HttpResponse<*>): Int? = runCatching {
            (Json.parseToJsonElement(r.response.bodyAsText()) as? JsonObject)?.get("attemptsLeft")?.jsonPrimitive?.content?.toInt()
        }.getOrNull()

        /**
         * A TV's account opened by its PIN (ADR 0160 decisions 3, 5): online only — the kept refresh token renews the
         * session, the PIN's verifier asks the server for the share (a wrong one throws [PinRefused] with the attempts left;
         * a wrap gone — the tenth failure, or removed elsewhere — forgets the account here and throws DEVICE_NOT_TRUSTED),
         * then the KEK derived from the hardware factor, the share and the PIN opens the wrap.
         */
        suspend fun unlockWithPin(
            primitives: Primitives,
            record: TrustedDevice,
            pin: String,
            device: ThisDevice,
            client: (block: io.ktor.client.HttpClientConfig<*>.() -> Unit) -> HttpClient,
        ): VeyqAccount {
            require(record.method == TrustedDevice.Method.DEVICE_PIN) { "not a PIN record" }
            require(PIN.matches(pin)) { "a PIN is six digits" }
            val pins = device.keys.pinFactors
            val factor = pins?.factor(record.alias)
            if (factor == null) {
                // a reinstall or another Apple TV user lost F: the wrap can never open here again (ADR 0160's Consequences)
                device.forgetLocked(record)
                throw SignInFailure(SignInFailure.Reason.DEVICE_NOT_TRUSTED, "no hardware factor")
            }
            val c = connect(primitives, record.server, client, device)
            return guarded(c) {
                val token = device.keys.secret(record.refreshAlias) ?: run {
                    device.forgetLocked(record)
                    throw SignInFailure(SignInFailure.Reason.SESSION_ENDED, "no refresh token kept")
                }
                val r = try {
                    TokenApi(c.base, c.http).refreshSession(RefreshRequest(token))
                } catch (e: Exception) {
                    throw SignInFailure.unreachable(e)
                }
                if (r.status == SignInFailure.TOO_MANY_REQUESTS) throw SignInFailure.refused("refresh", r.status)
                if (r.status in 400..499) {
                    device.forgetLocked(record)
                    throw SignInFailure(SignInFailure.Reason.SESSION_ENDED, "refresh ${r.status}")
                }
                if (!r.success) throw SignInFailure(SignInFailure.Reason.UNREACHABLE, "refresh ${r.status}")
                val pair = r.body()
                c.tokens.access = pair.accessToken
                c.tokens.refresh = pair.refreshToken
                pair.refreshToken?.let { device.keepRefresh(record.refreshAlias, it) }
                val verifier = c.suite.pinVerifier(factor, pin)
                val share = when (val answer = askShare(c.base, c.http, record.wrapId, verifier)) {
                    is ShareAnswer.Released -> answer.share
                    is ShareAnswer.Wrong -> throw PinRefused(answer.attemptsLeft)
                    ShareAnswer.Gone -> {
                        device.forgetLocked(record)
                        throw SignInFailure(SignInFailure.Reason.DEVICE_NOT_TRUSTED, "PIN wrap gone")
                    }
                }
                verifier.fill(0)
                val material = keyMaterial(c)
                val wrap = material.wraps.firstOrNull { it.method == MasterKeyWrap.Method.DEVICE_PIN && it.id == record.wrapId }
                    ?: throw SignInFailure(SignInFailure.Reason.DEVICE_NOT_TRUSTED, "wrap not served")
                val masterKey = try {
                    c.suite.decodePinKdfParams(unb64(wrap.kdfParams ?: throw OpenRefused("no kdfParams")))
                    val salt = c.suite.pinSalt(factor, share)
                    val kek = try { c.suite.kekPin(pin, salt) } finally { salt.fill(0) }
                    try { c.suite.open(Context("master-key"), kek, unb64(wrap.wrappedKey)) } finally { kek.fill(0) }
                } catch (e: OpenRefused) {
                    throw SignInFailure(SignInFailure.Reason.DEVICE_NOT_TRUSTED, "wrap does not open")
                } catch (e: IllegalArgumentException) {
                    throw SignInFailure(SignInFailure.Reason.DEVICE_NOT_TRUSTED, "wrap does not open")
                } finally {
                    share.fill(0)
                    factor.fill(0)
                }
                finish(c, primitives, record.email, material, masterKey, device, null)
            }
        }

        /**
         * Resumes an account the person chose to stay signed in to (the DEVICE_KEY wrap): its kept refresh token renews the
         * session, the wrap this device enrolled opens under the unlock key once the person authenticated. A refresh the
         * server refuses (4xx) ends the remembered session here: the token and the record go, the person signs in again;
         * a server that cannot be reached keeps both (UNREACHABLE).
         */
        suspend fun resume(
            primitives: Primitives,
            record: TrustedDevice,
            device: ThisDevice,
            client: (block: io.ktor.client.HttpClientConfig<*>.() -> Unit) -> HttpClient,
        ): VeyqAccount = try {
            resumeOnline(primitives, record, device, client)
        } catch (e: SignInFailure) {
            if (e.reason != SignInFailure.Reason.UNREACHABLE || e.localNetwork) throw e // as the unlock's
            resumeOffline(primitives, record, device, client) ?: throw e
        }

        /**
         * The start's resume with the server reached, never its offline twin: what [resume] tries first, and all a scheduled
         * run does (`BackgroundRun`, ADR 0153 decision 8: without the server it does nothing). [send]: writes waiting go at
         * once ([ensureOffline]).
         */
        internal suspend fun resumeOnline(
            primitives: Primitives,
            record: TrustedDevice,
            device: ThisDevice,
            client: (block: io.ktor.client.HttpClientConfig<*>.() -> Unit) -> HttpClient,
            send: Boolean = true,
        ): VeyqAccount {
            require(record.method == TrustedDevice.Method.DEVICE_KEY) { "not a remembered record" }
            val c = connect(primitives, record.server, client, device)
            return guarded(c) {
                val token = device.keys.secret(record.refreshAlias) ?: run {
                    device.forget(record.key)
                    throw SignInFailure(SignInFailure.Reason.SESSION_ENDED, "no refresh token kept")
                }
                val r = try {
                    TokenApi(c.base, c.http).refreshSession(RefreshRequest(token))
                } catch (e: Exception) {
                    throw SignInFailure.unreachable(e)
                }
                // the rate limit refuses no session: the token, the record and the store stay (inbox #1190)
                if (r.status == SignInFailure.TOO_MANY_REQUESTS) throw SignInFailure.refused("refresh", r.status)
                if (r.status in 400..499) {
                    device.keys.deleteSecret(record.refreshAlias)
                    device.forget(record.key)
                    device.offline?.let { o -> runCatching { o.wipe(record.key) } }
                    throw SignInFailure(SignInFailure.Reason.SESSION_ENDED, "refresh ${r.status}")
                }
                if (!r.success) throw SignInFailure(SignInFailure.Reason.UNREACHABLE, "refresh ${r.status}")
                val pair = r.body()
                c.tokens.access = pair.accessToken
                c.tokens.refresh = pair.refreshToken
                pair.refreshToken?.let { device.keepRefresh(record.refreshAlias, it) }
                val material = keyMaterial(c)
                val wrap = material.wraps.firstOrNull { it.method == MasterKeyWrap.Method.DEVICE_KEY && it.id == record.wrapId }
                    ?: throw SignInFailure(SignInFailure.Reason.DEVICE_NOT_TRUSTED, "wrap not served").also { notServed(device, record) }
                device.keepWrap(record.key, ThisDevice.KeptWrap(record.wrapId, wrap.wrappedKey, wrap.kdfParams))
                val masterKey = try {
                    device.keys.openUnlockable(unb64(wrap.kdfParams ?: throw OpenRefused("no iv")), unb64(wrap.wrappedKey), DEVICE_KEY_AAD, record.unlockLevel!!)
                } catch (e: DeviceAuthFailed) {
                    throw SignInFailure(if (e.cancelled) SignInFailure.Reason.DEVICE_AUTH_CANCELLED else SignInFailure.Reason.DEVICE_NOT_TRUSTED, e.message)
                } catch (e: OpenRefused) {
                    throw SignInFailure(SignInFailure.Reason.DEVICE_NOT_TRUSTED, "wrap does not open")
                }
                finish(c, primitives, record.email, material, masterKey, device, null, send = send)
            }
        }

        /**
         * A remembered account opened with the server unreachable (ADR 0140 decision 4): the kept DEVICE_KEY wrap opened
         * under the unlock key at the record's level — PRESENCE still asks the person, LOGIN still rests on the device's
         * sign-in —, then the store. Null where nothing is kept to open.
         */
        private suspend fun resumeOffline(
            primitives: Primitives,
            record: TrustedDevice,
            device: ThisDevice,
            client: (block: io.ktor.client.HttpClientConfig<*>.() -> Unit) -> HttpClient,
        ): VeyqAccount? {
            val kept = device.keptWrap(record.key)?.takeIf { it.wrapId == record.wrapId } ?: return null
            if (device.offline?.has(record.key) != true) return null
            val refresh = device.keys.secret(record.refreshAlias) ?: return null
            val masterKey = try {
                device.keys.openUnlockable(unb64(kept.kdfParams ?: throw OpenRefused("no iv")), unb64(kept.wrappedKey), DEVICE_KEY_AAD, record.unlockLevel!!)
            } catch (e: DeviceAuthFailed) {
                throw SignInFailure(if (e.cancelled) SignInFailure.Reason.DEVICE_AUTH_CANCELLED else SignInFailure.Reason.DEVICE_NOT_TRUSTED, e.message)
            } catch (e: OpenRefused) {
                throw SignInFailure(SignInFailure.Reason.DEVICE_NOT_TRUSTED, "wrap does not open")
            }
            return openedOffline(primitives, record, device, client, masterKey, refresh, null) ?: run {
                masterKey.fill(0)
                null
            }
        }
    }
}

/**
 * Keeps a remembered account's rotated refresh token. The refresh itself succeeded, so a store that fails here (a Secret
 * Service gone, DPAPI refusing: `DeviceAuthFailed(false)`) never fails the call that refreshed: the session goes on, and
 * the next start's resume finds the old token refused and asks for a sign-in (SESSION_ENDED) — the honest outcome
 * (ADR 0123 decision 8; `RefreshKeptTest`).
 */
private fun ThisDevice.keepRefresh(alias: String, token: String) {
    runCatching { keys.putSecret(alias, token) }
        .onFailure { println("veyq: the rotated sign-in token was not kept; the next start signs in: $it") }
}

/** One tenant of an account, opened: what the shell lists (ADR 0122). */
class TenantSession internal constructor(
    val account: VeyqAccount,
    val tenant: TenantRef,
    @PlatformApi
    @HiddenFromObjC
    val base: String,
    scopes: List<OpenScope>,
    private val applicationsOff: Set<String>,
    closed: Map<String, GrantOutcome.Reason> = emptyMap(),
    /** The tenant's members as read when the tenant was opened ([people]). */
    people: Map<String, Person> = emptyMap(),
    /** The tenant's external services by capability id, each its configured address (`serviceUrl`): only while the
     *  tenant's set has the capability on; empty when the set did not read, so nothing is fetched then. */
    private val services: Map<String, String> = emptyMap(),
    /** The tenant's guest links as its capability set has them ([ShareLinks.Rules.UNKNOWN] when it did not read). */
    val linkRules: ShareLinks.Rules = ShareLinks.Rules.UNKNOWN,
    /** The external services' attributions by capability id (`serviceAttribution`: the tiles' on `memories.map`). */
    private val attributions: Map<String, String> = emptyMap(),
    /**
     * Whether the tenant's capability set was read when it opened: false offline (ADR 0140 decision 4) or when the read
     * failed, so which services and hosts are served now is unknown (the map's "needs a connection", ADR 0143 D9).
     */
    val servicesRead: Boolean = false,
    /** The kind of each scope of [closed] (`TENANT`, `GROUP`, `PERSONAL`), by id: what a walk over the tenant's and the groups'
     *  scopes counts as not read (a person's index, ADR 0144 decision 12). */
    closedKinds: Map<String, String> = emptyMap(),
    /** The ids of the tenant's capability set that are on, as read when it opened; null where the set did not read. */
    private val on: Set<String>? = null,
    /** The view a GROUP's granter was judged against when the scopes opened; null offline (nothing new is judged then: a
     *  later [reopenMoved] online reads the members and judges anew). */
    private var view: TenantView? = null,
) : Library {
    /**
     * The open scopes, each with the key its grant carried: as opened with the tenant, and replaced where a later read of
     * the list serves a scope's grant moved ([reopenMoved]) — another device rotated the account's keys or gave the space a
     * new lock while this one stayed open (inbox #1021).
     */
    private var scopes: List<OpenScope> = scopes

    /** The scopes this tenant serves the account that stay closed, by id, and why (a grant refused or awaiting a key). */
    var closed: Map<String, GrantOutcome.Reason> = closed
        private set

    /** The kind of each scope of [closed] (`TENANT`, `GROUP`, `PERSONAL`), by id: what a walk over the tenant's and the groups'
     *  scopes counts as not read (a person's index, ADR 0144 decision 12). */
    @PlatformApi
    @HiddenFromObjC
    var closedKinds: Map<String, String> = closedKinds
        private set

    private val reopening = kotlinx.coroutines.sync.Mutex()

    /**
     * The scope list read anew and every scope whose grant moved since it was opened re-opened ([VeyqAccount.openScopes]: a
     * new epoch's grant verified and its succession from the held key checked; one behind the scope's current epoch closed
     * until its re-grant arrives) — what the web does at every scope entry (`openScopeById`) and a write's pull
     * (`refreshActiveScope`). A scope whose grant did not move keeps its key. Run by every read of the tree ([trees]) and by
     * a re-key that finds the scope ahead of the key held ([NodeRekey]); true where a key changed, a scope opened or one
     * closed. Offline, or where the list does not read, nothing changes: the keys held stay.
     */
    internal suspend fun reopenMoved(): Boolean = reopening.withLock {
        if (account.reach.value != Reach.Online) return@withLock false
        val summaries = try {
            val r = account.kept(KeptRead.MY_SCOPES, tenant.tenantId, "", "", settle = false) {
                account.fetched(account.respond { api(::ScopesApi).listMyScopes() }, null)
            }
            if (r.offline != null) return@withLock false
            VeyqAccount.KEPT_JSON.decodeFromString(ListSerializer(ScopeSummary.serializer()), r.pages.single().decodeToString())
                .filter { it.deletedAt == null }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            return@withLock false
        }
        val before = scopes
        // a failure that says nothing about a grant (a succession or member list that did not read) keeps the keys held
        val opened = try {
            account.openScopes(tenant, base, summaries, before, view)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            return@withLock false
        }
        val moved = opened.open.size != before.size || opened.closed.keys != closed.keys ||
            opened.open.any { s -> before.none { it.summary.id == s.summary.id && it.key === s.key } }
        scopes = opened.open
        closed = opened.closed
        closedKinds = opened.closedKinds
        view = opened.view
        opened.people?.let { people = it }
        if (moved) movedSinceRead = true
        moved
    }
    /** Whether capability [id] is on for the tenant; null where its set did not read (offline, a failed read). */
    fun capabilityOn(id: String): Boolean? = on?.contains(id)

    /** The address the tenant configured for external service [capabilityId], or null: off, or not read. */
    fun serviceUrl(capabilityId: String): String? = services[capabilityId]

    /** The attribution the tenant configured for external service [capabilityId] (plain text), or null. */
    fun serviceAttribution(capabilityId: String): String? = attributions[capabilityId]

    internal class OpenScope(val summary: ScopeSummary, val key: ByteArray, val name: String)

    /**
     * The tenant's members by user id, named by the display rule, as read when the tenant was opened or last by
     * [readPeople]; empty when this account holds no tenant grant or the list did not read. A user it does not list is a
     * former member.
     */
    var people: Map<String, Person> = people
        private set

    /**
     * Reads the tenant's members anew (a person's refresh, `ShellModel.refresh(people = true)`), as the open read them, and
     * keeps them as [people]: a member's new name or picture revision shows from then on. Null, and [people] as it was,
     * where this account holds no tenant grant or the list did not read (offline: the list as last kept, ADR 0144 decision 7).
     */
    @Throws(Exception::class)
    suspend fun readPeople(): Map<String, Person>? {
        val own = scopes.firstOrNull { it.summary.kind.value == "TENANT" && it.summary.id == tenant.tenantId } ?: return null
        val members = account.members(base, tenant.tenantId, tenant.tenantId) ?: return null
        return People.of(JoinRecords(account.suite), tenant.tenantId, own.key, own.summary.grantedEpoch.toLong(), members)
            .also { people = it }
    }

    private fun <T : ApiClient> api(make: (String, HttpClient) -> T): T = make(base, account.http)

    fun applicationsOff(): Set<String> = applicationsOff

    /** The tenant's origin: where its pages live (a link's address, the privacy notice). */
    val origin: String get() = base

    /** A person's safety number and the compare that verifies them in this tenant (ADR 0148 decision 3). */
    val personTrust: PersonTrust by lazy { PersonTrust(this) }

    /** Settings' *Members* of this tenant: the roster, an owner's role changes and removals ([TenantMembers]). */
    val members: TenantMembers by lazy { TenantMembers(this) }

    /** The owner's invites: by link or mail, the pending list, re-issue, revoke and label (uc.spaces.add-member). */
    val invites: TenantInvites by lazy { TenantInvites(this) }

    /** The tenant's groups: create, rename, delete and restore, members, invitations (uc.spaces.add-group-member). */
    val groups: TenantGroups by lazy { TenantGroups(this) }

    /** One's own profile in this tenant (ADR 0148 decision 2): a new model each time a place opens it; the host closes it. Android, whose core target has no libwebp, hands its own [encoder]. */
    fun profile(encoder: me.raddatz.veyq.mobile.media.WebpEncoder? = me.raddatz.veyq.mobile.media.coreWebpEncoder): ProfileModel = ProfileModel(TenantProfileDoor(this), account.suite, encoder)

    /** The icons of the tenant and its groups (uc.spaces.set-space-icon): opened here, set and removed by an owner; [encoder] as [profile]'s. */
    fun icons(encoder: me.raddatz.veyq.mobile.media.WebpEncoder? = me.raddatz.veyq.mobile.media.coreWebpEncoder): ScopeIcons = ScopeIcons(this, encoder)

    /** The kept time each of this tenant's pages shows offline (a Pot, a gallery): the shell's banner names the open page's. */
    val pagesOffline: me.raddatz.veyq.mobile.offline.PagesOffline = me.raddatz.veyq.mobile.offline.PagesOffline()

    /** The members' profile pictures, synced from [people]'s revisions (`MemberAvatars`). */
    val avatars: MemberAvatars by lazy { MemberAvatars(this) }

    /** The members' pictures a UI shows, and the rule of when they are synced ([AvatarsModel]). */
    val pictures: AvatarsModel by lazy { AvatarsModel.of(this) }

    /** The spaces' pictures and *Needs a new lock* marks the switcher and the drawer show, and when they are read ([SpaceFaces]). */
    val faces: SpaceFaces by lazy { SpaceFaces.of(this) }

    override suspend fun spaces(): List<SpaceRef> = scopes.map { SpaceRef(it.summary.id, it.summary.kind.value, it.name) }

    /** The kind of open scope [scopeId] (`TENANT`, `GROUP`, `PERSONAL`), or null where it is not open here. */
    @PlatformApi
    @HiddenFromObjC
    fun scopeKind(scopeId: String): String? = scopes.firstOrNull { it.summary.id == scopeId }?.summary?.kind?.value

    /** The ids of the open scopes, in the order they opened. */
    internal fun openScopeIds(): List<String> = scopes.map { it.summary.id }

    /** The summary [scopeId]'s open scope was read with; null where it is not open. */
    internal fun summaryOf(scopeId: String): ScopeSummary? = scopes.firstOrNull { it.summary.id == scopeId }?.summary

    /** The name an open scope is shown by (a group's opened on the device). */
    internal fun scopeName(scopeId: String): String? = scopes.firstOrNull { it.summary.id == scopeId }?.name

    private var tree: Map<String, List<OpenNode>>? = null

    /**
     * Each scope's tree revision as the server last answered it ([trees]: the `ETag` of a `200`, the one sent on a `304`):
     * what [treeMoved] asks against. Absent for a scope whose tree came from the store or was never read.
     */
    private val treeRevisions = HashMap<String, String>()

    /**
     * Whether scope [scopeId]'s tree moved since this session read it (ADR 0081: its revision moves with every node created,
     * moved, renamed, trashed, restored or whose meta was written): `listNodes` with the revision [trees] was answered with as
     * `If-None-Match`, a `304` being no. False where no revision is known (the tree came from the store, or was not read):
     * nothing to ask against. The answer's body is not kept: whoever asks reads the tree anew where it moved
     * ([forgetTree]). Throws where the server did not answer, as a live poll's failed tick.
     */
    @Throws(Exception::class)
    suspend fun treeMoved(scopeId: String): Boolean {
        val revision = treeRevisions[scopeId] ?: return false
        val r = account.respond { api(::ContentApi).listNodes(scopeId, revision) }
        return when {
            r.status == 304 -> false
            r.success -> true
            else -> throw IllegalStateException("tree ${r.status}")
        }
    }

    /**
     * The CURRENT members of [scopeId] (a proposed member who has not accepted is none yet), named by the tenant's
     * directory; null when the list does not read. A kept read (ADR 0144 decision 7): offline the list as last read online.
     */
    @Throws(Exception::class)
    suspend fun scopeMembers(scopeId: String): List<Person>? {
        val members = account.members(base, tenant.tenantId, scopeId) ?: return null
        return members.filter { it.pendingConsent != true }.map { people[it.userId] ?: Person(it.userId, it.username, it.username) }
    }

    /** Drops the read tree: the next read of it (a list, [trees]) reads every scope again — after a node was created, or a write met a re-keyed node. */
    fun forgetTree() {
        tree = null
        unreadTrees = emptySet()
        derived.clear()
    }

    /**
     * The tenant closes — a switch, a lock, a sign-out: the tree read and everything derived from it ([fromTree]) are
     * dropped now, not whenever this session is collected. A read after it reads anew.
     */
    fun close() {
        tasks.stop()
        forgetTree()
    }

    /**
     * The task queue's jobs this device runs for the tenant while it is open (inbox #966, the web's `grantDeliveryWorker`
     * and `scopeRotationWorker`): started when the tenant is shown (`AccountDoor.opened`), stopped by [close].
     */
    @PlatformApi
    @HiddenFromObjC
    val tasks: me.raddatz.veyq.mobile.session.tasks.TaskQueue by lazy { me.raddatz.veyq.mobile.session.tasks.TaskQueue.of(this) }

    /**
     * What is derived from the tree as last read ([trees]) and held in memory only — never on disk (a person's index,
     * ADR 0144 decision 12): [derive] runs once per tree read and its value is handed out until the tree is read anew
     * ([forgetTree]) or the tenant closes ([close]), which drop it. Keyed by [key], the deriving code's own name; core's
     * session names no application.
     */
    @PlatformApi
    @HiddenFromObjC
    suspend fun <V : Any> fromTree(key: String, derive: suspend (Map<String, List<OpenNode>>) -> V): V {
        val read = trees()
        derived[key]?.let { (from, value) ->
            @Suppress("UNCHECKED_CAST")
            if (from === read) return value as V
        }
        val value = derive(read)
        // a tree forgotten while [derive] ran is not held against: the next call derives from the new read
        if (tree === read) derived[key] = read to value
        return value
    }

    /** Whether a value derived under [key] is held now ([fromTree]): what a test of its lifetime reads. */
    @PlatformApi
    @HiddenFromObjC
    fun holdsDerived(key: String): Boolean = key in derived

    private val derived = HashMap<String, Pair<Map<String, List<OpenNode>>, Any>>()

    /** The open scopes whose tree did not read in [trees]' last read (offline with nothing of it kept): listed there as empty. */
    @PlatformApi
    @HiddenFromObjC
    var unreadTrees: Set<String> = emptySet()
        private set

    /**
     * The scope epoch this device holds [scopeId] at — its floor for writes (ADR 0109 point 6, layer 2): a node whose key
     * was minted below it is not re-keyed since the rotation, and nothing is sealed under its key. Null for a scope not open.
     */
    @PlatformApi
    @HiddenFromObjC
    fun scopeEpoch(scopeId: String): Int? = scopes.firstOrNull { it.summary.id == scopeId }?.summary?.grantedEpoch

    /** How this app re-keys and folds each kind (its composition root's), for a write that pulls its path forward and for
     *  the background run that finishes a scope's re-key ([NodeRekey.pull], [NodeRekey.resume]); null: neither runs. */
    var rekeyRules: NodeRekey.Rules? = null

    private val background = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)
    private val _rekeyed = kotlinx.coroutines.flow.MutableStateFlow(0L)

    /**
     * Moves each time a re-key may have changed keys this session read: the background run finished something, or a link
     * this device closed re-keyed what was below it ([noteRekeyed]). The models over this session read again on it — the
     * shell its lists, an open Pot its content under its key (`ShellModel`, `PotModel`) —, so no app re-reads by hand.
     */
    val rekeyed: kotlinx.coroutines.flow.StateFlow<Long> = _rekeyed

    /** A re-key ran through this session: the tree is read anew and every model over it reads again ([rekeyed]). */
    fun noteRekeyed() {
        forgetTree()
        _rekeyed.value = _rekeyed.value + 1
    }

    /**
     * Finishes, in the background, the re-key of every scope this session was served as re-keying (ADR 0114 decision 9: a
     * link's close or a rotation another device began, or this one left when it closed) — what this device can, top-down,
     * by [rekeyRules]; a run that cannot finish leaves the marks for the next start or another device. Started when the
     * tenant opens (`AccountDoor.opened`), never by an app. The run's outcome per scope, or null where none is due.
     */
    fun resumeRekeys(): kotlinx.coroutines.Deferred<Map<String, NodeRekey.Outcome>>? {
        if (rekeyRules == null || rekeyingScopes.isEmpty()) return null
        return background.async {
            val ran = runCatching { NodeRekey.resume(this@TenantSession) }.getOrDefault(emptyMap())
            if (ran.isNotEmpty()) noteRekeyed()
            ran
        }
    }

    /** Whether this account owns [scopeId] (an owner re-keys every node, a member all but the owner-only ones). */
    internal fun isScopeOwner(scopeId: String): Boolean =
        scopes.firstOrNull { it.summary.id == scopeId }?.summary?.role == me.raddatz.veyq.mobile.api.models.ScopeSummary.Role.OWNER

    /** The open scopes the server served as re-keying (a node of theirs is due, ADR 0114 decision 4), as this session read
     *  them: what a member's device continues in the background (ADR 0111 decision 11). */
    val rekeyingScopes: List<String> get() = scopes.filter { it.summary.rekeying == true }.map { it.summary.id }

    /** The scope key this device holds [scopeId] at, with its epoch; null for a scope not open. */
    @PlatformApi
    @HiddenFromObjC
    fun scopeKey(scopeId: String): Pair<ByteArray, Int>? =
        scopes.firstOrNull { it.summary.id == scopeId }?.let { it.key to it.summary.grantedEpoch }

    /**
     * Each open scope's tree: `listNodes` as a kept read (ADR 0140 decision 5) — its kept `ETag` sent as `If-None-Match`,
     * a newer answer replacing the kept one, the store's answer offline ([offline] then says as of when). A scope the
     * server no longer serves the account (`403`/`404`: a removed membership) lists nothing, and what was kept of it is
     * swept (decision 6). The store is swept once, after every scope was read.
     *
     * Each read first reads the scope list anew ([reopenMoved]): a scope another device rotated or gave a new lock while
     * this session stayed open is read under its new key, never under the one the tenant opened with, under which its
     * re-sealed root entries no longer open (inbox #1021). Where a key changed, the models over this session read again
     * ([rekeyed]) once this read is held — a Pot under its key, the shell its spaces.
     */
    @PlatformApi
    @HiddenFromObjC
    suspend fun trees(): Map<String, List<OpenNode>> = tree ?: run {
        reopenMoved()
        var asOf: OfflineAsOf? = null
        var unkept: Unreachable? = null
        val unread = HashSet<String>()
        val read = try {
            scopes.associate { s ->
                val rows = try {
                    val r = account.kept(KeptRead.NODES, tenant.tenantId, s.summary.id, s.summary.id, conditional = true, settle = false) { tag ->
                        account.fetched(account.respond { api(::ContentApi).listNodes(s.summary.id, tag) }).also { f ->
                            // the revision a live poll asks against ([treeMoved])
                            val now = when (f) {
                                is VeyqAccount.Fetched.Pages -> f.revision
                                is VeyqAccount.Fetched.NotModified -> tag
                                else -> null
                            }
                            if (now != null) treeRevisions[s.summary.id] = now else treeRevisions.remove(s.summary.id)
                        }
                    }
                    if (r.offline != null) asOf = OfflineAsOf(minOfNotNull(asOf?.asOf, r.offline.asOf))
                    VeyqAccount.KEPT_JSON.decodeFromString(ListSerializer(NodeSummary.serializer()), r.pages.single().decodeToString())
                } catch (e: VeyqAccount.Refused) {
                    if (e.status != 403 && e.status != 404) throw e
                    emptyList()
                } catch (e: Unreachable) {
                    // offline, a scope nothing of which was kept lists nothing; the others show what was
                    unkept = e
                    unread += s.summary.id
                    emptyList()
                }
                s.summary.id to Tree.open(account.suite, s.summary.id, s.key, rows)
            }
        } finally {
            account.settle()
        }
        // offline with nothing kept at all: the read failed, as it would have without a store
        if (unkept != null && asOf == null) throw unkept!!
        if (unkept != null && account.reach.value == Reach.Online) throw unkept!!
        offline = asOf
        unreadTrees = unread
        read
    }.also {
        tree = it
        if (movedSinceRead) {
            movedSinceRead = false
            _rekeyed.value = _rekeyed.value + 1
        }
    }

    /** A key changed in a [reopenMoved] since the last read of the tree: told to the models ([rekeyed]) once the next read is held. */
    private var movedSinceRead = false

    /** Where the last read of the tree came from the store with the server unreachable: as of when; null when it was the server's. */
    var offline: OfflineAsOf? = null
        private set

    private fun minOfNotNull(a: Long?, b: Long?): Long? = if (a == null) b else if (b == null) a else minOf(a, b)

    override suspend fun nodes(): List<NodeRef> = trees().flatMap { (_, nodes) -> nodes.map { it.asNode() } }

    override suspend fun objects(): List<ObjectRef> = trees().flatMap { (_, nodes) -> nodes.mapNotNull { it.asObject() } }

    /**
     * Each scope's pin set as read (core's `favorites.ts`, ADR 0068 § 10): the node ids in the member's order, sealed under
     * the Master Key per scope. Only a scope whose read answered is here: a set that does not open or parse is loaded and
     * empty, one whose request failed is not loaded, and a pin there is refused. Ids that do not resolve are kept — a
     * trashed node's pin survives its restore.
     */
    private val pinSets = HashMap<String, LinkedHashSet<String>>()

    override suspend fun favorites(): List<ObjectRef> {
        val all = objects().associateBy { it.scopeId to it.nodeId }
        return scopes.flatMap { s ->
            val ids = readPins(s.summary.id) ?: return@flatMap emptyList()
            ids.mapNotNull { all[s.summary.id to it] }
        }
    }

    private suspend fun readPins(scopeId: String): Set<String>? {
        val f = runCatching { account.call { api(::FavoritesApi).getFavorites(scopeId) } }.getOrElse {
            if (it is kotlin.coroutines.cancellation.CancellationException) throw it
            return pinSets[scopeId]
        }
        val ids = f.ciphertext?.let { ct ->
            runCatching {
                Json.parseToJsonElement(account.suite.open(favoritesContext(scopeId), account.masterKey, unb64(ct)).decodeToString())
                    .jsonArray.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { p -> p.isString }?.content }
            }.getOrDefault(emptyList())
        }.orEmpty()
        return LinkedHashSet(ids).also { pinSets[scopeId] = it }
    }

    private fun favoritesContext(scopeId: String) = Context("favorites", "scopeId" to scopeId)

    /** Node [nodeId] of [scopeId] as the tree holds it now (what an undo of its delete restores); null when not there. */
    @Throws(Exception::class)
    suspend fun node(scopeId: String, nodeId: String): OpenNode? = trees()[scopeId]?.firstOrNull { it.id == nodeId }

    /** Whether [nodeId] of [scopeId] is a guest's identity folder or lies in one, as the tree last read holds it (false before
     *  a read): its header and its level narrow to what a member does there (`NodeHeader.inIdentityFolder`). */
    fun inIdentityFolder(scopeId: String, nodeId: String): Boolean =
        tree?.get(scopeId)?.let { t -> NodeMove.inIdentityFolder(t.map { it.asNode() }, nodeId) } ?: false

    /** Whether [nodeId] of [scopeId] is pinned; null while that scope's set is not loaded (no pin is offered then). */
    fun isFavorite(scopeId: String, nodeId: String): Boolean? = pinSets[scopeId]?.contains(nodeId)

    /**
     * Pins [nodeId] of [scopeId] ([on]) or takes the pin off: the whole set sealed anew and stored (last writer wins, as the
     * contract says). Refused while the set is not loaded; a failed write puts the set back as it was. True when stored.
     */
    @Throws(Exception::class)
    suspend fun setFavorite(scopeId: String, nodeId: String, on: Boolean): Boolean {
        val set = pinSets[scopeId] ?: return false
        if (set.contains(nodeId) == on) return true
        val before = LinkedHashSet(set)
        if (on) set.add(nodeId) else set.remove(nodeId)
        val json = kotlinx.serialization.json.JsonArray(set.map { kotlinx.serialization.json.JsonPrimitive(it) }).toString()
        val stored = runCatching {
            val ciphertext = b64(account.suite.seal(favoritesContext(scopeId), account.masterKey, json.encodeToByteArray()))
            account.respond { api(::FavoritesApi).putFavorites(scopeId, me.raddatz.veyq.mobile.api.models.PutFavoritesRequest(ciphertext)) }.success
        }.getOrElse {
            if (it is kotlin.coroutines.cancellation.CancellationException) throw it
            false
        }
        if (!stored) {
            set.clear()
            set.addAll(before)
        }
        return stored
    }
}
