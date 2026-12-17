---
id: cr-apple-release-dmg
title: The Apple family's version from the tree, and the Mac's DMG built unsigned in Checks and signed at promotion
status: in-progress
satisfies: []
adrs: ["0164", "0165", "0139", "0091", "0123"]
invariants:
  - "the bytes a release ships are the bytes Checks built: signing adds signatures and changes no other byte (ADR 0164 decision 4)"
  - "a missing Apple certificate is a clear refusal, never a release without a signature and never a rebuild"
---

## Goal

The first part of [ADR 0164](../docs/decisions/0164-the-phone-and-mac-apps-ship-as-a-signed-apk-and-dmg-on-the-release-and-through-the-stores-where-a-platform-has-no-other-way.md)
for the Apple family: its version and build number counted from the tree (decision 3, ADR 0165 decision 3), the
measurement decision 4 asks first, and — only if that measurement holds — `veyq-<version>.dmg` built unsigned in Checks,
staged beside the desktop packages, and an `apple` job in `app-release.yml` that signs it in the environment
`apple-signing` and refuses without it. No notarization, no TestFlight, nothing for iPhone, iPad or Apple TV (decision 1:
no release file there).

## Context & constraints

- Measured 2026-12-17 on `origin/main` `0ece22c6e`: `src/mobile/apple/project.yml` sets `MARKETING_VERSION: "0.1.0"` and
  `CURRENT_PROJECT_VERSION: "1"`; `python3 scripts/app_family.py version apple` prints `1.17`; the families' file gives
  apple no `packages`; no CI job builds the Apple app (`grep -n xcodebuild .github/workflows/*.yml` finds nothing).
- The Mac target has no entitlements file in use (`CODE_SIGN_ENTITLEMENTS` is set for `sdk=iphone*` only); the share
  extension is iOS-only, so the Mac bundle is the app and its embedded `VeyqCore.framework`.
- The owner has no Apple account and no certificate yet. Everything is built so that it runs without them and refuses
  where one is needed.
- Another session (Android APK) edits `families.json`, `checks.yml`'s `apps-stage`, `app-release.yml` and
  `app_family.py` (`build-number`) at the same time; both are kept at the merge.

## Plan

1. **Version.** `app_family.py build-number <family>` (`major × 1 000 000 + minor`). The Apple project takes
   `MARKETING_VERSION` / `CURRENT_PROJECT_VERSION` from a config file xcodegen's pre-generation command writes from the
   count; a release build stamps *About veyq* with `--release`, a developer's says `dev`.
2. **Measure** decision 4 on a Mac with a self-made code-signing certificate standing in for Developer ID; record the
   result in ADR 0164 decision 4. If it fails: stop and report.
3. **Checks** builds the macOS Release unsigned, packs the DMG, smoke-starts a copy signed with a throwaway certificate
   on the runner, and keeps the unsigned DMG for `apps-stage`.
4. **Promotion**: `app-release.yml` gains `apple`, a signing job in `apple-signing` running the signing script that
   holds the payload to the staged one and refuses without the environment's certificate.
5. **Docs**: ADR 0164 Built line, decision 4 and Consequences; `infra/README.md` § Cutting a release (the owner's Apple
   steps); the site pages that verify release files.

## Done when

- `xcodebuild -project apple/Veyq.xcodeproj -target Veyq -sdk macosx build CODE_SIGNING_ALLOWED=NO` builds.
- `actionlint` clean; every `scripts/validate_*.py` and `scripts/*_selftest.py` green.
- A pull request against `main` whose Checks run builds the DMG on GitHub.

## Retrospective

(filled at the end)
