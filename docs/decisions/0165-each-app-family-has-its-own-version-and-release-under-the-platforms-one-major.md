# ADR 0165 — Each app family has its own version and release, under the platform's one major

- Status: Accepted
- Built: partly (not run yet: `app-release.yml` and the apps' drafts, both owed to GitHub; *About veyq*'s line not yet seen on Windows; no family's package but the desktops', Android's APK and the Mac's DMG; Android's release APK names its version, a debug build `dev`, and so does an Apple release build ([ADR 0164](0164-the-phone-and-mac-apps-ship-as-a-signed-apk-and-dmg-on-the-release-and-through-the-stores-where-a-platform-has-no-other-way.md)))
- Date: 2026-12-16
- Model: [release-and-deployment](../crosscutting/release-and-deployment.md)

## Context

A release is one number for the whole tree: `<major>.<minor>`, the minor counting every commit since `VERSION` changed
([ADR 0057](0057-release-identity-and-deployment-recipe.md) § 1).
[ADR 0139](0139-the-desktop-apps-ship-as-a-flatpak-bundle-and-an-msix-built-in-checks-and-promoted-with-the-release.md)
put the desktop packages on that release. For a server and its web client, which always ship together, that is right. The
apps ship apart:

- A fix in one app would need a server release, and every other app a new package with nothing new in it.
- Apple and Google review on their own time, so "all at once" is never true for a store app.
- A person would be told to update an app in which nothing changed.

The server tolerates it already: an app is compatible by **major**, never by minor
([ADR 0085](0085-one-major-moved-on-a-yearly-train.md) decisions 1 and 5).

## Decision

1. **Five release lines.** The server (with the web client, admin-web and the tools, as today) and four app families:
   **android** (phone, tablet, TV: one APK), **apple** (iPhone, iPad, Apple TV, Mac: one Xcode project), **linux** and
   **windows**. Each is released when it has something to release, never because another is.

2. **The major stays the platform's one.** It says which servers an app speaks to. A family has no major of its own, and
   a new look is no reason for one.

3. **A family's minor counts the commits that touch that family** since `VERSION` changed: its own directory and what it
   is built from (the core, the applications' modules, the composition, the words, the theme, the contracts; for the
   desktops the bridge). The paths of each family stand in one file, `src/mobile/families.json`, which the version is computed from
   (`scripts/app_family.py`). Nobody keeps a
   number by hand, and a commit that changes nothing in a family leaves its version as it is. Documentation and tests
   count for no family.
   - The count takes every commit of a merge's both sides (git's `--full-history`): git's shorter default could let a
     merge lower it.
   - The count can fall when a path moves or leaves the list. **A release refuses a version that is not higher than the
     family's last one**; a store would refuse it anyway, later and less clearly.
   - The server's minor keeps counting every commit.

4. **A release of its own:** tag `<family>-v<major>.<minor>` (`android-v1.87`), an immutable GitHub Release with that
   family's files, its own notes and its own signed `manifest.json`, which names the family. **App releases are promoted
   and signed by a workflow of their own**, `app-release.yml`. Keyless signing names the workflow, so an app's manifest
   can never pass for a server's: `veyqctl` accepts `release.yml`'s signature alone. The server's release loses ADR
   0139's jobs and its manifest's `apps` key.
   - **An app release is never GitHub's "latest".** The install command of `veyqctl` downloads from
     `releases/latest/download`.
   - The `v…` tags stay the server's alone, which is what `veyqctl` and an instance's update check match.

5. **Still one pipeline and a promoted snapshot.** Checks builds all families of a commit, a snapshot names and signs
   them, and a release promotes one line of a snapshot: bytes, signing job and provenance as in ADR 0139 decisions 7, 8
   and 10. A family's release needs its commit's green Checks run, not a server release of that commit. It starts as the
   server's does: a draft waits on the release page, written from the pull requests' notes, and the owner runs the
   workflow.

6. **A new major leaves the apps first.** Every family that is distributed publishes a version that speaks the new major
   before the server's release of it (ADR 0085 decision 2).

7. **An app says which one it is.** *About veyq* shows family, version and commit. The version reaches no wire, as before
   (ADR 0057 § 4).

## Consequences

- **A fix in the core can mean four releases**, and a security fix does. They come from one snapshot, so it is four
  promotions and no second build. The advisory names the fixed version per family.
- "Which version do you have?" no longer says which code runs, unless the family is named with it. Decision 7 answers it.
- Two numbers cannot be compared across families: Android 1.87 may be newer than Linux 1.90.
- **A server release comes before the first app release.** An installed instance up to v1.318 reads GitHub's release
  list in one answer of at most 1 MiB and then hears of nothing new; app releases fill that list faster. The repair reads
  it in pages ([ADR 0097](0097-an-instance-looks-for-new-releases-and-mails-its-server-owner.md)) and helps only the
  instances that have it.
- **A pull request's release note names the apps apart:** what someone notices in one stands under **The apps** or the
  family's name, and reaches that family's draft alone (`scripts/release_notes.py`). A family that changed and has no
  such item gets a draft that cannot be released until a person writes one or throws it away.
- **What the docs site says.** [Install the app](../../site/src/content/docs/getting-started/install-the-app.mdx) (EN and DE)
  says that Linux and Windows have releases of their own, and [Verify it yourself](../../site/src/content/docs/security/verify-it-yourself.md)
  gives the command and the identity an app's file verifies under.
- **A release moves no other line:** each family's workflow runs in a queue of its own, and a Linux release never
  touches the environment that holds the Windows signer.

## Alternatives considered

- **One version for everything** (until now). Rejected for the three reasons above. Its advantage was real: one number
  named one commit for every part.
- **The tree's one number, but each family released when it needs it.** Close, and simpler to build. Rejected: numbers
  would jump by dozens between two releases of an app, and a family without a change would still get a new number with
  every commit.
- **A version kept by hand per family.** Rejected: five numbers someone has to remember, and the tree would no longer
  say what it is (ADR 0057 § 1).
- **A version per device** (iPad, Apple TV and Mac apart). Rejected: each Apple app is built from one project and one
  core, and the App Store keeps them under one app.
- **A repository of its own for the app releases.** It would keep the server's release list clean. Rejected: the tag
  would name no commit of the code, and the pipeline would need a write token for a second repository.
