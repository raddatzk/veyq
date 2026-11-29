# UC: A member leaves a space themself

- **ID:** uc.spaces.leave-space
- **Primary actor:** **Member** — any accepted member of a shared space (the tenant or a group), an owner included.
  The new lock a leave leaves owed is fitted by **a remaining owner's device** (operator-blind — the server cannot
  rotate).
- **Goal:** leave a space without asking an owner to remove you — with exactly the effect an owner's removal of you
  would have, and without losing your account.
- **Preconditions:** The caller is an accepted member of the space, and **not its last owner**. The space is the
  tenant or a group, never the caller's personal space ([ADR 0014](../../../decisions/0014-group-scopes-and-governance.md) § 8).
- **Postconditions (success):** The caller is cut from the space as a removal cuts its target:
  - **the tenant** — the removal cascade of [uc.spaces.remove-tenant-member](uc.spaces.remove-tenant-member.md) with
    the caller as its target (shared memberships deleted, groups they solely owned handed on, their own scopes in the
    read-only grace, every scope cut counting the removal, their own links switched off), and the tenant's owners are
    told the space wants a new lock (A4);
  - **a group** — their membership deleted, the removal counted, their links there switched off, and the group's
    rotation queued for a remaining owner ([uc.spaces.complete-queued-rotation](uc.spaces.complete-queued-rotation.md)).

  What they wrote in the space stays in it. Their account and every other membership are untouched. The server saw
  only membership deletions, a removal count, a lifecycle timestamp, due marks below the links that went off and, for
  the tenant, one owner-only flag — never a key.

## Main flow

1. In the space's **members** panel (the tenant's, or the group's — which a plain member reads too), the member picks
   **Leave this space**.
2. A confirmation says what leaving does: they lose access to what is shared there, what they added stays, links they
   made there stop working, their own personal area of a tenant they leave stays readable to them for the grace
   window — and **their account is not erased**.
3. The server checks the caller is an accepted member, that the space is no personal one, and that they are not its
   last owner — under the locks a removal takes — then runs the removal's cut with the caller as the target.
4. The client drops the space: a left group goes from the switcher and the member lands on the tenant's Home; a left
   tenant leaves its domain's shared Home, and the member lands on their own (now read-only) personal Home there.

## Alternate / exception flows

- **A1 — the last owner.** The last owner of the space cannot leave (`409 last_owner`); the panel says to make
  someone else an owner first. A group whose only member is its owner is that case: they delete the group instead.
- **A2 — the personal space.** It cannot be left (`409 personal_scope`); no client offers it.
- **A3 — not a member.** A caller with no accepted membership — a stranger, or an invitee whose proposal is still
  open (they decline it instead) — gets `404 scope_not_found`, indistinguishable from an unknown scope
  ([ADR 0042](../../../decisions/0042-http-failure-projection.md)).
- **A4 — the tenant's new lock.** The leaver held the tenant key. The tenant is not rotated by the leave
  ([ADR 0025](../../../decisions/0025-forward-secrecy-policy-per-scope.md) § 2), so every owner's row of the tenant
  reads `compromiseRotation: departed` until a rotation of the tenant commits: the members panel says someone left and
  offers *Give it a new lock* (uc.spaces.remove-tenant-member A9), and the switcher marks the space *Needs a new lock*.
  A plain member never sees it.
- **A5 — a group owner leaves a group with a co-owner.** Allowed; the co-owner's worker fits the queued new lock.
- **A6 — a deleting group or a suspended tenant.** Refused as every write there is (`409 scope_deleting`,
  `403 tenant_suspended`).

## Quality notes

- **One effect, two doors.** A leave is the removal with the caller as its target, so the removal's guarantees
  (ADR 0075's link marks, ADR 0114's closes, the orphan rule, the grace on what is one's own) are not re-decided here.
- **Operator-blind.** The leaver mints nothing: a group's next epoch is minted by a remaining owner, so the leaver never
  holds it ([ADR 0014](../../../decisions/0014-group-scopes-and-governance.md) § 8).

## User impact

You can leave a shared space or a group yourself, whenever you want, and keep your account.

## Related

- Decisions: [ADR 0014](../../../decisions/0014-group-scopes-and-governance.md) § 8 (this use case's rules),
  [ADR 0025](../../../decisions/0025-forward-secrecy-policy-per-scope.md) (the tenant is not rotated),
  [ADR 0007](../../../decisions/0007-membership-role-grant-relation.md) (the last-owner guard)
- Sibling use-cases: [uc.spaces.remove-tenant-member](uc.spaces.remove-tenant-member.md) (the cut a tenant leave
  runs), [uc.spaces.manage-group-members](uc.spaces.manage-group-members.md) (group roles),
  [uc.spaces.complete-queued-rotation](uc.spaces.complete-queued-rotation.md) (a group's new lock after a leave)
- End-user view (docs site): [Your spaces](../../../../site/src/content/docs/spaces/index.mdx),
  [Invite and manage members](../../../../site/src/content/docs/space-owners/who-gets-into-your-space.mdx),
  [Group members](../../../../site/src/content/docs/spaces/group-members.mdx)
