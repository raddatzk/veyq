<script setup lang="ts">
import { resealingScopes } from './scopeRekey'
// uc.spaces.add-member (web, cr-0077) — the "Members" rubric of the tenant settings. Lists the active tenant's
// members (name/email + role) and, for the tenant OWNER, opens the invite dialog (a link or a mail, ADR 0129). Markup + classes mirror the
// create-tenant admin panel (settings-section-header + veyq-list-row + veyq-badge). Operator-blind: only operational
// metadata is shown — pubkeys/roles, never a key. Every listed member holds the tenant's key from its join on (ADR 0111:
// an invitee grants itself at accept). Inviting is owner-only (the backend 403s otherwise); the directory is any
// key-holder's.
import { computed, onBeforeUnmount, ref, useId, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRouter } from 'vue-router'
import VeyqButton from '../../shared/ui/VeyqButton.vue'
import VeyqMessage from '../../shared/ui/VeyqMessage.vue'
import VeyqIcon from '../../shared/ui/VeyqIcon.vue'
import VeyqInput from '../../shared/ui/VeyqInput.vue'
import { NOT_A_LOGIN } from '../../shared/ui/notALogin'
import { INVITE_LABEL_MAX_LENGTH } from './inviteLabel'
import InviteMemberDialog from './InviteMemberDialog.vue'
import InviteLinkResult from './InviteLinkResult.vue'
import VeyqDialog from '../../shared/ui/VeyqDialog.vue'
import SpaceIconDialog from './SpaceIconDialog.vue'
import TenantAvatar from '../../shared/ui/TenantAvatar.vue'
import PersonAvatar from '../../core/people/PersonAvatar.vue'
import { syncAvatars } from '../../core/people/avatarCache'
import {
  listMemberInvites,
  listScopeMembers,
  reissueMemberInvite,
  reissueMemberInviteLink,
  rekeySpace,
  removeTenantMember,
  leaveSpace,
  revokeMemberInvite,
  setTenantMemberRole,
  SetTenantMemberRoleRequestRoleEnum,
  memberError,
  openMemberInviteLabels,
  prepareInviteCode,
  setMemberInviteLabel,
  type InvitePhase,
  type MemberInviteLinkResult,
  type PendingMemberInvite,
  type ScopeMember,
} from './members'
import { listMyTenants, setSpaceIcon, clearSpaceIcon, openMyTenantIcon, revokeScopeShares, scopeLifecycle } from './scopes'
import { formatInviteCode } from '@veyq/crypto/invite'
import { bumpSpaceIcon } from './spaceIconSignal'
import { activeSpace, activeEpochKeys, refreshActiveScope } from '../../app/activeSpace'
import { rekeyScope, rekeyingCause } from '../../core/node/rekey/rekeyScope'
import { copyScopeKey, zeroScopeKey } from './epochs'
import { ScopeKind } from '../../api/generated/scopes'
import { openMemberName, type MemberName } from '../account/profile/profile'
import { isUnauthorized, isCodedError, HttpStatus } from '../../shared/httpError'
import { useMemberDirectory } from './useMemberDirectory'
import { useObjectUrl } from '../../shared/state/useObjectUrls'
import { useToast } from '../../shared/state/useToast'
import { useConfirm } from '../../shared/state/useConfirm'
import MemberTrustBadge from './MemberTrustBadge.vue'
import TrustResetLink from '../account/trustReset/TrustResetLink.vue'
import CompromiseRotationNotice from './CompromiseRotationNotice.vue'
import type { CompromiseRotation } from '../../api/generated/scopes'

const { t, locale } = useI18n()
const router = useRouter()
const toast = useToast()
const { ask, askWithOptions } = useConfirm()

// Locally-decrypted real names (first+last) keyed by userId — the sealed blob opened with K_tenant on-device.
const names = ref<Record<string, MemberName | null>>({})
const pendingInvites = ref<PendingMemberInvite[]>([])
// The link invites' private labels this client opened (ADR 0129 decision 7), by invite id; one that does not open is no
// entry, and its row says "Link invitation" (uc.spaces.manage-member-invites E2).
const inviteLabels = ref(new Map<string, string>())
// The label being edited: its invite, the draft, and the write in flight.
const labelEditing = ref<PendingMemberInvite | null>(null)
const labelDraft = ref('')
const labelSaving = ref(false)
const labelError = ref('')
const labelInputId = useId()
const actionError = ref('')
const inviteOpen = ref(false)

// The tenant identity header (uc.spaces.set-space-icon): the tenant's name + its avatar (the decrypted icon, or the
// initial), and — for the owner — set/replace/remove. The name is server-visible plaintext; the icon is sealed and
// opened on-device against the caller's own grant. Mirrors GroupMembersPanel's owner-gated `group-name-header`.
const tenantName = ref('')
/** Owner rows only: a compromise rotation queued on the tenant root that needs an owner
 *  (uc.spaces.complete-queued-rotation E2/E8), from the switcher's own row of this tenant. */
const stuckRotation = ref<CompromiseRotation | null>(null)
/** Owner-only: the tenant's last rotation is still fitting the new lock (ADR 0109). */
const rekeying = ref(false)
/** Owner-only: what re-keys is only what lies below closed links (ADR 0114) — the hint then names the link, not the space. */
const closeRekeying = ref(false)
// this device is re-sealing the space's scope-level rows for a rotation it runs (ADR 0115 decision 2)
const resealing = computed(() => { const id = activeSpace.scopeId; return id !== null && id !== undefined && resealingScopes.has(id) })
const tenantIcon = useObjectUrl() // an owned object URL for the decrypted icon (revoked on replace/unmount)
const iconDialogOpen = ref(false)
const iconBusy = ref(false)
const iconError = ref('')

// A re-issue mails the fresh secret to the invitee and returns none (ADR 0055 §2) — so there is no link to show
// and nothing for the owner to hand on. What stays is the confirmation of which address it went to.
const reissuedTo = ref('')
// The new invite's code, shown once beside the confirmation: the owner passes it on themselves (ADR 0111 decision 1).
const reissuedCode = ref('')
// The re-issue running now (one at a time: every re-issue button is disabled meanwhile, so a double click sends nothing
// twice) and the phase its row's status line names - securing on this device, then sending by email (inbox #630).
const reissuing = ref<string | null>(null)
const reissuePhase = ref<InvitePhase | null>(null)
// A link invite's re-issue (ADR 0129 decision 2): the new link, shown once in the dialog the invite dialog's result is
// drawn in (`InviteLinkResult`) — the server has its token alone.
const reissuedLink = ref<MemberInviteLinkResult | null>(null)
const reissuedLinkOpen = computed({
  get: () => reissuedLink.value !== null,
  set: (open) => { if (!open) reissuedLink.value = null },
})

/** A pending invite's expiry, as its row names it. */
const expiryFormat = computed(() => new Intl.DateTimeFormat(locale.value === 'de' ? 'de-DE' : 'en-US', { dateStyle: 'medium', timeStyle: 'short' }))

const inTenant = computed(() => activeSpace.kind === ScopeKind.Tenant && activeSpace.scopeId !== null)

// Shared directory core (members/trust/review/isOwner/load, cr-0156). The load body is Tenant-specific: fetch
// the roster, decrypt each real name with K_tenant (operator-blind, on-device), then read the owner-only invite
// list — and resolve ownership from the tenant role.
const { members, isOwner, trust, trustRefusal, loading, loadError, reload, on401 } =
  useMemberDirectory(async () => {
    if (!inTenant.value || !activeSpace.scopeId || !activeSpace.tenantId) throw new Error('no-active-tenant')
    const rows = await listScopeMembers(activeSpace.scopeId)
    // A member who set no name has no sealed name → null (the row shows only the @username).
    // Each name is bound to (this tenant scope, that member) — the scope we addressed and the row's member id — so a
    // server that moves one member's sealed name onto another's row shows no name there, not the wrong one. A name opens
    // through its value key, whose wrap is under the tenant's one key: every rotation re-wraps it (ADR 0115).
    const epochs = activeEpochKeys()
    const scopeId = activeSpace.scopeId
    names.value = epochs
      ? Object.fromEntries(rows.map((m) => [m.userId, openMemberName(epochs, { scopeId, userId: m.userId }, m.sealedName, m.wrappedNameValueKey) ?? null]))
      : {}
    // The members' pictures follow the roster (ADR 0084): the version integers it carries decide what is fetched. Not awaited -
    // the rows draw their letters at once; the keys' copy is zeroed when the fetches settle.
    if (epochs) {
      const copy = copyScopeKey(epochs)
      void syncAvatars({ tenantId: activeSpace.tenantId, scopeId, epochs: copy }, rows).finally(() => zeroScopeKey(copy))
    }
    const mine = (await listMyTenants()).find((tn) => tn.tenantId === activeSpace.tenantId)
    const owner = mine?.role === 'OWNER'
    // The identity header: the tenant name (plaintext) + its icon opened on-device against our own grant (null when
    // unset / unopenable → the initial shows). Every member reads it, not just the owner.
    tenantName.value = mine?.name ?? ''
    stuckRotation.value = mine?.compromiseRotation ?? null
    rekeying.value = owner && activeSpace.scopeId ? ((await scopeLifecycle(activeSpace.scopeId).catch(() => null))?.rekeying ?? false) : false
    // Only closed links re-keying claims their subtrees, not the space (ADR 0114 decision 9); unknown reads as a rotation's.
    closeRekeying.value = rekeying.value && activeSpace.scopeId
      ? (await rekeyingCause(activeSpace.scopeId).catch(() => 'rotation')) === 'close'
      : false
    const iconBytes = mine ? await openMyTenantIcon(mine) : null
    if (iconBytes) tenantIcon.set(new Blob([iconBytes as BlobPart], { type: 'image/webp' }))
    else tenantIcon.clear()
    // Only the owner may read the pending-invite list (the backend 403s any non-owner).
    pendingInvites.value = owner ? await listMemberInvites(activeSpace.tenantId) : []
    // A label that cannot be opened leaves its row named "Link invitation", never the panel unloaded.
    inviteLabels.value = owner
      ? await openMemberInviteLabels(activeSpace.tenantId, pendingInvites.value).catch(() => new Map<string, string>())
      : new Map<string, string>()
    return { rows, isOwner: owner }
  })

// The next re-issue's code, its link key's Argon2id already deriving (`prepareInviteCode`, inbox #566/#630): a re-issue
// has no typing time to hide the derivation in, so it starts as the owner sees a pending invite, and the click finds it
// done. One at a time and single-use - a re-issue takes it, a failed one zeroes what it derived and arms the next; an
// unused one is zeroed when the list goes or the panel closes. The cost is one derivation (about 0.85 s in the Argon2
// worker) per visit to a non-empty list.
let prepared: ReturnType<typeof prepareInviteCode> | null = null
function armReissue(): void {
  if (!prepared && isOwner.value && pendingInvites.value.length > 0) prepared = prepareInviteCode()
}
function dropPrepared(): void {
  prepared?.ahead.discard()
  prepared = null
}
watch(() => isOwner.value && pendingInvites.value.length > 0, (shown) => (shown ? armReissue() : dropPrepared()), { immediate: true })
onBeforeUnmount(dropPrepared)

/** The member's decrypted "First Last", or '' when none is sealed / unreadable. */
function fullName(userId: string): string {
  const n = names.value[userId]
  return n ? `${n.firstName} ${n.lastName}`.trim() : ''
}

async function onInvited(way: 'link' | 'mail') {
  // A link is handed over by the owner, so nothing was sent yet: its result view says what to do.
  if (way === 'mail') toast.success(t('members.inviteSent'))
  await reload()
}

// Set/replace the tenant icon: the dialog baked + encoded the bytes; here we seal + POST (retry-once-on-stale is in
// setSpaceIcon), then refresh the header and signal the always-mounted sidebar to re-decrypt (bumpSpaceIcon).
async function onIconSave(bytes: Uint8Array) {
  if (!activeSpace.scopeId) return
  iconBusy.value = true
  iconError.value = ''
  try {
    await setSpaceIcon(activeSpace.scopeId, bytes)
    iconDialogOpen.value = false
    bumpSpaceIcon()
    await reload()
    toast.success(t('spaceIcon.saved'))
  } catch (e) {
    on401(e)
    if (!isUnauthorized(e)) iconError.value = (await isCodedError(e, HttpStatus.conflict, 'stale_epoch')) ? t('spaceIcon.stale') : t('spaceIcon.failed')
  } finally {
    iconBusy.value = false
  }
}

async function removeIcon() {
  if (!activeSpace.scopeId) return
  const accepted = await ask({
    header: t('spaceIcon.removeConfirmTitle'),
    message: t('spaceIcon.removeConfirm'),
    acceptLabel: t('spaceIcon.remove'),
    acceptIcon: 'trash',
  })
  if (!accepted) return
  iconBusy.value = true
  iconError.value = ''
  try {
    await clearSpaceIcon(activeSpace.scopeId)
    bumpSpaceIcon()
    await reload()
    toast.success(t('spaceIcon.removed'))
  } catch (e) {
    on401(e)
    if (!isUnauthorized(e)) iconError.value = t('spaceIcon.failed')
  } finally {
    iconBusy.value = false
  }
}

function editLabel(invite: PendingMemberInvite) {
  labelEditing.value = invite
  labelDraft.value = inviteLabels.value.get(invite.inviteId) ?? ''
  labelError.value = ''
}

/** Seal and save the draft as the edited link invite's label, or clear it when the draft is empty. */
async function saveLabel() {
  const invite = labelEditing.value
  if (!invite || labelSaving.value) return
  labelSaving.value = true
  labelError.value = ''
  try {
    await setMemberInviteLabel(activeSpace.tenantId!, invite.inviteId, labelDraft.value)
    labelEditing.value = null
    await reload()
  } catch (e) {
    on401(e)
    if (!isUnauthorized(e)) labelError.value = t('members.labelFailed')
  } finally {
    labelSaving.value = false
  }
}

async function reissue(invite: PendingMemberInvite) {
  if (reissuing.value) return // one at a time: the buttons are disabled, and a click that slips through sends nothing
  reissuing.value = invite.inviteId
  actionError.value = ''
  reissuedTo.value = ''
  reissuedCode.value = ''
  // A re-issue is a new invite (ADR 0111): a new key, link and code — the old code opens nothing any more. Its code is the
  // one prepared ahead, its link key derived or deriving; this re-issue owns it now.
  const secret = prepared ?? prepareInviteCode()
  prepared = null
  try {
    const onPhase = (p: InvitePhase) => (reissuePhase.value = p)
    if (invite.email === undefined) {
      // A link invite (ADR 0129 decision 2): a new link in its place, shown once - the old one opens nothing any more.
      // Its label, as this client opened it, is sealed anew for the new invite (ADR 0129 decision 7).
      reissuedLink.value = await reissueMemberInviteLink(
        activeSpace.tenantId!, invite.inviteId, secret, onPhase, inviteLabels.value.get(invite.inviteId) ?? null,
      )
      toast.success(t('members.linkReissued'))
    } else {
      await reissueMemberInvite(activeSpace.tenantId!, invite.inviteId, invite.email, secret, onPhase)
      reissuedCode.value = formatInviteCode(secret.code)
      reissuedTo.value = invite.email
      toast.success(t('members.inviteSentTo', { email: invite.email }))
    }
    await reload()
  } catch (e) {
    secret.ahead.discard() // a failed re-issue's derivation is zeroed; its code is never reused
    on401(e)
    if (!isUnauthorized(e)) {
      actionError.value = (await isCodedError(e, HttpStatus.tooManyRequests, 'rate_limited'))
        ? t('members.inviteRateLimited')
        : (await isCodedError(e, HttpStatus.serviceUnavailable, 'mail_unavailable'))
            ? t('members.mailUnavailable')
            : (await isCodedError(e, HttpStatus.serviceUnavailable, 'mail_send_failed'))
                ? t('members.mailSendFailed')
                : t('members.actionFailed')
    }
  } finally {
    reissuing.value = null
    reissuePhase.value = null
    armReissue() // the next re-issue's code, while invites are still pending
  }
}

// Remove a member from the tenant (uc.spaces.remove-tenant-member, cr-0091) — owner-only, behind the confirmation
// dialog. The server runs the whole cascade; here we just fire it and refresh the directory (the ex-member drops
// out). Not offered on OWNER rows (owners are managed via co-ownership, not removed from the roster here). The
// dialog's two opt-ins, unchecked by default: turn off every link of the space in the same act (ADR 0075 point 5), and
// give the space a new lock after it (ADR 0025 § 2). LOAD-BEARING ORDER: the removal first, the rotation only once it
// landed — so the rotation's member set is one the member is no longer in, and never wraps to them.
async function remove(member: ScopeMember) {
  const answer = await askWithOptions({
    header: t('members.removeConfirmTitle'),
    message: t('members.removeConfirm'),
    acceptLabel: t('members.remove'),
    acceptIcon: 'user-minus',
    options: [
      { label: t('members.removeRevokeLinks'), hint: t('members.removeRevokeLinksHint') },
      { label: t('spaceLock.removeOption'), hint: t('spaceLock.removeOptionHint') },
    ],
  })
  if (!answer) return
  const [revokeLinks, alsoLock] = answer.options
  actionError.value = ''
  reissuedTo.value = ''
  try {
    await removeTenantMember(activeSpace.tenantId!, member.userId, revokeLinks)
    toast.success(t('members.removed'))
  } catch (e) {
    on401(e)
    if (!isUnauthorized(e)) actionError.value = t('members.actionFailed')
    return
  }
  if (alsoLock) await giveNewLock(member.userId)
  await reload()
}

// Give the space a new lock (ADR 0025 § 2) — owner-only, from the standalone action or after a removal. The rotation is
// the one every rotation is (`rekeySpace` → `commitRotation`): the next epoch minted here, every member this device
// anchors re-granted, the rest declared pending. Then, as after a group removal, the nodes are re-keyed on this device
// right away (ADR 0109); one that stops leaves the space re-keying — the hint below says so — and any member's worker
// resumes it. `excluding` is the member a removal just took out. Answers whether the new epoch landed.
const lockBusy = ref(false)
async function giveNewLock(excluding?: string): Promise<boolean> {
  const scopeId = activeSpace.scopeId
  if (!scopeId) return false
  lockBusy.value = true
  try {
    try {
      await rekeySpace(scopeId, excluding)
    } catch (e) {
      on401(e)
      if (!isUnauthorized(e)) actionError.value = excluding ? t('spaceLock.removedNotRekeyed') : t('spaceLock.failed')
      return false
    }
    // The always-mounted sidebar re-reads its tenant rows: the switcher's "Needs a new lock" mark (a `departed` row,
    // uc.spaces.leave-space A4) is gone once the rotation committed, not only after a reload.
    bumpSpaceIcon()
    const { done } = await rekeyScope(scopeId).catch(() => ({ done: false }))
    if (activeSpace.scopeId === scopeId) await refreshActiveScope()
    if (done) toast.success(t('spaceLock.done'))
    return true
  } finally {
    lockBusy.value = false
  }
}

async function newLock() {
  const accepted = await ask({
    header: t('spaceLock.confirmTitle'),
    message: t('spaceLock.confirm'),
    acceptLabel: t('spaceLock.action'),
    acceptIcon: 'lock',
  })
  if (!accepted) return
  actionError.value = ''
  if (await giveNewLock()) await reload()
}

// Leave this space yourself (uc.spaces.leave-space, ADR 0014 § 8) — every member, an owner who has a co-owner included.
// The server cuts the caller as an owner's removal would; the confirmation says the account stays. The last owner is
// told to hand on first instead of being offered the button (the server refuses them too, `409 last_owner`). Landing:
// the shared Home of this domain is no longer theirs, so the member lands on their own personal Home here — read-only
// for the grace window, as a removed member finds it; the sidebar re-reads its lists (the groups the leave cut go).
const leaving = ref(false)
const leaveError = ref('')
const lastOwner = computed(() => isOwner.value && members.value.filter((m) => m.role === 'OWNER').length <= 1)
async function leave() {
  const scopeId = activeSpace.scopeId
  if (!scopeId) return
  const accepted = await ask({
    header: t('leave.confirmTitle'),
    message: t('leave.confirmTenant'),
    acceptLabel: t('leave.action'),
    acceptIcon: 'sign-out',
  })
  if (!accepted) return
  leaveError.value = ''
  leaving.value = true
  try {
    await leaveSpace(scopeId)
  } catch (e) {
    on401(e)
    if (isUnauthorized(e)) return
    const { code } = await memberError(e)
    leaveError.value = code === 'last_owner' ? t('leave.lastOwner') : t('leave.failed')
    return
  } finally {
    leaving.value = false
  }
  toast.success(t('leave.left'))
  bumpSpaceIcon()
  await router.replace({ name: 'home', hash: '#~me' })
}

// Make a member an owner, or an owner a member again (ADR 0101 decision 9) — owner-only, mirroring GroupMembersPanel's
// promote/demote one scope-kind up. A pure role change, no key moves; the last-owner guard is the server's (`409
// last_owner`), and the directory reloads to show the new role. Stepping back yourself takes this panel's owner
// actions away with the reload — what the role says.
const roleBusy = ref<string | null>(null)
async function changeRole(member: ScopeMember, role: SetTenantMemberRoleRequestRoleEnum) {
  if (!activeSpace.tenantId) return
  actionError.value = ''
  reissuedTo.value = ''
  roleBusy.value = member.userId
  try {
    await setTenantMemberRole(activeSpace.tenantId, member.userId, role)
    toast.success(role === SetTenantMemberRoleRequestRoleEnum.Owner ? t('members.promoted') : t('members.demoted'))
    await reload()
  } catch (e) {
    on401(e)
    if (isUnauthorized(e)) return
    const { code } = await memberError(e)
    actionError.value = code === 'last_owner' ? t('members.lastOwner') : t('members.roleChangeFailed')
  } finally {
    roleBusy.value = null
  }
}

// Turn off every link of the space (ADR 0075 point 5) — owner-only, behind the confirmation dialog. Each link then
// comes back only as a new one its owner renews; the toast names how many went off.
const revokingLinks = ref(false)
async function revokeAllLinks() {
  const accepted = await ask({
    header: t('spaceLinks.revokeAll'),
    message: t('spaceLinks.revokeAllConfirm'),
    acceptLabel: t('spaceLinks.revokeAll'),
    acceptIcon: 'link',
  })
  if (!accepted || !activeSpace.scopeId) return
  actionError.value = ''
  revokingLinks.value = true
  try {
    const revoked = await revokeScopeShares(activeSpace.scopeId)
    toast.success(t('spaceLinks.revokedAll', { count: revoked }, revoked))
  } catch (e) {
    on401(e)
    if (!isUnauthorized(e)) actionError.value = t('spaceLinks.revokeAllFailed')
  } finally {
    revokingLinks.value = false
  }
}

async function revoke(invite: PendingMemberInvite) {
  const accepted = await ask({
    header: t('members.revokeConfirmTitle'),
    message: t('members.revokeConfirm'),
    acceptLabel: t('members.revoke'),
    acceptIcon: 'trash',
  })
  if (!accepted) return
  actionError.value = ''
  reissuedTo.value = ''
  try {
    await revokeMemberInvite(activeSpace.tenantId!, invite.inviteId)
    toast.success(t('members.inviteRevoked'))
    await reload()
  } catch (e) {
    on401(e)
    if (!isUnauthorized(e)) actionError.value = t('members.actionFailed')
  }
}
</script>

<template>
  <section class="veyq-surface settings-panel">
    <section class="settings-form">
      <!-- The tenant identity (uc.spaces.set-space-icon): its avatar + name; owner-only set/replace/remove icon.
           Mirrors GroupMembersPanel's owner-gated `group-name-header`, one scope-kind up (a tenant has no rename —
           its name is server-visible metadata, so only the icon is editable here). -->
      <div class="tenant-identity-header">
        <TenantAvatar :name="tenantName" :icon="tenantIcon.url.value ?? undefined" />
        <h1 class="tenant-identity-name">{{ tenantName }}</h1>
        <div v-if="isOwner" class="tenant-identity-actions">
          <VeyqButton
            :label="tenantIcon.url.value ? t('spaceIcon.change') : t('spaceIcon.add')"
            icon="image"
            appearance="text"
            size="small"
            :disabled="iconBusy"
            @click="iconDialogOpen = true"
          />
          <VeyqButton
            v-if="tenantIcon.url.value"
            :label="t('spaceIcon.remove')"
            icon="trash"
            appearance="text"
            variant="danger"
            size="small"
            :disabled="iconBusy"
            @click="removeIcon"
          />
        </div>
      </div>
      <VeyqMessage v-if="iconError" tone="error">{{ iconError }}</VeyqMessage>
      <CompromiseRotationNotice
        v-if="isOwner && activeSpace.scopeId"
        :scope-id="activeSpace.scopeId"
        :state="stuckRotation"
        @requeued="stuckRotation = $event"
        @new-lock="newLock"
      />
      <!-- the scope-level rows are sealed again under the new key before the rotation commits (ADR 0115 decision 2) -->
      <VeyqMessage v-if="resealing" tone="info">{{ t('spaceLock.resealing') }}</VeyqMessage>
      <VeyqMessage v-else-if="isOwner && rekeying" tone="info">{{ closeRekeying ? t('words.share_closed_rekeying') : t('rotation.statusHint.rekeying') }}</VeyqMessage>

      <div class="settings-section-header">
        <div>
          <h2>{{ t('members.title') }}</h2>
          <p>{{ t('members.sub') }}</p>
        </div>
        <VeyqButton
          v-if="isOwner"
          :label="t('members.invite')"
          icon="user-plus"
          size="small"
          @click="inviteOpen = true"
        />
      </div>

      <VeyqMessage v-if="actionError" tone="error">{{ actionError }}</VeyqMessage>
      <!-- This device refused its own pin store (ADR 0028 Decision 7): no wrap to a foreign key until it reads. -->
      <VeyqMessage v-if="trustRefusal" tone="warn">
        {{ t(trustRefusal) }}
        <TrustResetLink />
      </VeyqMessage>

      <!-- A re-issue has no link to surface: the fresh link went to the invitee (ADR 0055 §2). What the owner passes on
           is the new code, shown here once (ADR 0111 decision 1). Dismissible. -->
      <div v-if="reissuedTo" class="reissue-link">
        <div class="reissue-link-head">
          <p class="settings-muted">{{ t('members.inviteSentTo', { email: reissuedTo }) }}</p>
          <VeyqButton
            icon="times"
            variant="secondary"
            appearance="outlined"
            size="small"
            :aria-label="t('common.done')"
            :title="t('common.done')"
            @click="reissuedTo = ''"
          />
        </div>
        <p v-if="reissuedCode" class="settings-muted">{{ t('members.inviteCodeNote') }}</p>
        <code v-if="reissuedCode" class="invite-code" data-testid="reissued-invite-code">{{ reissuedCode }}</code>
      </div>

      <p v-if="loading" class="settings-muted">{{ t('members.loading') }}</p>
      <VeyqMessage v-else-if="loadError === 'notAuthorized'" tone="warn">
        {{ t('members.notAuthorized') }}
      </VeyqMessage>
      <VeyqMessage v-else-if="loadError === 'failed'" tone="error">
        {{ t('members.loadFailed') }}
      </VeyqMessage>
      <p v-else-if="members.length === 0" class="settings-muted">{{ t('members.empty') }}</p>

      <div v-else class="veyq-list management-list">
        <div class="veyq-list management-list-items">
          <div v-for="member in members" :key="member.userId" class="veyq-list-row has-leading member-row">
            <PersonAvatar :name="fullName(member.userId) || member.username" :user-id="member.userId" class="member-avatar" />
            <div class="veyq-row-main">
              <strong class="veyq-row-title">{{ fullName(member.userId) || '@' + member.username }}</strong>
              <span class="veyq-row-subtitle">
                <span v-if="fullName(member.userId)">@{{ member.username }} · </span>
                <span v-if="member.email">{{ member.email }} · </span>{{ member.role }}
              </span>
              <div class="veyq-row-meta">
                <span class="veyq-badge success">{{ t('members.statusActive') }}</span>
                <!-- Behind the tenant's epoch, declared pending by a rotation (ADR 0111 decision 9). -->
                <span v-if="member.pending" class="veyq-badge muted" data-testid="member-pending">{{ t('members.pending') }}</span>
                <!-- Identity trust (ADR 0028 Decision 2): "Verified" after a compare on the member's profile,
                     an anomaly when the served key does not follow from the pinned head. -->
                <MemberTrustBadge :badge="trust[member.userId]" />
              </div>
            </div>
            <div class="management-actions">
              <VeyqButton
                v-if="isOwner && member.role === 'MEMBER'"
                :label="t('members.promote')"
                icon="arrow-up"
                variant="secondary"
                appearance="outlined"
                size="small"
                :loading="roleBusy === member.userId"
                :data-promote="member.userId"
                @click="changeRole(member, SetTenantMemberRoleRequestRoleEnum.Owner)"
              />
              <VeyqButton
                v-else-if="isOwner && member.role === 'OWNER'"
                :label="t('members.demote')"
                icon="arrow-down"
                variant="secondary"
                appearance="outlined"
                size="small"
                :loading="roleBusy === member.userId"
                :data-demote="member.userId"
                @click="changeRole(member, SetTenantMemberRoleRequestRoleEnum.Member)"
              />
              <VeyqButton
                v-if="isOwner && member.role !== 'OWNER'"
                icon="user-minus"
                variant="danger"
                appearance="outlined"
                size="small"
                :aria-label="t('members.remove')"
                :title="t('members.remove')"
                @click="remove(member)"
              />
            </div>
          </div>
        </div>
      </div>
    </section>

    <!-- Pending member invites (uc.spaces.manage-member-invites, cr-0082) — owner-only: invited-but-not-joined,
         each re-issuable (fresh copyable link) or revocable. Hidden entirely for a non-owner and when empty. -->
    <section v-if="isOwner && !loading && pendingInvites.length > 0" class="settings-form">
      <div class="settings-section-header">
        <div>
          <h2>{{ t('members.pendingTitle') }}</h2>
          <p>{{ t('members.pendingSub') }}</p>
        </div>
      </div>

      <div class="veyq-list management-list">
        <div class="veyq-list management-list-items">
          <div v-for="invite in pendingInvites" :key="invite.inviteId" class="veyq-list-row invite-row">
            <div class="veyq-row-main">
              <!-- A link invite has no address (ADR 0129 decision 2): it is named by its label, else as a link invitation,
                   with its expiry (decision 7). -->
              <strong class="veyq-row-title" data-testid="invite-title">
                {{ invite.email ?? inviteLabels.get(invite.inviteId) ?? t('members.pendingLink') }}
              </strong>
              <span v-if="invite.email === undefined" class="veyq-row-subtitle" data-testid="invite-expiry">
                <template v-if="inviteLabels.has(invite.inviteId)">{{ t('members.pendingLink') }} · </template>
                {{ t('members.pendingExpires', { date: expiryFormat.format(invite.inviteExpiresAt) }) }}
              </span>
              <div class="veyq-row-meta">
                <span class="veyq-badge warning">{{ t('members.statusInvited') }}</span>
              </div>
              <p
                v-if="reissuing === invite.inviteId && reissuePhase"
                class="settings-muted reissue-progress"
                role="status"
                data-testid="reissue-progress"
              >
                <VeyqIcon name="spinner" spin />{{
                  reissuePhase === 'securing' ? t('members.inviteSecuring')
                  : invite.email === undefined ? t('members.linkCreating') : t('members.inviteSending')
                }}
              </p>
            </div>
            <div class="management-actions">
              <VeyqButton
                v-if="invite.email === undefined"
                icon="pencil"
                variant="secondary"
                appearance="outlined"
                size="small"
                :aria-label="t('members.labelEdit')"
                :title="t('members.labelEdit')"
                :disabled="reissuing === invite.inviteId"
                data-testid="invite-label-edit"
                @click="editLabel(invite)"
              />
              <VeyqButton
                icon="link"
                variant="secondary"
                appearance="outlined"
                size="small"
                :aria-label="invite.email === undefined ? t('members.reissueLink') : t('members.reissue')"
                :title="invite.email === undefined ? t('members.reissueLink') : t('members.reissue')"
                :loading="reissuing === invite.inviteId"
                :disabled="reissuing !== null"
                @click="reissue(invite)"
              />
              <VeyqButton
                icon="trash"
                variant="danger"
                appearance="outlined"
                size="small"
                :aria-label="t('members.revoke')"
                :title="t('members.revoke')"
                :disabled="reissuing === invite.inviteId"
                @click="revoke(invite)"
              />
            </div>
          </div>
        </div>
      </div>
    </section>

    <!-- Every public link of the space at once (ADR 0075 point 5) — owner-only: each comes back only by renewal. -->
    <section v-if="isOwner && !loading" class="settings-form space-links">
      <div class="settings-section-header">
        <div>
          <h2>{{ t('spaceLinks.title') }}</h2>
          <p>{{ t('spaceLinks.sub') }}</p>
        </div>
        <VeyqButton
          :label="t('spaceLinks.revokeAll')"
          icon="link"
          variant="danger"
          appearance="outlined"
          size="small"
          :loading="revokingLinks"
          @click="revokeAllLinks"
        />
      </div>
    </section>

    <!-- A new lock for the whole space, nobody removed (ADR 0025 § 2) — owner-only, for the compromise case. Laid out
         as the links section above: one owner action that acts on the whole space. -->
    <section v-if="isOwner && !loading" class="settings-form space-lock">
      <div class="settings-section-header">
        <div>
          <h2>{{ t('spaceLock.title') }}</h2>
          <p>{{ t('spaceLock.sub') }}</p>
        </div>
        <VeyqButton
          :label="t('spaceLock.action')"
          icon="lock"
          variant="danger"
          appearance="outlined"
          size="small"
          :loading="lockBusy"
          @click="newLock"
        />
      </div>
    </section>

    <!-- Leave this space (uc.spaces.leave-space) — every member; laid out as the owner sections above: one action on
         the caller's own membership. The last owner reads why they cannot, instead of the button. -->
    <section v-if="inTenant && !loading && loadError === ''" class="settings-form space-leave">
      <div class="settings-section-header">
        <div>
          <h2>{{ t('leave.title') }}</h2>
          <p>{{ lastOwner ? t('leave.lastOwner') : t('leave.sub') }}</p>
        </div>
        <VeyqButton
          v-if="!lastOwner"
          :label="t('leave.action')"
          icon="sign-out"
          variant="danger"
          appearance="outlined"
          size="small"
          :loading="leaving"
          @click="leave"
        />
      </div>
      <VeyqMessage v-if="leaveError" tone="error">{{ leaveError }}</VeyqMessage>
    </section>

    <InviteMemberDialog
      v-if="activeSpace.tenantId"
      v-model:visible="inviteOpen"
      :tenant-id="activeSpace.tenantId"
      :tenant-name="tenantName"
      @invited="onInvited"
    />

    <!-- A link invite's re-issue: the new link, shown once (ADR 0129 decision 2). Kept on a tap beside it, as every
         result shown once is. -->
    <VeyqDialog v-model:visible="reissuedLinkOpen" :header="t('members.linkResultTitle')" class="tenant-dialog" keep-on-outside>
      <div v-if="reissuedLink" class="veyq-form" data-testid="reissued-invite-link">
        <InviteLinkResult :link="reissuedLink.link" :expires-at="reissuedLink.expiresAt" :space-name="tenantName" />
        <div class="veyq-dialog-action-row">
          <VeyqButton :label="t('common.done')" icon="check" @click="reissuedLinkOpen = false" />
        </div>
      </div>
    </VeyqDialog>

    <!-- The owner's icon editor (uc.spaces.set-space-icon): pick + frame 1:1; on save the crop is baked + encoded
         on-device and this panel seals + POSTs it. -->
    <!-- A link invite's private label (ADR 0129 decision 7): an empty one clears it. -->
    <VeyqDialog
      :visible="labelEditing !== null"
      :header="t('members.labelTitle')"
      class="tenant-dialog"
      :closable="!labelSaving"
      :close-on-escape="!labelSaving"
      data-testid="invite-label-dialog"
      @update:visible="(v: boolean) => { if (!v) labelEditing = null }"
    >
      <form class="veyq-form" @submit.prevent="saveLabel">
        <div class="veyq-form-field">
          <label :for="labelInputId">{{ t('members.linkLabel') }}</label>
          <VeyqInput
            v-bind="NOT_A_LOGIN"
            :id="labelInputId"
            v-model="labelDraft"
            :maxlength="INVITE_LABEL_MAX_LENGTH"
            :disabled="labelSaving"
            data-testid="invite-label-input"
          />
          <span class="veyq-form-copy">{{ t('members.linkLabelHint') }}</span>
        </div>
        <VeyqMessage v-if="labelError" tone="error">{{ labelError }}</VeyqMessage>
        <div class="veyq-dialog-action-row">
          <VeyqButton
            :label="t('common.cancel')"
            icon="times"
            variant="secondary"
            appearance="outlined"
            :disabled="labelSaving"
            @click="labelEditing = null"
          />
          <VeyqButton type="submit" :label="t('common.save')" icon="check" :loading="labelSaving" data-testid="invite-label-save" />
        </div>
      </form>
    </VeyqDialog>
    <SpaceIconDialog v-if="iconDialogOpen" :busy="iconBusy" @save="onIconSave" @close="iconDialogOpen = false" />

    <!-- Review a changed identity key (cr-0099); the proactive compare is on the member's profile (ADR 0028 Decision 3). -->
  </section>
</template>

<style scoped>

.reissue-progress {
  display: flex;
  align-items: center;
  gap: 0.5rem;
  margin: 0.25rem 0 0;
}

/* A whole-space action beside a long explanation keeps its label on one line: the shared header lets the button shrink,
   which wrapped "Neues Schloss einbauen" over three lines and clipped it at 1280 px. */
.space-links .settings-section-header > button,
.space-lock .settings-section-header > button {
  flex-shrink: 0;
}

.reissue-link {
  display: flex;
  flex-direction: column;
  gap: 0.5rem;
}
.reissue-link-head {
  display: flex;
  align-items: center;
  gap: 0.5rem;
}
.reissue-link-head p {
  margin: 0;
  flex: 1;
}

/* The tenant identity header — the avatar + name on one row, owner actions trailing (mirrors group-name-header).
   A bottom rule (the --app-line divider the settings sections use between stacked blocks) sets it apart from the
   Members section below, rather than letting the two crowd together. */
.tenant-identity-header {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 0.75rem;
  padding-bottom: 1.2rem;
  margin-bottom: 1.2rem;
  border-bottom: 1px solid var(--app-line);
}
.tenant-identity-name {
  margin: 0;
  font-size: 1.25rem;
  font-weight: 600;
}
.tenant-identity-actions {
  display: flex;
  gap: 0.25rem;
  margin-left: auto;
}

</style>
