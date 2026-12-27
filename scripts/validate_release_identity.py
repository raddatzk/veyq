#!/usr/bin/env python3
"""Guard that a veyq release has an identity, that the identity comes from the tree, and that every artifact
naming a release names a shape the pipeline actually emits (ADR 0057).

**What it asserts.** Seventeen things (11 retired from this pipeline with the release kind, below), in the order a
snapshot happens. **Two files, one path of bytes** (ADR 0091 decisions 2 and 5, amended 2026-11-07,
cr-workflows-split-pipeline-callers): `checks.yml` is the pipeline — every push and pull request — and a push to `main`
or `release/<major>.x` STAGES its images (`kind == 'stage'`); `publish.yml` runs no pipeline and builds nothing, and
signs and names what the publishable commit's wholly green Checks push run staged
(`needs.checks-run.outputs.kind == 'snapshot'`). "The file" below is both files' jobs read together, each job answering to its own file's gate; what is one file's
says so. What the split holds besides: no job of a pull request's run writes (`build` and `apps-stage`, the two jobs
with `packages: write`, run on a push alone; `build-local` is `build`'s matrix and steps for a pull request); ORAS
writes in checks.yml from `apps-stage` alone, pushes `veyq-apps:build-<sha>-<platform>` and nothing else, and that
job checks out nothing, so its token meets no code of the commit (the desktop apps' packages, ADR 0139 decision 10); no
job of checks.yml asks for
`id-token`; `snapshot`, `snapshot-tag` and `checks-run` are publish.yml's own (keyless signing names the file holding
the signing job); publish.yml calls no workflow, builds nothing, downloads artifacts only from the run `checks-run`
verified, runs `scripts/snapshot.py checks-run` (exactly `contents: read`, `actions: read`) before its snapshot and
`snapshot.py staged` before the snapshot's first write, names the Checks run in each attestation, and deletes staging
images only from its schedule-only `staging-retention` through `scripts/staging_retention.py`; and the names
`snapshot.py` reads a Checks run by (the gate's, the lane's, the build matrix's images) are checks.yml's. And every
name a snapshot writes is the **publishable commit**'s (amended 2026-11-08): `checks-run` starts at `$GITHUB_SHA` and
outputs the commit it checked (HEAD, or a docs-only HEAD's newest tested ancestor); no step of `snapshot` or
`snapshot-tag` reads `$GITHUB_SHA`, each checks out `needs.checks-run.outputs.commit`, each `$COMMIT` it uses is set
from it, every `sha-` name and `--commit` is `$COMMIT`, and the staged-bytes check, the write-once refusal, the
manifests, the image signatures, the predicates and the tag each name it.

  1. **`VERSION` exists at the repository root and holds the major alone.** With the history it *is* the release
     identity (ADR 0057 §1): the minor is the number of commits since `VERSION` last changed, so a checkout
     answers what it is, with no network call and no registry — and no tree can hold the minor. `veyqctl`'s `MAJOR` is
     that major (ADR 0096 decision 9), and its `RELEASE` line is there once and unstamped, for the producer to stamp.
  2. **The publish workflow derives the version from the tree, offline.** The `version` job's compute step is
     *executed* here, inside a throwaway git repository this guard builds — `VERSION` changed twice, then a
     known number of commits, an older commit carrying an older `snapshot-` tag, plus a shallow clone of it and a
     clone whose HEAD carries its own `snapshot-` tag — so the minor is asserted against a known count, never
     against this repository's own history, which moves. Scenarios: a push to `main` and to `release/<major>.x`, and
     one to `main` whose HEAD already carries its snapshot (kind `stage`); a pull request, a push to a branch that
     disagrees with the tree or is not a release branch, and a local run (`runner.environment` `local`, as
     `scripts/run_pipeline.py` sets it) of a push to `main` and to a feature branch (kind `none`), every one stamping
     `<major>.<minor>` and never `-SNAPSHOT` (ADR 0091 decision 5) — and, each must FAIL, a shallow checkout. Executing it is the only
     honest way to assert what a publish *would* stamp; reading it would only
     assert what it looks like. The step is also held to declaring no network tool at all (a `git` that talks to
     a remote included), because a version a registry decides is not an identity (ADR 0057 § Rejected), and to
     receiving each input the scenarios set from the expression a run sets it from. `scripts/release_assets.py`
     counts the release a second time, to name the release's assets, and is held to the step's count on the same
     history and to refusing the shallow clone.
  3. **Only a staging push and a publish write; a snapshot refuses to replace itself, and its one git ref is
     `snapshot-…`.** Every write in the files — found by what a step does (a login or build-push action, or a `run:`
     that pushes, logs in, signs or attests), never listed — is gated by its step, its job or its push input on its
     file's gate (`needs.version.outputs.kind == 'stage'` in checks.yml, `needs.checks-run.outputs.kind == 'snapshot'`
     in publish.yml), so a pull request (an updater's included) and a local run write nothing.
     `workflow_dispatch` takes no input: a dispatch is a snapshot now, by hand, and a release is a promotion in a
     workflow of its own. The `snapshot` job holds `packages: write` and `id-token: write` and never `contents: write`; the
     `snapshot-tag` job needs it, is gated the same way and holds exactly `contents: write`; a ref write (`git push`, or
     `gh api … git/refs`, the way the tag is created) runs in that job alone, as `snapshot-${VERSION}` and never a `v…` name, and no step writes a GitHub Release — but the `release-draft`
     job's one draft (cr-release-draft-from-publish): exactly `contents: write` and `pull-requests: read`, after a green
     `snapshot-tag` and on `main` only, its one create-or-edit line behind its `draft == true` check, and no publishing,
     upload or `gh release` beside it. The `snapshot` job's
     refusal (`scripts/snapshot.py check-unpublished`) and the tag step are keyed on the *tree-derived* version, force
     nothing, and the refusal comes before the job's first write. The `build` job stamps the same value
     into the image as `VEYQ_VERSION`, which is what the running instance later reports — and every build-arg it
     stamps is declared by the target stage each matrix entry publishes, and by **no other stage** of that entry's
     Dockerfile (nor before its first `FROM`) — per entry: a build step gated `if: matrix.image == '<x>'` (or `!=`)
     stamps only the entries it builds, so the tools image's major entry (ADR 0098) is held to the tools image alone,
     and every entry must receive `VEYQ_VERSION` from some step. The stage that compiles the web client is served to anyone before any
     login, so a stamp it could read is a release on the pre-auth surface (ADR 0057 §4); a stamp the target does not
     declare is one Docker drops without a word. Both found by stage, from the build matrix, never listed.
 12. **The image's labels name the build that made it.** Each published target stage sets
     `org.opencontainers.image.version` and `.revision` from `${VEYQ_VERSION}` and `${VEYQ_REVISION}`, after it
     declares both, and its `.title` is the matrix's image name; the `build` job stamps `VEYQ_REVISION` into every
     entry; and no step of the file passes a label to a build (`labels:` on a build-push action, `--label` on a
     `docker build`), because a passed label overrides the Dockerfile's. Its premise is BuildKit's: a `LABEL` is image
     config, never a cached layer, so a fully cached build still carries the stamps it was given — measured
     2026-10-24 on the admin image (round 2 of the heavy stage: every layer cached from 2026-10-23, `Created`
     2026-10-23, `revision` the commit built), and re-measured on demand by `scripts/image_identity_cache_proof.py`,
     which builds each target at two revisions on a warm cache and also refuses an OCI label the base image lends.
  9. **The snapshot waits on every stage** (ADR 0091 decision 2). The workflow is the one pipeline per commit, and
     its image build starts beside the tests instead of after them — which is sound only while nothing it builds is
     published before every stage is green. So every other job of `checks.yml` is in its gate job's (`green`)
     `needs:`, found by reading the file's jobs, never listed; the gate is `if: always()` with one step whose `PASSED`
     is the condition and which fails unless it is `true` — never skipped behind a red stage, since `main`'s ruleset
     counts a skipped required check as passed (#107, 2026-12-19) — and that condition requires
     `needs.<job>.result == 'success'` of every need, the exceptions a job that runs by design on no event (`if:
     false`, as the jar-level upgrade proof was until the first release) or on one event alone (`if: github.event_name == '<event>'`, the two image
     builds), whose `skipped` it may accept alongside `success`, and a push-only lane (`PUSH_ONLY_LANES`, lane L3) or
     any stage a pull request may skip (the native apps' jobs when its change cannot reach them, ADR 0091 decision 2
     amended 2026-12-18), accepted by exactly two terms — `success` unless the event is a pull request, and `success`
     or `skipped` — so only a pull request may skip it; and `snapshot` is gated on `checks-run`'s verdict,
     which publishes only a Checks run whose gate concluded `success` (scripts/snapshot.py, selftested).
 10. **The snapshot waits on lanes L1, L2 and L3** (ADR 0090 decision 2, ADR 0091 decision 3). Assertion 9 holds the
     snapshot to the jobs the file has, and cannot see one that is gone; so the job of each lane — found by the
     orchestrator it runs (`LANE_ORCHESTRATORS`: `scripts/run_stack_e2e.py`, `scripts/run_stack_upgrade.py`,
     `scripts/run_stack_restore.py`), never by its name — must exist, need `build`, run on every architecture the build
     matrix publishes (lane L1; lanes L2 and L3, which prove the data path, on a non-empty subset of them — amd64, ADR
     0091 decision 6 amended 2026-11-27), and be in the gate's `needs:` with `needs.<lane>.result == 'success'` among
     its `&&` terms (lane L3, which runs on a push alone — `github.event_name == 'push'` an `&&` term of its `if:`, and no
     other lane's — by assertion 9's two push-only terms); and lane L2's job is named as `scripts/snapshot.py` reads it
     (`UPGRADE_JOB_NAME`), as L1's is.
 13. **Each lane's result is attested by the snapshot, never by the lane** (ADR 0091 decision 5). Each lane's job
     records each green leg (`scripts/snapshot.py lane-result --lane <its lane>`, gated like every write; lane L2's with
     `--predecessor` and lane L3's with `--backups`, no other lane's) and holds no `id-token`; the `snapshot` job
     assembles each lane's predicates once (`scripts/snapshot.py predicates --lane <lane>`) with `--arch` and `--shard`
     equal to that lane's matrix `arch` and its leg key (L1's `domain`, L2's `leg`, L3's `shard`), read from the file,
     and runs `cosign attest --type
     "$PREDICATE_TYPE"` with that variable set to `scripts/snapshot.py`'s `PREDICATE_TYPE`, after the predicates and
     after every image signature.
 11. **(Retired here.)** A release's one immutable GitHub Release, created last (ADR 0096 decision 3), left this
     pipeline with the release kind: a release is a promotion of a snapshot in a workflow of its own, and assertion
     14 holds it there. What stays of it here: **the
     cosign that signs is the line operators verify with** (inbox #474): exactly one `sigstore/cosign-installer` step
     in the file outside the stack lanes' jobs, in the `snapshot` job before every step that runs `cosign` (lane L2's
     installer is a cosign that verifies, through the starting release's `veyqctl`, and lane L3's one that verifies the
     archive's signature, each held to the same version as release.yml's), with `cosign-release` an exact
     `v<major>.<minor>.<patch>` no older than `src/tools/veyqctl.py`'s `COSIGN_MIN_VERSION` — never the installer's
     default, which lags — and no `cosign` line anywhere passes the deprecated flag that chose the bundle format
     (cosign 3 writes the Sigstore bundle by default, and only its `=false` spelling still writes the legacy one).
 14. **The promotion** (`.github/workflows/release.yml`, ADR 0091 decision 5): the file the release identity names
     exists; it is started by `workflow_dispatch` alone, whose one input is the boolean `unscheduled_major` (default
     false); it runs in concurrency group `veyq-release`, never cancelled, under `permissions: {}`, and its six jobs
     hold exactly — `check` contents write (draft listing) and packages read, `promote` packages and id-token write,
     `publish` contents write, `channels` packages write, `refused` contents write, `archive` (a call of `archive.yml`
     alone, assertion 18) packages and id-token write; `promote` needs `check`, `publish` both, `channels` and `archive`
     run only once `publish` says published — `archive` handed exactly that release's tag — `refused` never after it and
     whenever any job before publication failed. No step builds (a build-push
     action, `docker build`, `buildx build`, a Gradle or pnpm run); only `publish` and `refused` write to the repository
     or a GitHub Release; `<major>` and `latest` are named in `channels` alone. `publish` publishes the draft in one
     step (`draft=false`), after it verifies the files against `veyqctl`'s own identity (`scripts/promote.py
     release-identity`), sets the git tag, moves the draft and attaches every file — after it only the snapshot's tag
     and a replaced draft are deleted. `promote` produces the files with the snapshot commit's own producer (the
     `snapshot` worktree), holds them to the plan (`scripts/promote.py assets`), and only then signs exactly `veyqctl`
     and the manifest into the producer's reserved bundle names; it packages the chart from the snapshot's commit as
     `$VERSION` and signs it. Every job that runs cosign installs publish.yml's cosign first, the Helm pin is the
     pipeline's and publish.yml's (each states it: a caller's env does not reach a called workflow), the oras pin is
     archive.yml's and the pipeline's (lane L3 reads the archive with the oras it was written with),
     the file states no certificate identity of its own, and no other workflow writes a GitHub Release (a `gh api`
     write by `-X` or `--method`) but publish.yml's draft line, held by assertion 3. What
     `scripts/promote.py` decides — every refusal — is `scripts/promote_selftest.py`'s, which `check` and the
     pipeline's `guards` run.
 15. **A job that can write installs only hashed wheels.** Every `pip install` (also `python -m pip install`) of every
     `release.yml` job, and of every job of the Checks and Publish runs whose permissions hold a `write` (`id-token`, `packages`, `contents`,
     or `write-all`), carries `--require-hashes`, `--only-binary :all:` and `-r <file>`; each such file exists and every
     requirement in it is `<name>==<version>` followed by its `--hash=sha256:` values (`scripts/requirements-release.txt`).
     What PyPI serves unpinned at install time runs with the job's token — in `promote` the release identity's.
     The runs' read-only jobs are out of scope: they reach only their own runner.
 16. **No job relies on the implicit `success()` behind a job that can be skipped.** In the Checks and Publish runs and `release.yml`,
     a job whose needs reach a job with an `if:` (directly, or through the chain) states a status function in its own
     `if:` (`!cancelled()` or `always()`, never `success()`) and, for every such need, `needs.<job>.result == 'success'`
     (or a `contains(fromJSON(…), needs.<job>.result)`) as an `&&` term — GitHub's implicit `success()` looks at the
     whole chain, so a skipped job anywhere upstream skips everything after it. `!cancelled()` is the one negation the
     gating model of assertion 3 accepts.
 17. **Only a push stages, only the weekly schedule and a dispatch publish** (ADR 0091 decision 5, owner 2026-11-07).
     `checks.yml` triggers on exactly `push` and `pull_request`, `publish.yml` on exactly a `schedule` with at least one
     `cron` and `workflow_dispatch`. Of assertion 2's executed scenarios, the events that came out `kind=stage` are
     exactly `push` — derived from what the step wrote, not from the expectations table, so a pull request that stages
     is red even with the table edited to expect it. Whether a HEAD already has its snapshot is publish.yml's
     `checks-run` (its own checkout's tags). And each file's `concurrency.group` — *evaluated* for each event on
     `main` and `release/<major>.x`, never matched as text — puts the schedule and a dispatch of a ref in one group
     (publish.yml's) and a push or a pull request in another (checks.yml's), per ref, never cancelled in progress: two
     publishing runs then go one after the other, so the later one sees the earlier one's tag, and a push neither waits
     for a snapshot nor gets a pending scheduled run cancelled by queueing behind it.
 18. **Every signature names an identity this guard knows, and the archive's names nothing else** (ADR 0091 decision
     6). Keyless signing names the workflow file that holds the signing job, so every file under `.github/workflows/`
     with a job that runs `cosign sign`, `sign-blob`, `attest` or `attest-blob` is one of `SIGNING_WORKFLOWS` —
     publish.yml (the snapshot), release.yml (the release), app-release.yml (an app's), archive.yml (the archive) — and each listed file signs; a job
     that calls a workflow (`uses:`) and hands it `id-token: write` calls a listed one (it signs under the called file's
     name). The archive identity — `scripts/archive_backup.py`'s `IDENTITY_REGEXP`, with GitHub's issuer, the one
     `archive.yml` verifies its signature against and lane L3 will pin — accepts `archive.yml` on every branch assertion
     2's scenarios publish from, and rejects every other workflow on those branches (release.yml and publish.yml
     named apart), a non-release branch, a pull-request or tag ref, another owner, an owner or repository whose name
     only starts with ours, and the right identity quoted inside another URL; and `veyqctl`'s release identity rejects
     the archive's. `archive.yml` is started by `workflow_call` and `workflow_dispatch` alone, each taking exactly a
     required string `tag`, under `permissions: {}`, with one job `archive` holding exactly contents read, packages
     and id-token write, one concurrency group per tag never cancelled; it states no identity of its own (no `@refs/`);
     its steps check, archive (untagged), sign, verify (under the archive identity and against the release's, both read
     from the scripts that state them) and name the archive (`archive_backup.py publish`) once each and in that order;
     it signs with publish.yml's cosign, installed before; and its check and archive steps hand the run's ref.
     Assertions 15 and 16 read it as they read release.yml.
 19. **The apps' packages go the images' way to the snapshot, and one workflow releases them** (ADR 0139 decisions 7, 10
     and 12, ADR 0165 decisions 4 and 5). `apps-stage` stages exactly what checks.yml's `version` job counted with
     `scripts/app_family.py stage`; the snapshot runs `snapshot.py staged` and `check-unpublished` with `--apps`, names
     each package `<version>-SNAPSHOT-<platform>` and `sha-<commit>-<platform>` by the digest the Checks run kept and
     signs it by that digest; the weekly retention covers `veyq-apps`. release.yml names no app package. `app-release.yml`
     is dispatched only, with the one choice `family` of the families that have a package, in a concurrency group per
     family, under `permissions: {}`, its jobs holding exactly what they write; it builds nothing, sets no `v…` tag
     and never GitHub's latest release, writes the manifest before any name and signs it with every file it lists,
     verifies them under the identity `scripts/app_release.py` states, and publishes last; `site/`'s *Verify it yourself*
     gives that same identity. Every job that runs ORAS installs the one pin (`ORAS_VERSION`, `ORAS_SHA256`) checked
     against its hash first. Each package signer of `SIGNERS` holds alike: the environment `msix-signing` is named by
     `msix-sign` alone, which runs only for a release with an MSIX, on Windows, and signs in one step running
     `scripts/msix_sign.py sign` that receives exactly `MSIX_PFX_BASE64` and `MSIX_PFX_PASSWORD` through its env;
     `android-signing` by `apk-sign` alone, only for a release with an APK, on Linux, in one step running
     `scripts/apk_sign.py sign` that receives exactly `ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`,
     `ANDROID_KEY_ALIAS` and `ANDROID_KEY_PASSWORD`; `apple-signing` by `dmg-sign` alone, only for a release with a DMG,
     on macOS, in one step running `scripts/dmg_sign.py sign` that receives exactly `APPLE_DEVELOPER_ID_P12_BASE64`,
     `APPLE_DEVELOPER_ID_P12_PASSWORD`, `APPLE_DEVELOPER_ID_PROFILE_BASE64`, `APPLE_NOTARY_KEY_P8`, `APPLE_NOTARY_KEY_ID` and `APPLE_NOTARY_ISSUER_ID`. `testflight.yml` is dispatched only, builds and publishes nothing, and names the
     environment `app-store` in its job `upload` alone, whose two steps running `scripts/ipa_sign.py` receive exactly their
     own secrets. None uses an action but checkout and the artifact actions, nothing else in any
     workflow names their secrets, and no step puts a secret on its command line. The job `cask`
     alone names the environment `homebrew-tap`, after publication, and pushes to that tap and nowhere else. What a release refuses is
     `scripts/app_release_selftest.py`'s, what the signing refuses `scripts/msix_sign_selftest.py`'s,
     `scripts/apk_sign_selftest.py`'s and `scripts/dmg_sign_selftest.py`'s.
  8. **The chart is the snapshot's third artifact** (ADR 0064). The refuse step checks `--image` for every published
     image (the build matrix) AND `--chart charts/<name>` (`Chart.yaml`'s `name`) under the workflow's own registry; the
     step that runs `helm package` sets `--version` and `--app-version` to the tree-derived version's `-SNAPSHOT`
     name (the chart's `appVersion` is the image tag its values default to) and pushes to `oci://ghcr.io/<owner>/charts`;
     a `cosign sign` step names `charts/<name>`; and the
     chart's default image repositories are exactly the upstream images the Run area's verification page
     (`site/src/content/docs/run/verify-a-release.md`) verifies by digest — `image.repository` the chart's own
     name, `admin.image.repository` its `-admin` sibling, `backup.image.repository` its `-tools` one (ADR 0098). And that page verifies the chart itself by digest (assertion 7 collects `ghcr.io/<owner>/charts/<name>`
     tokens as it collects the images', and holds them to a digest the same way).
  4. **The release carries every file its recipe reads** (ADR 0096). `scripts/release_assets.py` derives the
     recipe set — the production compose file, `.env.example`, and every file the compose file reads relative to
     itself, in each spelling Compose has for that (`volumes` short and long-form `type: bind`, `env_file`,
     `label_file`, top-level `configs`/`secrets` `file:`) — and refuses what it cannot derive (`${…}` in such a
     path, `../`, a directory in it, a name GitHub would rename, `include:`, `extends`). Here that derivation is run
     on the tree, its refusals are this guard's reds, and the producer's carry step is run into a scratch directory,
     where every derived file must be, byte-identical to the tree (the `.env` template under its asset name,
     `env.example`). Every `*_ASSET` name `src/tools/veyqctl.py` fetches must be one a release has — the producer's
     files, the manifest, or one of the two bundle names the producer reserves and a release's publish writes (the
     promotion, ADR 0091 decision 5)
     — and its `MANIFEST_BUNDLE_ASSET`, the file it verifies the manifest against, is the manifest's bundle by name.
     The derived list is printed on the OK line. Plus: every veyq image
     tag written down in a tracked deployment file (`TAG_SCAN_DIRS`: `infra/`, lane L1's overlay, the API fuzzer)
     or on the Run pages (`site/src/content/docs/run/`, where the operator procedures live) matches a tag the
     pipeline emits.
  5. **Every service in the release recipe runs an image the operator can PULL.** No service in
     `infra/docker/docker-compose.prod.yml` carries a `build:` stanza, and every veyq-namespaced image it names is one
     `.github/workflows/checks.yml` actually stages — the set is read out of that workflow's build
     matrix, never listed here (§ *a guard derives its anchor set from the code*). A recipe that builds is a
     recipe only `docker compose` can deploy: Compose hides it by building on the operator's host, and
     [ADR 0064](../docs/decisions/0064-kubernetes-helm-deployment-target.md)'s Helm chart cannot, because a
     chart has nothing to build with.
  6. **The production project name is a property of the compose file, not a rule stated in prose.**
     `infra/docker/docker-compose.prod.yml` declares a top-level `name:`, and no file of durable state instructs
     `-p <that name>` / `--project-name <that name>`. Compose derives a project from the compose file's
     *directory* when the file names none, and both compose files sit in `infra/docker/` — so a production procedure
     that depends on an operator remembering a flag is one shell away from addressing the wrong stack. The two
     halves are one assertion, not two: dropping the flag is safe only *because* the file carries what the
     flag used to say, and re-introducing the flag beside the key is how the two start to disagree.
  7. **The operator's documented signature check is exactly as narrow as what signs a RELEASE** (ADR 0057 §3, ADR
     0091 decision 5). Every `cosign verify` and `cosign verify-blob` (the one for `veyqctl` itself, ADR 0096
     decision 3) on `site/src/content/docs/run/verify-a-release.md` pins GitHub's OIDC issuer and one certificate
     identity; that identity **accepts** the release workflow (`RELEASE_WORKFLOW`, `.github/workflows/release.yml`)
     on every branch assertion 2's scenarios turn into a publish, and **rejects** `publish.yml` — the snapshot identity —
     on each of those branches (a snapshot and its release are one digest, so accepting it verifies every snapshot as
     a release), every other workflow in `.github/workflows/`, non-release branches (which the version step must
     refuse as well), pull-request and tag refs (a `snapshot-` tag's included), another owner, a repository whose name
     only starts with ours, and the right identity quoted inside another URL. Every image the build matrix publishes is verified, by
     digest and never by tag, `veyqctl` itself is verified with `cosign verify-blob`, and so is the manifest — `cosign
     verify-blob --bundle <release_assets.MANIFEST_BUNDLE>` on `manifest.json`, before its digests are read (inbox
     #469) — and the workflow states no identity of its own. The upstream is the chart's
     `home`, not the workflow's `github.repository_owner`, which is whoever runs it — a fork included. The
     operator's tool runs the same check (`veyqctl verify`, `install`, `upgrade`, ADR 0096): `src/tools/veyqctl.py`'s
     `COSIGN_OIDC_ISSUER` and `COSIGN_IDENTITY_REGEXP` are held to the same accepts and rejects, and to be exactly
     the identity the page documents, so the page and the tool can never state two.

**The defect that bought it.** All of it was live when this guard was written (2026-08-11), and the first run
was the discovery: there was no `VERSION` file at all, so the publish workflow's (then `container.yml`) first command
(`tr -d '[:space:]' < VERSION`) died and **no image had ever been published** — while `infra/.env.example` told
the operator to pin `VEYQ_IMAGE=ghcr.io/<owner>/veyq:1.0.0`, a three-part shape this pipeline never emits, and
`infra/docker-compose.prod.yml`'s `${VEYQ_IMAGE:?…}` message repeated the invented shape as `…/veyq:1.2.3`. The
file had been deleted by a "cleanup" commit that also took `Dockerfile` and `scripts/run_web_e2e.py`; those two
were recovered and this one was not, and nothing noticed for the two months in which no container run happened.

Assertion 4 replaced a check that the `Dockerfile` copies the compose file and `.env.example` into the image
(cr-veyqctl, 2026-10-16), and what bought the replacement is the gap that check could not see: the compose file
reads `./garage.toml` beside itself, the image carried only the two files the check listed, and a recipe taken
out of the image could not start its store — `run_stack_e2e.py` had to take `garage.toml` from the checkout
instead (inbox #26, ADR 0096). A listed set is only as complete as the day it was written; this one is derived.

Assertion 5 was bought by a live defect too, and by the cheapest kind — its first run on the untouched tree
named the offender (2026-09-10). The release recipe carried a one-shot init sidecar built from a local
`Dockerfile` into an image no workflow publishes, which existed only because the official Garage image is
`scratch`-based and has no shell for its init script to run in. That was invisible under Compose and fatal
under Helm, and it is what [ADR 0067](../docs/decisions/0067-store-provisioning-from-a-declared-type.md)
removed by moving the bring-up into the backend. It was, measured at that moment, the only `build:` stanza in
either compose file.

Assertion 6 was bought separately and just as concretely (2026-08-17). `src/tools/instance_backup.py` builds
`docker compose -f <file> exec` with **no `-p`**, and no compose file declared a `name:`, so the documented
production capture resolved project `infra`. Measured on a host running the dev stack, that does not fail:
`docker compose -f infra/docker-compose.prod.yml ps` listed all four *dev* containers as its own and the
capture completed, writing a manifest for the wrong instance and reporting success. The rule it was supposed to
obey — *always name the project on the command line* — existed in exactly two places, both prose, enforced by
nothing.

Assertion 7 was bought by the same kind of first run (2026-09-25, cr-image-provenance-verifiable), red three
ways before a line of the fix existed: the only verification command in the repository was a comment in the
publish workflow whose pattern, `^https://github.com/<repo>/`, accepts a signature from any workflow in the
repository on any ref, a pull request's included; `infra/README.md` never told an operator to verify at all;
and the version step still published — and so signed — from a `master` branch nothing else knew about.

Assertions 2 and 3 were reshaped by a defect of the pipeline's own design (cr-release-pipeline-and-chart-oci,
2026-10-14), found when the first push was planned rather than by a run: every push to `main` published the
version in `VERSION`, so every push after the first would have been a red run at the refusal until someone
committed a bump, and there was no way to try the publish path before it named something for good. Publishing
moved behind a dispatch, and the minor into the history. They were reshaped again by ADR 0091 decision 5
(cr-release-promotes-a-tested-snapshot phase 1, 2026-11-06): a snapshot per commit can never be "a release whose name
exists", so every green push publishes one again — and with that, the gate moved from the event to the `version`
job's `kind`, because `scripts/run_pipeline.py` simulates a push and a local run on `main` would otherwise have
reached the registry and pushed a tag to the remote. The tag job's permission line came with the owner's decision of
that day: the job that writes to the repository holds that and nothing else.

Assertion 9 came with folding `container.yml` into `ci.yml` (cr-one-pipeline-per-commit, 2026-10-16), no incident:
the build stopped needing the tests, and from then on the publish's `needs:` is the only thing between a red stage
and a published image — a stage added to the file and forgotten there would be one a release never waited for.
Assertion 10 came with lane L1's job (cr-stack-e2e phase 4), no incident: assertion 9 reads the jobs the file has, so
deleting the lane — or renaming its job and dropping it from the publish's `needs:` in the same edit — was green there.
Its limit is assertion 9's: it reads the file, and proves no run ever waited. Assertion 13 came with the snapshot's
attestations (cr-release-promotes-a-tested-snapshot phase 1), no incident: an attestation that misses an architecture
the lane runs would leave that architecture's result unverifiable at the promotion. Assertion 14 came with the
promotion itself (the same CR, phase 3, 2026-11-06), no incident: it re-homes what assertion 11 held of a release, and
adds what a workflow that holds a release's write permissions must never do — build, write from the wrong job, move a
channel before the release exists, or publish before its files are on it. Assertion 15 came with the review of that
phase (2026-11-06): `release.yml`'s `check` and `promote` and `ci.yml`'s `build` installed PyYAML unpinned from PyPI,
so whatever PyPI served under that name would have run beside the release identity's OIDC token, the drafts and the
registry. Its first run against the untouched `build` job was red, as the bite that restores that line shows.
Assertion 16 came with the first real run of the snapshot (2026-11-06, run 42274582708): every stage green, the snapshot
published and attested, and `snapshot-tag` skipped. Its `if:` named no status function, so GitHub's implicit
`success()` saw the switched-off `upgrade-proof` (the jar-level proof, retired since) skipped upstream of `snapshot`,
and no `snapshot-` tag was set. The
assertion was written against that form first and was red on it, then the job was fixed.
Assertion 17 came with the owner's decision of 2026-11-07, no incident in the code: every green push published, so
once Dependabot opened its pull requests each merged bump was a snapshot, three images, a chart and a `snapshot-` tag
of its own. Publishing moved to a weekly schedule and the dispatch, gated on HEAD having no snapshot yet; a push still
runs the whole pipeline (ADR 0091 decision 2). Assertions 2 and 3 were reshaped with it: a push's scenarios now
expect `none`.

The split of `ci.yml` (cr-workflows-split-pipeline-callers, 2026-11-07, the owner's: one workflow per purpose before V1,
and then the same day: Publish signs what Checks tested, and runs no pipeline) reshaped assertions 2, 3, 9, 13 and 17
and added the split's own holds: the version step stages on a push and publishes nothing; every write answers to its
own file's gate; the gate is checks.yml's `green`, which publish.yml reads through the API; no pull request's job
writes; Publish builds nothing, downloads only from the run it verified and checks the staged bytes before its first
write. No incident: each new hold was bitten once (a stage dropped from the gate, the snapshot ungated from
`checks-run`, `packages: write` on `build-local`, `build` on every event, a write in a job a pull request runs, a
build or a pipeline call in Publish, an artifact from another run, the staged-bytes check dropped or moved after a
write, the version step staging a pull request, a tag pushed by git, a Helm pin that drifts). The desktop apps' stage
(cr-desktop-app-packaging phase 5, 2026-11-13) came with no incident either; each of its holds was bitten once:
`packages: write` on a build job, `apps-stage` on every event, a checkout in it, an ORAS push from another job, another
package pushed, the push step ungated (red on `oras login`, which the write pattern now names), no push at all.
Assertion 19 came with the release side of the packages (cr-desktop-app-packaging phase 6, 2026-11-13), no incident;
each hold was bitten once, in a copy of the tree of its own: the environment dropped from `msix-sign`, a signer secret
in another job's env, another action in `msix-sign`, a secret on a command line, `msix-sign` off Windows or widened
to `packages: read`, `refused` not reading its failure, an ORAS pin that differs, ORAS run unverified, the snapshot's
`staged` without `--apps`, one snapshot name only, the retention without `veyq-apps`. The APK's signer (cr-android-release-apk,
2026-12-17) was bitten the same way: `apk-sign`'s environment dropped or swapped for `msix-signing`, a signer secret in its
tools step, another action, the job run always or on macOS, one secret short. So was the DMG's (cr-apple-release-dmg,
2026-12-17): `dmg-sign`'s environment dropped or swapped for `msix-signing`, a signer secret in another job's env, another
action, the job run always or on Linux, one secret short.

The publishable commit's hold was bought by a live defect (2026-11-08, Publish run 42484798393): main's HEAD
`3ae1ae01c` and its parent changed only `site/**` and `docs/**`, which checks.yml's push filter ignores, so HEAD had no
Checks run and Publish was red — weekly and on a dispatch — whenever main's tip was docs-only. Publish now publishes
the newest tested ancestor, and the hold keeps a later edit from naming HEAD again anywhere a name is written.

Assertion 18 came with the backup archive (cr-stack-lane-l3-backup-archive phase 1, 2026-11-27), no incident: it
added a third file that signs, and nothing held which files sign at all — a fourth one would have signed under an
identity no verification pins, and an archive identity one character too wide (`(archive|release)\\.yml`) would let an
archive verify as a release, or a release as an archive. Each of its holds was bitten once: a new workflow that signs,
archive.yml's entry dropped from the list, that widened identity, the tag set before the signature, release.yml's
`archive` ungated from the publication, and the archive run without the run's ref.

Assertion 12 came with heavy-stage finding B1 (2026-10-24), which suspected the cache and found the labels instead.
The cache was innocent (above); the labels were not. The app image set no label at all, so `docker inspect` showed its
Ubuntu base's `version` 22.04 and no revision; the admin image showed nginx's `licenses` (Apache-2.0), `source`,
`url` and `created`; and on GitHub the `build` job passed metadata-action's labels, which name the branch (`main`)
as the published image's version and override the Dockerfile's. Nothing reads these labels to decide anything (the
instance reports `VEYQ_VERSION`, `veyqctl` deploys by digest), which is why it stayed unnoticed, and why this is an
assertion here and not a gate somewhere else.

Assertion 11 came with the GitHub Release (cr-veyqctl phase 5), and building it found a defect before any publish:
the template was carried as `.env.example`, and GitHub renames a release asset whose name starts with a period (its
REST docs, "Upload a release asset"), so every `veyqctl install` from GitHub would have fetched a name the release does
not have. The producer now names it `env.example` and refuses a recipe file GitHub would rename, and assertion 4 holds
`veyqctl`'s asset names to what the producer writes. Its two signatures came with inbox #469 (cr-signed-release-manifest):
the manifest was unsigned, so whoever controls the source could serve a forged manifest with a forged compose file that
matched it. Its release half left this pipeline with the release kind (ADR 0091 decision 5) and is assertion 14 now.

Assertion 11's cosign half came with inbox #474, from a measured gap rather than an incident: the publish installed
cosign through `sigstore/cosign-installer` v3.9.1, whose default is cosign v2.5.2, while `veyqctl` and the Run page
refuse anything older than 3.1.3 — so the one cosign that had never read a veyq bundle was the one writing them. The
v4.1.2 installer's own default is v3.0.6, inside the advisory's range, which is why the version is pinned and held
here. And the bundle flag this assertion used to REQUIRE had become the hazard: cosign 3.1.3 marks it deprecated
("this will be the only supported format in future versions", its `--help` hides it), so the requirement would have
broken the publish at the first cosign that removes it; its `=false` spelling, measured, writes the legacy bundle.

Assertion 8 came with the chart's OCI release (same CR): no incident, the chart had never been published. Each of
its halves was bitten by injection before it counted, and the measurement that shaped it is in ADR 0064 — `helm
push` appends the chart's name to the target, which is why the target ends in `/charts`.

**A note for whoever edits this next, because the first run of assertion 5 tripped on it:** this guard scans
durable state for a literal, and its own file is durable state, so spelling that literal here makes the guard
flag itself. Describe the flag, do not write it. The repair that suggests itself — excluding this file from the
scan — puts a hole in exactly the place a future instruction would hide.

**Its limit — what a green run does NOT prove.** It reads **files**, and executes exactly one of them (the
version step's shell, against a history it built — so `fetch-depth: 0` on the real checkout is proven only by a
run, where its absence is a loud red at the shallow refusal — and so is the tag check's premise, that the same
checkout holds every tag). Assertion 17 evaluates one expression, the concurrency group, by a model of GitHub's
expression language that knows `format`, `==`, `!=`, `&&`, `||`, `!`, string literals, `github.event_name` and
`github.ref` and refuses anything else (red, never a guess); that GitHub cancels and queues by that group as its docs
say is a run's to show, and the schedule firing at all is GitHub's (it runs on the default branch only, and a public
repository's schedule is switched off after 60 days without activity). It cannot prove a snapshot was ever published, that a
tag was created, that a second build of a commit was refused, or that the registry holds what the workflow says it
would push — those are a run's on GitHub (the remote exists since 2026-11-05; the first-run list is inbox #471), and
the publish path stays an explicitly stated ADR 0040 gap. It says nothing
about the backup manifest's `app.version` (its observable is a capture run against a live instance, not a file),
and its scan for written-down image tags covers `TAG_SCAN_DIRS` and the Run pages only: `docs/` quotes the *old, wrong*
shapes on purpose, as the defect being described.

Assertion 4's limits. **The guard and the producer share one derivation**, so a way of reading a file that the
derivation does not know — a Compose key added after it was written — is missed by both, and green; the spellings
it knows are the list above. **An absolute host path is the host's, unchecked**: `/srv/…` or `~/…` in the compose
file is neither carried nor refused. It runs the carry step, never the whole producer (the release number needs the
full history, and this guard's checkout may be shallow), and never a published release: that a GitHub Release holds
these assets is a publish's to prove.

Assertion 11's limits (its cosign half). It reads the installer's `cosign-release` input, not the binary a run puts on
the path: that the installer installs exactly that version is the action's (it verifies the download with a bootstrap
cosign it pins by sha256), and a `cosign` fetched another way — a `curl`, another action — is not recognised. A
`cosign` called through a variable or a script is not a line here.

Assertion 13's limits. It reads the workflow, not the registry: that `cosign attest` stored the predicate where a
promotion finds it is a run's to show. The predicates' own refusals (a missing, extra, failed or inconsistent leg) are
`scripts/snapshot_selftest.py`'s, which `guards` runs; this assertion holds the arguments the workflow hands them.

Assertion 18's limits. A signature is recognised by its `cosign` line: one made through a variable, a script, another
signer or an action is not seen, and `id-token: write` alone is no signature (site.yml's Pages deploy holds it for
GitHub's own OIDC). That keyless signing from a called workflow carries the called file's name (`job_workflow_ref`) is
GitHub's and Fulcio's documented behaviour, read, not measured here; the archive's own verify step (under its identity,
and refused under the release's) is what a run shows. The probe list of rejected identities is the same kind as
assertion 7's: a list of ways a pattern is too wide, not a proof that no other string is accepted.

Assertion 14's limits. It reads the file's lines and job graph, not GitHub: that a draft can be moved onto another tag,
that `gh release upload` finds a draft by its tag, that `make_latest` and the immutable-releases setting behave as the
REST docs say, and that Buildx copies a single index unchanged are the first promotion's to show (inbox #471); the
workflow reads back what it can (the moved draft's tag, the attached files, every new name's digest) and fails where
one differs, before publication. A write it does not recognise (another CLI, a `curl` to the API) is not held, and
the job table is by name: a job renamed is red until this guard learns its permissions.

Assertion 3's gating is read as a conservative model of GitHub's expression language: an `if:` counts as gated
only if it is a pure `&&` chain with the publishing test as one term, so an equivalent condition
spelled any other way is a false red, never a false green. A registry write it does not recognise — a new tool,
or an action other than the login and build-push ones — is not held; the recognised set is the regex and the two
action names in the code. The write-once refusal's decisions are `scripts/snapshot.py`'s (its self-test); this
assertion holds that the step runs it, on the tree's version, before the job's first write.

**Assertion 5's own limit, and it is deliberate: it is scoped to the RELEASE RECIPE and says nothing about
`infra/docker/docker-compose.yml`.** A chart deploys the recipe, not the dev stack, and a dev-only `build:` is a
legitimate thing to want — so forbidding one from a guard whose subject is *releases* would be this guard
overreaching into a file it has no argument about. It also reads the compose file rather than a registry, so
"the workflow publishes this name" means the matrix says so, never that a push ever succeeded (see the
no-remote limit above).

Assertion 6 adds two limits of its own, and the first is the one that matters. **It reads the file, so it says
nothing about the project the operator actually brought their stack up under.** `docker compose -p something-else
-f infra/docker/docker-compose.prod.yml up -d` overrides the declared name, and so does `COMPOSE_PROJECT_NAME` — a
green here means the *procedure* can no longer be wrong by default, never that a given host is right. `veyqctl`
closes that for an instance it manages — it records the project at `install` and names it on every command — which
is the tool's job and explicitly not this guard's.
Second, the flag scan covers **durable state only**: `changes/` and `docs/inbox.md` are the flow surfaces
(`docs/ai/README.md` § State vs. flow) and necessarily go on naming a retired rule in order to record that it
was retired, so an instruction hidden in a work order is out of reach. The line drawn is the repository's own,
not a convenience — a whitelist of files that happened to be red would have been the convenience.

Assertion 7's limits. **It proves the documented command's shape, never that it runs**: no veyq release has been
published, so it has never verified one (it was run once by hand, as written, against another image keyless-
signed from a GitHub workflow on `main`, with that image's identity). It judges the identity pattern with Python's
`re.search` as a model of cosign's Go `regexp.MatchString` — unanchored, which is why a pattern without `^…$`
fails here as it would there. The two engines agree on what the pattern uses (anchors, classes, alternation); a
construct where they diverge would be judged by the wrong one. The rejected identities are a probe list of the
ways a pattern is too wide, not a proof that no other string is accepted; the accepted ones are derived. The
registry (`ghcr.io`) is a constant here. And it cannot see whether an operator runs the command at all. For
`veyqctl` it reads the two constants, not the `cosign verify` and `cosign verify-blob` calls that pass them:
`src/tools/veyqctl_selftest.py` holds both calls to exactly those two values.
"""
from __future__ import annotations

import ast
import json
import pathlib
import re
import shlex
import subprocess
import sys
import tempfile

try:
    import yaml
except ModuleNotFoundError:  # pragma: no cover - same shape as the other guards
    print("PyYAML is required (pip install pyyaml)", file=sys.stderr)
    sys.exit(2)

import release_assets  # the producer: assertion 4 holds it to its own derivation, assertion 2 its release number
import repo_layout  # where the deployment files and the test harnesses live (ADR 0106)

ROOT = pathlib.Path(__file__).resolve().parent.parent

VERSION_FILE = ROOT / "VERSION"
# Two workflows (ADR 0091 decisions 2 and 5, amended 2026-11-07; cr-workflows-split-pipeline-callers): `checks.yml` is
# the pipeline — every push and pull request — and a push to a publishing branch STAGES its images; `publish.yml`
# (weekly, and on a dispatch) runs no pipeline and builds nothing: it signs and names what the publishable commit's
# green Checks run staged. WORKFLOW is the file that publishes — its keyless identity is the snapshot's.
CHECKS = ROOT / ".github/workflows/checks.yml"
WORKFLOW = ROOT / ".github/workflows/publish.yml"
# checks.yml's job that needs every stage; publish.yml reads its result through the API (scripts/snapshot.py).
GATE_JOB = "green"
# Its shape (assertion 9): it always runs, and its one step decides — `PASSED` is the whole condition, and the step
# fails unless it is `true`. A required check GitHub skipped counts as passed, so the gate is never skipped behind a red
# stage (#107, 2026-12-19: eight checks red, `Pipeline green` skipped, the pull request mergeable).
GATE_IF = "always()"
GATE_STEP = "Every stage passed"
GATE_FAILS = 'if [ "$PASSED" != "true" ]; then'


def gate_condition(job: dict) -> str:
    """The gate's decision, whitespace-normalized and stripped of `${{ }}`: its one step's `PASSED`; "" for none."""
    steps = job.get("steps") or []
    step = steps[0] if len(steps) == 1 and isinstance(steps[0], dict) else {}
    condition = " ".join(str((step.get("env") or {}).get("PASSED") or "").split())
    if condition.startswith("${{") and condition.endswith("}}"):
        condition = condition[3:-2].strip()
    return condition
# publish.yml's job that finds the publishable commit and its green Checks run, and the weekly one that deletes old staging images.
CHECKS_RUN_JOB, RETENTION_JOB = "checks-run", "staging-retention"
# The tracked files whose written-down image tags assertion 4 scans: the deployment, and the two harnesses that run
# the deployment (lane L1's overlay, the API fuzzer) - named, so a move of either does not quietly change the scan.
TAG_SCAN_DIRS = (repo_layout.INFRA_DIR, repo_layout.E2E_STACK_DIR, repo_layout.FUZZ_DIR)

# `VERSION` holds the major alone; the minor is a commit count, so no tree can hold it (ADR 0057 §1).
MAJOR = re.compile(r"^([0-9]+)$")
# `<major>.<minor>` — a release's whole identity. Not three parts: the pipeline emits `<major>`, `<major>.<minor>`,
# `<major>.<minor>-SNAPSHOT`, `sha-<sha>` and `latest`, and a patch component would name an artifact with no producer.
RELEASE_VERSION = re.compile(r"^([0-9]+)\.([0-9]+)$")

# Step ids this guard anchors on. A rename makes it say "step not found" rather than pass vacuously.
VERSION_JOB, VERSION_STEP = "version", "veyq-version"
# The job that publishes a snapshot, and the one job that writes to the repository: its git tag (ADR 0091 decision 5).
PUBLISH_JOB = "snapshot"
SNAPSHOT_TAG_JOB = "snapshot-tag"
# The one job beside release.yml that writes a GitHub Release: the release DRAFT, never a published release, and only
# through its one create-or-edit line (cr-release-draft-from-publish). Publishing stays release.yml's alone.
DRAFT_JOB = "release-draft"
DRAFT_PERMISSIONS = {"contents": "write", "pull-requests": "read"}
DRAFT_UPLOAD = re.compile(r"\buploads\.github\.com\b")  # the release-asset host: a draft job uploads nothing
DRAFT_WRITE = re.compile(r'^\s*gh api --method (?:POST "repos/\$\{GITHUB_REPOSITORY\}/releases"|'
                         r'PATCH "repos/\$\{GITHUB_REPOSITORY\}/releases/\$\{DRAFT_ID\}") --input "\$payload" --jq \.html_url\s*$')
DRAFT_GUARD = re.compile(r'if \[\[ "\$\(jq -r \.draft "\$payload"\)" != "true" \]\]; then\s*\n[^\n]*\n\s*exit 1')
# The draft job's whole gate, pinned: on `main`, for a version `checks-run` named, and only once the snapshot's tag
# exists — after a green `snapshot-tag`, or because the commit already carried its snapshot (`kind == 'none'`, the one
# case `snapshot-tag` is skipped with the tag there; a dispatch refreshes the draft then, ADR 0091 decision 5, refined 2026-11-23).
# Assertion 16 accepts this disjunction for `snapshot-tag` here and nowhere else; release_notes.py refuses unless
# `snapshot-<version>` names the commit.
DRAFT_IF = ("!cancelled() && github.ref_name == 'main' && needs.checks-run.outputs.draft_version != '' && "
            "(needs.snapshot-tag.result == 'success' || needs.checks-run.outputs.kind == 'none')")
REFUSE_STEP, TAG_STEP = "assert-snapshot-unpublished", "snapshot-tag"
STAGED_STEP = "assert-staged"  # publish.yml's check that the bytes are the Checks run's (scripts/snapshot.py staged)
BUILD_JOB, LOCAL_BUILD_JOB = "build", "build-local"
# The desktop apps' packages (ADR 0139 decision 10): staged as OCI artifacts under this package by this job alone.
APPS_STAGE_JOB, APPS_PACKAGE = "apps-stage", "veyq-apps"
ORAS_WRITE = re.compile(r"\boras\s+(?:push|login|tag|attach|cp|copy|manifest\s+push|blob\s+push)\b")
# The stack lanes' orchestrators: assertion 10 finds each lane's job by what it runs, never by the job's name, and
# assertion 13 reads its legs from the matrix key named here (lane L1's domains, lane L2's starting releases).
LANE_ORCHESTRATORS = {"L1": ("scripts/run_stack_e2e.py", "domain"), "L2": ("scripts/run_stack_upgrade.py", "leg"),
                      "L3": ("scripts/run_stack_restore.py", "shard")}
# The lanes that boot every architecture the build publishes; every other lane proves the data path, which no
# architecture changes, and runs on a non-empty subset of them (ADR 0091 decision 6, amended 2026-11-27).
EVERY_ARCH_LANES = {"L1"}
# The lanes that run on a push alone (ADR 0091 decision 6, amended 2026-11-26 point 5: a pull request keeps lane L2):
# the job's `if:` holds `github.event_name == 'push'` as an `&&` term, and the gate accepts it skipped on a pull request
# and nowhere else — by exactly the two `&&` terms PUSH_ONLY_GATE names, so on a push it must pass.
PUSH_ONLY_LANES = {"L3"}
PUSH_ONLY_IF = "github.event_name == 'push'"
# checks.yml's `cancel-in-progress`: true on a pull request alone (assertion on concurrency).
CHECKS_CANCEL = "${{ github.event_name == 'pull_request' }}"


def push_only_gate(job: str) -> set[str]:
    """The gate's two `&&` terms for a push-only lane job: success on a push, success or skipped on a pull request."""
    return {f"(needs.{job}.result == 'success' || github.event_name == 'pull_request')",
            f"contains(fromJSON('[\"success\", \"skipped\"]'), needs.{job}.result)"}
# The snapshot's decisions (assertion 13): a lane leg's record, the predicates, the write-once refusal.
SNAPSHOT_SCRIPT = "scripts/snapshot.py"
CHART_DIR = repo_layout.CHART_DIR
# The operator's verification is a page of the docs site's Run area (ADR 0087), kept `.md` with its commands in
# plain fenced blocks so this guard can read them; it moved there from infra/README.md, which keeps the dev stack.
VERIFY_PAGE = ROOT / "site/src/content/docs/run/verify-a-release.md"
# The workflow whose keyless signature says "release": the promotion of a snapshot (ADR 0091 decision 5; assertion 14
# holds what it does). Named once, here; the identity's owner and repository are
# not — they are the chart's `home:` (assertion 7), so a move of the repository changes that one line and this guard
# names every line that must follow it (`veyqctl`'s constant, the Run page's commands, the chart's image defaults).
RELEASE_WORKFLOW = ".github/workflows/release.yml"
APP_RELEASE_WORKFLOW = ".github/workflows/app-release.yml"  # an app family's release (ADR 0165), assertion 19
# The workflow whose keyless signature says "archive" (ADR 0091 decision 6; assertion 18), and the identity it signs
# under: string constants of scripts/archive_backup.py, where lane L3 reads them, read here without importing it.
ARCHIVE_SCRIPT = ROOT / "scripts/archive_backup.py"


def module_strings(path: pathlib.Path) -> dict[str, str]:
    """A module's module-level string constants, read without importing it; {} when the file is gone."""
    if not path.is_file():
        return {}
    return {node.targets[0].id: node.value.value for node in ast.parse(path.read_text()).body
            if isinstance(node, ast.Assign) and len(node.targets) == 1 and isinstance(node.targets[0], ast.Name)
            and isinstance(node.value, ast.Constant) and isinstance(node.value.value, str)}


ARCHIVE_CONSTANTS = module_strings(ARCHIVE_SCRIPT)
ARCHIVE_WORKFLOW_FILE = ARCHIVE_CONSTANTS.get("ARCHIVE_WORKFLOW", "")

# The tree-derived version, as the workflow refers to it. Every release-naming step must key on THIS and not on
# a registry query, a `git describe`, or a hand-typed literal.
VERSION_EXPR = "${{ needs.checks-run.outputs.version }}"  # publish.yml's: the version checks-run counted
# publish.yml's publishable commit: HEAD, or a docs-only HEAD's newest tested ancestor (ADR 0091 decision 5, amended
# 2026-11-08). Every name a snapshot writes is this commit's; `$GITHUB_SHA` is read by `checks-run` alone, as the start.
COMMIT_EXPR = "${{ needs.checks-run.outputs.commit }}"
STAGE_VERSION_EXPR = "${{ needs.version.outputs.version }}"  # checks.yml's: what the build stamps

# A veyq image reference with a literal tag: `…/veyq:<tag>` or a bare `veyq:<tag>`. The character after `veyq`
# must be `:`, so a `veyq-<something>:<tag>` sibling is not claimed as the app image — live today for
# `veyq-admin:<tag>`, which the release recipe names beside the app and which is a DIFFERENT published image
# (the same discrimination validate_config_secret_persistence.py's APP_IMAGE makes, and for the same reason).
IMAGE_TAG = re.compile(r"(?:^|[\s/=\"'`])veyq:([^\s\"'`,;)}\]]+)")

# Anything that would make the version a function of the network rather than of the tree — a `git` that talks to
# a remote included, because deepening a shallow clone is the obvious wrong repair for the shallow refusal.
NETWORK_TOOLS = re.compile(r"(?:^|[\s|(&;])(gh|curl|wget|nc|git\s+(?:fetch|pull|clone|ls-remote))\s", re.MULTILINE)

# The step's inputs, each from the expression a run actually hands it. The scenarios below set exactly these, so a
# workflow that stopped passing one would be executed here with a value it never receives.
STEP_ENV = {
    "EVENT_NAME": "${{ github.event_name }}",
    "REF_NAME": "${{ github.ref_name }}",
    "RUNNER_ENVIRONMENT": "${{ runner.environment }}",
}

# What every write of checks.yml is gated on: the `version` job's verdict that this push stages (a push to a publishing
# branch, on GitHub's runners) — never a pull request, never a local run (ADR 0091 decision 5, amended 2026-11-07).
STAGES = "needs.version.outputs.kind == 'stage'"
# What every write of publish.yml's snapshot is gated on: `checks-run`'s verdict that HEAD has a wholly green Checks
# run and no snapshot yet.
PUBLISHES = "needs.checks-run.outputs.kind == 'snapshot'"
# A `run:` that writes to a registry or to the remote — a GitHub Release included. `uses:` writers are recognised by
# action below. `cosign sign` matches `cosign sign-blob` too, and `cosign attest` is a write as well: both write to the
# transparency log, and an attestation to the registry.
REGISTRY_WRITE_RUN = re.compile(
    r"\b(?:helm\s+push|helm\s+registry\s+login|cosign\s+sign|cosign\s+attest|imagetools\s+create|docker\s+push|docker\s+login"
    r"|git\s+push|oras\s+(?:push|login|tag|attach|cp|copy)|gh\s+release\s+(?:create|upload|edit|delete|delete-asset))\b"
    r"|\bgh\s+api\b[^\n]*\bgit/refs\b"
)
# A write to the repository's refs: a `git push`, or a ref created or moved through the REST API (`gh api … git/refs`),
# which is how the tag job writes — a GITHUB_TOKEN `git push` of a tag is refused once main moved a workflow file.
GIT_PUSH = re.compile(r"\bgit\s+push\b|\bgh\s+api\b[^\n]*\bgit/refs\b")
# A GitHub Release, or anything else that writes to one: a snapshot gets none (ADR 0096 decision 3), and a release is a
# promotion in a workflow of its own.
GH_RELEASE_CREATE = re.compile(r"\bgh\s+release\s+create\b")
RELEASE_ASSET_WRITE = re.compile(
    r"\bgh\s+release\s+(?:upload|edit|delete|delete-asset)\b|uploads\.github\.com|\bgh\s+api\b[^\n]*/releases"
)
RELEASE_ACTION = re.compile(r"release", re.IGNORECASE)  # an action's `owner/name`: softprops/action-gh-release, …
# Deprecated in cosign 3 (default true, `--help` hides it); only `=false` still changes anything — to the legacy format.
NEW_BUNDLE_FORMAT = "--new-bundle-format"
COSIGN_INSTALLER = "sigstore/cosign-installer"
COSIGN_RUN = re.compile(r"(?:^|[\s;&|(])cosign\s")
EXACT_VERSION = re.compile(r"^v([0-9]+)\.([0-9]+)\.([0-9]+)$")
FIRST_PUBLISH_WRITE = re.compile(r"\b(?:imagetools\s+create|cosign\s+sign|cosign\s+attest|helm\s+push|git\s+push|gh\s+release)\b"
                                 r"|\bgh\s+api\b[^\n]*\bgit/refs\b")
COSIGN_ATTEST = re.compile(r"\bcosign\s+attest\b")


def non_release_branches(major: str) -> list[str]:
    """Adversarial branch names: each must be refused by the version step AND by the documented verify.

    A probe list, not an anchor set — the branches that DO publish are derived from the scenarios' outcomes.
    """
    return ["master", "develop", "main-next", f"release/{major}.x-rc", f"release/{major}.x/hotfix"]


# Filled by assertion 2's scenarios: every branch a run on which the version step stages, which are the branches a
# snapshot is published from.
publishing_branches: list[str] = []
# Filled by the same scenarios, for assertion 17: (event, checkout, label) of every one that came out `kind=stage`.
publishing_runs: list[tuple[str, str, str]] = []
# The events that may stage (assertion 17): a push, and nothing else checks.yml runs on.
STAGING_EVENTS = {"push"}

errors: list[str] = []
signing_cosign = ""  # assertion 11's installer pin, for the OK line


def fail(message: str) -> None:
    errors.append(message)


def rel_of(path: pathlib.Path) -> str:
    return path.relative_to(ROOT).as_posix()


# ---- 1. the release identity itself ------------------------------------------------------------------------

version_text = VERSION_FILE.read_text() if VERSION_FILE.is_file() else None
version_value = version_text.strip() if version_text is not None else None
version_match = MAJOR.match(version_value) if version_value else None

if version_text is None:
    fail(
        "there is no VERSION file at the repository root. It IS the release identity (ADR 0057 §1): without it "
        "the publish workflow dies on its first command and nothing can ever be published, while "
        "infra/docker/.env.example tells the operator to pin an image tag that has no producer."
    )
elif not version_match:
    fail(
        f"VERSION holds {version_value!r}, which is not the major alone. The minor is the number of commits since "
        f"VERSION last changed (ADR 0057 §1), so a tree cannot hold it — a minor written here is one the "
        f"publish would ignore or contradict."
    )
elif version_text != f"{version_value}\n":
    fail(
        f"VERSION must be exactly `{version_value}` and one trailing newline — it is read by shell, by this "
        f"guard and by a human, and whitespace that only one of them tolerates is a difference of opinion."
    )

# `veyqctl` is a client of the releases it manages and knows its own (ADR 0096 decision 9): it speaks `VERSION`'s major,
# written into it as the server and the web client compile it in, and its RELEASE line stays unstamped in the tree,
# where the producer stamps it ([release_assets.stamp_veyqctl], the one derivation, so the guard cannot disagree with it).
if version_match and repo_layout.VEYQCTL.is_file():
    veyqctl_text = repo_layout.VEYQCTL.read_text()
    veyqctl_majors = [
        node.value.value for node in ast.parse(veyqctl_text).body
        if isinstance(node, ast.Assign) and len(node.targets) == 1 and isinstance(node.targets[0], ast.Name)
        and node.targets[0].id == "MAJOR" and isinstance(node.value, ast.Constant)
    ]
    if veyqctl_majors != [int(version_value)]:
        fail(
            f"src/tools/veyqctl.py assigns `MAJOR` {veyqctl_majors or 'nowhere'}, and VERSION holds {version_value}: "
            f"veyqctl refuses every release of a major above its own, so a release whose veyqctl knows another major "
            f"than VERSION's refuses itself, or speaks a major it was not built for"
        )
    try:
        release_assets.stamp_veyqctl(veyqctl_text, f"{version_value}.0")
    except release_assets.ReleaseError as e:
        fail(f"src/tools/veyqctl.py cannot be stamped as a release would: {e}")


# ---- 2. the workflow derives that value, offline -------------------------------------------------------------

def job_steps(doc: dict, job: str) -> list[dict]:
    steps = ((doc.get("jobs") or {}).get(job) or {}).get("steps") or []
    return [s for s in steps if isinstance(s, dict)]


def veyqctl_constants(pattern: str) -> dict[str, str]:
    """`src/tools/veyqctl.py`'s module-level string constants whose names match `pattern`, read without importing it."""
    path = repo_layout.VEYQCTL
    if not path.is_file():
        return {}
    found = {}
    for node in ast.parse(path.read_text()).body:
        if (isinstance(node, ast.Assign) and len(node.targets) == 1 and isinstance(node.targets[0], ast.Name)
                and re.fullmatch(pattern, node.targets[0].id)
                and isinstance(node.value, ast.Constant) and isinstance(node.value.value, str)):
            found[node.targets[0].id] = node.value.value
    return found


def step_by_id(doc: dict, job: str, step_id: str) -> dict | None:
    return next((s for s in job_steps(doc, job) if s.get("id") == step_id), None)


def flag_values(argv: list[str], name: str) -> list[str]:
    values = []
    for index, token in enumerate(argv):
        if token == name and index + 1 < len(argv):
            values.append(argv[index + 1])
        elif token.startswith(name + "="):
            values.append(token.split("=", 1)[1])
    return values


def git(cwd: pathlib.Path, *args: str) -> str:
    """git with no user or system config, so a signing hook or alias on this machine cannot shape the history."""
    proc = subprocess.run(
        ["git", "-c", "commit.gpgsign=false", "-c", "core.hooksPath=/dev/null", *args],
        cwd=cwd,
        env={
            "PATH": "/usr/bin:/bin:/usr/local/bin:/opt/homebrew/bin",
            "HOME": str(cwd),
            "GIT_CONFIG_NOSYSTEM": "1",
            "GIT_AUTHOR_NAME": "release-identity",
            "GIT_AUTHOR_EMAIL": "guard@invalid",
            "GIT_COMMITTER_NAME": "release-identity",
            "GIT_COMMITTER_EMAIL": "guard@invalid",
        },
        capture_output=True,
        text=True,
        timeout=30,
    )
    if proc.returncode != 0:
        raise RuntimeError(f"git {' '.join(args)}: {proc.stderr.strip()}")
    return proc.stdout


# The throwaway history the version step is executed against: a known count, never this repository's own
# history, which moves with every commit. VERSION changes TWICE, so a step that counted from the first change
# (5) or counted every commit (6) is told apart from one that counts from the last change (3).
EXPECTED_MINOR = 3


def build_history(tmp: pathlib.Path, major: str) -> dict[str, pathlib.Path]:
    """Clones of a history whose VERSION last changed EXPECTED_MINOR commits ago, keyed by what HEAD carries.

    `full`: the commit before HEAD carries its `snapshot-` tag, HEAD none (assertion 17's decoy: an earlier week's
    snapshot must not stop this one). `tagged`: the same history, HEAD carrying its own `snapshot-` tag (it is
    published). `shallow`: one commit deep, which the step must refuse.
    """
    origin = tmp / "origin"
    origin.mkdir()
    git(origin, "init", "-q", "-b", "main")

    def commit(message: str, **files: str) -> None:
        for name, body in files.items():
            (origin / name).write_text(body)
        git(origin, "add", "-A")
        git(origin, "commit", "-q", "-m", message)

    commit("an older major", VERSION=f"{int(major) + 41}\n", notes="1\n")
    commit("work under it", notes="2\n")
    commit("the major this tree holds", VERSION=version_text or "")
    for n in range(EXPECTED_MINOR):
        commit(f"work {n}", notes=f"{n + 3}\n")
    # What the pipeline itself would have left on the parent: its snapshot's lightweight tag (`snapshot-tag`'s shape).
    git(origin, "tag", f"snapshot-{major}.{EXPECTED_MINOR - 1}", "HEAD~1")
    full = tmp / "full"
    tagged = tmp / "tagged"
    shallow = tmp / "shallow"
    git(tmp, "clone", "-q", "--no-local", str(origin), str(full))
    git(tmp, "clone", "-q", "--no-local", str(origin), str(tagged))
    git(tagged, "tag", f"snapshot-{major}.{EXPECTED_MINOR}", "HEAD")
    git(tmp, "clone", "-q", "--depth", "1", f"file://{origin}", str(shallow))
    return {"full": full, "tagged": tagged, "shallow": shallow}


def run_scenario(script: str, checkout: pathlib.Path, env: dict[str, str]) -> tuple[int, dict[str, str], str]:
    """Execute the workflow's own version script offline and read back what it wrote to $GITHUB_OUTPUT."""
    out = checkout.parent / f"github_output_{checkout.name}"
    out.write_text("")
    proc = subprocess.run(
        ["bash", "-c", script],
        cwd=checkout,
        env={"PATH": "/usr/bin:/bin", "HOME": str(checkout), "GITHUB_OUTPUT": str(out), **env},
        capture_output=True,
        text=True,
        timeout=30,
    )
    written = {}
    for line in out.read_text().splitlines():
        key, _, value = line.partition("=")
        written[key] = value
    return proc.returncode, written, (proc.stderr or proc.stdout).strip()


checks_doc: dict = {}  # checks.yml, the pipeline
publish_doc: dict = {}  # publish.yml
for path in (CHECKS, WORKFLOW):
    if not path.is_file():
        fail(f"{rel_of(path)} is missing — the pipeline is checks.yml and the snapshot publish.yml (ADR 0091 decisions "
             f"2 and 5); without it there is no publish pipeline to hold to the tree")
try:
    checks_doc = yaml.safe_load(CHECKS.read_text()) or {} if CHECKS.is_file() else {}
    publish_doc = yaml.safe_load(WORKFLOW.read_text()) or {} if WORKFLOW.is_file() else {}
except yaml.YAMLError as e:
    checks_doc, publish_doc = {}, {}
    fail(f"checks.yml or publish.yml is not readable YAML: {e}")
CHECKS_JOBS = set((checks_doc.get("jobs") or {}))
PUBLISH_JOBS = set((publish_doc.get("jobs") or {}))
if CHECKS_JOBS & PUBLISH_JOBS:
    fail(f"checks.yml and publish.yml share job ids {sorted(CHECKS_JOBS & PUBLISH_JOBS)} — this guard reads their jobs "
         f"together and holds each to its own file's rules")
# Both files' jobs, read together where an assertion follows the bytes from the stage to the snapshot (a job's
# file says which gate it answers to: STAGES in checks.yml, PUBLISHES in publish.yml).
workflow_doc: dict = {"jobs": {**(checks_doc.get("jobs") or {}), **(publish_doc.get("jobs") or {})}} \
    if checks_doc and publish_doc else {}


def gate_of(job_name: str) -> str:
    return STAGES if job_name in CHECKS_JOBS else PUBLISHES


def draft_write_ok(step: dict) -> bool:
    """Whether a `release-draft` step's release writes are exactly the draft's create-or-edit lines, behind the check
    that the payload is a draft — and nothing else that touches a release (no `gh release`, no upload, no publishing)."""
    body = str(step.get("run") or "")
    if step.get("uses") or "gh release" in body or DRAFT_UPLOAD.search(body) \
            or "draft=false" in body or '"draft": false' in body:
        return False
    writes = [line for line in body.splitlines() if RELEASE_ASSET_WRITE.search(line)]
    if not writes or not all(DRAFT_WRITE.match(line) for line in writes):
        return False
    guard = DRAFT_GUARD.search(body)
    return bool(guard) and guard.start() < body.find(writes[0])


compute = step_by_id(workflow_doc, VERSION_JOB, VERSION_STEP) if workflow_doc else None
if workflow_doc and compute is None:
    fail(
        f"{rel_of(CHECKS)}: no step `id: {VERSION_STEP}` in job `{VERSION_JOB}` — this guard "
        f"executes that step to assert what a publish would stamp, and cannot find it"
    )
elif compute is not None and version_match:
    script = str(compute.get("run") or "")
    step_env = {str(k): str(v) for k, v in (compute.get("env") or {}).items()}
    for key, expression in STEP_ENV.items():
        if step_env.get(key) != expression:
            fail(
                f"the `{VERSION_STEP}` step's env sets `{key}` to `{step_env.get(key)}`, not `{expression}` — this "
                f"guard executes the step with `{key}` set the way a run sets it, so a step that no longer receives "
                f"it would be proven here on an input it never gets"
            )
    if "${{" in script:
        fail(
            f"the `{VERSION_STEP}` step's script interpolates a `${{{{ }}}}` expression, so it cannot be run "
            f"outside GitHub Actions and this guard cannot assert what it would stamp. Pass values through "
            f"the step's `env:` instead, which is what makes the derivation locally checkable."
        )
    elif (tool := NETWORK_TOOLS.search(script)) is not None:
        fail(
            f"the `{VERSION_STEP}` step calls `{tool.group(1)}` — the version must be a function of the tree, "
            f"not of the network. A registry query makes the released artifact the authority on its own name, "
            f"cannot be checked without a network, and its error path republishes silently (ADR 0057 §1)."
        )
    else:
        major = version_match.group(1)
        release = f"{major}.{EXPECTED_MINOR}"

        def event(name: str, branch: str, runner: str = "github-hosted") -> dict[str, str]:
            # `_EVENT` names the scenario's event for the checks below; the step itself reads EVENT_NAME.
            return {"_EVENT": name, "EVENT_NAME": name, "REF_NAME": branch, "RUNNER_ENVIRONMENT": runner}

        # The stamp is `<major>.<minor>` on EVERY event (ADR 0091 decision 5: a release is the snapshot's bytes, so the
        # two carry one name); only `kind` says whether the run stages.
        stamp = {"version": release, "major": major}
        # (label, checkout, env, expected exit, expected outputs). The checkout is build_history's key: `full` (HEAD has
        # no snapshot yet, its parent has), `tagged` (HEAD has its snapshot), `shallow`.
        scenarios = [
            (
                # A push to a branch a snapshot is published from stages its images for publish.yml.
                "a push to main",
                "full", event("push", "main"), 0, {"kind": "stage", **stamp},
            ),
            (
                f"a push to release/{major}.x",
                "full", event("push", f"release/{major}.x"), 0, {"kind": "stage", **stamp},
            ),
            (
                # Staging names nothing, so a HEAD that has its snapshot stages again; publish.yml refuses a second one.
                "a push to main, whose HEAD already has its snapshot",
                "tagged", event("push", "main"), 0, {"kind": "stage", **stamp},
            ),
            (
                # An updater's included: a pull request builds and tests, and writes nothing.
                "a pull request",
                "full", event("pull_request", "12/merge"), 0, {"kind": "none", **stamp},
            ),
            (
                # scripts/run_pipeline.py simulates a push on `runner.environment` `local`: a local run on main must
                # not reach a registry or the remote.
                "a local run of a push to main",
                "full", event("push", "main", runner="local"), 0, {"kind": "none", **stamp},
            ),
            (
                # ... nor turn red on a feature branch, which is where a local run usually is.
                "a local run of a push to a feature branch",
                "full", event("push", "feature/x", runner="local"), 0, {"kind": "none", **stamp},
            ),
            (
                # A shallow clone counts 1: the step must refuse it rather than stamp a wrong minor that looks right.
                "a push to main from a shallow checkout",
                "shallow", event("push", "main"), 1, {},
            ),
            (
                "a pull request from a shallow checkout",
                "shallow", event("pull_request", "12/merge"), 1, {},
            ),
        ] + [
            # A ref that disagrees with the tree, and branches that are not release branches, stage nothing: a snapshot
            # is published from the two branch shapes alone, and assertion 7 holds the documented verify to rejecting
            # exactly these (ADR 0057 §3: what signs and what verifies agree). `master` is the one a publish accepted
            # until cr-image-provenance. A push there builds and tests, and writes nothing.
            (
                f"a push to {branch}, which is not a release branch of this tree",
                "full", event("push", branch), 0, {"kind": "none", **stamp},
            )
            for branch in [f"release/{int(major) + 7}.x", *non_release_branches(major)]
        ]
        try:
            with tempfile.TemporaryDirectory(prefix="release_identity_") as tmp:
                checkouts = build_history(pathlib.Path(tmp), major)
                full, shallow = checkouts["full"], checkouts["shallow"]
                # The producer counts the release a second time, in Python (it names the release's assets); the
                # two counts must agree, and its copy must refuse a shallow checkout as the step does.
                try:
                    produced = release_assets.tree_release(full)
                except release_assets.ReleaseError as e:
                    produced = f"a refusal ({e})"
                if produced != release:
                    fail(
                        f"scripts/release_assets.py counts this history as `{produced}` where the `{VERSION_STEP}` "
                        f"step counts `{release}` — a release's assets would carry another number than its images"
                    )
                try:
                    release_assets.tree_release(shallow)
                    fail("scripts/release_assets.py counts a release from a shallow checkout, which the version step refuses")
                except release_assets.ReleaseError:
                    pass
                for label, checkout, env, expect_rc, expect in scenarios:
                    try:
                        rc, written, message = run_scenario(
                            script, checkouts[checkout], {k: v for k, v in env.items() if not k.startswith("_")})
                    except subprocess.TimeoutExpired:
                        fail(f"the `{VERSION_STEP}` step hung for {label} — a version derivation that waits is waiting on a network")
                        continue
                    if rc == 0 and written.get("kind") == "stage":
                        publishing_branches.append(env["REF_NAME"])
                        publishing_runs.append((env["_EVENT"], checkout, label))
                    if expect_rc == 0 and rc != 0:
                        fail(f"the `{VERSION_STEP}` step fails for {label}: {message or f'exit {rc}'}")
                        continue
                    if expect_rc != 0:
                        if rc == 0:
                            fail(
                                f"the `{VERSION_STEP}` step accepts {label} and would stamp "
                                f"`{written.get('version')}` (kind `{written.get('kind')}`) — a snapshot names "
                                f"itself from the full history and is published only from main or "
                                f"release/<major>.x, so a ref that disagrees with VERSION, any other branch, and a "
                                f"shallow checkout must fail rather than publish a signed artifact under a wrong name"
                            )
                        continue
                    for key, want in expect.items():
                        if written.get(key) != want:
                            fail(
                                f"for {label} the `{VERSION_STEP}` step wrote `{key}={written.get(key)}`, expected "
                                f"`{key}={want}` (VERSION says {version_value}, and it last changed "
                                f"{EXPECTED_MINOR} commits before HEAD)"
                            )
        except (RuntimeError, subprocess.TimeoutExpired) as e:
            fail(f"could not build the throwaway history the version step is executed against, so it checked NOTHING: {e}")
        publishing_branches[:] = sorted(set(publishing_branches))

# The value the workflow derives must be the value stamped into the image, or the instance reports a version
# that is not the one it was published under.
build_args = "\n".join(
    str((s.get("with") or {}).get("build-args") or "") for s in job_steps(workflow_doc, BUILD_JOB)
)
if workflow_doc and f"VEYQ_VERSION={STAGE_VERSION_EXPR}" not in build_args:
    fail(
        f"the `{BUILD_JOB}` job does not pass `VEYQ_VERSION={STAGE_VERSION_EXPR}` as a build-arg — the running "
        f"instance would then report a release version that is not the one it was published under"
    )


# The stamp lands only in the stage a publish ships. A build stage that declares it compiles it into bits the
# image serves — the web bundle is served before any login, so that is the release on the pre-auth surface
# (ADR 0057 §4); the obvious repair for an export manifest that says `dev` is exactly that. And a stamp the target
# stage does not declare is silently dropped by Docker, so the instance reports no release at all.
ARG_LINE = re.compile(r"^\s*ARG\s+(.+?)\s*$", re.IGNORECASE)
FROM_LINE = re.compile(r"^\s*FROM\s+\S+(?:\s+--\S+)*(?:\s+AS\s+(\S+))?\s*$", re.IGNORECASE)


def stage_args(body: str) -> list[tuple[str | None, set[str]]]:
    """Each stage's declared ARG names, in order; the stage name is None for the preamble and an unnamed stage."""
    stages: list[tuple[str | None, set[str]]] = [(None, set())]
    for line in body.splitlines():
        start = FROM_LINE.match(line)
        if start:
            stages.append((start.group(1), set()))
            continue
        arg = ARG_LINE.match(line)
        if arg:
            stages[-1][1].update(token.split("=", 1)[0] for token in arg.group(1).split())
    return stages


STEP_FOR_IMAGE = re.compile(r"^\s*matrix\.image\s*(==|!=)\s*'([^']+)'\s*$")


def stamps_for(image: str) -> set[str]:
    """The build-args the build steps stamp into one matrix entry: a step whose `if:` is `matrix.image == '<x>'` builds
    that image alone, one whose `if:` is `matrix.image != '<x>'` every other, and any other step every image — so a
    stamp only one image declares (the tools image's major entry) is held to that image's target, and to no other."""
    found: set[str] = set()
    for step in job_steps(workflow_doc, BUILD_JOB):
        args = str((step.get("with") or {}).get("build-args") or "")
        if not args:
            continue
        gate = STEP_FOR_IMAGE.match(str(step.get("if") or ""))
        if gate and (gate.group(1) == "==") != (gate.group(2) == image):
            continue
        found |= {line.split("=", 1)[0].strip() for line in args.splitlines() if "=" in line}
    return found


stamped = {line.split("=", 1)[0].strip() for line in build_args.splitlines() if "=" in line}
stamped_targets = 0
if workflow_doc:
    matrix = ((workflow_doc.get("jobs") or {}).get(BUILD_JOB) or {}).get("strategy", {}).get("matrix", {}) or {}
    entries = [e for e in (matrix.get("include") or []) if isinstance(e, dict) and "dockerfile" in e]
    if not stamped:
        fail(f"the `{BUILD_JOB}` job passes no build-args — there is no stamp to hold to its stage, so this checked NOTHING")
    if not entries:
        fail(
            f"the `{BUILD_JOB}` job's matrix names no `dockerfile` — the stage a stamp belongs in cannot be found, "
            f"so this checked NOTHING"
        )
    for entry in entries:
        dockerfile, target = ROOT / str(entry["dockerfile"]), str(entry.get("target") or "")
        where = f"{dockerfile.relative_to(ROOT)}"
        if not dockerfile.is_file():
            fail(f"the `{BUILD_JOB}` matrix builds `{where}`, which does not exist")
            continue
        stages = stage_args(dockerfile.read_text())
        targets = [args for name, args in stages if name == target]
        if len(targets) != 1:
            fail(f"`{where}` has {len(targets)} stages named `{target}`, the target the `{BUILD_JOB}` matrix publishes")
            continue
        stamped_targets += 1
        mine = stamps_for(str(entry.get("image") or ""))
        if "VEYQ_VERSION" not in mine:
            fail(f"no build step of the `{BUILD_JOB}` job stamps `VEYQ_VERSION` into `{entry.get('image')}` — that "
                 f"image would report no release")
        for name in sorted(mine - targets[0]):
            fail(
                f"`{where}`'s `{target}` stage does not declare `ARG {name}`, which the `{BUILD_JOB}` job passes — "
                f"Docker drops an undeclared build-arg without failing, so the published image carries no {name}"
            )
        for name, args in stages:
            if name == target:
                continue
            for leaked in sorted(mine & args):
                fail(
                    f"`{where}` declares `ARG {leaked}` in "
                    + (f"its `{name}` stage" if name else "a stage with no name or before its first FROM")
                    + f", not only in `{target}`, the stage a publish ships. A build stage that reads the stamp "
                    f"compiles it into what the image serves, and the web client is served before any login — the "
                    f"precise release never goes there (ADR 0057 §4). An export names the major instead."
                )


# ---- 12. the image's labels name the build that made it --------------------------------------------------------

LABEL_START = re.compile(r"^LABEL\s+(.*)$", re.IGNORECASE | re.DOTALL)
# The two identity labels and the stamp each must come from.
IDENTITY_LABELS = {"org.opencontainers.image.version": "VEYQ_VERSION", "org.opencontainers.image.revision": "VEYQ_REVISION"}


def instructions(body: str) -> list[str]:
    """The Dockerfile's instructions, one per entry: continuation lines joined, comment lines dropped (Docker drops a
    comment line inside a continued instruction too)."""
    out: list[str] = []
    pending = ""
    for line in body.splitlines():
        if line.strip().startswith("#") or (not line.strip() and not pending):
            continue
        if line.rstrip().endswith("\\"):
            pending += line.rstrip()[:-1] + " "
            continue
        out.append((pending + line).strip())
        pending = ""
    if pending:
        out.append(pending.strip())
    return out


def stage_labels(body: str) -> dict[str | None, dict[str, tuple[str, frozenset[str]]]]:
    """Per stage name: each label key the stage sets, with its raw value and the ARG names the stage had declared by
    then (a stamp read before its stage declares it expands to nothing)."""
    stages: dict[str | None, dict[str, tuple[str, frozenset[str]]]] = {None: {}}
    current: str | None = None
    declared: set[str] = set()
    for instruction in instructions(body):
        start = FROM_LINE.match(instruction)
        if start:
            current, declared = start.group(1), set()
            stages[current] = {}
            continue
        arg = ARG_LINE.match(instruction)
        if arg:
            declared.update(token.split("=", 1)[0] for token in arg.group(1).split())
            continue
        label = LABEL_START.match(instruction)
        if label:
            for pair in shlex.split(label.group(1)):
                key, _, value = pair.partition("=")
                stages[current][key] = (value, frozenset(declared))
    return stages


labelled_targets = 0
if workflow_doc:
    for entry in entries:
        dockerfile, target, image = ROOT / str(entry["dockerfile"]), str(entry.get("target") or ""), str(entry.get("image") or "")
        if not dockerfile.is_file():
            continue  # reported above
        where = f"{dockerfile.relative_to(ROOT)}"
        labels = stage_labels(dockerfile.read_text()).get(target)
        if labels is None:
            continue  # reported above
        labelled_targets += 1
        title = labels.get("org.opencontainers.image.title", ("", frozenset()))[0]
        if title != image:
            fail(f"`{where}`'s `{target}` stage labels its title `{title or '(none)'}`, not `{image}`, the image the "
                 f"`{BUILD_JOB}` matrix publishes from it")
        mine = stamps_for(image)
        for key, stamp in IDENTITY_LABELS.items():
            if stamp not in mine:
                fail(f"no build step of the `{BUILD_JOB}` job stamps `{stamp}` into `{image}` — its `{key}` label "
                     f"would name no build")
            value, declared = labels.get(key, (None, frozenset()))
            if value not in (f"${{{stamp}}}", f"${stamp}"):
                fail(
                    f"`{where}`'s `{target}` stage sets `{key}` to `{value if value is not None else '(nothing)'}`, "
                    f"not `${{{stamp}}}` — `docker inspect` would then name a build this image is not (a base image "
                    f"lends its own: Ubuntu's `version` is 22.04)"
                )
            elif stamp not in declared:
                fail(f"`{where}`'s `{target}` stage sets `{key}` before it declares `ARG {stamp}`, so the label "
                     f"expands to nothing")
    # A label passed to the build overrides the Dockerfile's: the identity has one place, the target stage.
    for job_name, job in (workflow_doc.get("jobs") or {}).items():
        for step in job_steps(workflow_doc, job_name):
            name = step.get("name") or step.get("id") or "?"
            if "docker/build-push-action" in str(step.get("uses") or "") and (step.get("with") or {}).get("labels"):
                fail(f"the `{job_name}` job's step `{name}` passes `labels:` to its build — a passed label overrides "
                     f"the target stage's, and metadata-action's name the branch as the image's version")
            for line in str(step.get("run") or "").replace("\\\n", " ").splitlines():
                if re.search(r"\bdocker\b.*\bbuild\b", line) and re.search(r"(^|\s)--label(=|\s|$)", line):
                    fail(f"the `{job_name}` job's step `{name}` passes `--label` to `docker build` — a passed label "
                         f"overrides the target stage's")
    if not labelled_targets:
        fail(f"no published target stage was found to hold to its labels, so assertion 12 checked NOTHING")


# ---- 3. a publish refuses to replace a release, and leaves one ref -------------------------------------------

if workflow_doc:
    # `on:` is a YAML 1.1 boolean, so PyYAML keys it as True. Enumerate the spelling rather than guess it.
    triggers = publish_doc.get("on", publish_doc.get(True)) or {}
    checks_triggers = checks_doc.get("on", checks_doc.get(True)) or {}
    if (triggers.get("push") or {}).get("tags") or (checks_triggers.get("push") or {}).get("tags"):
        fail(
            f"{WORKFLOW.relative_to(ROOT)} triggers on a pushed tag. The pipeline CREATES `snapshot-<major>.<minor>`, "
            f"so a tag trigger could only re-run a commit whose snapshot exists — which the `{REFUSE_STEP}` step "
            f"refuses by design."
        )
    # A dispatch is a snapshot now, exactly as the weekly schedule makes one: an input would be a second kind of publish,
    # and the release kind left this file for the promotion (ADR 0091 decision 5).
    dispatch_inputs = (triggers.get("workflow_dispatch") or {}).get("inputs") if isinstance(
        triggers.get("workflow_dispatch"), dict) else None
    if "workflow_dispatch" not in triggers:
        fail(f"{WORKFLOW.relative_to(ROOT)} has no `workflow_dispatch` — a snapshot now, a release branch's fix "
             f"above all (the schedule runs on `main` alone), has no other way to be published")
    elif dispatch_inputs:
        fail(
            f"{WORKFLOW.relative_to(ROOT)}: `workflow_dispatch` takes inputs ({', '.join(map(str, dispatch_inputs))}) — a "
            f"dispatch publishes a snapshot exactly as the schedule does; a release is a promotion in a workflow of its own "
            f"(ADR 0091 decision 5), never a kind this pipeline builds"
        )

    def gated_on(condition: object, conjunct: str) -> bool:
        """Whether a GitHub `if:` (or an expression input) cannot be true unless `conjunct` is.

        Deliberately conservative: the expression must be a pure `&&` chain with the conjunct as one of its
        terms. Any `||` or a negation could reach the step without it, and is read as NOT gated — a false red,
        never a false green.
        """
        text = str(condition if condition is not None else "").strip()
        if text.startswith("${{") and text.endswith("}}"):
            text = text[3:-2].strip()
        if not text or "||" in text:
            return False
        terms = [" ".join(term.split()) for term in text.split("&&")]
        # `!cancelled()` is the one negation allowed: it lifts GitHub's implicit `success()` (assertion 16) and can
        # only narrow when the job runs, never let it run without the conjunct.
        if any(re.search(r"!(?!=)", term) for term in terms if term != "!cancelled()"):
            return False
        return conjunct in terms

    jobs = workflow_doc.get("jobs") or {}
    publish_job = jobs.get(PUBLISH_JOB) or {}
    tag_job = jobs.get(SNAPSHOT_TAG_JOB) or {}
    if not publish_job:
        fail(f"{WORKFLOW.relative_to(ROOT)} has no `{PUBLISH_JOB}` job — nothing publishes a green run's snapshot")
    if not tag_job:
        fail(f"{WORKFLOW.relative_to(ROOT)} has no `{SNAPSHOT_TAG_JOB}` job — no snapshot gets its git tag, so GitHub's "
             f"release page offers nothing to promote (ADR 0091 decision 5)")

    # The publish signs and writes the registry; the one write to the repository is the tag job's, which holds that
    # permission and NOTHING else (owner 2026-11-06): a job that signs and pushes refs is the one a compromise of any
    # step in it turns into both.
    publish_perms = publish_job.get("permissions") or {}
    if publish_perms.get("contents") == "write" or publish_perms.get("packages") != "write" \
            or publish_perms.get("id-token") != "write":
        fail(
            f"the `{PUBLISH_JOB}` job's permissions are {publish_perms or 'the default'} — it needs `packages: write` and "
            f"`id-token: write` (the registry, keyless signing) and must not hold `contents: write`, which is the "
            f"`{SNAPSHOT_TAG_JOB}` job's alone"
        )
    tag_perms = tag_job.get("permissions")
    if tag_job and tag_perms != {"contents": "write"}:
        fail(
            f"the `{SNAPSHOT_TAG_JOB}` job's permissions are {tag_perms or 'the default'}, not exactly "
            f"`contents: write` — it writes the snapshot's git tag and holds nothing else (ADR 0091 decision 5)"
        )
    raw_tag_needs = tag_job.get("needs") or []
    tag_needs = [raw_tag_needs] if isinstance(raw_tag_needs, str) else [str(n) for n in raw_tag_needs]
    if tag_job and PUBLISH_JOB not in tag_needs:
        fail(f"the `{SNAPSHOT_TAG_JOB}` job does not need `{PUBLISH_JOB}` — a tag would offer a snapshot that was never "
             f"published for promotion")
    tag_if = " ".join(str(tag_job.get("if") or "").split())
    if tag_job and (not gated_on(tag_job.get("if"), PUBLISHES)
                    or re.search(r"\b(?:always|failure)\s*\(", tag_if)
                    or f"needs.{PUBLISH_JOB}.result == 'success'" not in tag_if):
        fail(f"the `{SNAPSHOT_TAG_JOB}` job runs when `{PUBLISHES}` is not true, or does not require "
             f"`needs.{PUBLISH_JOB}.result == 'success'` (if: `{tag_job.get('if')}`) — a tag would offer a snapshot "
             f"that was never published")

    for job_name, step_id, must_contain, why in (
        (
            PUBLISH_JOB, REFUSE_STEP,
            (f"{SNAPSHOT_SCRIPT} check-unpublished", '--version "$VERSION"', '--commit "$COMMIT"'),
            "a snapshot is written once per commit and never replaced: a name that holds another build must FAIL the "
            "publish, and a registry error must not read as `nothing published yet` (ADR 0091 decision 5, ADR 0057 §1)",
        ),
        (
            SNAPSHOT_TAG_JOB, TAG_STEP,
            ('tag="snapshot-${VERSION}"', 'refs/tags/${tag}', '"repos/${GITHUB_REPOSITORY}/git/refs"', "--method POST",
             '"sha=${COMMIT}"'),
            "every snapshot gets the git tag `snapshot-<major>.<minor>` on its commit, from the tree-derived version "
            "(ADR 0091 decision 5)",
        ),
    ):
        step = step_by_id(workflow_doc, job_name, step_id)
        if step is None:
            fail(f"{WORKFLOW.relative_to(ROOT)}: no step `id: {step_id}` in job `{job_name}` — {why}")
            continue
        body = str(step.get("run") or "")
        if (step.get("env") or {}).get("VERSION") != VERSION_EXPR:
            fail(
                f"the `{step_id}` step's `VERSION` is not `{VERSION_EXPR}` — it must key on the version the tree "
                f"derived, never on a registry query or a hand-typed literal"
            )
        if (step.get("env") or {}).get("COMMIT") != COMMIT_EXPR:
            fail(f"the `{step_id}` step's `COMMIT` is not `{COMMIT_EXPR}` — it must name the commit `{CHECKS_RUN_JOB}` "
                 f"checked, which a docs-only HEAD is not")
        for needle in must_contain:
            if needle not in body:
                fail(f"the `{step_id}` step does not contain `{needle}` — {why}")
        if "--force" in body or re.search(r"\s-f\s", body):
            fail(f"the `{step_id}` step forces: a snapshot that can be overwritten names a moving artifact (ADR 0091 "
                 f"decision 5)")
    # The refusal runs before anything this job writes, or it refuses after the names have moved.
    publish_steps = job_steps(workflow_doc, PUBLISH_JOB)
    refuse_at = next((i for i, s in enumerate(publish_steps) if s.get("id") == REFUSE_STEP), None)
    first_write = next((i for i, s in enumerate(publish_steps)
                        if FIRST_PUBLISH_WRITE.search(str(s.get("run") or ""))), None)
    if refuse_at is not None and first_write is not None and first_write < refuse_at:
        fail(f"the `{PUBLISH_JOB}` job writes (step `{publish_steps[first_write].get('name')}`) before its `{REFUSE_STEP}` "
             f"step — the refusal would come after a published name already moved")

    # The release draft (cr-release-draft-from-publish): the one job beside release.yml that writes a GitHub Release, and
    # only a draft. It holds exactly what it needs, runs only after the snapshot's tag and only on `main`, and its writes
    # are the draft's create-or-edit lines (draft_write_ok, checked per step below); it signs nothing and pushes nothing.
    draft_job = jobs.get(DRAFT_JOB) or {}
    if DRAFT_JOB in PUBLISH_JOBS:
        if draft_job.get("permissions") != DRAFT_PERMISSIONS:
            fail(f"the `{DRAFT_JOB}` job's permissions are {draft_job.get('permissions') or 'the default'}, not exactly "
                 f"{DRAFT_PERMISSIONS} — it writes a draft and reads pull requests, and signs, stages and tags nothing")
        draft_if = " ".join(str(draft_job.get("if") or "").split())
        if draft_if.startswith("${{") and draft_if.endswith("}}"):
            draft_if = draft_if[3:-2].strip()
        if not {SNAPSHOT_TAG_JOB, "checks-run"} <= set(draft_job.get("needs") or []) or draft_if != DRAFT_IF:
            fail(f"the `{DRAFT_JOB}` job's `if:` is `{draft_if}`, not exactly `{DRAFT_IF}`, or it does not need "
                 f"`checks-run` and `{SNAPSHOT_TAG_JOB}` — a draft names a tagged snapshot (a green `{SNAPSHOT_TAG_JOB}`, "
                 f"or a commit that already carries it), and a fix release's draft is the owner's")
        for step in job_steps(workflow_doc, DRAFT_JOB):
            if RELEASE_ASSET_WRITE.search(str(step.get("run") or "")) and not draft_write_ok(step):
                fail(f"job `{DRAFT_JOB}`, step `{step.get('name') or step.get('id')}` writes a release other than by "
                     f"the draft's create-or-edit line behind its `draft == true` check — publishing is "
                     f"{RELEASE_WORKFLOW}'s alone")
    elif any(DRAFT_WRITE.match(line) for line in WORKFLOW.read_text().splitlines()):
        fail(f"{rel_of(WORKFLOW)} carries the draft's write outside a `{DRAFT_JOB}` job")

    # The only push to the repository is the tag job's, and it never pushes a release's name: `v…` says "released"
    # (ADR 0057 §2), and every tag watcher reads a `v` tag as a release.
    text = "\n".join(w.read_text() for w in (CHECKS, WORKFLOW))
    if re.search(r"refs/tags/v|\bgit\s+tag\s+\"?v", text):
        fail(f"{rel_of(CHECKS)} or {rel_of(WORKFLOW)} names a `v…` tag — a snapshot's tag is never `v…`; that name is a promotion's "
             f"(ADR 0091 decision 5)")
    for job_name in sorted(jobs):
        for step in job_steps(workflow_doc, job_name):
            if GIT_PUSH.search(str(step.get("run") or "")) and job_name != SNAPSHOT_TAG_JOB:
                fail(f"job `{job_name}`, step `{step.get('name') or step.get('id')}` writes a git ref — the one write to "
                     f"the repository is the `{SNAPSHOT_TAG_JOB}` job's, which holds `contents: write` and nothing else")
            if job_name == DRAFT_JOB and job_name in PUBLISH_JOBS and draft_write_ok(step):
                continue
            if GH_RELEASE_CREATE.search(str(step.get("run") or "")) or RELEASE_ASSET_WRITE.search(str(step.get("run") or "")) \
                    or RELEASE_ACTION.search(str(step.get("uses") or "").split("@", 1)[0]):
                fail(f"job `{job_name}`, step `{step.get('name') or step.get('id')}` writes a GitHub Release — a "
                     f"snapshot gets none (ADR 0096 decision 3); a release is a promotion, in a workflow of its own")

    # Every write is reachable only from a staging push (checks.yml) or a publish of a green Checks run (publish.yml)
    # — never a pull request, never a local run. The set is derived from what the steps DO — a login or build-push
    # action, or a `run:` that pushes, logs in, signs or attests — never listed, so a write added to any job is held
    # without anyone remembering to add it here. A job answers to its own file's gate (gate_of).
    # A login that can write nothing is none: the job's own permissions, stated on it, grant no write, and the password
    # is its own token — `flatpak` reads our private copy of the runtimes in a pull request too (ADR 0139 decision 2).
    def read_only_login(job: dict, step: dict) -> bool:
        perms = job.get("permissions")
        password = re.sub(r"\s", "", str((step.get("with") or {}).get("password") or ""))
        return isinstance(perms, dict) and all(str(v) in ("read", "none") for v in perms.values()) \
            and password in ("${{secrets.GITHUB_TOKEN}}", "${{github.token}}")

    registry_writes = 0
    for job_name, job in sorted(jobs.items()):
        if not isinstance(job, dict) or job_name == RETENTION_JOB:
            continue
        gate = gate_of(job_name)
        job_gated = gated_on(job.get("if"), gate)
        for step in job_steps(workflow_doc, job_name):
            uses = str(step.get("uses") or "")
            writes = []
            if uses.startswith("docker/login-action@") and not read_only_login(job, step):
                writes.append("logs in to a registry")
            if uses.startswith("docker/build-push-action@"):
                push = (step.get("with") or {}).get("push")
                if push is not False and str(push).lower() != "false":
                    writes.append("pushes an image")
                    if gated_on(push, gate):
                        registry_writes += 1
                        writes.pop()
            match = REGISTRY_WRITE_RUN.search(str(step.get("run") or ""))
            if match:
                writes.append(f"runs `{match.group(0)}`")
            registry_writes += len(writes)
            if writes and not (job_gated or gated_on(step.get("if"), gate)):
                fail(
                    f"job `{job_name}`, step `{step.get('name') or step.get('id')}` {' and '.join(writes)} when "
                    f"`{gate}` is not true — a pull request (an updater's included) and a local run write to no "
                    f"registry and no remote. Gate the step, its job, or the push input on `{gate}`."
                )
    if registry_writes == 0:
        fail(
            f"{rel_of(CHECKS)} and {rel_of(WORKFLOW)} have no registry write at all that this guard recognises — the "
            f"gating assertion would then hold NOTHING and report green"
        )

    # A pull request's run holds no write: every job of checks.yml but the push-only `build` reads, and `build` runs on
    # a push alone (owner 2026-11-07). The two image builds are one definition — a pull request's `build-local` has
    # `build`'s matrix and steps — so what a pull request proves is what a push stages.
    for name in sorted(CHECKS_JOBS):
        job = (checks_doc.get("jobs") or {}).get(name) or {}
        perms = job.get("permissions", checks_doc.get("permissions"))
        writes = sorted(k for k, v in (perms or {}).items() if v == "write") if isinstance(perms, dict) else \
            (["write-all"] if perms == "write-all" else [])
        # On a push alone: `github.event_name == 'push'` is the whole condition or one of its `&&` terms, and no `||`
        # can route around it (`apps-stage` adds `!cancelled()` and its needs' results, assertion 16).
        job_if = " ".join(str(job.get("if") or "").split())
        push_only = PUSH_ONLY_IF in {t.strip() for t in job_if.split("&&")} and "||" not in job_if
        if name in (BUILD_JOB, APPS_STAGE_JOB):
            if writes != ["packages"] or not push_only:
                fail(f"{rel_of(CHECKS)}: `{name}` holds {writes or 'no write'} on `if: {job.get('if')}` — it is one of "
                     f"the two jobs with a write, `packages`, and runs on a push alone, so a pull request's run can "
                     f"write nothing")
        elif writes:
            fail(f"{rel_of(CHECKS)}: job `{name}` holds `{', '.join(writes)}: write` — no job of checks.yml but the "
                 f"push-only `{BUILD_JOB}` and `{APPS_STAGE_JOB}` may write; a pull request runs every other one")
    # The desktop apps' packages (ADR 0139 decision 10): ORAS writes in checks.yml from the push-only `apps-stage`
    # alone, and only `veyq-apps` there; that job takes the packages the build jobs made as artifacts and checks out
    # nothing, so the token that can write meets no code of the commit (the build jobs, which run it, hold none).
    apps_stage = (checks_doc.get("jobs") or {}).get(APPS_STAGE_JOB)
    if not isinstance(apps_stage, dict):
        fail(f"{rel_of(CHECKS)} has no `{APPS_STAGE_JOB}` job — nothing stages the desktop apps' packages for the "
             f"snapshot (ADR 0139 decision 10)")
    else:
        for step in job_steps(checks_doc, APPS_STAGE_JOB):
            if str(step.get("uses") or "").startswith("actions/checkout@"):
                fail(f"{rel_of(CHECKS)}: `{APPS_STAGE_JOB}` checks out the repository — it holds `packages: write`, "
                     f"so it runs no code of the commit; it takes the packages as the build jobs' artifacts")
    apps_pushes = 0
    for name in sorted(CHECKS_JOBS):
        for step in job_steps(checks_doc, name):
            body = str(step.get("run") or "")
            if not ORAS_WRITE.search(body):
                continue
            if name != APPS_STAGE_JOB:
                fail(f"{rel_of(CHECKS)}: job `{name}`, step `{step.get('name')}` writes with ORAS — only "
                     f"`{APPS_STAGE_JOB}` stages the desktop apps' packages")
                continue
            for line in body.splitlines():
                if re.search(r"\boras\s+push\b", line):
                    apps_pushes += 1
                    if f"/{APPS_PACKAGE}:build-" not in line:
                        fail(f"{rel_of(CHECKS)}: `{APPS_STAGE_JOB}` pushes `{line.strip()}` — it stages "
                             f"`{APPS_PACKAGE}:build-<sha>-<platform>` and nothing else")
    if isinstance(apps_stage, dict) and apps_pushes == 0:
        fail(f"{rel_of(CHECKS)}: `{APPS_STAGE_JOB}` runs no `oras push` of `{APPS_PACKAGE}` this guard recognises — "
             f"the desktop apps' packages would never be staged, and this check would hold NOTHING")
    local = (checks_doc.get("jobs") or {}).get(LOCAL_BUILD_JOB) or {}
    build = (checks_doc.get("jobs") or {}).get(BUILD_JOB) or {}
    if " ".join(str(local.get("if") or "").split()) != "github.event_name == 'pull_request'" \
            or local.get("strategy") != build.get("strategy") or local.get("steps") != build.get("steps"):
        fail(f"{rel_of(CHECKS)}: `{LOCAL_BUILD_JOB}` is not `{BUILD_JOB}`'s matrix and steps on `if: "
             f"github.event_name == 'pull_request'` — a pull request would prove another build than a push stages")
    for name in sorted(CHECKS_JOBS):
        if "id-token" in (((checks_doc.get("jobs") or {}).get(name) or {}).get("permissions") or {}):
            fail(f"{rel_of(CHECKS)}: job `{name}` asks for `id-token` — nothing in checks.yml signs; a signature made "
                 f"there would carry `checks.yml`'s identity, which no verification accepts")
    for name in (PUBLISH_JOB, SNAPSHOT_TAG_JOB, CHECKS_RUN_JOB):
        if name not in PUBLISH_JOBS:
            fail(f"{rel_of(WORKFLOW)} has no `{name}` job — keyless signing names the file that holds the signing job, "
                 f"so the snapshot's jobs are publish.yml's own")

    # publish.yml runs no pipeline and builds nothing: no call of another workflow, no image build, no Gradle or pnpm.
    for name, job in sorted((publish_doc.get("jobs") or {}).items()):
        if isinstance(job, dict) and "uses" in job:
            fail(f"{rel_of(WORKFLOW)}: job `{name}` calls `{job['uses']}` — Publish runs no pipeline; it signs what the "
                 f"publishable commit's Checks run staged and tested (ADR 0091 decision 5, amended 2026-11-07)")
        for step in job_steps(publish_doc, name):
            body = str(step.get("run") or "")
            if str(step.get("uses") or "").startswith("docker/build-push-action@") or re.search(
                    r"\bdocker\s+build\b|\bbuildx\s+build\b|\bgradlew\b|\bpnpm\s+(?:install|run)\b", body):
                fail(f"{rel_of(WORKFLOW)}: job `{name}`, step `{step.get('name')}` builds — Publish builds nothing; "
                     f"the bytes it names are the ones Checks staged")
            if str(step.get("uses") or "").startswith("actions/download-artifact@"):
                given = step.get("with") or {}
                if str(given.get("run-id") or "").replace(" ", "") != "${{needs.checks-run.outputs.run_id}}" \
                        or not given.get("github-token"):
                    fail(f"{rel_of(WORKFLOW)}: job `{name}`, step `{step.get('name')}` downloads artifacts from "
                         f"`{given.get('run-id') or 'this run'}` — only from the Checks run `{CHECKS_RUN_JOB}` verified "
                         f"(`run-id: ${{{{ needs.checks-run.outputs.run_id }}}}`, with a token)")

    # checks-run decides, before anything writes: scripts/snapshot.py checks-run on this commit and branch.
    finder = publish_doc.get("jobs", {}).get(CHECKS_RUN_JOB) or {}
    finder_perms = finder.get("permissions") or {}
    if finder and finder_perms != {"contents": "read", "actions": "read"}:
        fail(f"{rel_of(WORKFLOW)}: `{CHECKS_RUN_JOB}` holds {finder_perms} — it reads the Checks run and the tree, and "
             f"holds exactly `contents: read` and `actions: read`")
    if finder and not any(f"{SNAPSHOT_SCRIPT} checks-run" in str(s.get("run") or "")
                          and '--commit "$GITHUB_SHA"' in str(s.get("run") or "")
                          and '--branch "$GITHUB_REF_NAME"' in str(s.get("run") or "")
                          for s in job_steps(publish_doc, CHECKS_RUN_JOB)):
        fail(f"{rel_of(WORKFLOW)}: `{CHECKS_RUN_JOB}` does not run `{SNAPSHOT_SCRIPT} checks-run` on this commit and "
             f"branch — nothing finds the publishable commit's green Checks run before the snapshot signs")
    # The weekly schedule waits for a Checks run still going; a dispatch never does (`snapshot.await_completion`): the
    # step passes `--wait-minutes "$WAIT_MINUTES"`, that variable is 120 on a schedule and 0 otherwise, and the job's
    # budget outlasts the wait. Without it a late schedule a few minutes after a merge refused, and the week had no
    # snapshot and no draft (2026-11-23, run 45179033821).
    waiting = [s for s in job_steps(publish_doc, CHECKS_RUN_JOB) if f"{SNAPSHOT_SCRIPT} checks-run" in str(s.get("run") or "")]
    wait_expr = " ".join(str(((waiting[0].get("env") or {}) if waiting else {}).get("WAIT_MINUTES") or "").split())
    budget = finder.get("timeout-minutes")
    if finder and (not waiting or '--wait-minutes "$WAIT_MINUTES"' not in str(waiting[0].get("run") or "")
                   or wait_expr != "${{ github.event_name == 'schedule' && '120' || '0' }}"
                   or not isinstance(budget, int) or budget <= 120):
        fail(f"{rel_of(WORKFLOW)}: `{CHECKS_RUN_JOB}` does not wait for a Checks run still going on the schedule alone "
             f"(`--wait-minutes \"$WAIT_MINUTES\"`, `WAIT_MINUTES` = `${{{{ github.event_name == 'schedule' && '120' "
             f"|| '0' }}}}`, a budget above 120 minutes; it is `{wait_expr}`, budget {budget}) — a late schedule refuses a "
             f"Checks run minutes from done, and the week gets no snapshot and no draft")
    if str((finder.get("outputs") or {}).get("kind") or "").replace(" ", "") != "${{steps.checks-run.outputs.kind}}":
        fail(f"{rel_of(WORKFLOW)}: `{CHECKS_RUN_JOB}`'s `kind` output is not its `checks-run` step's — the gate every "
             f"write of the snapshot answers to would come from somewhere else")
    # The publishable commit (ADR 0091 decision 5, amended 2026-11-08): a docs-only HEAD has no Checks run, so
    # `checks-run` resolves the tested commit, and every job after it checks that commit out and names it — never
    # `$GITHUB_SHA`, which would put a tested run's bytes under an untested commit's name (and its tag on it).
    if str((finder.get("outputs") or {}).get("commit") or "").replace(" ", "") != "${{steps.checks-run.outputs.commit}}":
        fail(f"{rel_of(WORKFLOW)}: `{CHECKS_RUN_JOB}`'s `commit` output is not its `checks-run` step's — the commit the "
             f"snapshot names would come from somewhere else than the one whose run was checked")
    commit_ref = re.compile(r"\$\{?COMMIT\b")
    for name in (PUBLISH_JOB, SNAPSHOT_TAG_JOB):
        for step in job_steps(publish_doc, name):
            label = f"{rel_of(WORKFLOW)}: job `{name}`, step `{step.get('name') or step.get('id')}`"
            if re.search(r"GITHUB_SHA|github\.sha", yaml.safe_dump(step)):
                fail(f"{label} reads `$GITHUB_SHA` — HEAD, which may be a docs-only commit no Checks run tested; it "
                     f"names `{COMMIT_EXPR}`")
            body = str(step.get("run") or "")
            if commit_ref.search(body) and (step.get("env") or {}).get("COMMIT") != COMMIT_EXPR:
                fail(f"{label} uses `$COMMIT` without `COMMIT: {COMMIT_EXPR}` in its env")
            code = "\n".join(line for line in body.splitlines() if not line.lstrip().startswith("#"))
            if re.search(r"\bsha-(?!\$\{COMMIT\})", code):
                fail(f"{label} writes a `sha-` name of something other than `${{COMMIT}}`")
            if re.search(r"--commit(?!\s+\"\$COMMIT\")\s", body):
                fail(f"{label} passes a `--commit` other than `\"$COMMIT\"`")
            if str(step.get("uses") or "").startswith("actions/checkout@") \
                    and str((step.get("with") or {}).get("ref") or "") != COMMIT_EXPR:
                fail(f"{label} checks out `{(step.get('with') or {}).get('ref') or 'HEAD'}`, not `{COMMIT_EXPR}` — the "
                     f"chart and the lane matrix would be read from another tree than the one tested")
    for step_id, needle in ((STAGED_STEP, f'{SNAPSHOT_SCRIPT} staged'), (REFUSE_STEP, "check-unpublished")):
        body = str((step_by_id(publish_doc, PUBLISH_JOB, step_id) or {}).get("run") or "")
        if needle not in body or '--commit "$COMMIT"' not in body:
            fail(f"{rel_of(WORKFLOW)}: step `{step_id}` does not run `{needle}` with `--commit \"$COMMIT\"`")
    for needle in ("imagetools create", "cosign sign --yes \"$image@", f"{SNAPSHOT_SCRIPT} predicates"):
        steps = [s for s in job_steps(publish_doc, PUBLISH_JOB) if needle in str(s.get("run") or "")]
        if not steps or not all(commit_ref.search(str(s.get("run"))) for s in steps):
            fail(f"{rel_of(WORKFLOW)}: no `{PUBLISH_JOB}` step running `{needle}` names `$COMMIT` — the snapshot's "
                 f"names, signatures and attestations are the publishable commit's")
    publish_needs_raw = publish_job.get("needs") or []
    if CHECKS_RUN_JOB not in ([publish_needs_raw] if isinstance(publish_needs_raw, str) else publish_needs_raw):
        fail(f"the `{PUBLISH_JOB}` job does not need `{CHECKS_RUN_JOB}` — it would sign before anything found a green "
             f"Checks run")
    snapshot_steps = job_steps(publish_doc, PUBLISH_JOB)
    staged_at = next((i for i, s in enumerate(snapshot_steps) if s.get("id") == STAGED_STEP
                      and f"{SNAPSHOT_SCRIPT} staged" in str(s.get("run") or "")), None)
    first_write_at = next((i for i, s in enumerate(snapshot_steps) if FIRST_PUBLISH_WRITE.search(str(s.get("run") or ""))
                           or s.get("id") == REFUSE_STEP), None)
    if staged_at is None or (first_write_at is not None and first_write_at < staged_at):
        fail(f"the `{PUBLISH_JOB}` job does not run `{SNAPSHOT_SCRIPT} staged` (step `{STAGED_STEP}`) before its first "
             f"write — it could name bytes the Checks run did not stage and test")

    # The weekly staging retention: on the schedule alone, it holds what it deletes with and nothing else, and deletes
    # through scripts/staging_retention.py only.
    keeper = publish_doc.get("jobs", {}).get(RETENTION_JOB) or {}
    if " ".join(str(keeper.get("if") or "").split()) != "github.event_name == 'schedule'" \
            or keeper.get("permissions") != {"contents": "read", "packages": "write"} \
            or not any("scripts/staging_retention.py" in str(s.get("run") or "") for s in job_steps(publish_doc, RETENTION_JOB)):
        fail(f"{rel_of(WORKFLOW)}: `{RETENTION_JOB}` is not the schedule-only job holding `contents: read` and "
             f"`packages: write` that runs scripts/staging_retention.py — the deletion of staging images must be the one "
             f"its selftest holds")

    # ---- 9. the publish waits on every stage ------------------------------------------------------------------
    # Every job of checks.yml is a stage (ADR 0091 decision 2), read from the file rather than listed, so a stage
    # added later is held without anyone remembering this guard. The gate job (`green`) needs every one of them, and
    # publish.yml publishes only a run whose gate concluded `success` (scripts/snapshot.py checks-run, its name held
    # here).
    gate_job = (checks_doc.get("jobs") or {}).get(GATE_JOB) or {}
    if not gate_job:
        fail(f"{rel_of(CHECKS)} has no `{GATE_JOB}` job — nothing says every stage passed, so the publish cannot wait on "
             f"them (ADR 0091 decision 2)")
    sys.path.insert(0, str(ROOT / "scripts"))
    import snapshot as snapshot_script  # noqa: E402 — the names the publish reads the Checks run by
    if gate_job and gate_job.get("name") != snapshot_script.GATE_JOB_NAME:
        fail(f"{rel_of(CHECKS)}'s `{GATE_JOB}` is named `{gate_job.get('name')}`, scripts/snapshot.py reads "
             f"`{snapshot_script.GATE_JOB_NAME}` — the publish would find no gate in a green run")
    raw_needs = gate_job.get("needs") or []
    gate_needs = [raw_needs] if isinstance(raw_needs, str) else [str(n) for n in raw_needs]
    publish_needs = gate_needs  # what the snapshot waits on, through the gate (assertion 10 reads it too)

    def needs_of(name: str) -> set[str]:
        raw = (jobs.get(name) or {}).get("needs") or []
        return {raw} if isinstance(raw, str) else {str(n) for n in raw}

    stage_jobs = sorted(str(j) for j in CHECKS_JOBS if j != GATE_JOB)
    if gate_job and not stage_jobs:
        fail(f"{rel_of(CHECKS)} has no job besides `{GATE_JOB}` — assertion 9 checked NOTHING")
    for stage in stage_jobs:
        if stage not in gate_needs:
            fail(
                f"the `{GATE_JOB}` job does not need `{stage}` — the build starts beside the tests, so the gate's "
                f"`needs:` is the only thing that keeps an image of a commit whose `{stage}` is red from being "
                f"published (ADR 0091 decision 2). Every other job of {rel_of(CHECKS)} is a stage it waits on."
            )
    # The gate always runs and fails on a red stage, never skipped (a skipped required check passes): `if: always()`,
    # one step, its `PASSED` the condition, the step failing unless it is `true`.
    gate_if = " ".join(str(gate_job.get("if") or "").split())
    gate_steps = gate_job.get("steps") or []
    gate_step = gate_steps[0] if len(gate_steps) == 1 and isinstance(gate_steps[0], dict) else {}
    if gate_job and (gate_if != GATE_IF or gate_step.get("name") != GATE_STEP
                     or GATE_FAILS not in str(gate_step.get("run") or "") or "exit 1" not in str(gate_step.get("run") or "")
                     or not gate_condition(gate_job)):
        fail(f"{rel_of(CHECKS)}'s `{GATE_JOB}` is not `if: {GATE_IF}` with one step `{GATE_STEP}` whose `PASSED` is the "
             f"condition and which fails (`{GATE_FAILS}` … `exit 1`) — a gate SKIPPED behind a red stage counts as passed "
             f"for `main`'s ruleset, and the pull request is mergeable (#107, ADR 0091 decision 2, amended 2026-12-19)")
    publish_if = gate_condition(gate_job)
    if re.search(r"\b(?:always|failure|cancelled)\s*\(\s*\)", gate_if):
        # A status function lifts GitHub's implicit `success()`, so a failed or skipped need no longer stops the job
        # by itself: the condition has to say, need by need, what it accepts. A job that runs by design on no event
        # (`if: false`) or on one event alone (`if: github.event_name == '<event>'`, the two builds) may be accepted
        # as `skipped` too.
        terms = {" ".join(t.split()) for t in publish_if.split("&&")}
        # The push-only lanes' jobs, found as assertion 10 finds every lane's: by the orchestrator they run.
        push_only_jobs = {str(name) for name, job in jobs.items() if isinstance(job, dict) and any(
            LANE_ORCHESTRATORS[lane_id][0] in str(st.get("run") or "")
            for lane_id in PUSH_ONLY_LANES for st in job_steps(workflow_doc, name))}
        for need in gate_needs:
            accepted = f"needs.{need}.result == 'success'" in terms
            if not accepted and need not in push_only_jobs:
                # A job a pull request may skip (ADR 0091 decision 2, amended 2026-12-18: the native apps' jobs when the
                # change cannot reach them, `apps-stage`): the two push-only terms, which still require `success` on a
                # push — what a publish reads is never a skipped stage.
                accepted = push_only_gate(need) <= terms
            if not accepted and need in push_only_jobs:
                # A push-only lane: accepted skipped on a pull request alone, and only while its job runs on a push alone.
                accepted = push_only_gate(need) <= terms
            need_if = " ".join(str((jobs.get(need) or {}).get("if")).split())
            by_design = need_if in ("False", "false") or bool(re.fullmatch(r"github\.event_name == '[a-z_]+'", need_if))
            if not accepted and by_design:
                accepted = f"contains(fromJSON('[\"success\", \"skipped\"]'), needs.{need}.result)" in terms
            if not accepted:
                fail(
                    f"the `{GATE_JOB}` job runs past a failed need (`if: {gate_if}`), but its step's `PASSED` does "
                    f"not require `needs.{need}.result == 'success'` as one of its `&&` terms — a "
                    f"publish would go ahead on a red `{need}` (ADR 0091 decision 2). Only a job that is literally "
                    f"`if: false`, or runs on one event alone, may be accepted as `skipped` too — and a push-only lane "
                    f"({', '.join(sorted(PUSH_ONLY_LANES))}) by exactly {sorted(push_only_gate(need))}."
                )
    snapshot_if = " ".join(str(publish_job.get("if") or "").split())
    if publish_job and not gated_on(publish_job.get("if"), PUBLISHES):
        fail(f"the `{PUBLISH_JOB}` job is not gated on `{PUBLISHES}` (found `{snapshot_if}`) — it could sign without "
             f"`{CHECKS_RUN_JOB}` having found a wholly green Checks run")
    # The names scripts/snapshot.py reads a Checks run's jobs by, and the images it expects staged, are checks.yml's.
    stack_name = str(((checks_doc.get("jobs") or {}).get("stack") or {}).get("name") or "")
    if stack_name.replace("${{ matrix.arch }}", "{arch}").replace("${{ matrix.domain }}", "{domain}") \
            != snapshot_script.LANE_JOB_NAME:
        fail(f"{rel_of(CHECKS)}'s lane job is named `{stack_name}`, scripts/snapshot.py reads "
             f"`{snapshot_script.LANE_JOB_NAME}` — the publish would find no lane leg in a green run")
    upgrade_name = str(((checks_doc.get("jobs") or {}).get(snapshot_script.UPGRADE_JOB) or {}).get("name") or "")
    if upgrade_name.replace("${{ matrix.arch }}", "{arch}").replace("${{ matrix.leg }}", "{leg}") \
            != snapshot_script.UPGRADE_JOB_NAME:
        fail(f"{rel_of(CHECKS)}'s lane L2 job `{snapshot_script.UPGRADE_JOB}` is named `{upgrade_name}`, "
             f"scripts/snapshot.py reads `{snapshot_script.UPGRADE_JOB_NAME}` — the publish would find no L2 leg")
    build_images = [str(i) for i in (((build.get("strategy") or {}).get("matrix") or {}).get("image") or [])]
    if tuple(build_images) != snapshot_script.BUILD_IMAGES:
        fail(f"{rel_of(CHECKS)} stages {build_images}, scripts/snapshot.py expects {list(snapshot_script.BUILD_IMAGES)}")

    # ---- 10. the snapshot waits on lane L1 ----------------------------------------------------------------------
    # Assertion 9 holds the publish to every job the file HAS; it cannot see a job that is gone. Lane L1 is the one
    # stage that installs the candidate as a Server Owner does (ADR 0090 decision 2), so its job is found by what it
    # runs — the orchestrator — never by its name, and must exist, follow the build, cover every architecture the
    # build publishes, and be waited on with `success`.
    lane_jobs: dict[str, str] = {}  # job -> lane
    for lane_id, (orchestrator, _) in LANE_ORCHESTRATORS.items():
        found_jobs = sorted(
            str(name) for name, job in jobs.items()
            if isinstance(job, dict) and any(orchestrator in str(s.get("run") or "") for s in job_steps(workflow_doc, name))
        )
        if not found_jobs:
            fail(
                f"no job of {WORKFLOW.relative_to(ROOT)} runs `{orchestrator}` — lane {lane_id} is gone, and the "
                f"`{PUBLISH_JOB}` job would publish images no stack ever booted from a release (ADR 0090 decision 2, "
                f"ADR 0091 decision 3)"
            )
        lane_jobs.update({name: lane_id for name in found_jobs})
    build_archs = {str(a) for a in (((jobs.get(BUILD_JOB) or {}).get("strategy") or {}).get("matrix") or {}).get("arch") or []}
    for lane, lane_id in sorted(lane_jobs.items()):
        lane_job = jobs[lane]
        raw = lane_job.get("needs") or []
        lane_needs = [raw] if isinstance(raw, str) else [str(n) for n in raw]
        if BUILD_JOB not in lane_needs:
            fail(f"lane {lane_id}'s job `{lane}` does not need `{BUILD_JOB}` — on a publishing run it installs the images "
                 f"that job pushed, so it must run after it (ADR 0090 decision 2)")
        gate_terms = {" ".join(t.split()) for t in publish_if.split("&&")}
        waits = (f"needs.{lane}.result == 'success'" in gate_terms
                 or (lane_id in PUSH_ONLY_LANES and push_only_gate(lane) <= gate_terms))
        if lane not in publish_needs or not waits:
            fail(f"the `{GATE_JOB}` job does not wait on lane {lane_id} (`{lane}`) with `needs.{lane}.result == "
                 f"'success'` (a push-only lane: {sorted(push_only_gate(lane))}) — the snapshot would be published on "
                 f"bytes the lane never installed (ADR 0090 decision 2)")
        lane_if = {" ".join(t.split()) for t in " ".join(str(lane_job.get("if") or "").split()).split("&&")}
        if (lane_id in PUSH_ONLY_LANES) != (PUSH_ONLY_IF in lane_if):
            fail(f"lane {lane_id}'s job `{lane}` {'does not run' if lane_id in PUSH_ONLY_LANES else 'runs'} on a push "
                 f"alone (`{PUSH_ONLY_IF}` as an `&&` term of its `if:`) — lane L3 runs on a push and the gate accepts "
                 f"it skipped on a pull request; every other lane runs on both (ADR 0091 decision 6, point 5)")
        lane_archs = {str(a) for a in (((lane_job.get("strategy") or {}).get("matrix") or {}).get("arch") or [])}
        if not build_archs:
            fail(f"the `{BUILD_JOB}` job's matrix names no `arch` — lane {lane_id}'s architectures cannot be held to it")
        elif lane_id in EVERY_ARCH_LANES and not build_archs <= lane_archs:
            fail(f"lane {lane_id}'s job `{lane}` runs on {sorted(lane_archs)}, the `{BUILD_JOB}` publishes "
                 f"{sorted(build_archs)} — what is published for an architecture must have passed on it (ADR 0091 "
                 f"decision 4)")
        elif lane_id not in EVERY_ARCH_LANES and (not lane_archs or not lane_archs <= build_archs):
            fail(f"lane {lane_id}'s job `{lane}` runs on {sorted(lane_archs)}, the `{BUILD_JOB}` publishes "
                 f"{sorted(build_archs)} — a data-path lane runs on at least one published architecture and on none "
                 f"the build does not publish (ADR 0091 decision 6, amended 2026-11-27)")

    # ---- 13. each lane's result is attested, per architecture, by the publish and never by the lane --------------
    # ADR 0091 decision 5: every snapshot is published with each lane's result as a signed attestation
    # (lane, architecture, outcome, inputs). A leg records what it ran; the publish assembles one predicate per
    # architecture from every leg the lane's matrix runs — the `--arch` and `--shard` it passes are that matrix, read
    # here, never listed — and attests it with the type `scripts/snapshot.py` names, after the signatures. The leg runs
    # the commit's test code, so it holds no `id-token`.
    sys.path.insert(0, str(ROOT / "scripts"))
    import snapshot as snapshot_script  # noqa: E402 — the predicate type the promotion verifies by

    def argv_lines(job_name: str, needle: str) -> list[tuple[int, dict, list[str]]]:
        found = []
        for index, step in enumerate(job_steps(workflow_doc, job_name)):
            body = str(step.get("run") or "").replace("\\\n", " ")
            for line in body.splitlines():
                if needle in line:
                    try:
                        found.append((index, step, shlex.split(line.split(" #", 1)[0])))
                    except ValueError as e:
                        fail(f"job `{job_name}`: cannot parse `{line.strip()[:80]}`: {e}")
        return found

    for lane, lane_id in sorted(lane_jobs.items()):
        matrix = ((jobs[lane].get("strategy") or {}).get("matrix") or {})
        lane_archs = sorted(str(a) for a in matrix.get("arch") or [])
        lane_shards = sorted(str(d) for d in matrix.get(LANE_ORCHESTRATORS[lane_id][1]) or [])
        if "id-token" in (jobs[lane].get("permissions") or {}):
            fail(f"lane {lane_id}'s job `{lane}` holds `id-token` — a leg runs the commit's test code and signs nothing; "
                 f"the `{PUBLISH_JOB}` job attests its result")
        records = [(i, s, argv) for i, s, argv in argv_lines(lane, f"{SNAPSHOT_SCRIPT} lane-result")]
        if not records:
            fail(f"lane {lane_id}'s job `{lane}` records no result (`{SNAPSHOT_SCRIPT} lane-result`) — the snapshot would "
                 f"carry no attestation of what the lane ran (ADR 0091 decision 5)")
        for _, step, argv in records:
            if not gated_on(step.get("if"), STAGES):
                fail(f"lane {lane_id}'s job `{lane}` records its result when `{STAGES}` is not true — a pull request "
                     f"pulled no digest to record")
            if flag_values(argv, "--lane") != [lane_id]:
                fail(f"lane {lane_id}'s job `{lane}` records its result as lane {flag_values(argv, '--lane')}")
            if (lane_id in snapshot_script.PREDECESSOR_LANES) != bool(flag_values(argv, "--predecessor")):
                fail(f"lane {lane_id}'s job `{lane}` records {'no' if lane_id in snapshot_script.PREDECESSOR_LANES else 'a'} "
                     f"`--predecessor` — lane L2's record names the release it started from, and only L2's (ADR 0091 "
                     f"decision 5)")
            if (lane_id in snapshot_script.BACKUP_LANES) != bool(flag_values(argv, "--backups")):
                fail(f"lane {lane_id}'s job `{lane}` records {'no' if lane_id in snapshot_script.BACKUP_LANES else ''} "
                     f"`--backups` — lane L3's record names the archived backups it restored, and only L3's (ADR 0091 "
                     f"decision 5)")
        assembled = [(i, step, argv) for i, step, argv in argv_lines(PUBLISH_JOB, f"{SNAPSHOT_SCRIPT} predicates")
                     if flag_values(argv, "--lane") == [lane_id]]
        if len(assembled) != 1:
            fail(f"the `{PUBLISH_JOB}` job runs `{SNAPSHOT_SCRIPT} predicates --lane {lane_id}` {len(assembled)} "
                 f"time(s), not once")
            continue
        assembled_at, assembled_step, argv = assembled[0]
        if str((assembled_step.get("env") or {}).get("RUN_URL") or "").replace(" ", "") \
                != "${{needs.checks-run.outputs.run_url}}" or '--run "$RUN_URL"' not in str(assembled_step.get("run")):
            fail(f"the `{PUBLISH_JOB}` job's attestations do not name the Checks run the lanes ran in (`--run \"$RUN_URL\"` "
                 f"with `RUN_URL: ${{{{ needs.checks-run.outputs.run_url }}}}`) — a promotion reads which run a result is from")
        if sorted(flag_values(argv, "--arch")) != lane_archs or sorted(flag_values(argv, "--shard")) != lane_shards:
            fail(
                f"the `{PUBLISH_JOB}` job assembles the attestations for architectures {sorted(flag_values(argv, '--arch'))} "
                f"and shards {sorted(flag_values(argv, '--shard'))}, while lane `{lane}` runs {lane_archs} and "
                f"{lane_shards} — a leg the attestation does not expect is unattested, and an expected leg that never runs "
                f"refuses every snapshot"
            )
        attests = [(i, s) for i, s in enumerate(job_steps(workflow_doc, PUBLISH_JOB))
                   if COSIGN_ATTEST.search(str(s.get("run") or ""))]
        signs = [i for i, s in enumerate(job_steps(workflow_doc, PUBLISH_JOB))
                 if re.search(r"\bcosign\s+sign\s", str(s.get("run") or ""))]
        if not attests:
            fail(f"the `{PUBLISH_JOB}` job runs no `cosign attest` — the lanes' results are assembled and never attested")
        for index, step in attests:
            env = {str(k): str(v) for k, v in (step.get("env") or {}).items()}
            if env.get("PREDICATE_TYPE") != snapshot_script.PREDICATE_TYPE or '--type "$PREDICATE_TYPE"' not in str(step.get("run")):
                fail(f"the `{PUBLISH_JOB}` job's attest step does not attest with `--type \"$PREDICATE_TYPE\"` set to "
                     f"`{snapshot_script.PREDICATE_TYPE}` (found `{env.get('PREDICATE_TYPE')}`) — the type is what a "
                     f"promotion verifies by")
            if index < assembled_at or not signs or index < max(signs):
                fail(f"the `{PUBLISH_JOB}` job attests before it assembles the predicates or before it signs the images "
                     f"— the attestation's subject is the signed index digest")

    # The cosign that signs is the line operators verify with (inbox #474): one installer, before every `cosign`, at an
    # exact version no older than the floor `veyqctl` refuses below — the installer's default lags (v4.1.2: v3.0.6).
    # A stack lane's own installer is the cosign that VERIFIES a published release (lane L2, through the starting
    # release's veyqctl), not one that signs: held to this one's version below, with release.yml's.
    installers = [
        (job_name, index, step)
        for job_name in sorted(jobs) if job_name not in lane_jobs
        for index, step in enumerate(job_steps(workflow_doc, job_name))
        if str(step.get("uses") or "").split("@", 1)[0] == COSIGN_INSTALLER
    ]
    cosign_runs = [
        (job_name, index, step, line.strip())
        for job_name in sorted(jobs)
        for index, step in enumerate(job_steps(workflow_doc, job_name))
        for line in str(step.get("run") or "").replace("\\\n", " ").splitlines()
        if COSIGN_RUN.search(line.split(" #", 1)[0])
    ]
    cosign_floor = veyqctl_constants(r"COSIGN_MIN_VERSION").get("COSIGN_MIN_VERSION") or ""
    floor_parts = tuple(int(x) for x in cosign_floor.split(".")) if re.fullmatch(r"[0-9]+\.[0-9]+\.[0-9]+", cosign_floor) else None
    if not cosign_runs:
        fail(f"{WORKFLOW.relative_to(ROOT)} runs no `cosign` at all, so the check of the cosign that signs checked NOTHING")
    if floor_parts is None:
        fail(f"src/tools/veyqctl.py assigns no `COSIGN_MIN_VERSION` as `<major>.<minor>.<patch>` (found {cosign_floor!r}) "
             f"— the floor the publish's cosign is held to is the one `veyqctl` verifies with")
    if len(installers) != 1 or installers[0][0] != PUBLISH_JOB:
        fail(
            f"{WORKFLOW.relative_to(ROOT)} uses `{COSIGN_INSTALLER}` in {len(installers)} step(s) "
            f"({', '.join(j for j, _, _ in installers) or 'none'}) — the publish installs the cosign it signs with "
            f"exactly once, in the `{PUBLISH_JOB}` job, so there is one answer to which cosign wrote a bundle"
        )
    else:
        _, installer_at, installer = installers[0]
        cosign_release = str((installer.get("with") or {}).get("cosign-release") or "")
        signing_cosign = cosign_release
        pinned = EXACT_VERSION.match(cosign_release)
        if not pinned:
            fail(
                f"the `{COSIGN_INSTALLER}` step's `cosign-release` is {cosign_release or 'unset'!r}, not an exact "
                f"`v<major>.<minor>.<patch>` — unset, the installer installs its own default, which lags (v4.1.2 "
                f"installs v3.0.6, a cosign `veyqctl` refuses: GHSA-fx35-mq7g-6g98)"
            )
        elif floor_parts and tuple(int(x) for x in pinned.groups()) < floor_parts:
            fail(
                f"the `{COSIGN_INSTALLER}` step installs cosign {cosign_release}, older than {cosign_floor}, the oldest "
                f"`veyqctl` (src/tools/veyqctl.py COSIGN_MIN_VERSION) and the Run page verify with — the publish would "
                f"sign with a cosign its own operators are told to refuse"
            )
        for job_name, index, step, line in cosign_runs:
            if job_name != PUBLISH_JOB or index < installer_at:
                where = f"outside the `{PUBLISH_JOB}` job" if job_name != PUBLISH_JOB else "before the installer"
                fail(
                    f"job `{job_name}`, step `{step.get('name') or step.get('id')}` runs `cosign` {where} — it would "
                    f"run whichever cosign the runner has, not the pinned one"
                )
    for job_name, index, step, line in cosign_runs:
        if NEW_BUNDLE_FORMAT in line:
            fail(
                f"job `{job_name}`, step `{step.get('name') or step.get('id')}` passes `{NEW_BUNDLE_FORMAT}` "
                f"(`{line[:80]}`) — cosign 3 deprecates it: the Sigstore bundle is its default and will be its only "
                f"format, so the flag can only break a later cosign, and its `=false` spelling writes the legacy "
                f"bundle every cosign up to 3.1.2 accepts forged (GHSA-fx35-mq7g-6g98)"
            )


# ---- 4. the release carries every file its recipe reads; written-down tags name a shape the pipeline emits --

recipe_assets: list[str] = []
reads, refusals = release_assets.recipe_reads()
for refusal in refusals:
    fail(f"the release recipe cannot be derived: {refusal}")
if not refusals:
    # asset -> (its file in the tree, why the release carries it)
    derived = {
        release_assets.COMPOSE.name: (release_assets.COMPOSE, "the recipe itself"),
        release_assets.TEMPLATE_ASSET: (release_assets.ENV_TEMPLATE, "the .env template"),
    }
    derived.update({asset: (release_assets.COMPOSE.parent / asset, ", ".join(wheres)) for asset, wheres in reads.items()})
    with tempfile.TemporaryDirectory(prefix="release_assets_") as tmp:
        carried = pathlib.Path(tmp)
        try:
            release_assets.write_assets(carried, f"{version_value if version_match else 0}.0")
        except (release_assets.ReleaseError, OSError) as e:
            fail(f"the producer's carry step failed, so no release can be produced: {e}")
        else:
            for asset, (source, why) in sorted(derived.items()):
                got = carried / asset
                if not got.is_file():
                    fail(
                        f"scripts/release_assets.py does not carry `{asset}`, which the release recipe reads "
                        f"({why}) — an operator would install a recipe that reads a file its release does not have"
                    )
                elif got.read_bytes() != source.read_bytes():
                    fail(f"scripts/release_assets.py carries a `{asset}` that differs from {source.relative_to(ROOT)}")
                else:
                    recipe_assets.append(asset)
            # `veyqctl` fetches the assets it names, by name: each must be one the producer writes, or an install
            # from a real release misses it (the template's name moved once, to `env.example`, for GitHub's sake).
            # The manifest and the two bundles are written beside the carried files (the bundles by the publish's
            # `cosign sign-blob`, whose names the producer reserves), so they are names a release has too.
            produced = {p.name for p in carried.iterdir()} | {
                release_assets.MANIFEST, release_assets.VEYQCTL_BUNDLE, release_assets.MANIFEST_BUNDLE}
            # Underscores in the prefix too: `[A-Z]+_ASSET` never saw `MANIFEST_BUNDLE_ASSET`, and an anchor set
            # found by a name pattern loses a constant silently, green (cr-signed-release-manifest).
            veyqctl_assets = veyqctl_constants(r"[A-Z][A-Z_]*_ASSET")
            if not veyqctl_assets:
                fail("src/tools/veyqctl.py names no `*_ASSET` constant, so the names it fetches checked NOTHING")
            # The manifest's bundle by name, not merely a name a release has: `veyqctl.bundle` is one too, and a
            # `veyqctl` that verified the manifest against it would refuse every published release.
            if veyqctl_assets.get("MANIFEST_BUNDLE_ASSET") != release_assets.MANIFEST_BUNDLE:
                fail(
                    f"src/tools/veyqctl.py's `MANIFEST_BUNDLE_ASSET` is `{veyqctl_assets.get('MANIFEST_BUNDLE_ASSET')}`, not "
                    f"`{release_assets.MANIFEST_BUNDLE}`, the manifest's bundle the publish writes — `veyqctl` would "
                    f"verify the manifest against another file, or refuse every release for the lack of it"
                )
            for constant, name in sorted(veyqctl_assets.items()):
                if name not in produced:
                    fail(
                        f"src/tools/veyqctl.py's `{constant}` is `{name}`, which scripts/release_assets.py does not write "
                        f"(it writes {', '.join(sorted(produced))}) — `veyqctl install` would miss it in every release"
                    )

written_tags = 0
# Tracked files only, as in assertion 9's flag scan. A gitignored `infra/docker/.env` is one operator's local pin (a
# dev build's `veyq:cr162`, say), not something this repository tells anyone to run — scanning it made the
# guard red on that machine and green in CI over the same commit.
RUN_PAGES = ROOT / "site/src/content/docs/run"  # the operator procedures (ADR 0087), which write tags down too
tracked_infra = subprocess.run(
    ["git", "ls-files", "-z", "--", *map(repo_layout.rel, TAG_SCAN_DIRS), repo_layout.rel(RUN_PAGES)],
    cwd=ROOT, capture_output=True, text=True,
)
if tracked_infra.returncode != 0:
    fail(
        "`git ls-files` failed, so this guard cannot enumerate the tracked deployment files and its tag scan "
        f"checked NOTHING ({tracked_infra.stderr.strip()[-200:]})."
    )
for path in sorted(ROOT / rel for rel in tracked_infra.stdout.split("\0") if rel):
    if not path.is_file():
        continue  # tracked but deleted in the working tree
    try:
        text = path.read_text()
    except (UnicodeDecodeError, OSError):
        continue
    for match in IMAGE_TAG.finditer(text):
        # `<tag>@sha256:<digest>` is how a release is deployed (ADR 0057 §3); the tag is the half that makes a claim
        # about the pipeline's shapes, and the digest's own form is validate_image_pins.py's business.
        tag = match.group(1).split("@", 1)[0]
        if tag.startswith("${") or "<" in tag:
            continue  # a variable or a placeholder, not a claim about a tag that exists
        written_tags += 1
        if not RELEASE_VERSION.match(tag):
            fail(
                f"{path.relative_to(ROOT)}: `veyq:{tag}` is not a tag this pipeline emits. A publish produces "
                f"`<major>`, `<major>.<minor>`, `<major>.<minor>-SNAPSHOT`, `sha-<sha>` and `latest`; of those only "
                f"a release's `<major>.<minor>` names a fixed set of bits, which is the only kind of tag worth writing down as the one an "
                f"operator pins and rolls back to (ADR 0056 §6)."
            )

# ---- 5. the release recipe runs only images an operator can PULL ---------------------------------------------

PROD_COMPOSE = repo_layout.PROD_COMPOSE

# A veyq-namespaced image name where an image reference would carry one: at the start of the value, or after a
# registry/owner `/`, and ending at the tag separator or the value's end. Deliberately NOT anchored on the whole
# value — the recipe's veyq images arrive as `${VEYQ_IMAGE:?…, e.g. ghcr.io/<owner>/veyq:1.0}`, so the only
# place the NAME appears is inside that error message, and a whole-value match would see none of them.
VEYQ_IMAGE_NAME = re.compile(r"(?:^|[\s/])(veyq(?:-[a-z0-9]+)*)(?=[:@\s}]|$)")


def published_images(workflow_text: str) -> set[str]:
    """The image names a publish actually emits, read out of the build matrix rather than listed here.

    Listing them would make this assertion only as complete as the day it was written: a third published image
    would be a name nobody asserted rather than a broken assertion (§ *a guard derives its anchor set from the
    code*, changes/README.md).
    """
    doc = yaml.safe_load(workflow_text) or {}
    matrix = ((doc.get("jobs") or {}).get(BUILD_JOB) or {}).get("strategy", {}).get("matrix", {})
    return {str(i) for i in (matrix.get("image") or [])}


if not PROD_COMPOSE.is_file():
    fail(f"`{PROD_COMPOSE.relative_to(ROOT)}` is missing — there is no release recipe to check")
elif not CHECKS.is_file():
    fail(f"`{rel_of(CHECKS)}` is missing — there is nothing to derive the published image set from")
else:
    publishable = published_images(CHECKS.read_text())
    if not publishable:
        fail(
            f"{rel_of(CHECKS)}'s `{BUILD_JOB}` job declares no `strategy.matrix.image` — this "
            f"assertion would then accept every image name and report green while checking NOTHING"
        )
    try:
        recipe_doc = yaml.safe_load(PROD_COMPOSE.read_text()) or {}
    except yaml.YAMLError as e:  # pragma: no cover - reported by assertion 6 too
        recipe_doc = {}
        fail(f"{PROD_COMPOSE.relative_to(ROOT)} is not readable YAML: {e}")

    checked_services = 0
    for name, service in sorted((recipe_doc.get("services") or {}).items()):
        if not isinstance(service, dict):
            continue
        checked_services += 1
        if "build" in service:
            fail(
                f"{PROD_COMPOSE.relative_to(ROOT)}: service `{name}` carries a `build:` stanza. The release "
                f"recipe must BUILD NOTHING — Compose hides this by building on the operator's host, and a "
                f"Helm chart (ADR 0064) cannot build at all, so the service simply has nothing to pull. "
                f"Publish the image, or move the work into something that is already published."
            )
        for veyq_name in VEYQ_IMAGE_NAME.findall(str(service.get("image", ""))):
            if publishable and veyq_name not in publishable:
                fail(
                    f"{PROD_COMPOSE.relative_to(ROOT)}: service `{name}` names veyq image `{veyq_name}`, which "
                    f"{WORKFLOW.relative_to(ROOT)} does not publish (it publishes "
                    f"{', '.join(sorted(publishable))}). An operator cannot pull it and a chart cannot build it."
                )
    if checked_services == 0:
        # A recipe with no services and a recipe whose services are all fine report the same green.
        fail(f"{PROD_COMPOSE.relative_to(ROOT)} declares no services — this assertion checked NOTHING")


if workflow_doc:
    # ---- 8. the chart is the snapshot's third artifact ----------------------------------------------------------
    chart_meta = yaml.safe_load((CHART_DIR / "Chart.yaml").read_text()) if (CHART_DIR / "Chart.yaml").is_file() else {}
    chart_name = str((chart_meta or {}).get("name") or "")
    owner_expr = "ghcr.io/${{ github.repository_owner }}"
    refuse = step_by_id(workflow_doc, PUBLISH_JOB, REFUSE_STEP) or {}
    try:
        refuse_argv = shlex.split(str(refuse.get("run") or "").replace("\\\n", " "))
    except ValueError:
        refuse_argv = []
    matrix_images = sorted(published_images(CHECKS.read_text())) if CHECKS.is_file() else []
    if not chart_name:
        fail(f"{(CHART_DIR / 'Chart.yaml').relative_to(ROOT)} names no chart, so the chart's snapshot cannot be held")
    if (refuse.get("env") or {}).get("REGISTRY") != owner_expr:
        fail(f"the `{REFUSE_STEP}` step's `REGISTRY` is not `{owner_expr}` — it would check another registry's names")
    for image in matrix_images:
        if image not in flag_values(refuse_argv, "--image"):
            fail(
                f"the `{REFUSE_STEP}` step does not check `--image {image}` — a snapshot with that image's names already "
                f"taken would be published around it, and a snapshot whose images disagree is a partial one (ADR 0065)"
            )
    if f"charts/{chart_name}" not in flag_values(refuse_argv, "--chart"):
        fail(f"the `{REFUSE_STEP}` step does not check `--chart charts/{chart_name}` — the chart's snapshot name would be "
             f"written over (ADR 0064)")
    package_steps = [s for s in job_steps(workflow_doc, PUBLISH_JOB) if "helm package" in str(s.get("run") or "")]
    if len(package_steps) != 1:
        fail(
            f"the `{PUBLISH_JOB}` job has {len(package_steps)} step(s) running `helm package`; the chart ships "
            f"with every snapshot, packaged exactly once (ADR 0064)"
        )
    for step in package_steps:
        body = str(step.get("run") or "")
        env = {str(k): str(v) for k, v in (step.get("env") or {}).items()}
        if env.get("VERSION") != VERSION_EXPR:
            fail(
                f"the chart packaging step's `VERSION` is `{env.get('VERSION')}`, not `{VERSION_EXPR}` — the "
                f"chart's version must be the tree's, never the in-tree placeholder or a literal"
            )
        # `-SNAPSHOT` on both: `appVersion` is the image tag the values default to, and the snapshot's images are
        # tagged `<version>-SNAPSHOT` — the release's chart, packaged by the promotion, names `<version>`.
        for flag in ('--version "${VERSION}-SNAPSHOT"', '--app-version "${VERSION}-SNAPSHOT"'):
            if flag not in body:
                fail(
                    f"the chart packaging step does not pass `{flag}` — the snapshot chart's `version` and `appVersion` "
                    f"are both the snapshot's name (ADR 0064); `appVersion` is the image tag the values default to, so "
                    f"a chart packaged otherwise deploys images this snapshot does not name"
                )
        if not re.search(r"helm\s+push\b", body) or f"oci://{owner_expr}/charts" not in str(step.get("env") or {}) + body:
            fail(
                f"the chart packaging step does not `helm push` to `oci://{owner_expr}/charts` — `helm push` "
                f"appends the chart's name, so that target is what puts it at `charts/{chart_name}` and not on "
                f"the app image's own repository (ADR 0064, measured with Helm 4.0.1)"
            )
    signs_chart = any(
        re.search(r"cosign\s+sign\b", str(s.get("run") or ""))
        and f"{owner_expr}/charts/{chart_name}" in str(s.get("env") or {}) + str(s.get("run") or "")
        for s in job_steps(workflow_doc, PUBLISH_JOB)
    )
    if chart_name and not signs_chart:
        fail(
            f"no `{PUBLISH_JOB}` step runs `cosign sign` over `{owner_expr}/charts/{chart_name}` — the chart is "
            f"verified the way the images are ({VERIFY_PAGE.relative_to(ROOT)}), and an unsigned one "
            f"verifies against nothing"
        )


# ---- 6. the production project is declared by the file, and no state instructs the flag it replaced ---------
# The flow surfaces. They record what was decided and retired, so a retired rule's name necessarily survives
# there — excluding them is the repository's own state/flow line, not a list of files that happened to be red.
FLOW_PREFIXES = ("changes/", "docs/inbox.md")

prod_project: str | None = None
if not PROD_COMPOSE.is_file():
    fail(f"`{PROD_COMPOSE.relative_to(ROOT)}` is missing — there is no production stack to name a project for")
else:
    try:
        prod_doc = yaml.safe_load(PROD_COMPOSE.read_text()) or {}
    except yaml.YAMLError as e:
        prod_doc = {}
        fail(f"{PROD_COMPOSE.relative_to(ROOT)} is not readable YAML: {e}")
    prod_project = prod_doc.get("name") if isinstance(prod_doc.get("name"), str) else None
    if not prod_project:
        fail(
            f"{PROD_COMPOSE.relative_to(ROOT)} declares no top-level `name:`. Compose then derives the project "
            f"from the file's DIRECTORY — `{PROD_COMPOSE.parent.name}` — which the dev compose file shares, so "
            f"an unqualified `down -v` reaches the production volumes and `src/tools/instance_backup.py`'s "
            f"`docker compose … exec` (which emits no `-p`) aims the documented production capture at whatever "
            f"runs out of that directory. On a host that also runs the dev stack it does not fail: it captures "
            f"the wrong instance and reports success."
        )

if prod_project:
    # The project flag in either spelling, carrying the declared name, wherever it is written — a fenced
    # command and a prose sentence are the same instruction, and the sentence is the shape this rule actually
    # took before the file carried it. Built from `prod_project` rather than typed, which is also what keeps
    # this line from being a copy of the very literal it forbids.
    flag = re.compile(rf"(?<![\w-])(?:-p|--project-name)[ =]\s*{re.escape(prod_project)}(?![\w.-])")
    tracked = subprocess.run(["git", "ls-files"], cwd=ROOT, capture_output=True, text=True)
    if tracked.returncode != 0:
        fail(
            "`git ls-files` failed, so this guard cannot enumerate durable state and its flag scan checked "
            f"NOTHING ({tracked.stderr.strip()[-200:]}). It is scoped to tracked files on purpose — an "
            "untracked build tree is not something this repository states."
        )
    for rel in sorted(tracked.stdout.split()):
        if rel.startswith(FLOW_PREFIXES):
            continue
        try:
            body = (ROOT / rel).read_text()
        except (UnicodeDecodeError, OSError):
            continue
        for number, line in enumerate(body.splitlines(), 1):
            if flag.search(line):
                fail(
                    f"{rel}:{number} instructs `-p {prod_project}`, which "
                    f"{PROD_COMPOSE.relative_to(ROOT)} now carries as `name: {prod_project}`. Two statements of "
                    f"one project name drift, and the one a reader obeys is whichever they saw last — while the "
                    f"one the tooling obeys is the file. Drop the flag; the file is what makes that safe."
                )

# ---- 7. the documented verification pins exactly the identity that signs -------------------------------------

CHART = CHART_DIR / "Chart.yaml"
OIDC_ISSUER = "https://token.actions.githubusercontent.com"
# The registry the publish pushes to. The owner is not taken from the workflow — there it is
# `github.repository_owner`, which is whoever runs it, a fork included — but from the chart's `home`, the one
# file of state that names the upstream.
REGISTRY = "ghcr.io"
UPSTREAM = re.compile(r"^https://github\.com/([^/\s]+)/([^/\s]+?)/?$")
FENCE = re.compile(r"^```[^\n]*\n(.*?)^```", re.MULTILINE | re.DOTALL)
# The operator's tool runs the same verification (ADR 0096): the identity it hands cosign is two module-level string
# constants, read here without importing it.
VEYQCTL = repo_layout.VEYQCTL
VEYQCTL_ISSUER = "COSIGN_OIDC_ISSUER"
VEYQCTL_IDENTITY = "COSIGN_IDENTITY_REGEXP"


def veyqctl_identity() -> tuple[str | None, str | None]:
    """`veyqctl`'s pinned issuer and identity pattern, or None for one it does not assign as a string literal."""
    if not VEYQCTL.is_file():
        return None, None
    found: dict[str, str] = {}
    for node in ast.parse(VEYQCTL.read_text()).body:
        if (isinstance(node, ast.Assign) and len(node.targets) == 1 and isinstance(node.targets[0], ast.Name)
                and isinstance(node.value, ast.Constant) and isinstance(node.value.value, str)):
            found[node.targets[0].id] = node.value.value
    return found.get(VEYQCTL_ISSUER), found.get(VEYQCTL_IDENTITY)


def verify_commands(markdown: str) -> list[list[str]]:
    """Every documented signature verification, as argv from the subcommand on, from the fenced blocks of a markdown
    file: `cosign verify` (an image, the chart) and `cosign verify-blob` (`veyqctl` itself, ADR 0096 decision 3)."""
    commands = []
    for block in FENCE.findall(markdown):
        for line in block.replace("\\\n", " ").splitlines():
            line = line.split(" #", 1)[0].strip()
            if not line.startswith("cosign "):
                continue
            try:
                argv = shlex.split(line)
            except ValueError as e:
                fail(f"{VERIFY_PAGE.relative_to(ROOT)}: cannot parse the command `{line[:80]}…`: {e}")
                continue
            if argv[:2] in (["cosign", "verify"], ["cosign", "verify-blob"]):
                commands.append(argv[1:])
    return commands


verify_summary = ""
upstream = None
if CHART.is_file():
    upstream = UPSTREAM.match(str((yaml.safe_load(CHART.read_text()) or {}).get("home") or ""))
if upstream is None:
    fail(
        f"{CHART.relative_to(ROOT)} has no `home: https://github.com/<owner>/<repo>` — it is where this guard "
        f"reads the upstream a verification must pin, so without it the identity check below checks NOTHING"
    )
elif not VERIFY_PAGE.is_file():
    fail(f"{VERIFY_PAGE.relative_to(ROOT)} is missing — it is where an operator is told how to verify a release")
else:
    owner, repo = upstream.group(1), upstream.group(2)
    # The identity a verification pins is the RELEASE workflow's — the promotion (ADR 0091 decision 5) — never the
    # pipeline's, which signs every snapshot: a snapshot and its release are one digest, so the identity is the only
    # thing that tells them apart.
    workflow_file = RELEASE_WORKFLOW
    snapshot_file = WORKFLOW.relative_to(ROOT).as_posix()

    def san(ref: str, workflow: str = workflow_file, slug: str = f"{owner}/{repo}") -> str:
        """The certificate identity keyless signing from a GitHub workflow produces."""
        return f"https://github.com/{slug}/{workflow}@{ref}"

    # The branches a release is promoted from are the ones a snapshot is published from (assertion 2's scenarios).
    accepted = {f"a release promoted on `{b}`": san(f"refs/heads/{b}") for b in publishing_branches}
    rejected = {
        **{
            f"`{w.relative_to(ROOT).as_posix()}` (another workflow) on main": san(
                "refs/heads/main", workflow=w.relative_to(ROOT).as_posix()
            )
            for w in sorted(WORKFLOW.parent.glob("*.y*ml"))
            if w.relative_to(ROOT).as_posix() != RELEASE_WORKFLOW
        },
        # Named apart, whether or not the file glob above still finds it: the snapshot identity, on every branch a
        # snapshot is signed on. Accepting it would make every snapshot verify as a release.
        **{f"the snapshot identity (`{snapshot_file}`) on `{b}`": san(f"refs/heads/{b}", workflow=snapshot_file)
           for b in publishing_branches},
        **{f"a push to `{b}`, not a release branch": san(f"refs/heads/{b}") for b in
           non_release_branches(version_match.group(1) if version_match else "1")},
        "a pull request ref": san("refs/pull/1/merge"),
        "a tag ref": san(f"refs/tags/v{version_value}.0"),
        # A `release` event runs on the tag of the release it was saved on — here a snapshot's: not a branch a
        # release is promoted from.
        "a snapshot tag ref": san(f"refs/tags/snapshot-{version_value}.0"),
        "another owner's repository": san("refs/heads/main", slug=f"not-{owner}/{repo}"),
        "an owner whose name only starts with ours": san("refs/heads/main", slug=f"{owner}x/{repo}"),
        f"a repository whose name only starts with `{repo}`": san("refs/heads/main", slug=f"{owner}/{repo}-fork"),
        "the right identity quoted inside another URL": "https://evil.example/" + san("refs/heads/main"),
    }
    if not accepted:
        fail(
            "assertion 2's scenarios found no branch the publish runs from, so the verify identity has nothing "
            "to be checked against and this assertion would check NOTHING"
        )

    commands = verify_commands(VERIFY_PAGE.read_text())
    if not commands:
        fail(
            f"{VERIFY_PAGE.relative_to(ROOT)} documents no `cosign verify`. Both images are keyless-signed by the "
            f"publish, and a signature nobody is told to check protects nobody (ADR 0057 §3). Document one per "
            f"published image, pinned to `{workflow_file}` in {owner}/{repo} on its release branches."
        )
    verified_images: set[str] = set()
    # `veyqctl verify` runs the same check for an operator (ADR 0096): its pinned pair is one more verification held
    # to the same accepts and rejects, and to the page's own identity, so the two can never state different ones.
    tool_issuer, tool_identity = veyqctl_identity()
    page_identities = {p for argv in commands for p in flag_values(argv, "--certificate-identity-regexp")}
    if tool_identity is None or tool_issuer is None:
        fail(
            f"{VEYQCTL.relative_to(ROOT)} assigns no `{VEYQCTL_ISSUER}` / `{VEYQCTL_IDENTITY}` string constant — "
            f"they are where this guard reads the identity `veyqctl verify` hands cosign, so it checked NOTHING there"
        )
    elif page_identities and page_identities != {tool_identity}:
        fail(
            f"{VEYQCTL.relative_to(ROOT)} verifies against `{tool_identity}`, and {VERIFY_PAGE.relative_to(ROOT)} "
            f"documents {sorted(page_identities)} — the operator's tool and the operator's page state one identity, "
            f"or one of them accepts what the other refuses"
        )
    tool_argv = ["verify"] + ([] if tool_issuer is None else ["--certificate-oidc-issuer", tool_issuer]) + (
        [] if tool_identity is None else ["--certificate-identity-regexp", tool_identity])
    sources = [(VERIFY_PAGE.relative_to(ROOT), argv) for argv in commands]
    if tool_identity is not None and tool_issuer is not None:
        sources.append((VEYQCTL.relative_to(ROOT), tool_argv))
    verify_summary = (
        f", and {len(commands)} documented `cosign verify`/`verify-blob` command(s) and `veyqctl`'s each accept the "
        f"{len(accepted)} release identities (`release.yml` on each publishing branch) and reject {len(rejected)} others"
    )
    for where, argv in sources:
        shown = " ".join(argv)[:120]
        issuers = flag_values(argv, "--certificate-oidc-issuer")
        if flag_values(argv, "--certificate-oidc-issuer-regexp") or issuers != [OIDC_ISSUER]:
            fail(
                f"{where}: `cosign {shown}` must pin exactly "
                f"`--certificate-oidc-issuer {OIDC_ISSUER}` — GitHub's OIDC issuer is what makes the identity "
                f"below mean `a GitHub workflow run`, and any other issuer lets someone else mint that string"
            )
        exact = flag_values(argv, "--certificate-identity")
        patterns = flag_values(argv, "--certificate-identity-regexp")
        if len(exact) + len(patterns) != 1:
            fail(
                f"{where}: `cosign {shown}` must carry exactly one certificate "
                f"identity (found {len(exact) + len(patterns)})"
            )
            continue
        if exact:
            matches = lambda subject, want=exact[0]: subject == want  # noqa: E731
        else:
            try:
                # cosign matches with Go's `regexp.MatchString`, which is UNANCHORED — `re.search`, not
                # `re.fullmatch`, is the faithful model. A pattern without `^…$` is exactly what it lets through.
                compiled = re.compile(patterns[0])
            except re.error as e:
                fail(f"{where}: the identity pattern `{patterns[0]}` does not compile: {e}")
                continue
            matches = lambda subject, rx=compiled: rx.search(subject) is not None  # noqa: E731
        for what, subject in accepted.items():
            if not matches(subject):
                fail(
                    f"{where}: `cosign {shown}` rejects {what} ({subject}) — the "
                    f"release is promoted and signed on that branch, so a genuine release fails to verify"
                )
        for what, subject in rejected.items():
            if matches(subject):
                fail(
                    f"{where}: `cosign {shown}` accepts {what} ({subject}). A "
                    f"verification is only as narrow as the identity it pins (ADR 0057 §3) — this one "
                    f"accepts a signature the veyq release never made."
                )
        for token in argv:
            # One segment or more: the chart lives at `charts/veyq`, and a token this did not collect would be one
            # nobody held to a digest.
            match = re.match(rf"^{re.escape(REGISTRY)}/{re.escape(owner)}/((?:[a-z0-9-]+/)*[a-z0-9-]+)([@:])", token)
            if match:
                if match.group(2) == ":":
                    fail(
                        f"{where}: `cosign {shown}` verifies a TAG. A tag can move "
                        f"between the verify and the pull; verify the digest the tag resolved to, and deploy "
                        f"that digest (ADR 0057 §3)."
                    )
                else:
                    verified_images.add(match.group(1))
    for image in sorted(published_images(CHECKS.read_text()) if CHECKS.is_file() else set()):
        if commands and image not in verified_images:
            fail(
                f"{VERIFY_PAGE.relative_to(ROOT)} never verifies `{REGISTRY}/{owner}/{image}` by digest. The publish "
                f"signs every image it ships, and an operator told to verify one of a pair runs the other on "
                f"trust — and the pair includes the higher-privilege admin image (ADR 0065)."
            )
    if commands and not any(argv[0] == "verify-blob" and "veyqctl" in argv[1:] for argv in commands):
        fail(
            f"{VERIFY_PAGE.relative_to(ROOT)} never runs `cosign verify-blob` on `veyqctl`. The publish signs it with "
            f"`cosign sign-blob` (ADR 0096 decision 3) because an operator fetches it by hand before anything else "
            f"is checked — a signature nobody is told to check protects nobody, and that `veyqctl` is what checks "
            f"every image after it."
        )
    if commands and not any(argv[0] == "verify-blob" and release_assets.MANIFEST in argv[1:]
                            and flag_values(argv, "--bundle") == [release_assets.MANIFEST_BUNDLE] for argv in commands):
        fail(
            f"{VERIFY_PAGE.relative_to(ROOT)} never runs `cosign verify-blob --bundle {release_assets.MANIFEST_BUNDLE}` "
            f"on `{release_assets.MANIFEST}`. The publish signs the manifest, and `veyqctl` verifies it before it trusts "
            f"any sha256 or digest in it (inbox #469) — the page keeps every step `veyqctl` runs, so that one can be done "
            f"by hand, and a by-hand check that reads the manifest's digests unverified trusts its source."
        )
    chart_ref = f"charts/{(yaml.safe_load(CHART.read_text()) or {}).get('name') or ''}"
    if commands and chart_ref not in verified_images:
        fail(
            f"{VERIFY_PAGE.relative_to(ROOT)} never verifies `{REGISTRY}/{owner}/{chart_ref}` by digest. The publish "
            f"signs the chart beside the images (ADR 0064), and a chart nobody is told to verify is the one "
            f"artifact of the release an operator installs on trust — the one that chooses which images run."
        )
    values_file = CHART_DIR / "values.yaml"
    values = (yaml.safe_load(values_file.read_text()) or {}) if values_file.is_file() else {}
    chart_name = str((yaml.safe_load(CHART.read_text()) or {}).get("name") or "")
    for key, image in (("image", chart_name), ("admin.image", f"{chart_name}-admin"),
                       ("backup.image", f"{chart_name}-tools")):
        node = values
        for part in key.split("."):
            node = (node or {}).get(part) if isinstance(node, dict) else None
        default = (node or {}).get("repository") if isinstance(node, dict) else None
        want = f"{REGISTRY}/{owner}/{image}"
        if default != want:
            fail(
                f"{values_file.relative_to(ROOT)}: `{key}.repository` defaults to `{default}`, not `{want}` — "
                f"the chart installs from the registry with the upstream's own images, the ones "
                f"{VERIFY_PAGE.relative_to(ROOT)} verifies (ADR 0064); a fork overrides it knowingly"
            )
        elif commands and image not in verified_images:
            fail(
                f"{values_file.relative_to(ROOT)}: `{key}.repository` defaults to `{want}`, which "
                f"{VERIFY_PAGE.relative_to(ROOT)} never verifies by digest — a default nobody is told to verify"
            )
    stating = [rel_of(w) for w in (CHECKS, WORKFLOW) if w.is_file() and "certificate-identity" in w.read_text()]
    if stating:
        fail(
            f"{', '.join(stating)} state(s) a verification identity of its own. The identity is stated once, in "
            f"{VERIFY_PAGE.relative_to(ROOT)}, where this guard holds it to what signs — a second copy is one "
            f"nothing checks, and the one the workflow carried accepted any workflow on any ref."
        )

# ---- 14. the promotion: one workflow, started by hand, each job holding only what it writes, publishing last ----------
# ADR 0091 decision 5 (and decision 3 of ADR 0096, which assertion 11 used to hold in `ci.yml`): a release is the
# snapshot's bytes under the release's names and signature, started from a saved draft and a dispatch (owner
# 2026-11-06). The file is the release identity (assertion 7), so what it may do is held here, job by job.
release_summary = ""
RELEASE_FILE = ROOT / RELEASE_WORKFLOW
# Each job's permissions, exactly: a job added, or a permission widened, is a decision this guard makes someone take.
RELEASE_JOBS = {
    "check": {"contents": "write", "packages": "read"},
    "promote": {"contents": "read", "packages": "write", "id-token": "write"},
    "publish": {"contents": "write"},
    "channels": {"contents": "read", "packages": "write"},
    "refused": {"contents": "write"},
    # A called workflow's job: what it grants is the most `archive.yml` may use (assertion 18 holds that file).
    "archive": {"contents": "read", "packages": "write", "id-token": "write"},
}
BUILD_RUN = re.compile(r"\b(?:docker\s+build|buildx\s+build|gradlew|pnpm\s|npm\s|quarkusBuild)\b")
PUBLISH_DRAFT = re.compile(r"-F\s+draft=false\b")
RELEASE_WRITE = re.compile(r"\bgh\s+release\s+(?:create|upload|edit|delete)\b|\bgh\s+api\s+(?:-X|--method)\s+(?:PATCH|POST|DELETE)\b[^\n]*releases"
                           r"|uploads\.github\.com")
if not RELEASE_FILE.is_file():
    fail(f"{RELEASE_WORKFLOW} is missing — the release identity (assertion 7) names a workflow that does not exist, so "
         f"no release can be promoted and none would ever verify")
else:
    try:
        rdoc = yaml.safe_load(RELEASE_FILE.read_text()) or {}
    except yaml.YAMLError as e:
        rdoc = {}
        fail(f"{RELEASE_WORKFLOW} is not readable YAML: {e}")
    rtext = RELEASE_FILE.read_text()
    rjobs = rdoc.get("jobs") or {}
    rtriggers = rdoc.get("on", rdoc.get(True)) or {}
    if set(rtriggers) != {"workflow_dispatch"}:
        fail(f"{RELEASE_WORKFLOW} triggers on {sorted(map(str, rtriggers))}, not on `workflow_dispatch` alone — a release "
             f"is started by its owner (a saved draft, then Run workflow, ADR 0091 decision 5); a push, a pull request, "
             f"a tag or a schedule would promote what nobody chose")
    inputs = ((rtriggers.get("workflow_dispatch") or {}) if isinstance(rtriggers.get("workflow_dispatch"), dict)
              else {}).get("inputs") or {}
    unscheduled = inputs.get("unscheduled_major") or {}
    if set(inputs) != {"unscheduled_major"} or unscheduled.get("type") != "boolean" or unscheduled.get("default") is not False:
        fail(f"{RELEASE_WORKFLOW}'s dispatch takes {sorted(inputs)} — exactly the boolean `unscheduled_major`, default "
             f"false: the draft names what is released, the dispatch only starts it")
    concurrency = rdoc.get("concurrency") or {}
    if concurrency.get("group") != "veyq-release" or concurrency.get("cancel-in-progress") is not False:
        fail(f"{RELEASE_WORKFLOW}'s concurrency is {concurrency} — group `veyq-release`, never cancelled: two promotions "
             f"(or a promotion and the snapshot retention) must not interleave, and a cancelled one leaves names half-moved")
    if rdoc.get("permissions") != {}:
        fail(f"{RELEASE_WORKFLOW} grants {rdoc.get('permissions')} to every job — `permissions: {{}}`, each job its own")
    if set(rjobs) != set(RELEASE_JOBS):
        fail(f"{RELEASE_WORKFLOW} has the jobs {sorted(rjobs)}, this guard holds {sorted(RELEASE_JOBS)} — a job added or "
             f"renamed is a permission decision; hold it here")
    for name, want in RELEASE_JOBS.items():
        got = (rjobs.get(name) or {}).get("permissions")
        if name in rjobs and got != want:
            fail(f"{RELEASE_WORKFLOW}: job `{name}` holds {got}, not exactly {want} — each job holds only what it writes "
                 f"(signing and the registry in `promote`, the GitHub Release in `publish`, the channels after it)")

    def rsteps(job: str) -> list[dict]:
        return [s for s in ((rjobs.get(job) or {}).get("steps") or []) if isinstance(s, dict)]

    def rneeds(job: str) -> set[str]:
        raw = (rjobs.get(job) or {}).get("needs") or []
        return {raw} if isinstance(raw, str) else {str(n) for n in raw}

    for job, needed in (("promote", {"check"}), ("publish", {"check", "promote"}), ("channels", {"check", "publish"}),
                        ("refused", {"check", "promote", "publish"}), ("archive", {"check", "publish"})):
        if not needed <= rneeds(job):
            fail(f"{RELEASE_WORKFLOW}: job `{job}` does not need {sorted(needed - rneeds(job))} — the order is check, "
                 f"promote, publish, then the channels and the archive; `refused` reads all three")
    channels_if = " ".join(str((rjobs.get("channels") or {}).get("if") or "").split())
    if "needs.publish.outputs.published == 'true'" not in channels_if or "||" in channels_if:
        fail(f"{RELEASE_WORKFLOW}: `channels` runs on `{channels_if}` — `<major>` and `latest` move only once the release "
             f"is published, or they point at a release that does not exist")
    # The archive (ADR 0091 decision 6): the called `archive.yml`, for exactly the release just published, and only
    # once it is — a failure there never reaches the release, which is immutable by then.
    archive_job = rjobs.get("archive") or {}
    archive_if = " ".join(str(archive_job.get("if") or "").split())
    if str(archive_job.get("uses") or "") != f"./{ARCHIVE_WORKFLOW_FILE}" or set(archive_job) - {
            "name", "needs", "if", "permissions", "uses", "with"}:
        fail(f"{RELEASE_WORKFLOW}: `archive` is no call of `./{ARCHIVE_WORKFLOW_FILE}` alone (uses "
             f"`{archive_job.get('uses')}`, keys {sorted(archive_job)}) — every release is archived by that workflow, "
             f"under its identity (assertion 18)")
    if "needs.publish.outputs.published == 'true'" not in archive_if or "||" in archive_if:
        fail(f"{RELEASE_WORKFLOW}: `archive` runs on `{archive_if}` — a release is archived once it is published, "
             f"never before (its files are read from the published release)")
    if (archive_job.get("with") or {}) != {"tag": "v${{ needs.check.outputs.version }}"}:
        fail(f"{RELEASE_WORKFLOW}: `archive` is handed {archive_job.get('with')} — exactly the release this run "
             f"published, `tag: v${{{{ needs.check.outputs.version }}}}`")
    refused_if = " ".join(str((rjobs.get("refused") or {}).get("if") or "").split())
    if "needs.publish.outputs.published != 'true'" not in refused_if:
        fail(f"{RELEASE_WORKFLOW}: `refused` runs on `{refused_if}` — it puts a draft back, so never after publication")
    for job in ("check", "promote", "publish"):
        if f"needs.{job}.result == 'failure'" not in refused_if:
            fail(f"{RELEASE_WORKFLOW}: `refused` does not run when `{job}` failed (`{refused_if}`) — a promotion that "
                 f"stops there would leave the draft without a word of why")

    for job in rjobs:
        for step in rsteps(job):
            run = str(step.get("run") or "")
            uses = str(step.get("uses") or "").split("@", 1)[0]
            if uses == "docker/build-push-action" or BUILD_RUN.search(run):
                fail(f"{RELEASE_WORKFLOW}: job `{job}`, step `{step.get('name')}` builds — a release is the snapshot's "
                     f"bytes, never built again (ADR 0091 decision 5)")
            if job not in ("publish", "refused") and (RELEASE_WRITE.search(run) or GIT_PUSH.search(run)):
                fail(f"{RELEASE_WORKFLOW}: job `{job}`, step `{step.get('name')}` writes to the repository or a GitHub "
                     f"Release — only `publish` (and `refused`, putting a draft back) does")
            if job != "channels" and re.search(r"\blatest\b|\$\{?MAJOR\b", run):
                fail(f"{RELEASE_WORKFLOW}: job `{job}`, step `{step.get('name')}` names `latest` or `<major>` — the "
                     f"channels move in `channels` alone, after publication")
    if "@refs/heads" in rtext or "@refs/tags" in rtext:
        fail(f"{RELEASE_WORKFLOW} states a certificate identity of its own — the snapshot identity is "
             f"scripts/promote.py's, the release identity `veyqctl`'s, each held where it is written")
    if "scripts/promote.py check" not in "\n".join(str(s.get("run") or "") for s in rsteps("check")):
        fail(f"{RELEASE_WORKFLOW}: `check` does not run `scripts/promote.py check` — nothing decides the promotion")

    # The publication: one step, after every file is attached and the git tag set; after it only clean-up.
    publish_steps = rsteps("publish")
    at = {k: [i for i, s in enumerate(publish_steps) if pattern.search(str(s.get("run") or ""))] for k, pattern in (
        ("publish", PUBLISH_DRAFT), ("upload", re.compile(r"\bgh\s+release\s+upload\b")),
        ("verify", re.compile(r"\bcosign\s+verify-blob\b")), ("tag", re.compile(r"\bgh\s+api\s+--method\s+POST\s+\"repos/\$\{GITHUB_REPOSITORY\}/git/refs\"\s*\\?\s*--raw-field\s+\"ref=refs/tags/v\$\{VERSION\}\"")),
        ("move", re.compile(r"tag_name=\"v\$\{VERSION\}\"")))}
    if len(at["publish"]) != 1:
        fail(f"{RELEASE_WORKFLOW}: `publish` publishes the draft in {len(at['publish'])} step(s), not one")
    else:
        last = at["publish"][0]
        for key in ("upload", "verify", "tag", "move"):
            if not at[key] or max(at[key]) > last:
                fail(f"{RELEASE_WORKFLOW}: `publish` {'never' if not at[key] else 'only after publishing'} "
                     f"{dict(upload='attaches the files', verify='verifies the files as veyqctl will', tag='sets the git tag', move='moves the draft onto it')[key]} "
                     f"— an immutable release takes nothing once published (ADR 0096 decision 3), so publication is LAST")
        for step in publish_steps[last + 1:]:
            run = str(step.get("run") or "")
            for line in run.splitlines():
                if (RELEASE_WRITE.search(line) and "-X DELETE" not in line) or (
                        GIT_PUSH.search(line) and "--delete \"refs/tags/snapshot-" not in line):
                    fail(f"{RELEASE_WORKFLOW}: `publish` writes after publishing (`{line.strip()[:80]}`) — only the "
                         f"snapshot's tag and a replaced draft are removed then")
    verify_runs = "\n".join(str(s.get("run") or "") for s in publish_steps)
    if "scripts/promote.py release-identity" not in verify_runs:
        fail(f"{RELEASE_WORKFLOW}: `publish` does not verify the files against `veyqctl`'s own identity "
             f"(`scripts/promote.py release-identity`) — a release `veyqctl` refuses could be published")

    # The files: the snapshot commit's producer, held to the plan, then the two reserved bundles — nothing after.
    files_run = next((str(s.get("run") or "") for s in rsteps("promote") if "release_assets.py" in str(s.get("run"))), "")
    lines = [line.strip() for line in files_run.replace("\\\n", " ").splitlines()]
    producer = [i for i, line in enumerate(lines) if "/snapshot/scripts/release_assets.py" in line]
    checked = [i for i, line in enumerate(lines) if "scripts/promote.py assets" in line]
    blobs = [(i, line) for i, line in enumerate(lines) if re.search(r"\bcosign\s+sign-blob\b", line)]
    bundles = sorted(re.search(r"--bundle\s+\"?[^\s\"]*/([^/\s\"]+)\"?", line).group(1) for _, line in blobs
                     if re.search(r"--bundle\s", line))
    if not producer:
        fail(f"{RELEASE_WORKFLOW}: `promote` does not produce the files with the snapshot commit's own "
             f"`scripts/release_assets.py` (from the `snapshot` worktree) — the files would be this branch's, untested")
    elif not checked or checked[0] < producer[0]:
        fail(f"{RELEASE_WORKFLOW}: `promote` does not hold the produced files to the plan (`scripts/promote.py assets`) "
             f"after producing them — the asset set the lanes installed would go unchecked")
    elif bundles != sorted([release_assets.VEYQCTL_BUNDLE, release_assets.MANIFEST_BUNDLE]) or any(
            i < checked[0] for i, _ in blobs) or any(i > max(i2 for i2, _ in blobs) for i in producer + checked):
        fail(f"{RELEASE_WORKFLOW}: `promote` signs {bundles} — exactly `veyqctl` and the manifest, into the bundle names "
             f"the producer reserves, after the files are checked and with nothing produced after")

    # The chart, from the snapshot's commit, as the release.
    chart_run = next((str(s.get("run") or "") for s in rsteps("promote") if "helm package" in str(s.get("run"))), "")
    if ('/snapshot/infra/kubernetes/charts/' not in chart_run or '--version "$VERSION"' not in chart_run
            or '--app-version "$VERSION"' not in chart_run or "helm push" not in chart_run):
        fail(f"{RELEASE_WORKFLOW}: `promote` does not package the chart from the snapshot's commit as `--version` and "
             f"`--app-version` `$VERSION` and push it (ADR 0064)")
    if not any(re.search(r"\bcosign\s+sign\s", str(s.get("run") or "")) and "charts/veyq" in str(s.get("env") or {})
               for s in rsteps("promote")):
        fail(f"{RELEASE_WORKFLOW}: `promote` does not sign the chart")

    # The pins it shares with the pipeline's runs: one cosign (publish.yml's `snapshot`), one Helm (checks.yml's
    # `chart` and publish.yml's chart packaging carry it each, a caller's env not reaching a called workflow).
    ci_installer = [s for s in job_steps(workflow_doc, PUBLISH_JOB) if str(s.get("uses") or "").startswith(COSIGN_INSTALLER)]
    ci_cosign = str(((ci_installer[0].get("with") or {}) if ci_installer else {}).get("cosign-release") or "")
    for job in rjobs:
        steps = rsteps(job)
        installs = [i for i, s in enumerate(steps) if str(s.get("uses") or "").startswith(COSIGN_INSTALLER)]
        runs = [i for i, s in enumerate(steps) if COSIGN_RUN.search(str(s.get("run") or "").replace("\\\n", " "))
                or "promote.py check" in str(s.get("run") or "")]
        if runs and (not installs or min(installs) > min(runs)):
            fail(f"{RELEASE_WORKFLOW}: job `{job}` runs cosign before installing the pinned one")
        for i in installs:
            if str((steps[i].get("with") or {}).get("cosign-release")) != ci_cosign:
                fail(f"{RELEASE_WORKFLOW}: job `{job}` installs cosign {(steps[i].get('with') or {}).get('cosign-release')}, "
                     f"`{rel_of(WORKFLOW)}` signs with {ci_cosign} — one cosign signs veyq (inbox #474)")
    # And the one lane L2 verifies the starting release with (checks.yml's `stack-upgrade`, through that release's
    # veyqctl): the same cosign, so a bundle the publish wrote is read by the version that wrote it.
    checks_full = yaml.safe_load(CHECKS.read_text()) or {}
    for job in (checks_full.get("jobs") or {}):
        for step in job_steps(checks_full, job):
            if str(step.get("uses") or "").startswith(COSIGN_INSTALLER) \
                    and str((step.get("with") or {}).get("cosign-release")) != ci_cosign:
                fail(f"{rel_of(CHECKS)}: job `{job}` installs cosign {(step.get('with') or {}).get('cosign-release')}, "
                     f"`{rel_of(WORKFLOW)}` signs with {ci_cosign} — one cosign signs and verifies veyq (inbox #474)")
    helm_pins = {}
    for path in (CHECKS, WORKFLOW, ROOT / RELEASE_WORKFLOW):
        env = (yaml.safe_load(path.read_text()) or {}).get("env") or {} if path.is_file() else {}
        helm_pins[rel_of(path)] = (env.get("HELM_VERSION"), env.get("HELM_SHA256"))
    if len(set(helm_pins.values())) != 1 or None in next(iter(helm_pins.values())):
        fail(f"the Helm pin differs between {helm_pins} — the chart a release packages is the snapshot's Helm's, and the "
             f"chart check's (a caller's workflow-level env does not reach the pipeline, so each file states it)")
    # And oras, the archive's OCI client: archive.yml writes the archive with it, checks.yml's lane L3 reads it — one pin,
    # the one the apps' packages are staged, named and released with too (assertion 19, which reads each job's).
    oras_pins = {}
    for path in (ROOT / (ARCHIVE_WORKFLOW_FILE or ".github/workflows/archive.yml"), CHECKS, WORKFLOW,
                 ROOT / APP_RELEASE_WORKFLOW):
        env = (yaml.safe_load(path.read_text()) or {}).get("env") or {} if path.is_file() else {}
        oras_pins[rel_of(path)] = (env.get("ORAS_VERSION"), env.get("ORAS_SHA256"))
    if len(set(oras_pins.values())) != 1 or None in next(iter(oras_pins.values())):
        fail(f"the oras pin differs between {oras_pins} — lane L3 reads the archive with the oras archive.yml wrote it "
             f"with, each file stating it (pin_follow.py oras rewrites them all)")
    release_summary = (f"; {RELEASE_WORKFLOW} is started by hand only, in group `veyq-release`, its {len(RELEASE_JOBS)} "
                       f"jobs each holding only what they write, builds nothing, moves the channels after publishing "
                       f"and publishes last")

# Only the release identities' files write a GitHub Release (what each signs is what verifies; assertion 19 holds
# app-release.yml's writes).
for other in sorted(WORKFLOW.parent.glob("*.y*ml")):
    if other.relative_to(ROOT).as_posix() in (RELEASE_WORKFLOW, APP_RELEASE_WORKFLOW):
        continue
    for number, line in enumerate(other.read_text().splitlines(), 1):
        if other == WORKFLOW and DRAFT_WRITE.match(line):
            continue  # the draft's one create-or-edit line, held to its job above
        if RELEASE_WRITE.search(line) or GH_RELEASE_CREATE.search(line):
            fail(f"{other.relative_to(ROOT)}:{number} writes a GitHub Release — only {RELEASE_WORKFLOW}, the release "
                 f"identity, does")

# ---- 18. every signature names an identity this guard knows, and the archive's names nothing else ----------------
# Keyless signing names the workflow file that holds the signing job, so each file that signs IS an identity: publish.yml
# the snapshot's, release.yml the release's (assertion 7), app-release.yml an app's (assertion 19), archive.yml the
# archive's (ADR 0091 decision 6). A further file
# that signs is an identity nothing verifies against and nobody decided on; and a listed one that no longer signs is a
# stale entry. A job that calls another workflow (`uses:`) signs under the CALLED file's name (`job_workflow_ref`), so it
# may hold `id-token: write` only to hand it to a listed one.
SIGNING_WORKFLOWS = {
    rel_of(WORKFLOW): "the snapshot identity (scripts/promote.py's, assertion 13)",
    RELEASE_WORKFLOW: "the release identity (veyqctl's and the Run page's, assertion 7)",
    APP_RELEASE_WORKFLOW: "the app release identity (scripts/app_release.py's, assertion 19)",
    ARCHIVE_WORKFLOW_FILE or ".github/workflows/archive.yml": "the archive identity (scripts/archive_backup.py's)",
}
SIGNS = re.compile(r"\bcosign\s+(?:sign|sign-blob|attest|attest-blob)\b")
archive_summary = ""


def id_token_writes(permissions: object) -> bool:
    return permissions == "write-all" or (isinstance(permissions, dict) and str(permissions.get("id-token")) == "write")


signers: dict[str, list[str]] = {}
for wf in sorted(WORKFLOW.parent.glob("*.y*ml")):
    rel = rel_of(wf)
    try:
        wdoc = yaml.safe_load(wf.read_text()) or {}
    except yaml.YAMLError:
        continue  # validate_pipeline_shape.py names a file that does not parse
    default = wdoc.get("permissions")
    for job_name, job in (wdoc.get("jobs") or {}).items():
        if not isinstance(job, dict):
            continue
        steps = [st for st in job.get("steps") or [] if isinstance(st, dict)]
        signing = [st.get("name") or "?" for st in steps if SIGNS.search(str(st.get("run") or "").replace("\\\n", " "))]
        called = str(job.get("uses") or "")
        if id_token_writes(job.get("permissions", default)) and called:
            target = called.removeprefix("./")
            if target not in SIGNING_WORKFLOWS:
                fail(f"{rel}: job `{job_name}` hands `id-token: write` to `{called}`, which is no workflow this guard "
                     f"knows as a signing identity ({', '.join(sorted(SIGNING_WORKFLOWS))}) — a called workflow signs "
                     f"under its own name")
        elif signing:
            # `id-token: write` alone is no signature: site.yml's Pages deploy holds it for GitHub's own OIDC.
            signers.setdefault(rel, []).append(job_name)
            if rel not in SIGNING_WORKFLOWS:
                fail(f"{rel}: job `{job_name}` signs (step(s) {', '.join(signing)}) — keyless "
                     f"signing names this file, an identity no verification here pins and nobody decided on. A file "
                     f"that signs is listed in SIGNING_WORKFLOWS with the identity it is, and held like the others")
for rel, what in SIGNING_WORKFLOWS.items():
    if rel not in signers:
        fail(f"{rel} is listed as {what}, and no job of it signs (or the file is gone) — a stale identity is one a "
             f"verification would pin for nothing")

# The archive's identity: archive.yml on the branches a release is promoted from, and nothing else — above all never
# the release's (an archive would verify as a release) and never the snapshot's.
ARCHIVE_FILE = ROOT / (ARCHIVE_WORKFLOW_FILE or ".github/workflows/archive.yml")
archive_identity = ARCHIVE_CONSTANTS.get("IDENTITY_REGEXP")
if not ARCHIVE_SCRIPT.is_file() or not ARCHIVE_WORKFLOW_FILE or archive_identity is None:
    fail(f"{rel_of(ARCHIVE_SCRIPT)} assigns no `ARCHIVE_WORKFLOW` / `IDENTITY_REGEXP` string constant — where the archive "
         f"identity is stated, so assertion 18 checked NOTHING of it")
elif ARCHIVE_CONSTANTS.get("OIDC_ISSUER") != OIDC_ISSUER:
    fail(f"{rel_of(ARCHIVE_SCRIPT)}'s OIDC_ISSUER is {ARCHIVE_CONSTANTS.get('OIDC_ISSUER')!r}, not GitHub's {OIDC_ISSUER}")
elif upstream is not None:
    owner, repo = upstream.group(1), upstream.group(2)

    def asan(ref: str, workflow: str = ARCHIVE_WORKFLOW_FILE, slug: str = f"{owner}/{repo}") -> str:
        return f"https://github.com/{slug}/{workflow}@{ref}"

    a_accepted = {f"an archive written on `{b}`": asan(f"refs/heads/{b}") for b in publishing_branches}
    a_rejected = {
        **{f"`{rel_of(w)}` on `{b}`": asan(f"refs/heads/{b}", workflow=rel_of(w))
           for w in sorted(WORKFLOW.parent.glob("*.y*ml")) if rel_of(w) != ARCHIVE_WORKFLOW_FILE
           for b in publishing_branches},
        **{f"the release identity (`{RELEASE_WORKFLOW}`) on `{b}`": asan(f"refs/heads/{b}", workflow=RELEASE_WORKFLOW)
           for b in publishing_branches},
        **{f"a run on `{b}`, not a release branch": asan(f"refs/heads/{b}") for b in
           non_release_branches(version_match.group(1) if version_match else "1")},
        "a pull request ref": asan("refs/pull/1/merge"),
        "a tag ref": asan(f"refs/tags/v{version_value}.0"),
        "another owner's repository": asan("refs/heads/main", slug=f"not-{owner}/{repo}"),
        "an owner whose name only starts with ours": asan("refs/heads/main", slug=f"{owner}x/{repo}"),
        f"a repository whose name only starts with `{repo}`": asan("refs/heads/main", slug=f"{owner}/{repo}-fork"),
        "the right identity quoted inside another URL": "https://evil.example/" + asan("refs/heads/main"),
    }
    try:
        archive_rx = re.compile(archive_identity)
    except re.error as e:
        archive_rx = None
        fail(f"{rel_of(ARCHIVE_SCRIPT)}: the archive identity `{archive_identity}` does not compile: {e}")
    if archive_rx is not None:
        if not a_accepted:
            fail("assertion 2's scenarios found no publishing branch, so the archive identity was checked against NOTHING")
        for what, subject in a_accepted.items():
            if archive_rx.search(subject) is None:
                fail(f"the archive identity `{archive_identity}` rejects {what} ({subject}) — a genuine archive "
                     f"would not verify")
        for what, subject in a_rejected.items():
            if archive_rx.search(subject) is not None:
                fail(f"the archive identity `{archive_identity}` accepts {what} ({subject}) — an archive is "
                     f"`{ARCHIVE_WORKFLOW_FILE}`'s signature and nothing else's")
    # And the release identity refuses the archive's, named apart whether or not assertion 7's glob still finds it.
    tool_identity = veyqctl_identity()[1]
    if tool_identity:
        for b in publishing_branches:
            if re.search(tool_identity, asan(f"refs/heads/{b}")):
                fail(f"veyqctl's release identity accepts the archive identity on `{b}` — an archive would verify as "
                     f"a release")

    # The archive workflow: what it may be started by, hold and do, and the order of its writes.
    if not ARCHIVE_FILE.is_file():
        fail(f"{ARCHIVE_WORKFLOW_FILE} is missing — the archive identity names a workflow that does not exist")
    else:
        adoc = yaml.safe_load(ARCHIVE_FILE.read_text()) or {}
        atext = ARCHIVE_FILE.read_text()
        atriggers = adoc.get("on", adoc.get(True)) or {}
        if set(atriggers) != {"workflow_call", "workflow_dispatch"}:
            fail(f"{ARCHIVE_WORKFLOW_FILE} triggers on {sorted(map(str, atriggers))} — exactly `workflow_call` (a "
                 f"release, from {RELEASE_WORKFLOW}) and `workflow_dispatch` (a release already out)")
        for trigger in ("workflow_call", "workflow_dispatch"):
            inputs = ((atriggers.get(trigger) or {}) if isinstance(atriggers.get(trigger), dict) else {}).get("inputs") or {}
            tag_input = inputs.get("tag") or {}
            if set(inputs) != {"tag"} or tag_input.get("type") != "string" or tag_input.get("required") is not True:
                fail(f"{ARCHIVE_WORKFLOW_FILE}'s `{trigger}` takes {sorted(inputs)} — exactly a required string `tag`")
        if adoc.get("permissions") != {}:
            fail(f"{ARCHIVE_WORKFLOW_FILE} grants {adoc.get('permissions')} to every job — `permissions: {{}}`")
        ajobs = adoc.get("jobs") or {}
        want = {"contents": "read", "packages": "write", "id-token": "write"}
        if list(ajobs) != ["archive"] or (ajobs.get("archive") or {}).get("permissions") != want:
            fail(f"{ARCHIVE_WORKFLOW_FILE} has the jobs {sorted(ajobs)} — one, `archive`, holding exactly {want}")
        aconcurrency = (ajobs.get("archive") or {}).get("concurrency") or {}
        if aconcurrency.get("cancel-in-progress") is not False or "inputs.tag" not in str(aconcurrency.get("group")):
            fail(f"{ARCHIVE_WORKFLOW_FILE}: `archive`'s concurrency is {aconcurrency} — one group per tag, never "
                 f"cancelled: two runs of one release push one after the other, and the second finds the first's tag")
        if "@refs/" in atext:
            fail(f"{ARCHIVE_WORKFLOW_FILE} states a certificate identity of its own — the archive's is "
                 f"{rel_of(ARCHIVE_SCRIPT)}'s and the release's veyqctl's, each read from where it is written")
        asteps = job_steps(adoc, "archive")

        def at(pattern: str) -> list[int]:
            return [i for i, st in enumerate(asteps) if re.search(pattern, str(st.get("run") or "").replace("\\\n", " "))]

        checked, archived = at(r"archive_backup\.py\s+check\b"), at(r"archive_backup\.py\s+archive\b")
        signed, named = at(r"\bcosign\s+sign\b"), at(r"archive_backup\.py\s+publish\b")
        verified = [i for i in at(r"\bcosign\s+verify\b") if re.search(
            r"archive_backup\.py\s+identity", str(asteps[i].get("run") or ""))
            and re.search(r"promote\.py\s+release-identity", str(asteps[i].get("run") or ""))]
        installs = [i for i, st in enumerate(asteps) if str(st.get("uses") or "").startswith(COSIGN_INSTALLER)]
        order = [("checks whether the release is archived", checked), ("archives", archived), ("signs", signed),
                 ("verifies under the archive identity and against the release's", verified), ("names it", named)]
        if any(len(found) != 1 for _, found in order):
            fail(f"{ARCHIVE_WORKFLOW_FILE}: `archive` must run each of these in one step — "
                 + ", ".join(f"{what} ({len(found)})" for what, found in order))
        elif [found[0] for _, found in order] != sorted(found[0] for _, found in order):
            fail(f"{ARCHIVE_WORKFLOW_FILE}: `archive`'s writes are out of order — check, archive (pushed untagged), "
                 f"sign, verify, and the tag LAST (`archive_backup.py publish`): a tag set before the signature names an "
                 f"archive nobody can verify, and it is written once")
        elif not installs or min(installs) > signed[0] or any(
                str((asteps[i].get("with") or {}).get("cosign-release")) != signing_cosign for i in installs):
            fail(f"{ARCHIVE_WORKFLOW_FILE}: `archive` signs with a cosign that is not installed before it as "
                 f"`cosign-release: {signing_cosign}`, publish.yml's — one cosign signs veyq (inbox #474)")
        for i in archived + checked:
            if '--ref "$GITHUB_REF"' not in str(asteps[i].get("run") or ""):
                fail(f"{ARCHIVE_WORKFLOW_FILE}: step `{asteps[i].get('name')}` does not hand the run's ref "
                     f"(`--ref \"$GITHUB_REF\"`) — a dispatch from another branch would write an archive whose "
                     f"signature never verifies, under a tag that is written once")
        archive_summary = (f"; the {len(SIGNING_WORKFLOWS)} signing workflows are the {len(SIGNING_WORKFLOWS)} known "
                           f"identities, and the archive's accepts {len(a_accepted)} and rejects {len(a_rejected)} "
                           f"others, the release's among them")

# ---- 15. a job that can write installs no Python package it has not pinned by hash ---------------------------------
# Code PyPI serves at install time runs with the job's token: in `release.yml`'s `promote` the release identity's OIDC
# token, in `check` the drafts, in the pipeline's `build` the registry. So every `pip install` of every `release.yml` job,
# and of every job of the Checks and Publish runs that holds a write permission (`id-token`, `packages`, `contents` …), installs exact
# versions by hash and wheels only, from a requirements file whose every requirement carries its hashes. A read-only
# job of those runs is out of scope: what it could reach is the runner it runs on.
PIP_INSTALL = re.compile(r"\bpip3?\"?\s+install\b|\bpython3?\s+-m\s+pip\s+install\b")
HASHED_REQUIREMENT = re.compile(r"^[A-Za-z0-9_.-]+==[0-9][^\s]*(?:\s+--hash=sha256:[0-9a-f]{64})+$")
pip_summary = ""


def can_write(permissions: object) -> bool:
    if isinstance(permissions, str):
        return permissions == "write-all"
    return isinstance(permissions, dict) and any(str(v) == "write" for v in permissions.values())


held_installs = 0
requirement_files: set[str] = set()
RELEASE_PATH = ROOT / RELEASE_WORKFLOW
APP_RELEASE_PATH = ROOT / APP_RELEASE_WORKFLOW
ARCHIVE_PATH = ROOT / (ARCHIVE_WORKFLOW_FILE or ".github/workflows/archive.yml")
for wf_path, wf_doc, every_job in (
        (WORKFLOW, publish_doc, False), (CHECKS, checks_doc, False),
        (RELEASE_PATH, yaml.safe_load(RELEASE_PATH.read_text()) or {} if RELEASE_PATH.is_file() else {}, True),
        (APP_RELEASE_PATH, yaml.safe_load(APP_RELEASE_PATH.read_text()) or {} if APP_RELEASE_PATH.is_file() else {}, True),
        (ARCHIVE_PATH, yaml.safe_load(ARCHIVE_PATH.read_text()) or {} if ARCHIVE_PATH.is_file() else {}, True)):
    if not wf_doc:
        continue
    default_permissions = wf_doc.get("permissions")
    for job_name, job in (wf_doc.get("jobs") or {}).items():
        if not isinstance(job, dict):
            continue
        permissions = job.get("permissions", default_permissions)
        if not (every_job or can_write(permissions)):
            continue
        for step in job.get("steps") or []:
            if not isinstance(step, dict):
                continue
            for line in str(step.get("run") or "").replace("\\\n", " ").splitlines():
                if not PIP_INSTALL.search(line):
                    continue
                held_installs += 1
                files = re.findall(r"(?:^|\s)(?:-r|--requirement)\s+(\S+)", line)
                if "--require-hashes" not in line or "--only-binary :all:" not in line or not files:
                    fail(
                        f"{wf_path.relative_to(ROOT)}: job `{job_name}` (permissions {permissions}) runs "
                        f"`{line.strip()[:100]}` — a job that can write installs only exact, hashed wheels: "
                        f"`pip install --require-hashes --only-binary :all: -r <requirements>`, or what PyPI serves at "
                        f"that moment runs with its token"
                    )
                requirement_files.update(files)
for rel in sorted(requirement_files):
    path = ROOT / rel
    if not path.is_file():
        fail(f"`{rel}`, which a writing job installs from, does not exist")
        continue
    requirements = [" ".join(line.split()) for line in path.read_text().replace("\\\n", " ").splitlines()
                    if line.strip() and not line.lstrip().startswith("#")]
    if not requirements:
        fail(f"`{rel}` names no requirement, so the hashed install proves nothing")
    for requirement in requirements:
        if not HASHED_REQUIREMENT.match(requirement):
            fail(f"`{rel}`: `{requirement[:80]}` is not `<name>==<version>` followed by its `--hash=sha256:` lines — "
                 f"every requirement of a writing job is exact and hashed")
if held_installs == 0:
    fail("no `pip install` found in release.yml or in a writing job of the pipeline's runs — assertion 15 checked NOTHING; re-anchor "
         "it if the jobs no longer install Python packages")
pip_summary = (f"; every one of the {held_installs} `pip install`(s) of a job that can write takes exact, hashed wheels "
               f"({', '.join(sorted(requirement_files))})")

# ---- 16. no job relies on the implicit `success()` behind a job that can be skipped --------------------------------
# GitHub adds `success()` to a job's `if:` unless the condition calls a status function itself, and that `success()`
# looks at the WHOLE chain of needs: a job skipped anywhere upstream skips everything after it. `snapshot` waited on the
# then switched-off `upgrade-proof` (`if: false`, a job retired since) and survived through `always()`; on the first real run (2026-11-06,
# 42274582708) `snapshot-tag`, which needs `snapshot` and stated no status function, was skipped — the snapshot got no
# tag. So in the Checks and Publish runs and `release.yml` a job whose needs reach a job with an `if:` (one that can be skipped) states its
# own gate: a status function (`always()`, `!cancelled()`) and, for each direct need that can be skipped or follows
# one, that need's result (`needs.<job>.result == 'success'`, or a `contains(fromJSON(…), needs.<job>.result)`).
STATUS_FUNCTION = re.compile(r"\b(?:always|cancelled|failure|success)\s*\(\s*\)")
gates_checked = 0
for wf_path, wf_doc in ((WORKFLOW, publish_doc), (CHECKS, checks_doc),
                       (RELEASE_PATH, yaml.safe_load(RELEASE_PATH.read_text()) or {} if RELEASE_PATH.is_file() else {}),
                       (APP_RELEASE_PATH, yaml.safe_load(APP_RELEASE_PATH.read_text()) or {} if APP_RELEASE_PATH.is_file() else {}),
                       (ARCHIVE_PATH, yaml.safe_load(ARCHIVE_PATH.read_text()) or {} if ARCHIVE_PATH.is_file() else {})):
    wf_jobs = wf_doc.get("jobs") or {}

    def direct_needs(name: str) -> list[str]:
        raw = (wf_jobs.get(name) or {}).get("needs") or []
        return [raw] if isinstance(raw, str) else [str(n) for n in raw]

    skippable: dict[str, bool] = {}

    def can_be_skipped(name: str, seen: frozenset = frozenset()) -> bool:
        """A job with an `if:` can be skipped, and so, by GitHub's implicit `success()`, can anything after one."""
        if name in skippable:
            return skippable[name]
        job = wf_jobs.get(name) or {}
        result = "if" in job or any(can_be_skipped(n, seen | {name}) for n in direct_needs(name) if n not in seen)
        skippable[name] = result
        return result

    for name, job in wf_jobs.items():
        if not isinstance(job, dict):
            continue
        risky = [n for n in direct_needs(name) if can_be_skipped(n)]
        if not risky:
            continue
        gates_checked += 1
        condition = " ".join(str(job.get("if") or "").split())
        if condition.startswith("${{") and condition.endswith("}}"):
            condition = condition[3:-2].strip()
        # The Checks gate decides in its step (assertion 9): its `PASSED` holds the needs' results.
        decided = gate_condition(job) if wf_path == CHECKS and name == GATE_JOB else condition
        terms = {t.strip() for t in decided.split("&&")}
        if not STATUS_FUNCTION.search(condition) or "success()" in condition.replace(" ", ""):
            fail(
                f"{wf_path.relative_to(ROOT)}: job `{name}` needs {risky}, which can be skipped (or follow a job that "
                f"can), and its `if:` (`{condition or 'none'}`) states no status function of its own — GitHub's implicit "
                f"`success()` then skips it whenever anything upstream was skipped, as it skipped `snapshot-tag` on the "
                f"first real run. Gate it with `!cancelled()` (or `always()`) and the needs' results."
            )
            continue
        for need in risky:
            if wf_path == APP_RELEASE_PATH and name == "refused":
                continue  # it runs BECAUSE a job failed, and others are skipped behind that one (assertion 19 holds it)
            if wf_path == WORKFLOW and name == DRAFT_JOB and need == SNAPSHOT_TAG_JOB and condition == DRAFT_IF:
                continue  # its pinned gate: a skipped `snapshot-tag` is accepted only with `kind == 'none'` (DRAFT_IF)
            if (f"needs.{need}.result == 'success'" not in terms
                    and not any(f"needs.{need}.result)" in t and t.startswith("contains(fromJSON(") for t in terms)):
                fail(
                    f"{wf_path.relative_to(ROOT)}: job `{name}` lifts the implicit `success()` (`{condition}`) but does "
                    f"not require `needs.{need}.result == 'success'` as one of its `&&` terms — it would run after a "
                    f"failed or skipped `{need}`"
                )
if gates_checked == 0:
    fail("no job in the pipeline's runs or release.yml follows a job that can be skipped — assertion 16 checked NOTHING; "
         "re-anchor it")


# ---- 17. only the weekly schedule and a dispatch publish, and never twice for one commit ---------------------------
# Owner 2026-11-07: a snapshot per green push flooded the registry and the tags once Dependabot opened its pull
# requests. A push still runs the whole pipeline (ADR 0091 decision 2); what publishes is the weekly schedule and a
# dispatch, on a HEAD that has no snapshot yet.
EXPR = re.compile(r"\$\{\{(.*?)\}\}", re.DOTALL)
EXPR_TOKEN = re.compile(r"\s*(?:('[^']*')|(github\.event_name|github\.ref)\b|(format)\s*(?=\()|(==|!=|&&|\|\||!|\(|\)|,))")


def evaluate_expression(text: str, context: dict[str, str]) -> str:
    """A GitHub expression of the small subset a concurrency group needs, evaluated; anything else is refused.

    Literals, `github.event_name`, `github.ref`, `format(…)`, `==`, `!=`, `&&`, `||`, `!` and parentheses. `&&` and `||`
    return an operand, as GitHub's do. String comparison is GitHub's: case-insensitive.
    """
    tokens: list[tuple[str, str]] = []
    pos, text = 0, text.strip()
    while pos < len(text):
        m = EXPR_TOKEN.match(text, pos)
        if not m or m.end() == pos:
            raise ValueError(f"cannot read `{text[pos:pos + 30]}` (this guard models only a concurrency group's subset)")
        literal, name, func, op = m.groups()
        tokens.append(("lit", literal[1:-1]) if literal else ("ctx", name) if name else ("fn", func) if func
                      else ("op", op))
        pos = m.end()
    at = 0

    def peek() -> tuple[str, str] | None:
        return tokens[at] if at < len(tokens) else None

    def take(kind: str, value: str | None = None) -> tuple[str, str]:
        nonlocal at
        token = peek()
        if token is None or token[0] != kind or (value is not None and token[1] != value):
            raise ValueError(f"expected {value or kind}, found {token}")
        at += 1
        return token

    def primary() -> object:
        token = peek()
        if token is None:
            raise ValueError("the expression ends early")
        if token == ("op", "!"):
            take("op", "!")
            return not primary()
        if token == ("op", "("):
            take("op", "(")
            value = disjunction()
            take("op", ")")
            return value
        if token[0] == "lit":
            take("lit")
            return token[1]
        if token[0] == "ctx":
            take("ctx")
            return context[token[1]]
        if token[0] == "fn":
            take("fn")
            take("op", "(")
            args = [disjunction()]
            while peek() == ("op", ","):
                take("op", ",")
                args.append(disjunction())
            take("op", ")")
            out = str(args[0])
            for index, arg in enumerate(args[1:]):
                out = out.replace("{" + str(index) + "}", str(arg))
            return out
        raise ValueError(f"unexpected {token}")

    def comparison() -> object:
        left = primary()
        while peek() in (("op", "=="), ("op", "!=")):
            op = take("op")[1]
            right = primary()
            same = str(left).lower() == str(right).lower()
            left = same if op == "==" else not same
        return left

    def conjunction() -> object:
        left = comparison()
        while peek() == ("op", "&&"):
            take("op", "&&")
            right = comparison()
            left = right if left else left
        return left

    def disjunction() -> object:
        left = conjunction()
        while peek() == ("op", "||"):
            take("op", "||")
            right = conjunction()
            left = left if left else right
        return left

    value = disjunction()
    if at != len(tokens):
        raise ValueError(f"unread tokens after the expression: {tokens[at:]}")
    return str(value)


publish_summary = ""
if workflow_doc and checks_doc and version_match:
    rel = rel_of(WORKFLOW)

    def triggers_of(path: pathlib.Path) -> dict:
        on = (yaml.safe_load(path.read_text()) or {})
        on = on.get("on", on.get(True)) or {}
        return {on: {}} if isinstance(on, str) else {e: {} for e in on} if isinstance(on, list) else dict(on)

    # Each file starts what it is for, and nothing else (ADR 0091 decisions 4 and 5): checks.yml on every push and pull
    # request, publish.yml on the weekly schedule and a dispatch.
    checks_on, publish_on = triggers_of(CHECKS), triggers_of(WORKFLOW)
    if set(checks_on) != {"push", "pull_request"}:
        fail(f"{rel_of(CHECKS)} triggers on {sorted(map(str, checks_on))}, not exactly `push` and `pull_request` — every "
             f"push and pull request runs the whole pipeline (ADR 0091 decision 2); the schedule and a dispatch are "
             f"publish.yml's")
    if set(publish_on) != {"schedule", "workflow_dispatch"}:
        fail(f"{rel} triggers on {sorted(map(str, publish_on))}, not exactly `schedule` and `workflow_dispatch` — only "
             f"the weekly schedule and the owner's dispatch publish (owner 2026-11-07); a push or a pull request is "
             f"checks.yml's")
    crons = [str(entry.get("cron")) for entry in (publish_on.get("schedule") or [])
             if isinstance(entry, dict) and entry.get("cron")] if isinstance(publish_on.get("schedule"), list) else []
    if not crons:
        fail(f"{rel} has no `schedule` with a `cron` — the weekly snapshot (owner 2026-11-07) never runs, so `main` is "
             f"published only when someone remembers to dispatch")
    events = {event for event, _, _ in publishing_runs}
    if events != STAGING_EVENTS:
        fail(f"the `{VERSION_STEP}` step turned {sorted(events) or 'no event'} into a staging run, not exactly "
             f"{sorted(STAGING_EVENTS)} — a pull request and a local run write nothing; a push to a publishing branch "
             f"stages what publish.yml signs")

    # Concurrency: each file its own group, never cancelled in progress — a publish cancelled midway leaves a
    # half-written snapshot, a push cancelled midway an untested, unpublishable commit. Checks alone may cancel a pull
    # request's run, by exactly CHECKS_CANCEL, which is false on a push: a pull request's run stages nothing (ADR 0091
    # decision 2, amended 2026-12-18).
    groups: dict[str, str] = {}
    for path, doc in ((CHECKS, checks_doc), (WORKFLOW, publish_doc)):
        concurrency = doc.get("concurrency")
        groups[rel_of(path)] = str(concurrency.get("group") or "") if isinstance(concurrency, dict) else ""
        allowed = (False, CHECKS_CANCEL) if path == CHECKS else (False,)
        if not isinstance(concurrency, dict) or concurrency.get("cancel-in-progress") not in allowed:
            fail(f"{rel_of(path)}'s concurrency is {concurrency!r} — it needs a `group` and `cancel-in-progress: false`: "
                 f"a run cancelled midway leaves a half-written snapshot or an untested push behind")
    try:
        major = version_match.group(1)

        def group_of(path: pathlib.Path, event: str, ref: str) -> str:
            return EXPR.sub(lambda m: evaluate_expression(m.group(1), {"github.event_name": event, "github.ref": ref}),
                            groups[rel_of(path)])

        refs = ["refs/heads/main", f"refs/heads/release/{major}.x"]
        seen: dict[str, tuple[str, str]] = {}
        for ref in refs:
            schedule, dispatch = group_of(WORKFLOW, "schedule", ref), group_of(WORKFLOW, "workflow_dispatch", ref)
            push, pull = group_of(CHECKS, "push", ref), group_of(CHECKS, "pull_request", "refs/pull/12/merge")
            if schedule != dispatch:
                fail(f"{rel}: on {ref} the schedule runs in concurrency group `{schedule}` and a dispatch in `{dispatch}` "
                     f"— two publishing runs of one ref must go one after the other, or both build a snapshot of a HEAD "
                     f"neither has tagged yet")
            for other, value in (("a push", push), ("a pull request", pull)):
                if value == schedule:
                    fail(f"{rel_of(CHECKS)}: on {ref} {other} shares concurrency group `{value}` with the publishing "
                         f"runs — queued behind one it delays the snapshot, and a push arriving while a scheduled run "
                         f"waits cancels that run (GitHub keeps one pending run per group)")
            for value, what in ((schedule, "publish"), (push, "push")):
                if value in seen and seen[value] != (what, ref):
                    fail(f"concurrency group `{value}` is shared by {seen[value]} and {(what, ref)} — one group per ref, "
                         f"or a push to one branch waits on another's run")
                seen.setdefault(value, (what, ref))
        publish_summary = (f"; only {rel}'s schedule ({', '.join(crons) or '?'}) and dispatch publish, never a HEAD "
                           f"that has its snapshot, in a concurrency group apart from {rel_of(CHECKS)}'s")
    except (ValueError, KeyError) as e:
        fail(f"a caller's concurrency group cannot be evaluated here: {e}")

# ---- 19. the apps' packages: staged and signed as the snapshot's, released by app-release.yml alone ---------------------
# ADR 0139 decisions 7, 10 and 12, ADR 0165 decisions 4 and 5. What `apps-stage` pushes (assertion 3) is what a snapshot
# names and signs and an app release promotes: the packages src/mobile/families.json names, at the versions checks.yml's
# version job counts. `app-release.yml` is the app release identity (scripts/app_release.py states it), so what it may do
# is held job by job, as release.yml's is by assertion 14, and release.yml touches no app package. ORAS is one pin
# everywhere, checked by its SHA-256 before a job runs it. Each package signer — the MSIX's PFX and its password, the
# APK's keystore, alias and passwords, the Mac's Developer ID certificate and its password — is the secret of an
# environment of its own (`msix-signing`, `android-signing`, `apple-signing`), which one job alone names (`msix-sign`,
# `apk-sign`, `dmg-sign`), for its own family alone (SIGNERS).
apps_summary = ""
import app_family  # noqa: E402 - the families and their packages
import app_release  # noqa: E402 - the identity an app's release is signed with
ORAS_PIN = ("ORAS_VERSION", "ORAS_SHA256")
# Per signing job: its environment, when it runs, its runner, the one step that signs, the secrets that step alone
# receives, and a pattern no other place of any workflow may name them by.
SIGNERS = {
    "msix-sign": {"environment": "msix-signing", "if": "needs.check.outputs.msix == 'true'", "runs-on": "windows-",
                  "why": "signtool signs on Windows", "step": "scripts/msix_sign.py sign",
                  "secrets": {"MSIX_PFX_BASE64", "MSIX_PFX_PASSWORD"}, "names": r"MSIX_PFX"},
    "dmg-sign": {"environment": "apple-signing", "if": "needs.check.outputs.dmg == 'true'", "runs-on": "macos-",
                 "why": "codesign signs on macOS", "step": "scripts/dmg_sign.py sign",
                 "secrets": {"APPLE_DEVELOPER_ID_P12_BASE64", "APPLE_DEVELOPER_ID_P12_PASSWORD",
                             "APPLE_DEVELOPER_ID_PROFILE_BASE64", "APPLE_NOTARY_KEY_P8",
                             "APPLE_NOTARY_KEY_ID", "APPLE_NOTARY_ISSUER_ID"},
                 "names": r"APPLE_DEVELOPER_ID|VEYQ_APPLE_P|APPLE_NOTARY|VEYQ_NOTARY"},
    "apk-sign": {"environment": "android-signing", "if": "needs.check.outputs.apk == 'true'", "runs-on": "ubuntu-",
                 "why": "the Android SDK's build tools sign on Linux", "step": "scripts/apk_sign.py sign",
                 "secrets": {"ANDROID_KEYSTORE_BASE64", "ANDROID_KEYSTORE_PASSWORD", "ANDROID_KEY_ALIAS",
                             "ANDROID_KEY_PASSWORD"}, "names": r"ANDROID_KEY|VEYQ_APK_KEY"},
}
SIGNING_ACTIONS = {"actions/checkout", "actions/download-artifact", "actions/upload-artifact"}
APP_RELEASE_FILE = ROOT / APP_RELEASE_WORKFLOW
app_doc = (yaml.safe_load(APP_RELEASE_FILE.read_text()) or {}) if APP_RELEASE_FILE.is_file() else {}
app_jobs = app_doc.get("jobs") or {}
families_doc = json.loads((ROOT / app_family.FILE).read_text(encoding="utf-8"))
app_platforms = app_family.platforms(families_doc)


def run_of(doc: dict, job: str) -> str:
    return "\n".join(str(s.get("run") or "") for s in job_steps(doc, job)).replace("\\\n", " ")


# Staged by what the version job counted: `apps-stage` checks out nothing, so the list reaches it as that job's output.
version_outputs = ((checks_doc.get("jobs") or {}).get(VERSION_JOB) or {}).get("outputs") or {}
counted_by = re.fullmatch(r"\$\{\{ steps\.([\w-]+)\.outputs\.apps \}\}", str(version_outputs.get("apps") or ""))
counting = step_by_id(checks_doc, VERSION_JOB, counted_by.group(1)) if counted_by else None
if not counting or "python3 scripts/app_family.py stage" not in str(counting.get("run") or ""):
    fail(f"{rel_of(CHECKS)}: `{VERSION_JOB}`'s output `apps` is not what `scripts/app_family.py stage` printed — the "
         f"packages would be staged under versions nobody counted (ADR 0165 decision 3)")
stagers = [s for s in job_steps(checks_doc, APPS_STAGE_JOB) if "oras push" in str(s.get("run") or "")]
if len(stagers) != 1 or (stagers[0].get("env") or {}).get("PACKAGES") != f"${{{{ needs.{VERSION_JOB}.outputs.apps }}}}" \
        or 'done <<< "$PACKAGES"' not in str(stagers[0].get("run")) \
        or '"$found" != "$wanted"' not in str(stagers[0].get("run")):
    fail(f"{rel_of(CHECKS)}: `{APPS_STAGE_JOB}` does not stage exactly the packages `{VERSION_JOB}` counted (its env "
         f"`PACKAGES`, read into the wanted list the found files must equal)")
snapshot_runs = run_of(publish_doc, PUBLISH_JOB)
for command in ("scripts/snapshot.py staged", "scripts/snapshot.py check-unpublished"):
    line = next((l for l in snapshot_runs.splitlines() if command in l), "")
    if "--apps " not in line:
        fail(f"{rel_of(WORKFLOW)}: `{PUBLISH_JOB}` runs `{command}` without `--apps` — the app packages would be named "
             f"without their staging checked, or over a name another run took")
snapshot_apps = [s for s in job_steps(publish_doc, PUBLISH_JOB) if "veyq-apps" in str(s.get("run") or "")]
apps_run = "\n".join(str(s.get("run") or "") for s in snapshot_apps)
if not (re.search(r'\boras\s+tag\s+"\$\{REGISTRY\}/veyq-apps@\$\{digest\}"\s+"\$\{VERSION\}-SNAPSHOT-\$\{platform\}"\s+'
                  r'"sha-\$\{COMMIT\}-\$\{platform\}"', apps_run)
        and re.search(r'\bcosign\s+sign\s+--yes\s+"\$\{REGISTRY\}/veyq-apps@\$\{digest\}"', apps_run)
        and "app-digests" in apps_run):
    fail(f"{rel_of(WORKFLOW)}: `{PUBLISH_JOB}` does not name each staged app package `<version>-SNAPSHOT-<platform>` "
         f"and `sha-<commit>-<platform>` by the digest `apps-stage` kept, and sign it by that digest")
if "--image veyq-apps" not in run_of(publish_doc, RETENTION_JOB):
    fail(f"{rel_of(WORKFLOW)}: `{RETENTION_JOB}` does not cover `veyq-apps` — its staging packages would pile up")

# The server's release knows no app: an app's line is its own (ADR 0165 decision 4).
if re.search(r"veyq-apps|\boras\b|\.msix\b|\.flatpak\b", (ROOT / RELEASE_WORKFLOW).read_text() if (ROOT / RELEASE_WORKFLOW).is_file() else ""):
    fail(f"{RELEASE_WORKFLOW} names an app package or ORAS — the apps are released by {APP_RELEASE_WORKFLOW} alone, under "
         f"their own version and identity (ADR 0165 decision 4)")

# The app release: started by hand for one family that has packages, each job holding only what it writes.
APP_RELEASE_JOBS = {
    "check": {"contents": "write", "packages": "read"},
    "pull": {"packages": "read"},
    **{job: {"contents": "read"} for job in SIGNERS},
    "sign": {"contents": "read", "packages": "write", "id-token": "write"},
    "publish": {"contents": "write"},
    "cask": {"contents": "read"},
    "refused": {"contents": "write"},
}
CASK_JOB, CASK_ENVIRONMENT, CASK_SECRET = "cask", "homebrew-tap", "HOMEBREW_TAP_TOKEN"
if app_release.WORKFLOW != APP_RELEASE_WORKFLOW:
    fail(f"scripts/app_release.py's WORKFLOW is `{app_release.WORKFLOW}`, not `{APP_RELEASE_WORKFLOW}` — the identity it "
         f"states names a file that does not sign")
app_triggers = app_doc.get("on", app_doc.get(True)) or {}
app_inputs = ((app_triggers.get("workflow_dispatch") or {}) if isinstance(app_triggers, dict) else {}).get("inputs") or {}
releasable = sorted(f for f, entry in families_doc["families"].items() if entry["packages"])
if set(app_triggers) != {"workflow_dispatch"} or set(app_inputs) != {"family"} \
        or app_inputs["family"].get("type") != "choice" or app_inputs["family"].get("required") is not True \
        or sorted(app_inputs["family"].get("options") or []) != releasable:
    fail(f"{APP_RELEASE_WORKFLOW} is not started by `workflow_dispatch` alone with the one required choice `family` of "
         f"{releasable}, the families with a package ({app_family.FILE}) — it takes {sorted(map(str, app_triggers))}, {app_inputs}")
app_concurrency = app_doc.get("concurrency") or {}
if app_concurrency != {"group": "veyq-app-release-${{ inputs.family }}", "cancel-in-progress": False}:
    fail(f"{APP_RELEASE_WORKFLOW}'s concurrency is {app_concurrency} — one group per family, never cancelled: in a group "
         f"shared with another line a third run would cancel the waiting one")
if app_doc.get("permissions") != {}:
    fail(f"{APP_RELEASE_WORKFLOW} grants {app_doc.get('permissions')} to every job — `permissions: {{}}`, each job its own")
if {n: (j or {}).get("permissions") for n, j in app_jobs.items()} != APP_RELEASE_JOBS:
    fail(f"{APP_RELEASE_WORKFLOW}'s jobs hold { {n: (j or {}).get('permissions') for n, j in app_jobs.items()} }, not exactly "
         f"{APP_RELEASE_JOBS} — each job holds only what it writes")


def app_needs(job: str) -> set[str]:
    raw = (app_jobs.get(job) or {}).get("needs") or []
    return {raw} if isinstance(raw, str) else {str(n) for n in raw}


for job, needed in (("pull", {"check"}), *((signer, {"check", "pull"}) for signer in SIGNERS),
                    ("sign", {"check", "pull", *SIGNERS}), ("publish", {"check", "sign"}),
                    (CASK_JOB, {"check", "publish"}), ("refused", {"check", "pull", *SIGNERS, "sign", "publish"})):
    if app_needs(job) != needed:
        fail(f"{APP_RELEASE_WORKFLOW}: job `{job}` needs {sorted(app_needs(job))}, not {sorted(needed)} — the order is "
             f"check, pull, the packages signed, sign, publish; `refused` reads every one")
app_refused_if = " ".join(str((app_jobs.get("refused") or {}).get("if") or "").split())
if "needs.publish.outputs.published != 'true'" not in app_refused_if or any(
        f"needs.{job}.result == 'failure'" not in app_refused_if for job in APP_RELEASE_JOBS if job not in ("refused", CASK_JOB)):
    fail(f"{APP_RELEASE_WORKFLOW}: `refused` runs on `{app_refused_if}` — after any job before publication failed, and never "
         f"after it")
app_text = APP_RELEASE_FILE.read_text() if APP_RELEASE_FILE.is_file() else ""
if "@refs/heads" in app_text or "@refs/tags" in app_text:
    fail(f"{APP_RELEASE_WORKFLOW} states a certificate identity of its own — scripts/app_release.py states it")
if "scripts/app_release.py check" not in run_of(app_doc, "check"):
    fail(f"{APP_RELEASE_WORKFLOW}: `check` does not run `scripts/app_release.py check` — nothing decides the release")
for job in app_jobs:
    steps = job_steps(app_doc, job)
    for s in steps:
        run = str(s.get("run") or "")
        if str(s.get("uses") or "").startswith("docker/build-push-action") or BUILD_RUN.search(run):
            fail(f"{APP_RELEASE_WORKFLOW}: job `{job}`, step `{s.get('name')}` builds — an app release is the tested bytes")
        if job not in ("publish", "refused") and (
                RELEASE_WRITE.search(run) or (GIT_PUSH.search(run) and job != CASK_JOB)):
            fail(f"{APP_RELEASE_WORKFLOW}: job `{job}`, step `{s.get('name')}` writes to the repository or a GitHub Release — "
                 f"only `publish` (and `refused`, taking the tag back) does")
        if re.search(r"refs/tags/v|\bmake_latest=(?!false\b)", run):
            fail(f"{APP_RELEASE_WORKFLOW}: job `{job}`, step `{s.get('name')}` sets a `v…` tag or GitHub's latest release — "
                 f"both are the server's alone: an install of `veyqctl` reads them (ADR 0165 decision 4)")
        pushed = re.search(r"\boras\s+(?:push|attach|cp|copy|manifest\s+push|blob\s+push|manifest\s+delete)\b", run)
        if pushed or (re.search(r"\boras\s+tag\b", run) and job != "sign"):
            fail(f"{APP_RELEASE_WORKFLOW}: job `{job}`, step `{s.get('name')}` writes with ORAS — a release only names what "
                 f"the snapshot holds (`oras tag`, in `sign`)")
    installs = [i for i, s in enumerate(steps) if str(s.get("uses") or "").startswith(COSIGN_INSTALLER)]
    cosigns = [i for i, s in enumerate(steps) if COSIGN_RUN.search(str(s.get("run") or "").replace("\\\n", " "))
               or "app_release.py check" in str(s.get("run") or "")]
    if cosigns and (not installs or min(installs) > min(cosigns)):
        fail(f"{APP_RELEASE_WORKFLOW}: job `{job}` runs cosign before installing the pinned one")
    for i in installs:
        if str((steps[i].get("with") or {}).get("cosign-release")) != signing_cosign:
            fail(f"{APP_RELEASE_WORKFLOW}: job `{job}` installs cosign {(steps[i].get('with') or {}).get('cosign-release')}, "
                 f"`{rel_of(WORKFLOW)}` signs with {signing_cosign} — one cosign signs veyq (inbox #474)")
# The manifest before any name, every file signed after it; publication last, beside nothing that writes after.
sign_at = {k: [i for i, s in enumerate(job_steps(app_doc, "sign")) if re.search(p, str(s.get("run") or ""))] for k, p in (
    ("manifest", r"scripts/app_release\.py manifest\b"), ("name", r"\boras\s+tag\b"), ("blobs", r"\bcosign\s+sign-blob\b"))}
if any(len(v) != 1 for v in sign_at.values()) or not sign_at["manifest"] < sign_at["name"] < sign_at["blobs"] \
        or "for name in manifest.json $(jq -r '.files | keys[]' manifest.json)" not in run_of(app_doc, "sign"):
    fail(f"{APP_RELEASE_WORKFLOW}: `sign` does not write the manifest, then name the packages, then sign the manifest and "
         f"every file it lists, once each ({sign_at})")
app_at = {k: [i for i, s in enumerate(job_steps(app_doc, "publish")) if re.search(p, str(s.get("run") or "").replace("\\\n", " "))]
          for k, p in (("verify", r"scripts/app_release\.py identity\b[\s\S]*\bcosign\s+verify-blob\b"),
                       ("tag", r"--raw-field \"ref=refs/tags/\$\{TAG\}\""), ("upload", r"\bgh\s+release\s+upload\b"),
                       ("publish", r"-F\s+draft=false\b[\s\S]*make_latest=false\b"))}
app_order = [app_at[k] for k in ("verify", "tag", "upload", "publish")]
if any(len(v) != 1 for v in app_order) or app_order != sorted(app_order) \
        or app_at["publish"][0] != len(job_steps(app_doc, "publish")) - 1:
    fail(f"{APP_RELEASE_WORKFLOW}: `publish` does not verify the files under the app release identity, set the tag, attach "
         f"the files and publish with `make_latest=false`, once each, in that order and publication last ({app_at})")

# The cask (ADR 0166 decision 7): after publication and for a DMG alone, into the tap and nothing else; its token in the
# one step that pushes, and in no other job of any workflow.
cask_job = app_jobs.get(CASK_JOB) or {}
cask_if = str(cask_job.get("if") or "")
cask_pushes = [s for s in job_steps(app_doc, CASK_JOB) if CASK_SECRET in yaml.safe_dump(s)]
if "needs.publish.outputs.published == 'true'" not in cask_if or "needs.check.outputs.dmg == 'true'" not in cask_if \
        or cask_job.get("environment") != CASK_ENVIRONMENT or len(cask_pushes) != 1 \
        or 'cd "${RUNNER_TEMP}/tap"' not in str(cask_pushes[0].get("run")) \
        or "scripts/homebrew_cask.py" not in run_of(app_doc, CASK_JOB):
    fail(f"{APP_RELEASE_WORKFLOW}: `{CASK_JOB}` does not write the released Mac app's cask with `scripts/homebrew_cask.py` "
         f"after publication, in the environment `{CASK_ENVIRONMENT}`, its `{CASK_SECRET}` in the one step that pushes the tap")
for path in sorted(WORKFLOW.parent.glob("*.y*ml")):
    for name, job in ((yaml.safe_load(path.read_text()) or {}).get("jobs") or {}).items():
        if (path, name) != (APP_RELEASE_FILE, CASK_JOB) and re.search(rf"{CASK_SECRET}|\b{CASK_ENVIRONMENT}\b", yaml.safe_dump(job)):
            fail(f"{rel_of(path)}: job `{name}` names `{CASK_ENVIRONMENT}` or its token — they are `{CASK_JOB}`'s alone")

# ORAS: one pin, verified before it runs.
pins: dict[str, tuple] = {}
TESTFLIGHT = ROOT / ".github/workflows/testflight.yml"
store_doc = (yaml.safe_load(TESTFLIGHT.read_text()) or {}) if TESTFLIGHT.is_file() else {}
for path, doc in ((CHECKS, checks_doc), (WORKFLOW, publish_doc), (APP_RELEASE_FILE, app_doc), (TESTFLIGHT, store_doc)):
    for job_name, job in (doc.get("jobs") or {}).items():
        if not isinstance(job, dict):
            continue
        steps = [s for s in job.get("steps") or [] if isinstance(s, dict)]
        runs_oras = [i for i, s in enumerate(steps) if re.search(r"\boras\s+\w", str(s.get("run") or "").replace(
            '"${RUNNER_TEMP}/oras/oras"', "oras"))]
        if not runs_oras:
            continue
        envs = [job.get("env") or {}] + [s.get("env") or {} for s in steps] + [doc.get("env") or {}]
        pin = next(((e.get(ORAS_PIN[0]), e.get(ORAS_PIN[1])) for e in envs if ORAS_PIN[0] in e), (None, None))
        pins[f"{rel_of(path)}:{job_name}"] = pin
        installs = [i for i, s in enumerate(steps) if "${ORAS_SHA256}" in str(s.get("run") or "")
                    and re.search(r"sha256sum\s+(?:-c|--check)", str(s.get("run") or ""))]
        if not installs or min(installs) > min(runs_oras):
            fail(f"{rel_of(path)}: job `{job_name}` runs ORAS before installing the pinned tarball checked against "
                 f"`ORAS_SHA256`")
if len(set(pins.values())) != 1 or None in next(iter(pins.values()), (None,)):
    fail(f"the ORAS pin differs, or a job that runs it states none: {pins} — one ORAS stages, names and releases the "
         f"app packages (ADR 0139 decision 10), each copy checked against the same SHA-256")
# The package signers: each one environment, one job, for its family alone, its secrets in that job's signing step's env
# only — and that step's run names no secret, so a command line never carries one.
signing_steps: list[dict] = []
for signer, rule in SIGNERS.items():
    sign_job = app_jobs.get(signer) or {}
    if str(sign_job.get("if") or "") != rule["if"]:
        fail(f"{APP_RELEASE_WORKFLOW}: `{signer}` runs on `{sign_job.get('if')}` — only a release that carries its package "
             f"(`{rule['if']}`) touches the signer's environment")
    if not str(sign_job.get("runs-on") or "").startswith(rule["runs-on"]):
        fail(f"{APP_RELEASE_WORKFLOW}: `{signer}` runs on `{sign_job.get('runs-on')}` — {rule['why']}")
    sign_steps = [s for s in sign_job.get("steps") or [] if isinstance(s, dict)]
    for s in sign_steps:
        uses = str(s.get("uses") or "").split("@", 1)[0]
        if uses and uses not in SIGNING_ACTIONS:
            fail(f"{APP_RELEASE_WORKFLOW}: `{signer}` uses `{uses}` — the job that holds the signing key runs no action but "
                 f"{sorted(SIGNING_ACTIONS)}")
    steps_here = [s for s in sign_steps if rule["step"] in str(s.get("run") or "")]
    secret_env = {k for s in steps_here for k, v in (s.get("env") or {}).items() if "secrets." in str(v)}
    used = {m for s in steps_here for v in (s.get("env") or {}).values() for m in re.findall(r"secrets\.(\w+)", str(v))}
    if len(steps_here) != 1 or used != rule["secrets"] or len(secret_env) != len(rule["secrets"]):
        fail(f"{APP_RELEASE_WORKFLOW}: `{signer}` does not sign in one step running `{rule['step']}` that receives exactly "
             f"{sorted(rule['secrets'])} through its env (it receives {sorted(used)})")
    signing_steps += steps_here
environments = {rule["environment"]: signer for signer, rule in SIGNERS.items()}
for path in sorted(WORKFLOW.parent.glob("*.y*ml")):
    # the very document whose signing steps are exempt below, so that exemption is by identity
    doc = app_doc if path == APP_RELEASE_FILE else yaml.safe_load(path.read_text()) or {}
    for name, job in (doc.get("jobs") or {}).items():
        env_name = (job or {}).get("environment")
        env_name = env_name.get("name") if isinstance(env_name, dict) else env_name
        is_signer = path == APP_RELEASE_FILE and name in SIGNERS
        owner = environments.get(env_name)
        if (is_signer and SIGNERS[name]["environment"] != env_name) or (owner and not (is_signer and owner == name)) or (
                env_name and not is_signer and path in (APP_RELEASE_FILE, ROOT / RELEASE_WORKFLOW)
                and (path, name) != (APP_RELEASE_FILE, CASK_JOB)):
            fail(f"{rel_of(path)}: job `{name}` names the environment `{env_name}` — each signer's environment "
                 f"({', '.join(f'`{e}` of `{j}`' for e, j in environments.items())}) is `{APP_RELEASE_WORKFLOW}`'s "
                 f"signing job's alone, and no other job of a release names one")
        steps = [s for s in (job or {}).get("steps") or [] if isinstance(s, dict)]
        for s in steps:
            if "${{ secrets." in str(s.get("run") or ""):
                fail(f"{rel_of(path)}: job `{name}`, step `{s.get('name')}` puts a secret on its command line")
        # the job as a whole — its env, its `with:`s, every step — but its own signing step
        rest = {**(job or {}), "steps": [s for s in steps if not any(s is signing for signing in signing_steps)]}
        dumped = yaml.safe_dump(rest)
        for signer, rule in SIGNERS.items():
            if re.search(rule["names"], dumped):
                fail(f"{rel_of(path)}: job `{name}` names {signer}'s secrets outside `{signer}`'s signing step — only "
                     f"that step receives them")
# TestFlight (ADR 0164 decision 6): started by hand, building and publishing nothing, the App Store's secrets in the two
# steps of its one job that sign and upload, and nowhere else in any workflow.
STORE_STEPS = {
    "scripts/ipa_sign.py sign": {"APP_STORE_P12_BASE64", "APP_STORE_P12_PASSWORD", "APP_STORE_PROFILE_APP_BASE64",
                                 "APP_STORE_PROFILE_SHARE_BASE64"},
    "scripts/ipa_sign.py upload": {"APP_STORE_KEY_P8", "APP_STORE_KEY_ID", "APP_STORE_ISSUER_ID"},
}
STORE_JOBS = {"check": {"contents": "read", "packages": "read"}, "pull": {"packages": "read"}, "upload": {"contents": "read"}}
store_jobs = store_doc.get("jobs") or {}
if set(store_doc.get("on", store_doc.get(True)) or {}) != {"workflow_dispatch"} or store_doc.get("permissions") != {} \
        or {n: (j or {}).get("permissions") for n, j in store_jobs.items()} != STORE_JOBS:
    fail(f"{rel_of(TESTFLIGHT)} is not started by `workflow_dispatch` alone with `permissions: {{}}` and exactly the jobs "
         f"{STORE_JOBS} — it signs what a snapshot holds and writes nothing here")
if "scripts/testflight.py check" not in run_of(store_doc, "check") or BUILD_RUN.search(
        "\n".join(run_of(store_doc, job) for job in store_jobs)):
    fail(f"{rel_of(TESTFLIGHT)} does not take the package `scripts/testflight.py check` decides, or builds one")
for s in job_steps(store_doc, "check"):
    if str(s.get("uses") or "").startswith(COSIGN_INSTALLER) and (s.get("with") or {}).get("cosign-release") != signing_cosign:
        fail(f"{rel_of(TESTFLIGHT)} verifies with cosign {(s.get('with') or {}).get('cosign-release')}, not {signing_cosign}")
store_secret_steps = [s for s in job_steps(store_doc, "upload") if any(c in str(s.get("run") or "") for c in STORE_STEPS)]
for command, secrets in STORE_STEPS.items():
    got = [set(re.findall(r"secrets\.(\w+)", yaml.safe_dump(s.get("env") or {}))) for s in store_secret_steps
           if command in str(s.get("run") or "")]
    if got != [secrets]:
        fail(f"{rel_of(TESTFLIGHT)}: `upload` does not run `{command}` in one step that receives exactly {sorted(secrets)} "
             f"through its env (it receives {got})")
for s in job_steps(store_doc, "upload"):
    if (uses := str(s.get("uses") or "").split("@", 1)[0]) and uses not in SIGNING_ACTIONS:
        fail(f"{rel_of(TESTFLIGHT)}: `upload` uses `{uses}` — the job that holds the signing key runs no action but "
             f"{sorted(SIGNING_ACTIONS)}")
for path in sorted(WORKFLOW.parent.glob("*.y*ml")):
    doc = store_doc if path == TESTFLIGHT else yaml.safe_load(path.read_text()) or {}
    for name, job in (doc.get("jobs") or {}).items():
        here = path == TESTFLIGHT and name == "upload"
        env_name = (job or {}).get("environment")
        env_name = env_name.get("name") if isinstance(env_name, dict) else env_name
        rest = {**(job or {}), "steps": [s for s in (job or {}).get("steps") or [] if not any(s is k for k in store_secret_steps)]}
        if (env_name == "app-store") != here or re.search(r"APP_STORE_|VEYQ_STORE_|VEYQ_ASC_", yaml.safe_dump(rest)):
            fail(f"{rel_of(path)}: job `{name}` names the environment `app-store` or its secrets — only "
                 f"{rel_of(TESTFLIGHT)}'s `upload` runs in it, and only its signing and upload steps receive them")
# The page a person checks a package by pins the very identity that signs it, and never the server's.
APP_PAGE = ROOT / "site/src/content/docs/security/verify-it-yourself.md"
if upstream is not None:
    stated = app_release.identity(f"{upstream.group(1)}/{upstream.group(2)}")
    if stated not in (APP_PAGE.read_text(encoding="utf-8") if APP_PAGE.is_file() else ""):
        fail(f"{rel_of(APP_PAGE)} does not give `{stated}`, the identity scripts/app_release.py states, as a package's "
             f"`--certificate-identity-regexp`")
signer_paths = ", ".join(f"`{job}` through `{rule['environment']}`" for job, rule in SIGNERS.items())
apps_summary = (f"; the app packages ({', '.join(app_platforms)}) are staged at their family's version, signed by digest "
                f"and released by {APP_RELEASE_WORKFLOW} alone ({', '.join(releasable)}), one ORAS pin "
                f"({next(iter(pins.values()), ('?',))[0]}) checked by its hash, and each package's signer reaches its job alone "
                f"({signer_paths})")

if not written_tags and not errors:
    # A guard that checked nothing and a guard whose subject is sound report the same green.
    fail(
        f"no literal veyq image tag found anywhere under {'/, '.join(map(repo_layout.rel, TAG_SCAN_DIRS))}/ or "
        f"{RUN_PAGES.relative_to(ROOT)}/ — this half of the guard "
        f"checked NOTHING and would report green either way"
    )

if errors:
    print("RELEASE IDENTITY VALIDATION FAILED:")
    for e in errors:
        print("  -", e)
    sys.exit(1)

print(
    f"release identity OK: VERSION {version_value} is the major, the minor is counted offline from the history "
    f"({len(publishing_branches)} publishing branch(es), a shallow checkout refused, a pull request and a local run "
    f"publishing nothing), every write waits for `{PUBLISHES}`, the stamp is declared by the {stamped_targets} published "
    f"target stage(s) and no other, which label their version and revision from it with no build step overriding a "
    f"label, a snapshot refuses to replace one, is signed by the pinned cosign {signing_cosign or '?'} and attested per "
    f"lane and architecture, gets its `snapshot-` tag from a job holding `contents: write` alone and, of GitHub Releases, only a draft from `release-draft`, "
    f"the snapshot waits on every one of the "
    f"{len(stage_jobs) if workflow_doc else 0} stages as green, the producer carries "
    f"the {len(recipe_assets)} recipe file(s) the derivation names ({', '.join(recipe_assets)}), {written_tags} written-down image "
    f"tag(s) name a shape the pipeline emits, and the production stack names its own project "
    f"(`name: {prod_project}`) with nothing in durable state instructing the flag it replaced{verify_summary}"
    f"{release_summary}{archive_summary}{pip_summary}{publish_summary}{apps_summary}"
)
