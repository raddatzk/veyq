// The sealed device register — the operator-blind naming layer over ADR 0004's deliberately unnamed session
// families (en.account.device-register).
//
// ONE blob sealed under the Master Key (`seal({ purpose: "device-register", revision }, masterKey, blob)`), synced with the account:
// the server relays one opaque ciphertext + a monotonic `revision` for optimistic concurrency, and learns no
// device name, no device count, and above all no device<->family and no device<->wrap link — the links the
// unnamed families and the anonymous wraps exist to withhold. The sealed plaintext is
// `{ devices: { <deviceId>: { label, lastSeenAt } }, families: { <familyId>: <deviceId> },
//    wraps: { <wrapId>: <deviceId> }, introduced: { <what>: <when> } }`; `revision` is the cleartext wire counter, NOT
// part of the plaintext.
//
// Three device maps rather than one because they decay at completely different rates: a family dies at every logout,
// expiry and revoke; a wrap dies at every re-enrolment, including re-enrolling at the SAME tier (ADR 0005 §9);
// a device persists across all of them. Folding either join into the device entry would tie a device's lifetime
// to its newest family or wrap — the exact bug the register exists to avoid. It also keeps a device entry
// single-writer, so retiring another device's wrap never rewrites somebody else's entry.
//
// The wrap join is what makes ADR 0058's escalation possible: a wrap id is known ONLY to the device that minted
// it (it comes back from the add-wrap call and lives in that device's local trust/remember record), so no other
// client could ever derive this mapping — the register is the only place it can be shared, and it is shared
// sealed. Note the direction of the dependency: the enrolment modules know nothing about this file. They RETURN
// the new id and their caller records it, which is what keeps the register off every unlock path.
//
// `introduced` is about the account, not a device: which introductions the person has seen (uc.account.welcome) - the
// welcome, and the overview of each platform. It only ever grows, so the merge needs no rule of its own, and it lives here
// because the register is already sealed, synced, rotated and erased with the account: the operator learns nothing of it.
//
// Every open — before a read and before every write — goes through this device's trust-state marks exactly as
// the pin store's does (`trustMarks.ts`, ADR 0028 Decision 7): an older register, a missing one after this device
// held one, and one that does not open are refused, never read as empty. The sessions view still lists and
// revokes every row without it (uc.account.sessions §E4); what a refusal costs is the names and the writes.
import * as v1 from '@veyq/crypto/v1'
import { b64std, fromB64std } from '@veyq/crypto/base64'
import { accountDeviceRegisterApi } from '../../api/client'
import { withRefresh } from '../../app/sessionRefresh'
import { isCodedError, HttpStatus } from '../../shared/httpError'
import { masterKey } from '../../app/vault'
import { openAccountDocument, raiseMarks, servedDocument, type AccountDocumentStore } from './trustMarks'

/** The register's seal context at a stored `revision` (ADR 0072, vector `seal.sym.device-register`, domain-separate
 *  from the pins): bound to the revision the server stores it at, so a blob served under another does not open. */
const registerContext = (revision: number) => ({ purpose: 'device-register', revision }) as const

export interface DeviceEntry {
  label: string
  /** When this device last reconciled the register. Bounds growth (eviction) — never shown to the user, who
   *  sees the SERVER's timestamps, which are the authoritative ones. */
  lastSeenAt: number
}

export interface RegisterPlain {
  devices: Record<string, DeviceEntry>
  /** familyId → deviceId. The join that lets a session row find its device. */
  families: Record<string, string>
  /** wrapId → deviceId. The join that lets ONE device retire ANOTHER's convenience wrap (ADR 0058). */
  wraps: Record<string, string>
  /** What the person was introduced to (`welcome`, or a platform: `web`, `ios`, …) → when. Added to, never pruned. */
  introduced: Record<string, number>
}

/** What the sessions view reads back — the annotation layer over the two server-authoritative lists it holds. */
export interface RegisterView {
  /** familyId → device label. A family the register cannot name is simply absent (§E4). */
  names: Record<string, string>
  /**
   * familyId → the **served** wrap ids of that family's device: the handle ADR 0058's escalation deletes.
   * Empty/absent is the normal case for a device the register has never seen — and is exactly when the
   * escalation must not be offered.
   */
  wrapsOfFamily: Record<string, ReadonlyArray<string>>
  /** § Devices with a saved key — a register-known device holding a served wrap with no live family. */
  savedKeyDevices: ReadonlyArray<SavedKeyDevice>
}

export interface SavedKeyDevice {
  deviceId: string
  label: string
  /** The served wrap ids this device holds. Non-empty by construction — that is what puts it in this list. */
  wrapIds: ReadonlyArray<string>
}

interface OpenedRegister extends RegisterPlain {
  revision: number
}

const encoder = new TextEncoder()
const decoder = new TextDecoder()

/** Bounds the re-read/merge/retry loop on a `409 stale_revision` — a real conflict is a concurrent device write. */
const MAX_WRITE_ATTEMPTS = 5

/**
 * How many devices the register aims to keep: beyond it, **orphans** — devices no family row and no wrap row names —
 * are evicted, least recently seen first. A device a family or wrap row still names is never evicted — 32 sign-ins
 * of new devices used to push out a device in daily use, saved key and all (en.account.device-register § Growth) —
 * so the register may stand over this bound; the hard bound is [MAX_BLOB_CHARS].
 *
 * Set above the backend's per-method wrap ceiling (20). A wrong value here costs a **label** of a device nothing
 * names any more — never a session row and never a revoke, both of which come from the server.
 */
export const MAX_DEVICES = 32

/** The contract's `maxLength` on the sealed blob (`DeviceRegisterUpdate.blob`, account.openapi.yaml). A register
 *  whose seal is longer is refused here with `device_register_full`, not sent for the server's `400`. */
export const MAX_BLOB_CHARS = 65532

const empty = (): RegisterPlain => ({ devices: {}, families: {}, wraps: {}, introduced: {} })

const mapOr = <T = string>(value: unknown): Record<string, T> =>
  value && typeof value === 'object' ? (value as Record<string, T>) : {}

// NOTE for anyone adding a fifth map: the Kotlin core's `DeviceRegisterStore.Plain` names them too, and drops on its next
// write what it does not name. And here, [unsealRegister] and [sealRegister] enumerate the maps BY NAME. A map
// added to `RegisterPlain`, `empty`, `evict` and `mutateAndSave`'s spread but not to these two is dropped
// silently on write — and an in-memory test stays green, because the object it asserts on never went through
// the seal. `a sealed round-trip carries every map` is the test that pins it.

/** Decrypt the register from a sealed blob. Throws when it does not open; the caller refuses it as unreadable
 *  (ADR 0028 Decision 7). A map missing from a register that did open reads as empty — an older writer's shape. */
function unsealRegister(mk: Uint8Array, blobB64: string, revision: number): RegisterPlain {
  const parsed = JSON.parse(decoder.decode(v1.open(registerContext(revision), mk, fromB64std(blobB64)))) as Partial<RegisterPlain>
  if (!parsed || typeof parsed !== 'object') throw new Error('device_register_unreadable')
  return {
    devices: parsed.devices && typeof parsed.devices === 'object' ? parsed.devices : {},
    families: mapOr(parsed.families),
    wraps: mapOr(parsed.wraps),
    introduced: mapOr<number>(parsed.introduced),
  }
}

/** Open a served register through this device's marks — refused if rolled back, missing after a mark, or
 *  unreadable. uc.account.sessions §E4 still holds above it: the sessions view renders rows unnamed. */
function openRegister(mk: Uint8Array, served: { blob: string | null; revision: number }): Promise<RegisterPlain> {
  return openAccountDocument('register', mk, served, (blob) => unsealRegister(mk, blob, served.revision), empty)
}

/** Seal a register under the Master Key for the revision it will be stored at — the PUT's `revision + 1`, since the
 *  server bumps the revision it accepts by one → the opaque base64 blob to PUT. */
function sealRegister(mk: Uint8Array, reg: RegisterPlain, storedRevision: number): string {
  const json = encoder.encode(JSON.stringify({ devices: reg.devices, families: reg.families, wraps: reg.wraps, introduced: reg.introduced }))
  return b64std(v1.seal(registerContext(storedRevision), mk, json))
}

/** Fetch + open the caller's register (born-empty → revision 0). Requires an unlocked vault. Throws
 *  `TrustStateRefused` for a register this device must not accept. */
async function loadRegister(): Promise<OpenedRegister> {
  const mk = masterKey()
  if (!mk) throw new Error('device register requires an unlocked vault')
  try {
    const res = await withRefresh(() => accountDeviceRegisterApi().getDeviceRegister())
    return { revision: res.revision, ...(await openRegister(mk, servedDocument(res))) }
  } finally {
    mk.fill(0)
  }
}

function isStaleRevision(e: unknown): Promise<boolean> {
  return isCodedError(e, HttpStatus.conflict, 'stale_revision')
}

/**
 * Bring the register back to [MAX_DEVICES] by evicting **orphans** only — devices no family row and no wrap row
 * names — least recently seen first, and only as many as the bound needs. A device a row still names is in use as
 * far as the register can know (the rows are pruned only against the server's lists, by [reconcileWithSessions]),
 * so it is never evicted: when only such devices are left, the register stays over the bound. An orphan has no row
 * to take along. **Always recomputed on the map it is about to seal** — see [mutateAndSave].
 */
function evict(reg: RegisterPlain): void {
  const ids = Object.keys(reg.devices)
  if (ids.length <= MAX_DEVICES) return
  const named = new Set([...Object.values(reg.families), ...Object.values(reg.wraps)])
  const orphans = ids
    .filter((id) => !named.has(id))
    .sort((a, b) => (reg.devices[a].lastSeenAt ?? 0) - (reg.devices[b].lastSeenAt ?? 0))
  for (const id of orphans.slice(0, ids.length - MAX_DEVICES)) delete reg.devices[id]
}

/**
 * Apply a change and store it, revision-guarded. On a `409 stale_revision` (another device wrote first) re-read the
 * server's current register, **re-apply the same change on top of it**, and retry.
 *
 * This is where the register's correctness lives, and the rule is not the pin store's. A union-merge would
 * ordinarily resurrect a removed device — deletion here is *real*. It does not, because **every removal in this
 * register is derived, never a user's intent**: the server's family list is the authority, and a client that
 * prunes is only recomputing what the server already decided. A resurrected row names nothing and the next
 * reconcile removes it again.
 *
 * That safety holds only under one discipline, and `apply` callers must honour it:
 *
 *   - A removal whose truth is **external** (the server's family list or its served key material, snapshotted
 *     when it was read) is applied as a **frozen id-delta** — "remove exactly these ids". Never as "keep only
 *     what I saw": a family or a wrap created by another device *between our read and our write* is absent from
 *     our list without ever having been dropped, and the second formulation deletes it.
 *   - A removal whose truth is **internal** (the register's own contents, i.e. eviction) is **recomputed on the
 *     merged map**. That is why [evict] is called here, after `apply`, and not inside any caller.
 *
 * A **user-intended** removal — ADR 0058's "cut this device off completely" — is safe under the same rule only
 * because the intent is executed against the server first: the DELETE on the wrap endpoint is what makes it
 * true, and the join row's disappearance is *derived* from the next read of key material. So a wrap row is never
 * pruned from a DELETE this client merely issued (that would make the removal internal again, and would destroy
 * the handle a half-succeeded escalation is retried from) — only from [reconcileWithSessions]'s frozen delta.
 *
 * There is deliberately no manual "forget this entry": that would be the one removal with *no* server act behind
 * it, which a union-merge resurrects from any concurrent device and nothing ever heals. Adding it needs
 * tombstones.
 */
async function mutateAndSave(base: OpenedRegister, apply: (reg: RegisterPlain) => void): Promise<void> {
  let current = base
  for (let attempt = 0; ; attempt++) {
    const next: RegisterPlain = {
      devices: { ...current.devices },
      families: { ...current.families },
      wraps: { ...current.wraps },
      introduced: { ...current.introduced },
    }
    apply(next)
    evict(next) // internal truth ⇒ recomputed on the merged map, every attempt
    const mk = masterKey()
    if (!mk) throw new Error('device register requires an unlocked vault')
    try {
      const blob = sealRegister(mk, next, current.revision + 1)
      // Over the contract's bound only devices in use are left (evict took every orphan it could): no write.
      if (blob.length > MAX_BLOB_CHARS) throw new Error('device_register_full')
      await withRefresh(() =>
        accountDeviceRegisterApi().putDeviceRegister({ deviceRegisterUpdate: { blob, revision: current.revision } }),
      )
      await raiseMarks(mk, { register: current.revision + 1 })
      return
    } catch (e) {
      if (attempt + 1 < MAX_WRITE_ATTEMPTS && (await isStaleRevision(e))) {
        current = await loadRegister() // re-base on the server's current register, then re-apply + retry
        continue
      }
      throw e
    } finally {
      mk.fill(0)
    }
  }
}

/**
 * The register as one whole document (`trustMarks.ts` § `AccountDocumentStore`) — the pin store's sibling
 * (`identityPins.ts` § `pinStoreDocument`), for the same two operations: key rotation re-seals it under the new
 * Master Key inside its own request (mid-rotation the vault still holds the old key, so [mutateAndSave] would seal
 * under the one being retired), and the user's reset writes its `empty()` when this device refuses the register.
 *
 * On the rotation the contents cross unchanged, including the wrap join rows. That looks wrong for a moment and
 * is right: the rotation deletes every device wrap server-side, so those rows are already stale — and pruning
 * them **there** would be an internal removal (the rule above forbids it), where the honest path is the next
 * [reconcileWithSessions], whose frozen delta against the server's served wrap list removes them as derived
 * truth.
 */
export const registerDocument: AccountDocumentStore<RegisterPlain> = {
  document: 'register',
  fetch: async () => servedDocument(await withRefresh(() => accountDeviceRegisterApi().getDeviceRegister())),
  open: openRegister,
  seal: (mk, value, storedRevision) => ({ blob: sealRegister(mk, value, storedRevision) }),
  empty,
  write: async (deviceRegisterUpdate) => {
    await withRefresh(() => accountDeviceRegisterApi().putDeviceRegister({ deviceRegisterUpdate }))
  },
}

/**
 * Everything the sessions view reads out of the register, against the two **server-authoritative** lists it is
 * holding — the live families and the served wrap ids. The register annotates those lists; it never replaces
 * them, so anything it does not know still renders and is still revocable (§E4).
 *
 * `servedWrapIds` is `null` when the caller does **not** hold the authoritative wrap list (the key-material
 * fetch failed, or the panel is locked). That is emphatically not the same as "the server serves no wraps": with
 * `null` no wrap is claimed to exist and no escalation is offered, whereas an empty array would say "the server
 * serves none", which is a fact only a successful fetch can assert.
 *
 * **`thisDeviceId` is excluded from both wrap-bearing results on purpose.** Every action they feed reaches into
 * *another* device; the local equivalent is untrust/forget on the device panel, which also drops the local key.
 * Offering the remote-only half here would leave this browser holding a local record whose wrap is gone — a
 * state uc.account.trust-device E1 tolerates after an operator withholds a wrap, but that we must not create on
 * purpose.
 */
export async function readRegisterView(
  liveFamilyIds: ReadonlyArray<string>,
  servedWrapIds: ReadonlyArray<string> | null,
  thisDeviceId: string,
): Promise<RegisterView> {
  const reg = await loadRegister()
  const live = new Set(liveFamilyIds)
  const served = servedWrapIds === null ? null : new Set(servedWrapIds)

  const names: Record<string, string> = {}
  for (const [familyId, deviceId] of Object.entries(reg.families)) {
    const entry = reg.devices[deviceId]
    if (entry) names[familyId] = entry.label
  }

  // deviceId → its served wrap ids. One convenience wrap per device is the rule (ADR 0005 §9), but a row a
  // reconcile has not caught up with yet makes this a list rather than a value — and "remove this device's saved
  // key" means all of them, not an arbitrary one.
  const servedWrapsOfDevice: Record<string, string[]> = {}
  if (served) {
    for (const [wrapId, deviceId] of Object.entries(reg.wraps)) {
      if (!served.has(wrapId) || deviceId === thisDeviceId || !reg.devices[deviceId]) continue
      ;(servedWrapsOfDevice[deviceId] ??= []).push(wrapId)
    }
  }

  const wrapsOfFamily: Record<string, ReadonlyArray<string>> = {}
  const devicesWithLiveFamily = new Set<string>()
  for (const [familyId, deviceId] of Object.entries(reg.families)) {
    if (!live.has(familyId)) continue
    devicesWithLiveFamily.add(deviceId)
    const wrapIds = servedWrapsOfDevice[deviceId]
    if (wrapIds?.length) wrapsOfFamily[familyId] = wrapIds
  }

  const savedKeyDevices = Object.entries(servedWrapsOfDevice)
    .filter(([deviceId]) => !devicesWithLiveFamily.has(deviceId))
    .map(([deviceId, wrapIds]) => ({ deviceId, label: reg.devices[deviceId].label, wrapIds }))

  return { names, wrapsOfFamily, savedKeyDevices }
}

/**
 * Write moment 1 — record this device, the family this login created, and the convenience wrap this device
 * currently holds according to its **local** trust/remember record. Purely **additive**, so a union-merge is
 * trivially correct and a concurrent device's entry always survives.
 *
 * Note it runs after the **unlock**, not the login: the blob is Master-Key-sealed and at login there is no Master
 * Key. An existing label is preserved — a rename must not be undone by the next sign-in.
 *
 * Re-asserting the wrap row from local state on every unlock is what makes the join **self-healing**: a row lost
 * to a prune, a failed write, or an operator that briefly withheld the wrap comes back without anyone noticing
 * it was gone. It is also why the id must come from the local record and never from the register — the register
 * is on no unlock path, in either direction.
 */
export async function rememberThisDevice(
  thisDeviceId: string,
  fallbackLabel: string,
  familyId: string | null,
  wrapId: string | null,
  now: number = Date.now(),
): Promise<void> {
  const base = await loadRegister()
  await mutateAndSave(base, (reg) => {
    const prior = reg.devices[thisDeviceId]
    reg.devices[thisDeviceId] = { label: prior?.label ?? fallbackLabel, lastSeenAt: now }
    if (familyId) reg.families[familyId] = thisDeviceId
    if (wrapId) reg.wraps[wrapId] = thisDeviceId
  })
}

/**
 * Write moment 2 — right after enrolling a convenience wrap, the **only** moment the new wrap id exists
 * anywhere. Every enrolment mints a fresh id (ADR 0005 §9), so without this write the register trails a session
 * behind and the device that most needs naming — one signed into exactly once, on someone else's machine — is
 * the one it could not name.
 *
 * The device entry is upserted alongside because write moment 1 is fire-and-forget: this can land first, and a
 * wrap row pointing at a device with no entry is an unresolvable join. Purely additive, like moment 1.
 */
export async function rememberThisDeviceWrap(
  thisDeviceId: string,
  fallbackLabel: string,
  wrapId: string,
  now: number = Date.now(),
): Promise<void> {
  const base = await loadRegister()
  await mutateAndSave(base, (reg) => {
    const prior = reg.devices[thisDeviceId]
    reg.devices[thisDeviceId] = { label: prior?.label ?? fallbackLabel, lastSeenAt: now }
    reg.wraps[wrapId] = thisDeviceId
  })
}

/**
 * Write moment 3 — reconcile against the two authoritative lists the sessions view is holding.
 *
 * `liveFamilyIds` and `servedWrapIds` are the server's answers, so both prunes are **external truth** and are
 * frozen into explicit id-deltas *before* any retry can re-base. `currentFamilyId` covers the path where write
 * moment 1 could not name the family (a cold boot restore, where no login happened in this page load and the
 * client never learned its own family id): the server's own current-marker supplies it here.
 *
 * `servedWrapIds === null` means "I do not hold the wrap list" (the fetch failed) — then no wrap row is pruned
 * at all. An empty array is the opposite claim, and only a successful fetch may make it.
 *
 * Returns whether anything was written, so callers can skip a needless re-read.
 */
export async function reconcileWithSessions(
  liveFamilyIds: ReadonlyArray<string>,
  servedWrapIds: ReadonlyArray<string> | null,
  thisDeviceId: string,
  fallbackLabel: string,
  currentFamilyId: string | null,
  now: number = Date.now(),
): Promise<boolean> {
  const base = await loadRegister()
  const live = new Set(liveFamilyIds)

  // FROZEN id-deltas: exactly the ids this client saw and the server did not list. Computed once, from the
  // pre-merge map, and applied verbatim on every retry — so a family or a wrap another device created after our
  // read is not in either set and therefore survives.
  const doomedFamilies = Object.keys(base.families).filter((id) => !live.has(id))
  const doomedWraps =
    servedWrapIds === null
      ? []
      : (() => {
          const served = new Set(servedWrapIds)
          return Object.keys(base.wraps).filter((id) => !served.has(id))
        })()

  const needsCurrent = currentFamilyId !== null && base.families[currentFamilyId] !== thisDeviceId
  const needsDevice = !base.devices[thisDeviceId]
  if (doomedFamilies.length === 0 && doomedWraps.length === 0 && !needsCurrent && !needsDevice) return false

  await mutateAndSave(base, (reg) => {
    for (const id of doomedFamilies) delete reg.families[id]
    for (const id of doomedWraps) delete reg.wraps[id]
    if (needsDevice || needsCurrent) {
      const prior = reg.devices[thisDeviceId]
      reg.devices[thisDeviceId] = { label: prior?.label ?? fallbackLabel, lastSeenAt: now }
    }
    if (currentFamilyId) reg.families[currentFamilyId] = thisDeviceId
  })
  return true
}

/**
 * Rename the device a family belongs to. A device is one-to-many with its sessions, so this reaches every session
 * of that device at once — the UI copy must say so.
 *
 * Last write wins on a conflict: a rename is a deliberate act, and whoever renamed last meant it. Renaming a
 * family the register cannot name is a no-op, not an error — there is no device to rename.
 */
export async function renameDeviceOfFamily(familyId: string, label: string): Promise<void> {
  const base = await loadRegister()
  const target = base.families[familyId]
  if (!target) return
  await mutateAndSave(base, (reg) => {
    const prior = reg.devices[target]
    if (prior) reg.devices[target] = { ...prior, label }
  })
}

/** What the person was introduced to on any device of the account (uc.account.welcome). Rejects when the register cannot
 *  be read or is refused: the caller then introduces nothing, rather than again. */
export async function readIntroduced(): Promise<ReadonlySet<string>> {
  return new Set(Object.keys((await loadRegister()).introduced))
}

/** Record that the person has now seen `what`. Purely additive; the first time it was seen stands. */
export async function markIntroduced(what: readonly string[], now: number = Date.now()): Promise<void> {
  const base = await loadRegister()
  if (what.every((w) => w in base.introduced)) return
  await mutateAndSave(base, (reg) => {
    for (const w of what) reg.introduced[w] ??= now
  })
}
