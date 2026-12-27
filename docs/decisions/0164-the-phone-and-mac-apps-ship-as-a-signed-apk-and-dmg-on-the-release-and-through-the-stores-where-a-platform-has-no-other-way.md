# ADR 0164 — The phone and Mac apps ship as a signed APK and DMG on the release, and through the stores where a platform has no other way

- Status: Accepted
- Built: partly (built: decision 7's permission, which `NOTICE` and `CONTRIBUTING.md` carry; for Android decisions 3 and
  4 and the release key's half of 5 — the version from the tree, the APK built unsigned, checked and smoke-started in
  Checks and staged, and `app-release.yml`'s `apk-sign`, written and never run: the key, its certificate and the
  environment `android-signing` are the owner's; for Apple decision 3 (the version and build number from the tree) and
  decision 4 for the Mac — the DMG built unsigned in Checks (`dmg`) and staged, signed at promotion by `app-release.yml`'s
  `dmg-sign` in `apple-signing` and notarized, never run: the environment is the owner's;
  for iPhone and iPad the app built unsigned in Checks and staged, signed and handed to TestFlight by `testflight.yml` in
  `app-store`, never run; not built:
  nothing for Apple TV, Google Play's job and
  environment (decisions 5 and 6), decision 8)
- Date: 2026-12-16
- Model: [native-apps](../crosscutting/native-apps.md)
- Replaced in part: the Consequences' updates, for the Mac, by ADR 0166 (not built)

## Context

[ADR 0139](0139-the-desktop-apps-ship-as-a-flatpak-bundle-and-an-msix-built-in-checks-and-promoted-with-the-release.md)
decided how the Linux and Windows apps reach a person and left Android's and Apple's to their own record (inbox #884).
Those apps run from a developer's build only: no release key, no Apple team in `project.yml`, the version fixed at
`0.1.0` / `1` on both, and no CI job builds either.

What ADR 0139 rests on binds here too: a package anyone can build and install without a store, bytes a Checks run tested
and a release only signs ([ADR 0091](0091-one-pipeline-per-commit-a-release-promotes-a-tested-snapshot.md) decision 5),
the signer pinned in the tree. What differs:

- **Apple lets no one install an iPhone, iPad or Apple TV app from a file.** The EU's web distribution asks the
  developer for one of: a fee waiver (closed to individuals), a D&B risk rating, a stock listing, venture capital, a
  USD 1,000,000 letter of credit, an audit, or a million installs a year
  ([Apple](https://developer.apple.com/support/web-distribution-eu/), read 2026-12-16).
- **Android is closing.** From 2027 a certified device installs an app only if a developer with a verified identity
  registered its package; until then that binds store installs in a few countries. What stays for an unregistered app
  is `adb` and an "advanced flow" the person sets up once, with a day's wait
  ([Google's FAQ](https://developer.android.com/developer-verification/guides/faq), read 2026-12-16).
- **The App Store's terms restrict what a recipient may do with a copy**, and the AGPL (§ 10) lets a distributor add no
  restriction. A sole copyright holder may permit it all the same; once someone else's code is in, only every holder
  together may. veyq takes contributions under AGPL-3.0-only, with no right to relicense
  ([ADR 0095](0095-contributions-come-in-under-the-agpl-with-a-dco-sign-off.md)), and has one author so far.

## Decision

1. **Channels.**

   | Platform | On the release | Store |
   |---|---|---|
   | Android, Android TV | `veyq-<version>.apk`, signed | Google Play |
   | macOS | `veyq-<version>.dmg`, Developer ID signed and notarized | none |
   | iPhone, iPad, Apple TV | none: Apple offers no way | App Store, TestFlight first |

   The release file comes first where a platform allows one; a store is added on top. No Mac App Store: it demands the
   sandbox, which the Mac app does not run in. F-Droid is a later topic of its own: it publishes a developer's own
   signature only for a reproducible build, and none of our builds is one.

2. **Two Android signatures, the release's key never at Google.** The APK is signed by a key of the project's own. Play
   signs with a key Google generates, and gets an upload key that signs nothing a person installs. Google would accept
   a copy of our key, and a person could then move between the two without reinstalling; but Google could then sign an
   APK that replaces the release's, and the release's file is the one for people who trust no store. The cost: moving
   from one to the other means uninstalling, which loses the device's trust, its offline store and any write not yet
   sent. The install page says so.

3. **Identity and version come from the tree.** The id is `app.veyq` on every platform of this record, permanent once
   people install it. Android and Apple each have a version and a release of their own
   ([ADR 0165](0165-each-app-family-has-its-own-version-and-release-under-the-platforms-one-major.md)); "the release" in this record is that one. Android's
   `versionCode` and Apple's build number are `major × 1 000 000 + minor`, so they rise with every release of `main`.
   A fix on an older major's release branch goes to no store: its number would be lower, and the newer app speaks the
   older major anyway ([ADR 0085](0085-one-major-moved-on-a-yearly-train.md) decision 5).

4. **Built unsigned in Checks, signed at promotion, the payload held unchanged**, as ADR 0139 decisions 7 and 10 do it
   for the MSIX. Checks builds the release variants, smoke-runs a copy signed with a throwaway key, and stages them
   beside the desktop packages.
   - **APK:** `apksigner`, schemes v2 and v3 only (minSdk 31 needs no v1). The job refuses unless every ZIP entry is
     byte-identical to the staged file's and the signer is the certificate committed in the tree.
   - **Apple:** signing rewrites each executable and adds a provisioning profile, so "unchanged" has to be defined: every
     other file byte-identical, each executable equal once its signature is removed. **Measured, it holds**
     (2026-12-17, Xcode 27.3 on macOS 27.2, this tree at `0ece22c6e`): the macOS Release built with
     `CODE_SIGNING_ALLOWED=NO` carries only the linker's ad-hoc signature, and its bundle is one executable — VeyqCore is
     linked statically there and the share extension is iOS's. Signed afterwards inside out with the hardened runtime
     and `Veyq/Veyq.entitlements`, it verifies strictly; signing added `Contents/_CodeSignature/CodeResources` alone, every
     other file stayed byte-identical, and after `codesign --remove-signature` the two executables differed in two bytes,
     `__LINKEDIT`'s `vmsize`, rounded from the signature's size — the field the rule zeroes (`scripts/dmg_sign.py`,
     `compare`). The same held with the entitlements a team adds (`com.apple.application-identifier`, the team's,
     `keychain-access-groups`) and a file standing in for `embedded.provisionprofile`. The signed copy, opened through
     LaunchServices, showed its sign-in. **The stand-in** was a self-made code-signing certificate in a keychain of its
     own, trusted nowhere: it proves the file rule and that `codesign` signs the unsigned build with its entitlements;
     it does not prove Apple's chain, a secure timestamp, notarization (whose checks — hardened runtime, no
     `get-task-allow` — the signature meets on paper), stapling, or that a real profile allows the team's entitlements
     at launch. Those are the owner's first pass with a real Developer ID.
   - The APK and the DMG are listed in their family's signed manifest and get a `cosign sign-blob` bundle.

5. **Each key in a GitHub environment only its own job names:** `android-signing` (the release key), `play-store` (the
   upload key and a service account), `apple-signing` (the Developer ID certificate, its provisioning profile and the notary's API key) and `app-store` (the Apple
   Distribution certificate, the App Store profiles and an App Store Connect API key), each open to `main` and `release/*`
   alone, `app-store` to `main` only (decision 3). **The Android release key is also kept offline in two places:** lost, no installed APK
   can ever be updated again, and the package cannot be registered with Google.

6. **A store never holds up a release.** The upload runs after the promotion, in jobs of their own. Every release goes to
   TestFlight and to a Play testing track by itself; sending one to everybody is the owner's click. A refused review
   delays that store and nothing else. A server major leaves only once the apps that speak it are in the stores
   (ADR 0085's release order).

7. **An App Store permission on the AGPL**, granted before the first outside contribution: `NOTICE` holds its text, and
   [ADR 0095](0095-contributions-come-in-under-the-agpl-with-a-dco-sign-off.md) decision 1 why it is needed and what it
   does not allow. Every library in the Apple app must be under a licence that the App Store's terms do not break either,
   which a check of the dependency list holds.

8. **What the stores ask for, and our answer.**
   - **A login for the reviewer** (Apple 2.1): an instance reachable from the internet with a throwaway account and no
     real content. It exists for the review alone, and nothing else depends on it.
   - **User content** (Apple 1.2 asks for a filter, a report, a block and a contact). Built, each instance's
     own: reporting, moderation, a moderator's block of a guest and the Server Owner's of a member's sign-in
     ([ADR 0093](0093-a-report-opens-one-window-for-the-moderator-and-a-hold-copies-never-blocks.md) § 6). No server-side filter is possible, since the server sees ciphertext.
     We say that in the review notes; no scan on the device is built to please a review.
   - **Encryption:** veyq encrypts with standard algorithms from its own libraries, not the system's, so Apple asks for
     a French declaration before the app is offered in France
     ([Apple](https://developer.apple.com/help/app-store-connect/reference/app-information/export-compliance-documentation-for-encryption/)).
     French law asks it of whoever supplies cryptography in France, by any channel, unless an exemption applies
     ([décret 2007-663](https://www.legifrance.gouv.fr/jorf/id/JORFTEXT000000646995)). So it is filed once, for veyq as a
     whole, server included, as [Debian](https://www.debian.org/legal/anssi.fr.html) did. Whether an exemption covers veyq
     is open. Until it is filed, the App Store listing leaves France out.
   - **Android's media permissions** (`READ_MEDIA_IMAGES`, `READ_MEDIA_VIDEO`) need Google's approval. The reason is real:
     the system picker strips a photo's place and name. If Google refuses, the Play build alone uses the picker and the
     app says what is lost.
   - **A privacy policy** at a public address, covering the app: [Privacy in the veyq apps](../../site/src/content/docs/privacy/apps.md).

## Consequences

- **The store accounts are a person's, not an organization's.** So Apple shows the owner's legal name as the seller and
  Google the account's legal name, and Play first asks for a test with 12 people over 14 days. Apple costs USD 99 a
  year, Google USD 25. An organization would need a legal entity with a D-U-N-S number.
- **The owner declares no trader** under the EU's Digital Services Act, so no address or phone number is published for
  that reason. The declaration is about the person's activity, so it is looked at again if veyq ever earns money: a paid
  app, a paid service, or hosting sold under the name.
- **France waits.** The declaration of decision 8 is not filed and has no date. Until it is, the App Store listing leaves
  France out. Whether the releases on GitHub need it too is open, and is not settled by waiting.
- **Owed by the owner before anything is listed:** Google's account (Apple's exists: the team above), the Android key, the Apple certificates, the three
  environments, and the registration of `app.veyq` with Google.
- **The local network came before the APK** (inbox #1441, built 2026-12-17): Android 17 keeps an app off a home network,
  which is where a self-hosted server stands, until the person allows it. The app declares `ACCESS_LOCAL_NETWORK`, asks
  for it whenever a way in is kept from a server at home, and says so at once when refused
  ([native-apps § Built, by area](../crosscutting/native-apps.md#built-by-area); inbox #1449 for the ways beyond the
  sign-in and the unlock).
- **A self-built Android app gets harder from 2027 on.** Someone who builds `app.veyq` with their own key cannot register
  it: they use `adb`, the advanced flow, or an id and account of their own. The docs say so; nothing of ours can lift it.
- **On an iPhone, Apple is a party to the delivery.** It can withhold an app, pull it, and delivers the bytes itself; on
  Play, Google signs them. Neither is the instance's operator, so [ADR 0026](0026-client-trust-tiers.md)'s tier stands,
  but a person trusts the store as well. *Known limitations* names it with the first listing. Who wants no store on an
  iPhone builds the app with their own Apple account, or uses the web client.
- **The Mac app keeps the device trust only in a team's build**: the ad-hoc build never does (native-apps § Platforms),
  since the Keychain gives an app without an access group nothing. A release is therefore signed with the team's
  entitlements beside the committed ones — the app's and the team's identifier and the Keychain group `app.veyq.shared` —
  and carries the Developer ID provisioning profile that grants them (`Contents/embedded.provisionprofile`; built
  2026-12-27). Passed that day on the owner's Mac: a copy signed so with the real Developer ID and profile started, and
  kept its sign-in across a restart. `dmg_sign.py` refuses a profile of another app, team, certificate or kind. The committed file stays without
  them, because macOS does not start an app that claims them with no profile, which a self-built one has not.
- **The Mac app is notarized twice** (built 2026-12-27, no real run yet): `dmg-sign` submits the signed app, staples its
  ticket, packs the DMG around it, then submits and staples the DMG, and asks Gatekeeper about each. The app carries a
  ticket of its own because a person drags it out of the image. The ticket is one file, `Contents/CodeResources`, which
  decision 4's rule allows after the notarization and never before. The team in `src/mobile/apple/release-signer.json`,
  `MDQY93XVHF`, already signs and notarizes the owner's other Mac apps (owner 2026-12-21), and the order is theirs.
- **What a person checks of the DMG**, its cosign bundle, its manifest entry and its Developer ID signer, is
  [Verify it yourself](../../site/src/content/docs/security/verify-it-yourself.md) § the app's packages.
- **Updates:** the stores update by themselves. The APK is replaced by hand, as the desktop packages are (inbox #883);
  the Mac app updates itself through Sparkle from a signed feed, and Homebrew installs it from the owner's tap
  ([ADR 0166](0166-the-mac-app-updates-itself-through-sparkle-from-a-signed-feed-and-installs-through-the-owners-homebrew-tap.md)).
- **Order of building:** the version from the tree and release builds in Checks; the APK; the DMG; TestFlight; Play; the
  App Store. Each is usable without the next.
- **As built for Android** (2026-12-17): the release variant's `versionName` and `versionCode` are read from
  `scripts/app_family.py` (`version`, `build-number`) when a release task runs, so a debug build says `dev` and a
  shallow checkout fails only a release build. Checks' `apk` job (`src/mobile/android/package.py all --smoke`) builds
  the unsigned APK, signs a copy with a key made for that run through the release's own path (`scripts/apk_sign.py`:
  apksigner of the pinned build tools, v2 and v3 alone, `apksigner verify`, `zipalign -c`, every entry the staged one's)
  and starts it on an emulator until it shows its sign-in. Signing with v2 and v3 adds zeros after the entries up to the
  next 4 KiB, then the signing block, and moves the central directory's offset; nothing else changes (measured on a
  release APK and its copy, apksigner 36.0.0). The signer is pinned as `src/mobile/android/release-signer.der`; until
  the owner commits it, `app-release.yml` refuses an Android release at `check`, and the manifest holds the signed APK to
  the staged bytes and that certificate once more, outside the job that held the key. The APK is about 83 MB: no
  shrinking (R8) runs, which a later step may weigh against what it changes in the bytes Checks tests.
- **As built for iPhone and iPad** (2026-12-27): Checks' `dmg` job also builds the app for `iphoneos` unsigned
  (`src/mobile/apple/run.py ipa --smoke`, on the same Mac, since GitHub has few) and signs a copy with a throwaway
  certificate under the payload rule of decision 4; `families.json` marks the package `store`, so it is staged and signed
  with the snapshot and no release carries it. `testflight.yml` is started by hand and takes the newest snapshot of `main`,
  released or not: a TestFlight build is how a release is tried on a real device before it is one. That every release goes there by itself (decision 6) follows once
  an Apple release has run. `scripts/ipa_sign.py` refuses a profile that is not the bundle's own App Store one. An iPhone executable built unsigned carries
  no signature, not even the linker's: signing adds one load command and up to 15 zero bytes, which the rule now removes
  too (measured on this build, Xcode 27.3). The app
  declares why it calls the APIs Apple asks a reason for (`Veyq/PrivacyInfo.xcprivacy`) and turns every way on an iPad;
  App Store Connect is remembered to refuse a build without either. Apple's own checks have seen no build yet.
- **What the docs site says.** [Verify it yourself](../../site/src/content/docs/security/verify-it-yourself.md) gives how
  an APK's file and its signer are checked. Install the app offers no APK yet: that waits for the first Android release
  and for inbox #1441 (above).

## Alternatives considered

- **Stores only.** Rejected: a person could then install veyq on no device without Apple's or Google's consent, though
  Android and macOS do not force that.
- **One Android key for the release and Play.** Rejected for decision 2's reason. It is the more convenient answer, and
  the only one of the two that cannot be taken back: a key Google has seen stays seen.
- **An alternative marketplace or web distribution in the EU.** Rejected: the conditions above, and it would reach the EU
  alone.
- **Leaving iPhones to the web client.** The way to avoid decision 7 entirely. Rejected: offline content, the share sheet
  and a client the operator does not serve exist only in the app.
- **The Mac App Store beside the DMG.** Rejected for now: the sandbox changes the file access, the Keychain and the
  camera path of an app that has none of it today, for a second way to the same Mac.
