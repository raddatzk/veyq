---
id: cr-welcome
title: A welcome once per account, and an overview of where things are once per platform
status: in-progress
satisfies: ["uc.account.welcome"]
adrs: ["0028", "0122", "0161"]
invariants:
  - "the server never learns whether a person was welcomed or which platforms they use (sealed register only)"
  - "every writer of the device register carries `introduced`"
---

## Goal

[uc.account.welcome](../docs/features/account/use-cases/uc.account.welcome.md) on the web and in every app but a TV's.

## Decisions (owner 2026-12-25)

- The overview is per **platform**, not per device; an account older than the feature gets both.
- What was seen is a map of the sealed device register. Rejected: a plaintext profile field as
  `donationBannerDismissed` (the operator would learn the platforms) and a sealed record of its own as the kit's
  (a table, a seal purpose and a required rotation field for a handful of words).

## Phase 1 — the register and the web

The map in the web's register and in the core's (`DeviceRegisterStore.Plain`) in one change; the tour, the account
menu's entry, the e2e suite's skip (`tests/e2e/src/welcome.ts`).

**Done when:** `pnpm run check` in `src/web`, `AccountSettingsTest`, the trust chain; a browser pass in both languages,
wide and narrow; one lane L1 run, since the tour stands over every first sign-in there.

**Open:** the browser pass from a real sign-in, in both languages. Lane L1's 195 tests passed locally on 2026-12-26
(measured: `scripts/run_stack_e2e.py`), its traces holding the skip click in 13 of them.

## Phase 2 — the apps

The core holds the steps, their words (from `words.json`, the web's sentences where they are the same), when to show them
and the marking under the platform's own name; Android, Apple, Linux and Windows draw it, each overview naming that
platform's places (ADR 0122: the drawer, its switcher, New, the application's bar, Search). An iPad counts as `ios`.
Settings opens it again.

**Done when:** the core's tests, each app's build, and a pass per platform.
