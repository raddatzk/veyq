---
id: cr-member-self-leave
title: A member leaves a space themself — the tenant or a group, with an owner's removal's effect
status: in-progress
satisfies: ["uc.spaces.leave-space"]
adrs: ["0014", "0007", "0024", "0025", "0075"]
invariants:
  - "a leave writes exactly what an owner's removal of the leaver writes, plus the tenant's departed flag — never a key"
  - "the leaver never mints the epoch that shuts them out: a group's rotation is queued for a remaining owner"
  - "the last owner of the space and the personal space are refused before anything is written"
---

## Goal

Build [ADR 0014](../docs/decisions/0014-group-scopes-and-governance.md) § 8 (owner 2026-11-27, inbox #1419 on the V2
line): one operation, `leaveScope` (`POST /api/scopes/{scopeId}/leave`), that a member calls on the tenant or a group
they belong to; the web's members panels offer it behind a confirmation that says the account stays; the tenant's
owners see `compromiseRotation: departed` until a new lock is in.

## Inventory

| Layer | Where | Locator |
|---|---|---|
| contracts | `contracts/api/scopes.openapi.yaml` — `leaveScope`, `CompromiseRotation` gains `departed` | `grep -n "leaveScope\|departed" contracts/api/scopes.openapi.yaml` |
| backend | `TenantHandler.leave` (the cascade with the caller as target), `ScopesStore.leaveGroup`, `ScopesHandler.leaveScope`, `ScopesResource`, the `member_left` column cleared by `ScopesStore.rotate` | `grep -rn "leaveScope\|memberLeft\|leaveGroup" src/backend --include=*.kt` |
| web | `features/spaces/members.ts` `leaveSpace`, `TenantMembersPanel.vue`, `GroupMembersPanel.vue`, `CompromiseRotationNotice.vue`, `i18n/index.ts` (`leave.*`, `members.compromiseRotation.departed`) | `grep -rn "leaveSpace\|departed" src/web/src` |
| docs | uc.spaces.leave-space + coverage, ADR 0014 § 8, the site's two member pages (EN+DE) | `grep -rln "leave-space\|leave this space\|Bereich verlassen" docs site` |

## Done when

- `./gradlew check` (src/backend), `pnpm run check` (src/web) and the trust chain are green.
- The load-bearing tests were made to fail once on purpose (last-owner refusal, the personal refusal, the queued
  rotation, the departed flag cleared by a rotation).

## Decision log

- **One operation for both kinds**, on the scopes API (`POST /api/scopes/{scopeId}/leave`): the tenant scope's id is the
  tenant id, so a client says "leave this space" without knowing which handler runs it. The handler dispatches by kind.
- **A group leave queues the rotation** (the decline's path, `TasksStore.originateScopeRotation`) instead of a
  removal-rotation: the leaver would hold the epoch it mints.
- **The last owner is refused on the space being left, also for a group whose only member they are** (delete the group
  instead) — the owner's "hand over first". A tenant leave still runs the removal's orphan rule on the groups it cuts.
- **The tenant's new-lock hint is a stored flag, `veyq_scope.member_left`**, set by a tenant leave, cleared by any
  commit of a rotation of that scope, served to owners only as a third `CompromiseRotation` value, `departed` (lowest:
  `failed` and `stalled` win). Reusing the enum puts it where the sidebar mark and the panel notice already read; a
  remover who declined the new lock is not nagged (only a leave sets it). No dismiss: the hint stands until a lock is in.
- **A pending proposal cannot "leave"** — `404 scope_not_found`; it declines.
- **After a tenant leave the web lands on the member's own personal Home on that domain** (`#~me`), which is read-only
  in the grace window — the same place a removed member finds.
