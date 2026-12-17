---
id: cr-android-local-network
title: Android 17 — the app asks for the local network where a sign-in's server is on it, and says so when refused
status: done
satisfies: []
adrs: ["0164", "0161", "0123", "0026"]
invariants:
  - "the core holds the logic — which addresses and names are the local network, what a refusal says; Android draws only its prompt (ADR 0161)"
  - "a server at home stays reachable: self-hostable by default is the security guarantee (ADR 0026), so a refusal is said, never a 30 s timeout"
  - "no request is ever sent to a local address while the permission is withheld; nothing about the server is kept for it"
---

## Goal

Close inbox #1441, which [ADR 0164](../docs/decisions/0164-the-phone-and-mac-apps-ship-as-a-signed-apk-and-dmg-on-the-release-and-through-the-stores-where-a-platform-has-no-other-way.md)'s
Consequences put before any APK is offered. The Android app targets SDK 37, and on Android 17 an app reaches nothing on
the local network without the runtime permission `ACCESS_LOCAL_NETWORK`: a self-hosted veyq at home (`192.168.x`, LAN
mode's `*.local`) and the emulator's dev instance at `10.0.2.2` time out after 30 s with *The server could not be
reached*. After this CR the manifest declares the permission, a request to a local address fails at once while it is
withheld, and a sign-in or an unlock that failed so asks for it — retrying once granted, and saying why it cannot reach
the server when refused.

## Context & constraints

- Android's rule (developer.android.com/privacy-and-security/local-network-permission, read 2026-12-17): the local
  network is traffic over a broadcast-capable interface (Wi-Fi, Ethernet), not cellular or VPN, gated in the network
  stack for every API; resolving a `.local` name needs it too; a DNS server on the local network is exempt. Without it
  *"TCP Connections will typically result in a timeout error"* — hence the 30 s. Target 36 or lower gets an implicit
  grant; the permission is a dangerous one in `NEARBY_DEVICES`, requested at runtime.
- Android decides by interface, so the app cannot know before connecting. The core's rule is the address's: RFC 1918
  (`10/8`, `172.16/12`, `192.168/16`), link-local (`169.254/16`, `fe80::/10`), IPv6 unique-local (`fc00::/7`), multicast,
  an IPv4-mapped one of those, and a `.local` name. Loopback is not a broadcast interface, so it is not local; neither
  is CGNAT's `100.64/10` (a carrier's or a VPN's, e.g. Tailscale). A host with both a public and a local address keeps
  its public ones.
- The core's transport failures become `SignInFailure(UNREACHABLE)` at five places in `session/Account.kt`; every reader
  of `UNREACHABLE` (the offline unlock, the background run) keeps reading it. A refusal is `UNREACHABLE` marked
  `localNetwork`, said by its own word.
- OkHttp resolves a name through its `Dns`, but an IP literal never reaches it: the gate is both the `Dns` and an
  application interceptor. It throws an `IOException` (an asynchronous call's interceptor must), whose cause is the
  core's `LocalNetwork.Withheld`.
- The gate's state is not added to the wire: `Gate.SignIn`/`Unlock` carry the word, and `SessionModel.asksLocalNetwork`
  reads it, as `Unlock.asksPin` is read from its record. The desktops never raise it.
- Words: `docs/crosscutting/ui-web-styleguide.md` § Words don't explain the obvious; `signin_kit_scan_denied` is the
  pattern (*allow it in Settings*).

## Phases

- [x] 1 core — `session/LocalNetwork.kt` (the rule, `Withheld`), `SignInFailure.unreachable(e)` with `localNetwork`,
      `SessionModel`'s word for it at every failure it shows and `asksLocalNetwork`; `signin_error_local_network` (EN, DE);
      `LocalNetworkTest`, `SessionModelTest` cases. · Done when: `./gradlew compileKotlinJs compileTestKotlinJs jvmTest
      macosArm64Test` green, and the rule's test red with a range removed.
- [x] 2 android — the permission in the main manifest; `LocalNetworkGate` (the `Dns` around the debug resolver or the
      system's, and the interceptor for IP literals), installed by `VeyqApplication`; the ask on the sign-in, the unlock
      and the TV's sign-in and PIN unlock, the sign-in and the unlock re-sent once granted. · Done when:
      `./gradlew :android:assembleDebug` green; on an API 37 emulator a sign-in to `veyq.localhost:8080` (→ `10.0.2.2`)
      prompts, signs in once allowed, and says the new word at once when refused; on API 36 it signs in with no prompt.
- [x] 3 docs — ADR 0164's Consequences line, native-apps' Android, `src/mobile/CLAUDE.md`'s trap, inbox #1441 closed.
      · Done when: every `scripts/validate_*.py` green.

## Definition of done

The checks above green; the two emulator passes done; `satisfies: []` — no use-case changes (a platform's permission,
not a flow: uc.account.login's and unlock's steps are the server's and stay as written). No docs-site page speaks for
the Android app yet (no APK is offered: ADR 0164), so none changes.

## Retrospective

- The first emulator pass found what the plan missed: an unlock with kept content fell back offline on a withheld local
  network, so an existing user at home would never be asked and would see "Offline" instead of why. The rule was decided
  in place (no offline cover while withheld) because the brief asked for a clear error, not a quiet one; the same pass
  showed Android names the permission *Nearby devices*, so the word changed. Next time: read the offline fallback's
  readers of `UNREACHABLE` before splitting a reason, and look at the system's own wording before writing a word that
  points into Settings.
- The work order's base was wrong in the brief: `src/mobile/` lives only on PR #119's branch, so this branch stacks on it
  rather than on `main`.
