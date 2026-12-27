# ADR 0166 — The Mac app updates itself through Sparkle from a signed feed, and installs through the owner's Homebrew tap

- Status: Accepted
- Built: partly (decision 7 without `auto_updates`, never run: the cask's template, `scripts/homebrew_cask.py` and
  `app-release.yml`'s `cask`; the environment `homebrew-tap` is the owner's. Not built: Sparkle, decisions 1 to 6)
- Date: 2026-12-21
- Model: [native-apps](../crosscutting/native-apps.md)

## Context

[ADR 0164](0164-the-phone-and-mac-apps-ship-as-a-signed-apk-and-dmg-on-the-release-and-through-the-stores-where-a-platform-has-no-other-way.md)
ships the Mac app as a Developer ID signed, notarized DMG on the Apple family's release, with no store, and left updates to
the person (inbox #883). On a Mac, the usual answer to both is [Sparkle](https://sparkle-project.org), and the usual way
to install is Homebrew. The owner runs both for their other Mac apps: tapboard, shareparty and sshvault are signed by the
same Apple team, update through Sparkle and are installed from `github.com/raddatzk/homebrew-tap`, whose casks each app's
release workflow pushes (tapboard's `docs/RELEASE.md`, read 2026-12-21).

veyq cannot copy that recipe as it is:

- **Its feed has no stable URL on GitHub.** tapboard reads `releases/latest/download/appcast.xml`, but an app release is
  never GitHub's "latest", which is the server's ([ADR 0165](0165-each-app-family-has-its-own-version-and-release-under-the-platforms-one-major.md)
  decision 4), and releases are immutable.
- **The bytes are fixed before signing.** The DMG is built in Checks and only signed at promotion, its payload held
  unchanged (ADR 0164 decision 4). Sparkle adds code that has to be signed with the team's identity: a bare
  `Autoupdate` executable, `Updater.app` and two XPC services inside `Sparkle.framework`, which `scripts/dmg_sign.py`'s
  walk over nested *bundles* would not all reach.
- **An update check contacts a third party.** It reveals the Mac's address and the app's version to the feed's host. That
  is personal data under the GDPR, so the privacy notice has to name it and the person has to choose it.

Facts from Sparkle's documentation (read 2026-12-21; the latest release is 2.11.0, MIT): an update archive may be a DMG.
Since 2.9 a feed can be signed (`SURequireSignedFeed`, which needs `SUVerifyUpdateBeforeExtraction`). Since 2.11 a feed
can be bound to the bundle id (`SURequireFeedBundleIdentifier`). Unless `SUEnableAutomaticChecks` is set, the person is
asked on the app's second launch whether it may check by itself. System profiling is off by default. A non-sandboxed app
may remove the XPC services. The helpers are to be signed inside out, never with `--deep`.

From Homebrew's documentation (read 2026-12-21): official casks must pass Gatekeeper. Since Homebrew 6.0 a third-party
tap needs one `brew trust`. A self-submitted cask enters `homebrew/cask` only from 225 stars, 90 forks or 90 watchers.

## Decision

1. **Sparkle 2 in the Mac app, and only in a release build.** The package is linked into the macOS destination alone, at
   a pinned version. `SUFeedURL` and `SUPublicEDKey` are written only when `run.py dmg` builds a release
   (`VEYQ_RELEASE_BUILD=YES`, as the build stamp already is). Any other build, whether a developer's, Checks' smoke copy or
   someone's own build under their own team, has no updater, and *About veyq* says that this build does not update
   itself. Only the project's release can then offer an update, and a build signed by another team never tries ours.

2. **The person chooses whether it checks.** `SUEnableAutomaticChecks` stays unset: Sparkle asks on the second launch, and
   checks once a day after a yes (owner 2026-12-21). It downloads and installs only when the person allows that too
   (`SUAutomaticallyUpdate` is NO, and the option is offered). *Check for Updates…* is always in the app menu.
   `SUEnableSystemProfiling` is NO, stated, not left to a default. An update's relaunch goes through the app's own quit,
   so the question before dropping uploads ([ADR 0145](0145-the-apps-uploads-go-on-with-the-app-left-and-show-in-the-gallery-a-desktop-asks-before-a-quit-drops-them.md))
   asks there as well.

3. **The update is the release's DMG**, the file cosign signs and the manifest lists. There is no second archive (tapboard
   ships a zip beside its DMG). Sparkle and Homebrew both install from that file.

4. **Two signatures, and a signed feed.** Each update is signed with Developer ID and with a Sparkle EdDSA key of veyq's
   own, which no other app of the owner's shares. Sparkle accepts an update only if both hold.
   - The private key is a secret of `apple-signing`. Like the Android release key (ADR 0164 decision 5), it is kept
     offline in two places, since a lost key leaves every install accepting only a rotation through Developer ID. The
     public half is committed in the tree.
   - The feed is signed (`SURequireSignedFeed`, `SUVerifyUpdateBeforeExtraction`, `SURequireFeedBundleIdentifier` with
     `app.veyq`). So its host can withhold an update, but it cannot change what is offered or the release notes that
     Sparkle renders.
   - `dmg-sign` writes the feed after the DMG is notarized and stapled, so the EdDSA signature covers the final bytes.
     The feed holds one item, with `sparkle:minimumSystemVersion` 26.0 and `sparkle:hardwareRequirements` arm64, and the
     release notes are embedded and signed with it. It is an asset of the release (`appcast.xml`), listed in the manifest
     with its own cosign bundle.

5. **The feed's address is `https://veyq.app/appcast/apple.xml`.** `site.yml` copies the `appcast.xml` of the
   highest-numbered `apple-v…` release there, byte for byte, and holds no key. `app-release.yml`'s `publish` starts that
   run by `workflow_dispatch` (`actions: write`) once an Apple release is out. The weekly run is the fallback. A fix on an
   older major's branch has a lower number, so it never becomes the feed: it reaches no store either (ADR 0164
   decision 3).

6. **`dmg-sign` signs every Mach-O inside out, not every bundle.** The build removes Sparkle's XPC services, which a
   non-sandboxed app does not use, as Sparkle's own documentation allows. `dmg_sign.py` then signs each nested
   executable and bundle deepest first: `Autoupdate`, `Updater.app`, `Sparkle.framework`, `VeyqCore.framework`, the app.
   Its payload rule already holds every Mach-O equal once its signature is removed. The first measurement is Checks'
   smoke signing (`run.py dmg --smoke`, the throwaway identity), before any real release.

7. **Homebrew installs from the owner's existing tap.** The cask `veyq` lives in `github.com/raddatzk/homebrew-tap`
   (owner 2026-12-21), as `Casks/veyq.rb`: the release's DMG with its `sha256`, `auto_updates true`,
   `depends_on arch: :arm64`, `depends_on macos: :tahoe`, `uninstall quit: "app.veyq"` and a `zap` of the app's
   containers. Its template is in this tree beside the Apple app. A job `cask` runs after `publish` in an environment
   `homebrew-tap` of its own. Its one secret is a fine-grained token with contents write on that one repository. It
   renders the cask and pushes it, as the sibling apps' workflows do. Like a store upload, it never holds up a release
   (ADR 0164 decision 6). A person runs `brew trust --cask raddatzk/tap/veyq` once, then
   `brew install --cask raddatzk/tap/veyq`. `homebrew/cask` is a later step, open once veyq meets its notability rule.
   The cask then moves there (`cask_renames.json`).
   **It comes before Sparkle** (owner 2026-12-27): until the app updates itself the cask says no `auto_updates`, so
   `brew upgrade` brings the next release; Sparkle's build adds the line. A cask never goes back to a lower version, so a
   fix on an older major's branch leaves it alone.

## Consequences

- **Notarization comes first.** Without it Gatekeeper refuses Sparkle's update and Homebrew's install alike. So nothing
  here ships before ADR 0164's notarization has run once (built 2026-12-27).
- **The privacy notice changes before the first release with Sparkle.** It names the check against `veyq.app` (served by
  GitHub Pages), what a request carries (the address, the app and its version), and the download from GitHub. That is a
  legal duty, and the cheap safe side, the prompt before any check, is decision 2 (inbox #942 holds the rest of the
  notice's app passages).
- **Owed by the owner:** the EdDSA key (`generate_keys` with a keychain account of its own), its two offline copies, its
  secret in `apple-signing`, and the environment `homebrew-tap` with its token. The team is `MDQY93XVHF`, the sibling apps' (owner
  2026-12-21); it is pinned in `src/mobile/apple/release-signer.json`.
- **The Sparkle pin needs an updater** ([ADR 0158](0158-every-pin-has-an-updater-a-self-hosted-renovate-proposes-each-bump-with-what-moves-with-it.md)).
  It is the Apple app's first Swift package, and `project.yml` is no manifest Renovate reads by itself.
- **The Mac is the first platform with an update channel.** inbox #883 stays open for Linux and Windows. Android's APK
  is still replaced by hand.
- **The token reaches a repository that holds other apps' casks.** A compromised `cask` job could change them. A
  fine-grained token cannot be scoped to a path, so the environment's protection (only `main` and `release/*`) is the
  bound, as for the stores' credentials.
- **What the docs site says**, once built: *Install the app* gives the brew command, the trust step and the prompt on the
  second launch. *Verify it yourself* gives the feed's signature and what it proves.

## Alternatives considered

- **Updates by hand, as now.** Rejected: on a Mac the person has no store to catch a security fix, and ADR 0165 already
  expects a core fix to mean an Apple release.
- **Only a notice that a newer version exists.** Rejected: it does the half that costs as much as the whole (a feed, its
  host, the privacy notice) and leaves the install to the person.
- **The feed as a release asset at a fixed tag.** Impossible: releases are immutable, and no app release is "latest".
- **No signed feed, as tapboard does.** Rejected: the feed's host (GitHub Pages behind veyq.app's DNS) is not the
  release's signer, and Sparkle renders the release notes it serves.
- **Checks without asking.** Rejected by the owner: a third party learns the address of every installed Mac without a
  choice.
- **The tap's own workflow pulls each release** (no token into another repository, the reason ADR 0165 gave against a
  second repository). Rejected: the tap is shared with apps that all push, and the cask's logic would live outside this
  tree, where veyq's checks do not see it.
- **`homebrew/cask` now.** Not open: veyq does not yet meet its notability rule.
