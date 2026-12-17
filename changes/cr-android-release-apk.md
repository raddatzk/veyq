---
id: cr-android-release-apk
title: The Android app's release APK — version from the tree, built unsigned in Checks, signed at promotion by app-release.yml
status: in-progress
satisfies: []
adrs: ["0164", "0165", "0139", "0091"]
invariants:
  - "the APK a release attaches carries exactly the ZIP entries Checks built and staged, byte for byte; only the APK Signing Block is added (ADR 0164 decision 4)"
  - "the release key is used only by a job in the environment `android-signing`, and the signer must be the certificate committed in the tree (ADR 0164 decision 5)"
  - "without the environment's secrets or the committed certificate the release refuses; nothing signs with another key"
---

## Goal

The first part of ADR 0164's order of building for Android (decisions 1–5): the version from the tree, a release APK
built unsigned and checked in Checks, staged beside the desktop packages, and signed with the project's own key when
`app-release.yml` promotes an `android` release. No Play upload (decision 6 is a later step).

## Context

- Measured 2026-12-17 on `origin/main` `0ece22c6e`: `src/mobile/android/build.gradle.kts` sets `versionCode = 1`,
  `versionName = "0.1.0"`; its stamp task always writes `dev`; no Checks job builds `:android` (`grep -n android
  .github/workflows/checks.yml`: only a comment and a `rm -rf` of the runner's SDK); `families.json`'s android has no
  `packages`; `app-release.yml` offers `linux` and `windows`.
- The desktops are the model: `run.py inputs`/`package --sign --smoke` in Checks, `msix_sign.py` at promotion
  (ADR 0139 decisions 7, 10, 12). A parallel session does the Apple side and touches `families.json`, `checks.yml`
  `apps-stage`, `app-release.yml` and `validate_release_identity.py` § 19 too: merged by keeping both.

## Plan

1. **Version.** `scripts/app_family.py build-number <family>` (`major × 1 000 000 + minor`, refused at a minor of a
   million). The release variant's `versionCode`/`versionName` are read lazily from it and its stamp is `--release`; the
   debug variant says `dev` (versionCode 1). A shallow checkout fails only a release build, with app_family's refusal.
2. **APK in Checks.** `src/mobile/android/package.py` (`build`, `sign-copy`, `smoke`): `assembleRelease` unsigned →
   `build/android/package/veyq-<version>.apk`; a copy signed with a throwaway key by `apksigner` (v2+v3, min SDK 31),
   verified and held to the staged entries by `scripts/apk_sign.py compare`; smoke-start on an emulator if the hosted
   runner can within a budget (measured on the PR's run). `families.json` android `packages.apk`; `checks.yml` job `apk`,
   `apps-stage` and `green` carry it.
3. **Release signing.** `scripts/apk_sign.py sign` in `app-release.yml`'s `apk-sign` (environment `android-signing`,
   secrets `ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`); the signer
   must be `src/mobile/android/release-signer.der` (`repo_layout.APK_CERTIFICATE`), committed by the owner later.
   `app_release.py check` refuses an android release before anything is written while that file is missing.
   `validate_release_identity.py` § 19 holds the job as it holds `msix-sign`.
4. **Docs.** ADR 0164's Built line and Consequences, ADR 0165's Built line, `infra/README.md` § Cutting a release,
   `site/` Verify it yourself and Install the app where they speak of the APK, `src/mobile/CLAUDE.md`.

## Done when

`./gradlew :android:assembleRelease :android:assembleDebug :android:testDebugUnitTest` green; `actionlint` clean; every
`scripts/validate_*.py` and `scripts/*_selftest.py` green; the site check green if touched; the PR's Checks run builds,
signs a copy of and verifies the APK on GitHub. Then this CR is deleted.
