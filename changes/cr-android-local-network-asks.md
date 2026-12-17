---
id: cr-android-local-network-asks
title: Android 17 — every way to a server at home asks for the local network, and the rule follows the way the traffic takes
status: done
satisfies: []
adrs: ["0164", "0161", "0140"]
invariants:
  - "the core holds the logic — which way is the local network's, when to ask, when to say why; Android gives the facts and draws the prompt (ADR 0161)"
  - "no wire shape changes: the bridge's and Apple's states stay as they are (the desktops and Apple never withhold)"
  - "a server reached over a VPN is never refused by the app: Android does not count a VPN as the local network"
---

## Goal

Close inbox #1449, left by #1441's PR: on Android 17 only the sign-in, the unlock and a TV's picker and PIN unlock ask
for `ACCESS_LOCAL_NETWORK`. A TV's QR sign-in, a received link, device linking and the recovery's ask fail at once on a
server at home but ask nothing, and a server at a public address on the person's own network is missed by the address
rule and still times out. After this CR one ask per activity covers every request the app's client withholds, a
refusal there is said once in the core's word, and the rule is the way's: an address the device reaches over Wi-Fi or
Ethernet without a VPN route, private or on-link, is local; one a VPN carries never is.

## Context & constraints

- Android (developer.android.com/privacy-and-security/local-network-permission, read 2026-12-17): the local network is
  traffic over a broadcast-capable interface, "excludes cellular (WWAN) or VPN connections". #1441's rule withheld every
  private address, so a home server reached through WireGuard at `192.168.x` was refused by the app though Android lets
  it through; and a public IPv6 address on the home network's own prefix was let through and timed out.
- The other flows carry *unreachable* in states the bridge, Apple and the desktops read (`ShareGates.State.Unavailable`,
  `DeviceLink.Refusal`, `RecoveryFinish.refusal`): a value of their own would change every platform's UI for a case only
  Android has. So the activity says it, once, beside the flow's own failure.
- What Android knows of the way: `ConnectivityManager` for the active network — its transports (Wi-Fi, Ethernet, VPN,
  cellular), its `LinkProperties` link addresses (the on-link prefixes) and routes (`RouteInfo.matches`). minSdk 31.

## Phases

- [x] 1 core — `LocalNetwork.withholds(address, way)` (`Way`: over a VPN route, over Wi-Fi or Ethernet, on-link) and
      `reachable` over it; `LocalNetworkAsks` (one ask at a time; a request the client withheld asks unless refused in
      this process, a failed sign-in or unlock asks again; a refusal of a withheld request is said once; a grant's round);
      `local_network_settings` (EN, DE). · Done when: `LocalNetworkTest`, `LocalNetworkAsksTest` green with a bite, and
      `./gradlew compileKotlinJs compileTestKotlinJs jvmTest macosArm64Test` green.
- [x] 2 android — the gate asks `ConnectivityManager` for each address's way and tells `LocalNetworkAsks` what it
      withheld; one launcher per activity (`MainActivity`'s root, `TvActivity`'s root) asks, and says a refusal in a dialog
      with *Open settings*; the sign-in and the unlock report their failure and resend on a grant. · Done when:
      `:android:assembleDebug`, `:android:lintDebug`, `:android:testDebugUnitTest` green; on the API 37 emulator a QR sign-in
      ("Sign in with a QR code") to `veyq.localhost:8080` asks, and a refusal says the word; the sign-in still resends.
- [x] 3 docs — native-apps' paragraph, inbox #1449 closed. · Done when: every `scripts/validate_*.py` green.

## Definition of done

The checks above green and the emulator pass done. `satisfies: []`: a platform's permission, no flow's steps. No docs
site page speaks for the Android app yet (no APK offered, ADR 0164).

## Retrospective

- #1441's proof claimed `:android:lintDebug` green: its wrapper printed `EXIT 0` whatever Gradle answered, and the
  claim rested on that line, not on Gradle's own. Lint was red then too, with 8 errors in files neither CR touched
  (#1450). Next time: a check's claim names Gradle's exit code (`gradle rc=`) or its BUILD line, never a wrapper's.
- #1441's address rule was written before Android's definition was read to its end (*excludes cellular or VPN*): a
  home server over WireGuard would have been refused by the app. Next time: test a platform rule against every case
  the platform's own definition names, before the first pass.
