# UC: Be welcomed, and find things on each platform

- **ID:** uc.account.welcome
- **Status:** built (web); the apps planned (`cr-welcome`). Decided 2026-12-25 with the owner. The dialog was drawn in a
  browser (German, 1211 and 375 px wide, 2026-12-25) by mounting it on the sign-in page; a pass from a real sign-in is owed.
- **Primary actor:** A member, signed in and unlocked.
- **Goal:** Know what veyq is, what it holds, who sees what and what the Emergency Kit is for; and on each platform,
  know where things are.
- **Preconditions:** The vault is unlocked and the member is on a page of the app shell.
- **Postconditions (success):** The account's sealed device register names what was seen
  ([en.account.device-register](../enablers/en.account.device-register.md) § `introduced`).

## Main flow

1. **First sign-in of the account, on any platform.** A dialog shows the tour, one step at a time: what veyq is; its
   applications; who sees what (Personal, the shared space, groups, links); the Emergency Kit, with a way to its settings;
   and where things are on this platform.
2. **First sign-in on a further platform.** The dialog shows that platform's overview alone.
3. **Finish or skip.** Either one, and closing the dialog, counts as seen: it does not come up again on this platform.

## Alternate / exception flows

- **A1 — see it again:** the account menu's *Introduction* opens the whole tour at any time.
- **A2 — an account older than this feature** is welcomed as a new one is (owner 2026-12-25).
- **A3 — an application, groups or links switched off here** are not named.
- **A4 — a TV** shows neither: it is a viewing form of the app.
- **E1 — the register cannot be read, or is refused:** nothing is shown and nothing is marked; the next start asks again.
- **E2 — the write fails:** this browser remembers by itself; another device may show the tour once more. So may every
  device after the register was started over.

## Quality notes

- **Operator-blind.** Which platforms a person uses, and whether they were welcomed, is only in the sealed register.
- **Per platform, not per device** (owner 2026-12-25): a second browser or a second phone of the same kind shows nothing.
- **Core names no application:** each says in one sentence what it is for, with its registration.

## User impact

The first time you sign in, veyq explains itself in five short steps. On every other kind of device it only shows where
things are.

## Related

- Feature: [Account & auth](../_index.md)
- Use-cases: [uc.account.renew-emergency-kit](uc.account.renew-emergency-kit.md)
- End-user view (docs site): [Sign in](../../../../site/src/content/docs/getting-started/sign-in.mdx)
