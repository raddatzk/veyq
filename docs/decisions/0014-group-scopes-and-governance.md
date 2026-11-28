# ADR 0014 — Group scopes & governance: shared scopes, private even from the tenant owner

- Status: Accepted
- Built: yes
- Date: 2026-06-28
- Model: [scopes-and-tenancy](../crosscutting/scopes-and-tenancy.md)
- Replaced in part: § 2, § 5 by ADR 0111 (built); § 3, § 5 by ADR 0027 (built); § 7 by ADR 0068 (built)

## Context

The [spaces feature](../features/spaces/_index.md) always planned **groups** ("create / join a group"). The
foundation is in place: scope identity (opaque `scopeId` + `kind` TENANT/GROUP/PERSONAL,
[ADR 0002](0002-personal-scope-per-tenant.md) + [en.spaces.personal-scope](../features/spaces/enablers/en.spaces.personal-scope.md)),
membership = role + grant ([ADR 0007](0007-membership-role-grant-relation.md)), the hybrid-KEM grant
([ADR 0017](0017-crypto-primitives-and-post-quantum-strategy.md)), and the content-key hierarchy
([ADR 0012](0012-content-key-hierarchy.md), where a scope's `K_SC` is already "one key, many wraps"). A group
is therefore **mostly a multi-member scope** — little new crypto. What is *not* yet settled, and what this ADR
nails, is the **governance**: who may do what, how members are added operator-blind, the group lifecycle, and
— the question that drove the refinement — **what relationship, if any, a tenant owner has to groups**.

Considered and rejected during refinement:

- **Tenant owner can see all groups in the tenant (read-only oversight).** Rejected. Visibility without any
  capability is **surveillance, not governance** — and group existence + membership are *already* server-side
  metadata the invariant sanctions (the server must hold scope + membership rows to route grants), which on a
  **self-hosted** instance the tenant owner — frequently also the operator — can read at the DB level anyway.
  A product feature would add UI + a "the admin watches your groups" signal for **zero new power**, while the
  real guarantee (names + content sealed) holds regardless. Dropped entirely.
- **Tenant owner can force-delete a group, or add themselves to one.** Rejected — both break the core promise
  that a group is confidential *even from a privileged tenant role*. The only legitimate need behind them —
  **orphaned groups** when an owner leaves the tenant — is met by an automatic rule, not an admin power (below).
- **Plaintext group name stored server-side.** Rejected — a leak; the name is sealed like any node name.
- **Email-invite outsiders as the first way to add a member.** Deferred (not rejected) — start with
  **username search of existing tenant members** (their identity public key already exists); email-invite
  onboarding is a later, heavier flow.
- **Server-computed group navigation / a server-side group slug.** Rejected — like the personal scope, groups
  are addressed and navigated **client-side**: the `@group` URL fragment resolves against the member's own
  decrypted group list ([ADR 0015](0015-operator-blind-readable-urls.md)).

## Decision

**A group is a `kind=GROUP` scope, born warm by an existing tenant member, whose members each hold a grant —
and which is confidential even from the tenant owner.**

1. **Birth (warm, client-driven).** An existing, unlocked tenant member (the **GroupOwner**) mints it like a
   personal scope ([en.spaces.personal-scope](../features/spaces/enablers/en.spaces.personal-scope.md)) but
   **named + multi-member-capable**: generate a random `K_SC`, **seal the group name** under the name key derived
   from it (§ 3), and
   `asymWrap` `K_SC` to their **own** identity public key (the self-grant). `POST` the ciphertext name + grant
   under a scope id the client minted ([ADR 0072](0072-a-seal-binds-its-object.md));
   the server records the `GROUP` scope under it + the creator's `role=OWNER` membership. No new crypto — the KEM grant of
   [ADR 0017](0017-crypto-primitives-and-post-quantum-strategy.md), the content keys of [ADR 0012](0012-content-key-hierarchy.md).

2. **Key distribution = one grant per member.** A member holds the group iff a membership row carries `K_SC`
   `asymWrap`'d to *their* identity public key. Adding a member is exactly: the adding owner's client wraps the
   group's current epoch to the target's key and `POST`s that grant with the add
   ([ADR 0111](0111-an-invitee-grants-itself-a-rotator-re-keys-its-own-scopes-and-a-key-chain-anchors-trust.md)
   decision 4). The server never holds `K_SC`.

3. **The name is sealed under a key derived from `K_SC`** — the name key `K_name` of the epoch the name was sealed
   at ([ADR 0027](0027-group-invite-name-shared-key.md)). Only members, and an invitee handed that one key, decrypt
   it. The server — and anyone with server/DB access,
   including a self-hosting tenant owner — sees an **unnamed** group: opaque `scopeId`, `kind`, members. This is
   what makes a group **private even from the tenant owner** — against a passive operator, and against an active one
   only on a client it does not serve ([ADR 0026](0026-client-trust-tiers.md)): a self-hosting tenant owner who serves
   the web client is that active operator.

4. **Authority model.**

   | Role | May |
   |---|---|
   | **GroupOwner** (`OWNER` on a GROUP scope) | create the group · **add members via username search** · **remove a member, with a rotation** · **promote a member to co-owner / demote a co-owner** · rename it · switch off every link in it · **delete the group with a grace period**, and restore it |
   | **Member** (any role with a grant) | read + write the group's content (holds `K_SC`) · **leave it** (§ 8) |
   | **TenantOwner** | **nothing** with respect to groups — groups are **not surfaced** to them, and they cannot delete a group or add themselves |

   Only two roles — **OWNER / MEMBER** (no `ADMIN`; an admin-over-groups would be surveillance for zero power,
   above). A group follows the cross-cutting ownership rule ([ADR 0007](0007-membership-role-grant-relation.md)):
   **multiple owners allowed, at least one required** — the last owner cannot be removed, demoted or leave (the
   last-owner guard); a sole owner leaving the tenant triggers the orphan rule (§6).

5. **Adding a member = username search + consent.** The GroupOwner searches by **username** — a **per-tenant,
   unique-within-tenant** handle ([ADR 0023](0023-per-tenant-member-identity.md)), not email; the server resolves
   it to the target's **identity public key**.
   - **The resolve is owner-gated, but that is not an enumeration barrier.** Any tenant member can create a group
     and become its owner in O(1), so the username → identity-public-key → consent-flag resolve is effectively
     available to *every* tenant member. This is deliberate and within the metadata model (per-tenant usernames +
     identity pubkeys are tenant-visible, [ADR 0023](0023-per-tenant-member-identity.md); the consent flag is the
     one honest low-sensitivity exception). The owner-gate is convenience, not confidentiality — code and contract
     must not present it as the latter.
   - **Default = direct add.** The owner picks the member and the owner's client wraps the group's current epoch to
     them ([ADR 0111](0111-an-invitee-grants-itself-a-rotator-re-keys-its-own-scopes-and-a-key-chain-anchors-trust.md)
     decision 4, what the server checks [ADR 0020](0020-grant-distribution-invite-wrap.md) move 3). They simply find
     themselves in the group.
   - **Optional consent (a per-user "ask before adding me" toggle) makes the add a proposal.** A non-auto-join
     member is *proposed*, held as a **soft** membership; the server serves the group to the invitee only after
     **Accept**. Until then the proposal is no member to any role decision: it cannot be made an owner and counts as
     no owner to the last-owner guard ([ADR 0007](0007-membership-role-grant-relation.md)). What a proposal holds, and
     the rotation a Decline or a rescind queues, are ADR 0111 decision 4's.
     To let them decide informed, the owner's device hands the invitee the group's **derived name-key `K_name`**,
     wrapped to their identity, so the invitee opens the scope's
     **canonical** sealed name — the same ciphertext the members read — and **cannot** be shown a divergent,
     owner-typed name; the derivation and the rejected alternatives are [ADR 0027](0027-group-invite-name-shared-key.md)'s. The invitee sees the (group-consistent) name +
     who added them.
   - **Threat:** a malicious operator could return a public key it controls (MITM) and read the group.
     **Defense:** the anchor check and the safety-number compare of that identity — the stance is
     [ADR 0028](0028-identity-authenticity-tofu-verification.md) and
     [ADR 0111](0111-an-invitee-grants-itself-a-rotator-re-keys-its-own-scopes-and-a-key-chain-anchors-trust.md)
     decision 15. A hard gate before the first grant (opt-in strict mode, ADR 0028 Decision 4) is decided, not
     built.

6. **Lifecycle** ([uc.spaces.delete-group](../features/spaces/use-cases/uc.spaces.delete-group.md)):
   - **Owner delete = soft + grace.** Any GroupOwner deletes; the group enters **pending-deletion** and is
     hard-purged by a scheduled job once a grace period (the scope trash's retention) has passed. **During
     grace the group stays
     viewable + downloadable but read-only, clearly marked as deleting** (members can see their pictures one last
     time; a member may still switch off a link of theirs, which only closes exposure); grants/memberships are
     untouched, so **any owner can restore** in-window (trivial: clear the marker).
     The **hard-purge erases content + blob objects** from the store, not just DB rows — the erasure the
     [security-model](../crosscutting/security-model.md) mandates. Purge is a **server job** (operator-blind-safe: it deletes only ciphertext + opaque rows + blobs, never a key/name),
     unlike removal's key rotation.
   - **Orphans = an automatic rule, not an admin power.** When a user is removed from a tenant, a group they are the
     **only accepted owner** of is **transferred** — ownership passes automatically to the **oldest remaining
     accepted member** (the earliest to join, promoted to OWNER); if **no** accepted member remains, it is
     **grace-tombstoned** (same soft-delete as above). Either way its **open consent proposals expire**, as the owner
     decided: a proposal is no member (ADR 0007), so it is never handed the group, and the group's
     governance starts afresh with whoever accepted. On a hand-over the group's queued rotation takes the proposals'
     key away with the departed owner's; a tombstoned group has nobody left to hold a key, so nothing rotates. A removed user who is only *proposed* to a group loses that proposal as a decline would, and
     the group keeps its owner. A server rule, so no tenant-owner snooping power is needed.
     Its trigger is **tenant member-removal** ([uc.spaces.remove-tenant-member](../features/spaces/use-cases/uc.spaces.remove-tenant-member.md)):
     removing a member cuts their **shared** access at once (whether the tenant re-keys is
     [ADR 0025](0025-forward-secrecy-policy-per-scope.md) § 2's), but their **own** scopes (personal + any solo group)
     are **grace-tombstoned with read access kept**, so they can read/export their own memories for the window before
     erasure — their stuff isn't taken the instant they leave. Who rotates the groups they merely co-shared is
     [keys, grants and trust § Rotating a scope](../crosscutting/keys-grants-and-trust.md#rotating-a-scope).
   - **Removal → rotation.** A removed member keeps the content key they already held; confidentiality of **new**
     content is restored by rotating the scope forward ([ADR 0024](0024-scope-key-rotation.md) decision 4,
     [ADR 0109](0109-a-scope-rotation-re-keys-every-node-below-it.md)); already-read content cannot be retracted (a
     stated limitation).

7. **A member's Memory favorites** are [ADR 0068](0068-favorites-two-confidentiality-levels.md)'s: `K_SC` is shared in a
   group, so a member's private favorites seal under their own master key, never under it.

8. **A member leaves a space themself** ([uc.spaces.leave-space](../features/spaces/use-cases/uc.spaces.leave-space.md),
   owner 2026-11-27). Any accepted member of a shared space — the tenant or a group — may leave it, owners included;
   leaving is **the server effect of an owner's removal of that member**, nothing more and nothing less, so what a
   removal promises (the cut, the links, the orphan rule, the read-only grace on what is their own) holds for a leave
   unchanged:
   - **Leaving the tenant** runs the removal cascade of
     [uc.spaces.remove-tenant-member](../features/spaces/use-cases/uc.spaces.remove-tenant-member.md) with the leaver as
     its target: their shared memberships go, their own links are switched off, a group they solely owned passes to its
     oldest accepted member, and their own spaces (personal and any group only they are in) enter the read-only grace.
   - **Leaving a group** is the same cut on that one group: the membership goes, the removal is counted
     ([ADR 0075](0075-a-link-a-departed-member-could-copy-is-reissued.md) point 4), their links there are switched off,
     and the group's rotation is **queued** for a remaining owner, as a decline's is. Not a removal-rotation of their
     own ([ADR 0024](0024-scope-key-rotation.md) decision 4): the leaver would mint, and so hold, the very epoch that
     is meant to shut them out.
   - **What they wrote stays.** A leave deletes memberships and marks links; no node, medium or entry of a shared space
     goes with its writer.
   - **The last owner cannot leave** (`409 last_owner`, the last-owner guard of
     [ADR 0007](0007-membership-role-grant-relation.md)): they make someone else an owner first. For a group that
     includes its only member — they delete the group instead. The orphan rule above is the removal's, applied to the
     groups a tenant leave cuts, not a way out of this guard for the space being left.
   - **The personal space cannot be left** (`409 personal_scope`): it has one member, and leaving it would be erasing it.
   - **The new lock.** The leaver held the space's key. A group's queued rotation takes it away as a removal's does. The
     tenant is not rotated (ADR 0025 § 2, as after a removal), so its owners are told instead: the tenant's owner rows
     read `compromiseRotation: departed` — *someone left; give the space a new lock* — the same choice the removal
     confirmation offers its remover, now offered to whoever owns the space, until any rotation of the tenant
     commits. The server learns that a member left, which the membership deletion already told it.
   - **The account stays.** A leave erases no account and no other membership; the confirmation says so. Erasing the
     account is [ADR 0101](0101-an-account-is-erased-on-request-and-only-what-the-law-keeps-stays.md)'s.
   - **As built.** One operation for both kinds, `leaveScope` (`POST /api/scopes/{scopeId}/leave`): the tenant scope's
     id is the tenant's, so a client says "leave this space" without knowing which cut runs, and the server dispatches
     by kind. Only an accepted member leaves: an invitee whose proposal is open declines it (`404` to a leave, as to a
     stranger). The departed hint is a stored flag, `veyq_scope.member_left`, set only by a tenant leave — an owner's
     removal offered its remover the new lock in its own confirmation, so it sets none — and cleared by the commit of any
     rotation of that scope; it is the lowest of the owner row's values (`failed` and `stalled` win), so it lands where
     the switcher's *Needs a new lock* mark and the members panel's notice already read, and it has no dismiss: it
     stands until a lock is in. A client lands a left group on the tenant's Home, and a left tenant on the leaver's own
     personal Home there, read-only in its grace — where a removed member finds themself. The apps reach the same
     places by reading their lists anew after the leave: the core's shell gives a space no longer listed way to the
     default one (`ShellModel.next`), so no client steers the landing itself. The core decides who is offered the leave
     (`TenantMembers.Roster.leave`, `TenantGroups.GroupPage.leave`, each with its line for the last owner), every client
     draws it as the last section of Members and of a group's page, and the apps' `departed` line carries no button of
     its own: its remedy is the *New lock* section the same page already offers an owner, as `stalled`'s is the list's
     co-owner.

## Consequences

- **Groups reuse the content stack.** The Memory tree ([ADR 0012](0012-content-key-hierarchy.md)), browse, and
  favorites work per-scope already — a group is "another scope" to them. Favorites are the one place that needed
  more than "another scope": see §7 and [ADR 0068](0068-favorites-two-confidentiality-levels.md).
- **Confidential even from the tenant owner.** The product gives the tenant owner no power over a group and surfaces
  neither its existence nor its membership to them. Cryptographically a group's *content and name* are sealed and only
  its *existence + membership* are visible to whoever runs the server — against a passive operator, and against an
  active one only on a client it does not serve ([ADR 0026](0026-client-trust-tiers.md)); a self-hosting tenant
  owner who serves the web client is such an active operator.
- **No new crypto, no new operator trust.** Member grants are the same hybrid KEM as the tenant's
  ([ADR 0020](0020-grant-distribution-invite-wrap.md)); the only new server state is the GROUP scope row's sealed name
  + the per-member grants + the pending-deletion lifecycle.

Explained for security researchers on the docs site: [What the server sees](../../site/src/content/docs/security/what-the-server-sees.md).
