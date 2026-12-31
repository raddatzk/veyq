# infra — local dev stack

The deployment lives here by target ([ADR 0106](../docs/decisions/0106-deployment-under-infra-tests-under-tests.md)):
[`docker/`](docker/) holds what Compose runs — the dev stack's `docker-compose.yml` this file is about, the production
recipe `docker-compose.prod.yml` and what both read beside them; [`kubernetes/`](kubernetes/) holds the Helm chart
(`infra/kubernetes/charts/veyq/`). An instance's local `.env` sits beside the compose file, in `infra/docker/`. The
images' Dockerfiles are not here: each lives beside the code it ships (`src/backend/`, `src/admin-web/`, `src/tools/`
for the `veyq-tools` image only the chart runs), built from the repo root.

## The launcher: `./gradlew <surface>:<verb>`

The repo root is a Gradle build whose only job is to **trigger** what this file and the surfaces' own docs
describe — the compose lines below, the package scripts, the backend's own `./gradlew` — from a terminal or from
IntelliJ's Gradle tool window (link the root `settings.gradle.kts` as a Gradle project beside `src/backend/`, which
stays its own). It replaces the IntelliJ run configurations `.run/` used to carry. It is not an orchestrator: it
holds no surface's build, and no task aggregates their checks — each still proves itself with its own
`pnpm run check` / `./gradlew check` (the tasks live in `launcher/<surface>/build.gradle.kts`; no task is named
`check`, `test` or `clean`, so a bare `./gradlew check` aggregates nothing).

| Task | Runs |
|---|---|
| `infra:up` · `infra:down` · `infra:wipe` | the compose lines below with `--profile s3 --profile mail` (`up -d`, then waiting on MariaDB's healthcheck) · `down` · `down -v` — **wipe deletes the dev database and every blob** |
| `infra:lan` | `scripts/lan_tunnel.py`, in the foreground until Ctrl+C: LAN mode's door opened to the home network (only with `veyq.lanHost`, § [LAN mode](#lan-mode-a-real-device-on-the-home-network)) |
| `web:bootstrap` | `pnpm install` in `src/web/` — the workspace install — then `pnpm run generate:api`, which regenerates web's API client (the install's `prepare` does so only when the install changed something) |
| `admin:bootstrap` | `pnpm install` in `src/admin-web/` — the same workspace install — then `pnpm run generate:api` for admin-web's API client |
| `site:bootstrap` | `pnpm install` in `site/` (outside the workspace) |
| `backend:run` · `web:run` · `admin:run` · `site:run` | `quarkusDev` · Vite on 8081 · Vite on 5174 · Astro on 4321 |
| `backend:seed` | `pnpm run bootstrap:user` in `src/web/` ([§ Seeding](#seeding-the-local-dev-principal)) |
| `backend:build` · `web:build` · `admin:build` · `site:build` | `quarkusBuild` (no tests) · `pnpm run build` in each |
| `backend:image` · `admin:image` | `docker build` of `src/backend/Dockerfile` (the app image, web's SPA baked in) · of `src/admin-web/Dockerfile`, context the repo root as CI builds them; both tagged `local`, a tag no publish emits, so it is never one to deploy |
| `linux:build` · `linux:run` · `linux:coreTest` · `linux:bridge` | the Linux app's `src/mobile/linux/run.py` verbs `build` · `run` · `test` · `bridge` ([`src/mobile/CLAUDE.md`](../src/mobile/CLAUDE.md) § Prove your work): the Kotlin cross-compiled by `src/mobile/`'s own Gradle wrapper, cargo and the app in its Fedora 44 image (Docker); `run` serves the app under Broadway at `http://127.0.0.1:8095` |
| `windows:build` · `windows:run` · `windows:coreTest` · `windows:bridge` | the Windows app's `src/mobile/windows/run.py` verbs `build` · `run` · `test` · `bridge` (the same § Prove your work): the Kotlin cross-compiled here, the rest on a Windows host over ssh (`VEYQ_WINDOWS_SSH`, set in the developer's own environment, no default); `run` starts the app in that host's logged-on session and holds the tunnel to the dev backend until it is stopped. `run.py drive` and `register` have no task |

A cold start is `infra:up` → `backend:run` → `web:run` (and `admin:run` for first-run setup) → `backend:seed`, then
browse `veyq.localhost:8081`. `backend:run` does not start the infra on its own: a backend restart should not touch
compose. Its hot reload reaches every module of the backend (ADR 0079): a change under `src/backend/core`,
`src/backend/apps/memories` or `src/backend/apps/depot` is recompiled and restarts the app on the next HTTP request — measured
2026-10-20 through this launcher from a worktree, one source edit per module, each answered by Quarkus' "Restarting
quarkus due to changes in …" naming that module's classes. A verb without a surface selects every surface's — `./gradlew bootstrap`, `./gradlew build`; a bare
`./gradlew run` selects all five `run`s, which run one after another and so block on the first unless `--parallel`
is given (`backend:run web:run --parallel` ran both, measured). So **a bare `./gradlew build` also builds the Linux
and the Windows app: it starts Docker and cargo, and reaches the Windows host over ssh** beside the other surfaces'
builds (`./gradlew -q build --dry-run` lists `:admin:build`, `:backend:build`, `:linux:build`, `:site:build`, `:web:build`
and `:windows:build`, measured 2026-11-11) — the owner's decision of 2026-11-10 for Linux, which Windows' build
follows, not a caveat; one surface's build is `<surface>:build`. A new surface's verbs are named against
the rule above, not after its own script's: `run.py test` is `linux:coreTest`, since no task is named `test`.

`./gradlew tasks --all --group veyq` lists every task with its description; without `--all`, Gradle folds the
same verb across projects into one row (`run`, `build`, … with one surface's description), so it is no task list.
A task finds `pnpm`, `node` and `docker` in `veyq.toolPath` (`local.properties` or `-P`, a PATH-style list), then the
Gradle daemon's `PATH`, then `/opt/homebrew/bin` and `/usr/local/bin`, and hands the process that list as its `PATH`: a
daemon IntelliJ starts has only macOS' minimal `PATH`, not the shell environment IntelliJ loads (`settings.gradle.kts`
says why). A command found nowhere fails naming the list it searched. IntelliJ's project-interpreter setting, which the
run configurations used, no longer applies.

**A fresh checkout** needs one install before anything else: `web:bootstrap` or `admin:bootstrap` — either installs the
whole workspace (one lockfile, one root `node_modules`) and generates its own client; the other generates the second.

**`infra:*` always runs the main checkout's compose file**, also from a worktree. The containers are named
(`veyq-mariadb`, …) and the file declares its project (`name: infra`), so a worktree's copy is the same project
with other mount sources, and `up` would recreate the running containers onto the worktree's files (measured with
`--dry-run`: `veyq-garage` and `veyq-traefik` *Recreate*). One machine, one dev infra.

**A second instance from a worktree** moves its ports in an untracked `local.properties` at the worktree's root
(or `-P…` per call, which wins): `veyq.webPort`, `veyq.adminPort`, `veyq.sitePort`, `veyq.backendPort`,
`veyq.backendAdminPort`, `veyq.debugPort`. An absent property sets nothing — every surface keeps its own default —
and a given one sets everything derived from it: `veyq.webPort` also moves the store endpoint `backend:run` signs
presigned URLs for (`http://veyq.localhost:<webPort>`), `veyq.backendPort` / `veyq.backendAdminPort` also move
web's and admin-web's proxy targets and `backend:seed`'s bases. Ports do not separate the data: both instances run
on the one dev database and bucket, so a branch's schema meets the other checkout's backend (inbox #456).

**A real device on the home network** takes `veyq.lanHost` (and `veyq.lanPort`, default 18081) the same way:
`infra:up` then adds the `lan` profile's door, `backend:run` signs presigned URLs for it, and `infra:lan` opens it
to the network until Ctrl+C — § [LAN mode](#lan-mode-a-real-device-on-the-home-network).

**A database and a store of its own** take a stack of their own: a copy of `docker/docker-compose.yml` kept outside
the repository, with `mariadb` and `garage` only, other `container_name`s, volumes and host ports (beside it a copy of
`garage.toml`), started as its own project (`docker compose -p <name> -f <copy> up -d`, removed with `down -v`); the
owner's stack is untouched. The backend then takes `QUARKUS_DATASOURCE_JDBC_URL` (e.g.
`jdbc:mariadb://localhost:13306/veyq`), `VEYQ_BUNDLED_STORE_ENDPOINT` and `VEYQ_BUNDLED_STORE_ADMIN_ENDPOINT` (the
copy's S3 and admin ports) besides the ports above, and web's Vite `VEYQ_STORE_TARGET` (the copy's S3 port). Its first
start sets the bucket up, as on the shared stack; seed it with `bootstrap:user` against the moved bases.

## Compose profiles

Docker Compose for the local dev dependencies. Four profiles:

- **default** — `mariadb`: the persistent dev database (prod-parity for `quarkusDev`). The test suites use
  in-memory H2 and need none of this.
- **`s3`** (opt-in) — `garage` + `traefik`: the bundled object store for **media blobs**
  ([ADR 0013](../docs/decisions/0013-blob-storage-presigned-direct-to-store.md), cr-0028 / cr-0029).
- **`mail`** — `mailpit`: a throwaway test mailbox for the per-tenant SMTP send path
  ([ADR 0048](../docs/decisions/0048-provider-neutral-smtp-mail-transport.md)). Opt-in for a hand dev loop, but
  **`scripts/run_web_e2e.py` always brings it up**: a member invite travels by mail only
  ([ADR 0055](../docs/decisions/0055-mail-is-a-precondition-not-a-capability.md) §2), so every web e2e suite
  reads this mailbox.
- **`lan`** (opt-in, the launcher's `veyq.lanHost`) — `traefik-lan`: the narrowed door a real device on the home
  network reaches through `scripts/lan_tunnel.py`, § [LAN mode](#lan-mode-a-real-device-on-the-home-network) below.

**Every port is published on `127.0.0.1` only.** The stack's credentials are throwaways that are public with the
repository, so a port on every interface (Compose's default) would let anyone on the same network into the dev
database and store with them. Nothing in the dev loop needs another interface: the backend, Vite (which proxies
`/blobs/`) and the e2e orchestrators reach the ports on the host, and the containers that need the store or the
database join the compose network. A stack started before 2026-10-26 keeps its old bindings until its containers are
recreated — `docker compose -f infra/docker/docker-compose.yml --profile s3 --profile mail up -d` recreates the four
changed services and keeps their volumes; `scripts/run_web_e2e.py`'s `up --no-recreate` never does.

```sh
# database only (the usual dev loop)
docker compose -f infra/docker/docker-compose.yml up -d
docker compose -f infra/docker/docker-compose.yml down        # stop, keep data
docker compose -f infra/docker/docker-compose.yml down -v      # stop AND wipe (fresh instance)

# + the bundled object store (media transport). This leaves it RUNNING BUT NOT USABLE —
# the first backend start sets up layout + bucket + dev key + CORS itself (ADR 0067)
docker compose -f infra/docker/docker-compose.yml --profile s3 up -d

# + the test mailbox (per-tenant SMTP smoke) — SMTP on :11025, web UI/API on :18025
docker compose -f infra/docker/docker-compose.yml --profile mail up -d
```

## Object store (media, `--profile s3`)

The backend is **operator-blind**: it never streams media bytes, it only **presigns** short-TTL URLs the
client PUT/GETs directly against the store ([ADR 0013](../docs/decisions/0013-blob-storage-presigned-direct-to-store.md)),
via the **vendor-neutral AWS S3 SDK** (works against any S3-compatible store). The bundled store is **Garage**
(S3-compatible, AGPL, built for self-hosting — it replaced the archived MinIO, cr-0029).

**`--profile s3 up` starts the store; it does not make it usable.** A fresh Garage has no layout, no bucket, no
access key and no grant, and since [ADR 0067](../docs/decisions/0067-store-provisioning-from-a-declared-type.md)
the **backend** closes that gap on its first start, from the **bundled-store hint** (`veyq.bundled-store.*`: the
endpoint, the admin endpoint and the admin token; [ADR 0089](../docs/decisions/0089-instance-settings-live-in-admin-web-the-environment-only-bootstraps.md)).
It assigns a single-node layout, creates the bucket `veyq.bundled-store.bucket` names (`blobs` by default), imports the key
pair **derived from the admin token** (so the e2e, a dev backend and the backup tool agree on one pair without any being
told it), grants it, and writes the bucket CORS policy. **On a fresh instance the backend then sets the bundled store itself**
and runs its check, so the first upload works without a step of yours (ADR 0089 decision 3); a store saved in admin-web's
Server → Object store first is never replaced. Every step is idempotent on
its own, so a later start repairs a missing piece rather than skipping the lot, and a `down -v` wipe self-heals on
the next start.

There is no init sidecar any more, in dev or in production, and that is deliberate rather than a simplification:
its image was built locally and published nowhere, so a Helm chart had nothing to pull
([ADR 0064](../docs/decisions/0064-kubernetes-helm-deployment-target.md)) — and keeping a *dev-only* one would
have meant the store was always already provisioned by the time a dev backend started, so the **fresh** path
would never run outside a unit test.

*"I brought the store up and media still fails"* has one answer: read `GET /api/instance/store-provisioning` as
the Server Owner (the admin console's **Object store** rubric), which reports `PROVISIONED`, `IN_PROGRESS`,
`FAILED`, or `NOT_ATTEMPTED` for a store you brought yourself. Provisioning never gates the boot, so the app
starts and looks healthy either way.

- **S3 API** → `http://localhost:19000`. The dev key pair is derived from the dev admin token (`BundledStoreCredentials`),
  bucket `blobs`, region `us-east-1` — local throwaway only.
- **Admin API** → `http://localhost:19003`, token `veyq-dev-admin-token` — how the backend provisions the
  store, published local-only in dev and **not published at all** in production (the app reaches it on the
  compose network as `http://garage:3903`).
- **Backend e2e** (`BlobBatchE2ETest`): bring the profile up **and start a backend once** so the bucket exists,
  then
  `VEYQ_S3_E2E=1 ./gradlew :apps:memories:test --tests '*BlobBatchE2ETest'` from `src/backend/` (the test lives in the
  Memories module; defaults match the compose; override via
  `VEYQ_S3_ENDPOINT`/`VEYQ_S3_ADMIN_TOKEN`/`VEYQ_S3_BUCKET`/`VEYQ_S3_REGION`).
- **Backend against the store** (`quarkusDev`): `application-dev.properties` already carries the hint for this Garage, so
  there is nothing to point it at; only `VEYQ_BUNDLED_STORE_PUBLIC_ENDPOINT` is yours (the origin you browse — the run
  configuration sets it). An instance with no store chosen **starts** and refuses uploads with a reason; the in-memory stub
  exists only in `%test`.

### Same-origin via Traefik (web, no CORS)

A browser can only PUT/GET a presigned URL if the store is reachable from the web origin **and** allows CORS —
unless the store is **same-origin**. `traefik` path-routes the bucket so it is, from the static
[`traefik-dev/blobs.yml`](docker/traefik-dev/blobs.yml) — its only provider, as in production, so it holds no Docker
socket. It forwards `/<bucket>/…` **without stripping the prefix** and **preserving the Host header** (SigV4 signs host+path+query, so a
stripPrefix or host rewrite would break the signature). Entry is `http://localhost:18080`; sign presigned URLs
for that public endpoint via `veyq.bundled-store.public-endpoint=http://localhost:18080` (CORS-free, ADR 0013 §4).
(The backend + web are added behind Traefik in a fuller deployment; this profile routes only the bucket path.)

## LAN mode (a real device on the home network)

A real Apple TV, phone or tablet reaches the dev instance through none of its usual names: `veyq.localhost` resolves to
the device itself, and the backend and Vite listen on `127.0.0.1` alone. LAN mode gives such a device one door, for a
session on a real device only:

- **The door is `traefik-lan`** (`--profile lan`, [`traefik-lan/routes.yml`](docker/traefik-lan/routes.yml)), on
  `127.0.0.1:18082` like every port of the stack: `/api/` to the dev backend on the host (`host.docker.internal`, the
  backend still on loopback) and, of `/blobs/`, an object's `GET`, `HEAD` and `PUT` to Garage, the Host passed on;
  everything else `404`. The store's dev key is public with the repository, so that narrowing is what keeps a request
  signed with it from the network from listing the bucket, deleting or starting a multipart upload; reading or replacing
  an object needs its random key. What stays open while the door is: anyone on the network who reads this repository can
  write new objects into the dev bucket.
- **The network reaches it only through the tunnel**, [`scripts/lan_tunnel.py`](../scripts/lan_tunnel.py)
  (`./gradlew infra:lan`): it listens on every interface at `veyq.lanPort` (default 18081) and hands each connection to
  the door byte for byte, filtering nothing itself. It runs in the foreground only, so the opening is always a process
  someone started and sees: Ctrl+C, a closed terminal or a reboot closes it, and no compose file publishes a port beyond
  loopback (`validate_compose_posture.py` assertion 7 holds unchanged). It logs no connection. Nothing else opens:
  the backend is never bound to `0.0.0.0`, because its admin listener (the Server-Owner operations, ADR 0065) binds to
  the same host as the API (`AdminListener`), and Vite stays on loopback with its source and its dev credentials
  (`/__dev/seed-credentials`). Measured 2026-12-02 through the tunnel at the `.local` name: `/api/setup` 200;
  `/q/dev-ui/`, `GET /blobs/` (with and without `list-type`), `DELETE` and `POST ?uploads` on an object 404; an object's
  `GET`, `HEAD`, `PUT` 403 (Garage, unsigned); from the Mac's LAN address the door's 18082, the backend's 8080 and the
  admin's 8090 unreachable, and 18081 too once the tunnel stopped.
- **The name is the Mac's Bonjour name**, `scutil --get LocalHostName` lower-cased with `.local` — a device resolves
  it by mDNS, nothing to set up on the network, and it is a tenant domain the contract takes (an IP literal is not).
- **The tenant is a second one on that name**: the backend picks the tenant from the Host, and a tenant has one
  domain. `VEYQ_SEED_TENANT` births it for the principal (`src/mobile/CLAUDE.md`, `DevSecondTenantTest`), seeded *at
  the door* so its origin is the door's: a tenant's origin is its domain at the sign-in's port. It starts empty, and
  the web cannot fill it — plain http on a `.local` origin is no secure context, so the browser offers no WebCrypto
  there; the app suite's live cases fill it, pointed at the door (`VEYQ_LIVE=http://<name>.local:18081`).
- **The store's endpoint follows the door.** `backend:run` signs presigned URLs for `http://<lanHost>:<lanPort>` while
  `veyq.lanHost` is set. There is one endpoint, so meanwhile the browser at `veyq.localhost` loads no blob (its origin
  is not the signed one): restart `backend:run` without the property to have it back.
- **The apps take it in a debug build only.** App Transport Security allows plain http to `*.localhost` in every Apple
  build; a Debug build's Info.plist also gets `NSAllowsLocalNetworking` (a build step of `project.yml`), so `.local` names
  load over http — a release build keeps ATS. A server is typed with its scheme, `http://<name>.local:18081`: a bare
  host other than `*.localhost` is https (`SessionModel.origin`).

```sh
# once per machine: the name, kept for every task of this checkout (or -P on each call)
echo "veyq.lanHost=$(scutil --get LocalHostName | tr A-Z a-z).local" >> local.properties
./gradlew infra:up            # + traefik-lan, on loopback
./gradlew backend:run         # signs blobs for the door
./gradlew infra:lan           # opens it to the network, until Ctrl+C
# the LAN tenant, through the door (from src/mobile; VEYQ_ENV_FILE=<main checkout>/.run/.env from a worktree)
VEYQ_LIVE=http://<name>.local:18081 VEYQ_SEED_TENANT="<name>.local|TV im LAN" ./gradlew :core:jvmTest --tests '*DevSecondTenantTest*' --rerun
```

Then point the device at `http://<name>.local:18081` (an Apple debug build: `VEYQ_DEV_SERVER` in its scheme, or
`devlogin.py` with `VEYQ_DEV_SERVER`). Measured 2026-12-02 on the tvOS 27.2 and iOS 27.2 simulators against this Mac:
the TV signed in by QR through the door, read the tenant's Pot and drew a Memory's tiles from blobs fetched through it.
Measured on a real device too, 2026-12-02: an Apple TV 4K (3rd generation, tvOS 27.2.1) on the same network ran the debug build at `http://macbook-pro-von-kevin.local:18081` and signed in by QR through the door; tvOS asked for no local-network access. Linux's
Docker reaches a loopback-bound backend through `host-gateway` only where the backend listens on the bridge — not
measured. `infra:down` takes `traefik-lan` down with the rest. The chart has no
dev stack, so LAN mode has no counterpart there: a cluster is reached by its own ingress.

## Mail (test mailbox, `--profile mail`)

A tenant can configure its **own SMTP** so member invites are emailed from its own domain
([ADR 0048](../docs/decisions/0048-provider-neutral-smtp-mail-transport.md)); with none configured a **member**
invite is refused outright (`503 mail_unavailable`) rather than falling back to a copy-link — mail is the only
channel it has ([ADR 0055](../docs/decisions/0055-mail-is-a-precondition-not-a-capability.md) §2). The one invite
that still falls back is the ServerOwner's tenant-**bootstrap** invite, which by construction predates any mail
settings (§3). **Mailpit** is a throwaway mailbox to smoke that send path locally — MIT-licensed
and actively maintained (**not** the archived MailHog; root `CLAUDE.md` forbids EOL deps). It accepts any SMTP
AUTH over plain (dev only) and exposes an HTTP API, so a harness can read what arrived without scraping a UI.

- **SMTP** → `localhost:11025`; **web UI + HTTP API** → `http://localhost:18025` (nothing persists across
  restarts — a test mailbox, by design).
- **Smoke the send path**: bring the profile up, then (as a tenant owner) `PUT /api/tenants/{id}/mail-settings`
  with `host=mailpit.localhost`, `port=11025`, `tls=false`. The next
  **member** invite is emailed; read it at `http://localhost:18025` or fetch it from the API
  (`GET http://localhost:18025/api/v1/messages`). **The host must be a dotted name** — `TenantMailSettingsUpdate.host`
  is pinned to `^([a-z0-9](-?[a-z0-9])*\.)+[a-z]{2,}$`, so a bare `localhost` is a `400`, while any `*.localhost`
  resolves to loopback and passes. Leave `username` unset unless you want to exercise SMTP AUTH: it is what keys
  the sealed-password path, so an auth-less send needs neither a stored password nor an openable KEK. `pnpm run
  bootstrap:user` writes exactly these settings for the dev tenant, so a hand-seeded instance can invite members
  out of the box. Sealing the SMTP password needs the **config-secret KEK**
  ([ADR 0050](../docs/decisions/0050-operator-config-secret-encryption.md)): the server **generates
  and manages** this key as a `0600` file on first start (default `config-secret.key` in the process CWD — a local
  `quarkusDev` drops one there, gitignored), so a fresh instance can seal secrets with **no** operator setup. To
  supply your own key (e.g. a mounted K8s/Docker secret), point `VEYQ_SECURITY_CONFIG_SECRET_FILE` at it. **In a
  container the key file MUST live on a persisted volume** — otherwise every recreate loses it, and the server
  then reports the stored SMTP password as undecryptable (`configSecretState: MISMATCH`, the fingerprint tripwire
  firing loudly) and **refuses member invites and password resets** (`503 mail_unavailable`) until the key is
  restored or the password re-entered. That is a hard stop, not a degraded mode — which is why the key belongs on
  a persisted volume rather than wherever the container happened to start.
- **The backend's own coverage needs no container**: it is hermetic (an in-JVM GreenMail server in
  `SmtpInviteMailSendTest`), so `./gradlew check` never touches this profile. The **web e2e** harness is the
  opposite — `scripts/run_web_e2e.py` starts this profile itself and waits on it, because every suite it runs
  onboards a member out of this mailbox.

## Cutting a release

For the maintainer; an operator starts at the [Run area](https://veyq.app/run/) of the docs site. The
release model itself — the version, snapshot and release, the assets, both targets, what is built and what is only
decided — is [`docs/crosscutting/release-and-deployment.md`](../docs/crosscutting/release-and-deployment.md); this
section keeps the commands.

**A snapshot is published weekly, or when you ask for one** ([ADR 0091](../docs/decisions/0091-one-pipeline-per-commit-a-release-promotes-a-tested-snapshot.md)
decision 5, amended 2026-11-07). Every push to `main` or `release/<major>.x` and every pull request (Renovate's
included) runs **Checks** (`.github/workflows/checks.yml`) — the one pipeline per commit, every stage listed once in the
stage map of [How veyq is tested](../site/src/content/docs/security/how-veyq-is-tested.md#where-and-when-each-stage-runs)
— and **publishes nothing**; a push to `main` or `release/<major>.x` also **stages** the images (`build-<sha>-<arch>`,
unsigned) that its lane L1 installs. **Publish** (`.github/workflows/publish.yml`) is what publishes, on two triggers:
the **weekly schedule** (Monday 03:17 UTC, `main` only — GitHub runs a schedule on the default branch alone) and a
**dispatch**. It runs no pipeline: it takes the **publishable commit's newest Checks push run** — HEAD's, or, when HEAD
and the commits before it change only docs, Markdown or the site (which Checks skips), the newest tested ancestor's (a
notice names HEAD, that commit and the commits skipped; a code commit without a run in between is red, named) —
refuses unless that run is wholly green (its gate and every lane leg on both architectures), and its `snapshot` job
publishes the three images on exactly the digests that run staged and its lanes installed, as
`<major>.<minor>-SNAPSHOT` and `sha-<commit>`, and the chart as `<major>.<minor>-SNAPSHOT`, signs them, attests each
lane's result per architecture (naming the Checks run), and `snapshot-tag` sets the git tag `snapshot-<major>.<minor>`
on that commit — the tested one, never a docs-only HEAD above it — in minutes. A snapshot is **written once and never
replaced**: a run whose publishable commit already carries a `snapshot-` tag publishes nothing (a notice says so). A
local run (`scripts/run_pipeline.py`) publishes and stages nothing. If that Checks run is still going, red, or was
cancelled by hand, Publish is red and says so: re-run that Checks run (or push again), then publish. The weekly run
also deletes staging images older than 30 days that are no branch tip.

**A snapshot now:** GitHub → **Actions → Publish → Run workflow**, branch `main` (or `release/<major>.x` for a fix of a
previous major, which the schedule never reaches; any other branch is red at `checks-run`). From a terminal:

```sh
gh workflow run publish.yml --ref main               # the tip's snapshot now, as the weekly run makes it
```

- **The weekly run and a dispatch queue behind each other** (one concurrency group per ref for Publish), never behind a
  push: Checks has a group of its own, so a dispatch starts at once beside a running push. A
  second dispatch while one waits replaces the waiting one. A publish that lost its tag (`snapshot` green,
  `snapshot-tag` failed) is not seen as published: the next run is red at the write-once refusal — re-run the old
  run's failed `snapshot-tag` instead. GitHub disables a public repository's scheduled workflow after 60 days without
  activity in it (its docs, not measured here); Actions then offers to enable it again.

- **A snapshot is signed by `publish.yml`, a release by `release.yml`**, both on `main` or `release/<major>.x` (keyless
  signing names the file holding the signing job, and `snapshot` is Publish's own; a snapshot signed by `ci.yml`, before
  the split of 2026-11-07, is not promotable). The two are
  the same digests, so the identity is what tells them apart: Verify a release and `veyqctl` accept only the release
  identity. To check a snapshot you try on a throwaway instance, verify it under the snapshot identity (the two
  commands spell `raddatzk/veyq` themselves and no guard reads them: a move of the repository edits them by hand):

  ```sh
  cosign verify ghcr.io/raddatzk/veyq@sha256:<digest> \
    --certificate-oidc-issuer https://token.actions.githubusercontent.com \
    --certificate-identity-regexp '^https://github\.com/raddatzk/veyq/\.github/workflows/publish\.yml@refs/heads/(main|release/[0-9]+\.x)$'
  cosign verify-attestation ghcr.io/raddatzk/veyq@sha256:<digest> --type https://veyq.app/attestations/stack-lane/v1 \
    --certificate-oidc-issuer https://token.actions.githubusercontent.com \
    --certificate-identity-regexp '^https://github\.com/raddatzk/veyq/\.github/workflows/publish\.yml@refs/heads/(main|release/[0-9]+\.x)$'
  ```

- **The image carries `<major>.<minor>`**, the release its commit can become, never `-SNAPSHOT`: a snapshot instance
  reports that number, and only the release signature says it is a release.
- **The version is the tree's.** `VERSION` holds the major alone; the minor counts the commits since `VERSION` last
  changed, so `VERSION` is touched only to change the major — any commit touching it restarts the minor at `0`.
  Major `0` is pre-release: it exercises the whole path and promises no upgrade path.
- **The packages must be pullable.** The first publish creates `veyq`, `veyq-admin`, `veyq-tools` and `charts/veyq` under the
  owner's GHCR packages. Make all four public, or every operator needs registry credentials — and the chart has no
  `imagePullSecrets` value, so public is the state it supports. `veyq-apps` (the apps' packages, created by the
  first Checks push that stages them) need not be public: a person takes a package from its release, and only the
  repository's own workflows read it, which a package their token created grants (remembered from GHCR's defaults,
  not measured — the first publish shows it).
- **The desktop app's Windows signer** (built, never run: [ADR 0139](../docs/decisions/0139-the-desktop-apps-ship-as-a-flatpak-bundle-and-an-msix-built-in-checks-and-promoted-with-the-release.md)
  decisions 7 and 12). `app-release.yml`'s `msix-sign` job signs the staged MSIX on Windows with **the project's own
  self-signed certificate, subject `CN=veyq`** (the owner, 2026-11-13), and refuses unless the payload and the block
  map are unchanged and the signer is the certificate committed as `src/mobile/windows/veyq.cer`
  (`scripts/msix_sign.py`). Until that file exists, a Windows release is refused at `check`, by name, before it writes
  anything. **Setting it up — the owner's, once, before the first Windows release:**
  1. Make the certificate on a Windows machine you trust, its key exportable, valid as long as released packages
     should install (the signature carries no timestamp, so a package installs only while its certificate is valid):
     ```powershell
     $c = New-SelfSignedCertificate -Type Custom -Subject 'CN=veyq' -FriendlyName 'veyq release signing' `
       -KeyUsage DigitalSignature -KeyExportPolicy Exportable -KeyAlgorithm RSA -KeyLength 3072 -CertStoreLocation Cert:\CurrentUser\My `
       -NotAfter (Get-Date).AddYears(5) -TextExtension @('2.5.29.37={text}1.3.6.1.5.5.7.3.3', '2.5.29.19={text}')
     Export-PfxCertificate -Cert $c -FilePath veyq.pfx -Password (Read-Host -AsSecureString 'PFX password')
     Export-Certificate -Cert $c -FilePath veyq.cer
     ```
  2. Commit `veyq.cer` as `src/mobile/windows/veyq.cer` (public: the tree's pin of the signer;
     `python3 scripts/msix_sign.py certificate` prints its subject and SHA-256 and refuses another subject).
  3. Create the environment: GitHub → Settings → Environments → **New environment** `msix-signing`; under *Deployment
     branches and tags*, **Selected branches**: `main` and `release/*` (the branches a release is promoted from); a
     required reviewer if each signing should wait for one.
  4. Its two secrets (environment secrets, never repository ones): `MSIX_PFX_BASE64` — the PFX as base64
     (`[Convert]::ToBase64String([IO.File]::ReadAllBytes('veyq.pfx'))`, or `base64 -i veyq.pfx` on a Mac) — and
     `MSIX_PFX_PASSWORD`. Then delete `veyq.pfx` and the certificate's key from the machine you made it on, or keep
     them offline: the environment is the one place the release reads them from.
  No key, PFX or password is ever committed. **Rotation:** a new certificate under the same subject replaces
  `veyq.cer` (a commit) and the two secrets together — the signing job refuses a PFX that is not the committed
  certificate's — and installs over the released app as before; a different subject is a different package family —
  the next package installs beside the old app instead of updating it — so it is a change of identity, not a rotation
  (remembered from MSIX's package identity, not measured). Each person trusts the certificate itself, once: a new one
  is a new trust step for everyone, so say so in the notes of the first release it signs.
- **The Mac app's Developer ID signer** (built, never run: [ADR 0164](../docs/decisions/0164-the-phone-and-mac-apps-ship-as-a-signed-apk-and-dmg-on-the-release-and-through-the-stores-where-a-platform-has-no-other-way.md)
  decisions 4 and 5). `app-release.yml`'s `dmg-sign` job signs the app inside the staged DMG on macOS with **the
  project's Developer ID Application certificate**, and refuses unless every file but the signatures is unchanged and
  the signer is a Developer ID of the team in `src/mobile/apple/release-signer.json` (`scripts/dmg_sign.py`). Apple's
  notary service then accepts the app and the DMG around it, and each carries its ticket, so both open without the
  network and without a question. **Setting it up — the owner's, once, before the first Apple release:**
  1. The team's **Developer ID Application** certificate (Xcode → Settings → Accounts → the team → Manage Certificates),
     exported with its private key from Keychain Access as a `.p12` with a password.
  2. In App Store Connect → Users and Access → Integrations, a team API key with the role **Developer**; the one TestFlight
     uses (below) does.
  3. The environment: GitHub → Settings → Environments → **New environment** `apple-signing`; under *Deployment branches
     and tags*, **Selected branches**: `main` and `release/*`; a required reviewer if each signing should wait for one.
  4. At developer.apple.com → Profiles → + → **Developer ID**, a profile for `app.veyq` with that certificate. Without it
     the app forgets the device at every start, so the release is refused.
  5. Its six secrets (environment secrets, never repository ones): `APPLE_DEVELOPER_ID_P12_BASE64` (`base64 -i
     <file>.p12`), `APPLE_DEVELOPER_ID_P12_PASSWORD`, `APPLE_DEVELOPER_ID_PROFILE_BASE64` (`base64 -i
     <file>.provisionprofile`), `APPLE_NOTARY_KEY_P8` (the `.p8` file's text), `APPLE_NOTARY_KEY_ID`
     and `APPLE_NOTARY_ISSUER_ID`. Then delete the files, or keep them offline.
  The first release signed this way is also the first pass of what the measurement could not prove (ADR 0164 decision
  4): Apple's chain on the runner — if `codesign` finds it incomplete, the `.p12` carries Apple's Developer ID
  intermediate as well —, the secure timestamp, Apple's acceptance, and the app starting from the DMG on another Mac.
  **Rotation:** a new certificate of the same team replaces its two secrets and needs a new profile, a new API key its
  three; another team is another signer, so `release-signer.json` changes with it, and the Keychain items an installed app keeps
  belong to the old team's app (remembered from Apple's Keychain access groups, not measured).
- **The Mac app in the Homebrew tap** (built, never run: [ADR 0166](../docs/decisions/0166-the-mac-app-updates-itself-through-sparkle-from-a-signed-feed-and-installs-through-the-owners-homebrew-tap.md)
  decision 7). After an Apple release, `app-release.yml`'s `cask` job writes `Casks/veyq.rb` into `raddatzk/homebrew-tap`
  (`scripts/homebrew_cask.py`). If it fails the release stands: run the failed job again. **Setting it up — the owner's,
  once:** a fine-grained personal access token with access to `raddatzk/homebrew-tap` only and *Contents: Read and write*;
  the environment `homebrew-tap` (**Selected branches**: `main` and `release/*`) with the token as its secret
  `HOMEBREW_TAP_TOKEN`. The token expires; a new one replaces the secret.
- **The iPhone and iPad app in TestFlight** (built, never run: [ADR 0164](../docs/decisions/0164-the-phone-and-mac-apps-ship-as-a-signed-apk-and-dmg-on-the-release-and-through-the-stores-where-a-platform-has-no-other-way.md)
  decisions 4 to 6). `testflight.yml` takes the package of `main`'s newest snapshot, signs it (`scripts/ipa_sign.py`) and
  hands it to App Store Connect; it needs no release, and submits nothing to a review:
  ```sh
  gh workflow run testflight.yml --ref main
  ```
  App Store Connect then asks once per build which encryption it uses (ADR 0164 decision 8), before anyone can install
  it. **Setting it up — the owner's, once:**
  1. An **Apple Distribution** certificate (Xcode → Settings → Accounts → the team → Manage Certificates → +), exported
     with its private key from Keychain Access as a `.p12` with a password.
  2. At developer.apple.com → Identifiers, `app.veyq` and `app.veyq.share` each with the capability **App Groups** and the
     group `group.app.veyq`. Then Profiles → + → **App Store Connect**, one per identifier, with that certificate.
  3. In App Store Connect → Users and Access → Integrations, a team API key with the role **Developer**. Its `.p8` can be
     downloaded once.
  4. The environment: GitHub → Settings → Environments → **New environment** `app-store`; under *Deployment branches and
     tags*, **Selected branches**: `main`.
  5. Its seven secrets (environment secrets, never repository ones): `APP_STORE_P12_BASE64` (`base64 -i <file>.p12`),
     `APP_STORE_P12_PASSWORD`, `APP_STORE_PROFILE_APP_BASE64` and `APP_STORE_PROFILE_SHARE_BASE64` (`base64 -i
     <file>.mobileprovision`, the app's and the share extension's), `APP_STORE_KEY_P8` (the file's text),
     `APP_STORE_KEY_ID` and `APP_STORE_ISSUER_ID`. Then delete the files, or keep them offline.
  Certificate and profiles run out after a year: make them anew and replace their four secrets together.
- **The Android app's signer** (built, never run: [ADR 0164](../docs/decisions/0164-the-phone-and-mac-apps-ship-as-a-signed-apk-and-dmg-on-the-release-and-through-the-stores-where-a-platform-has-no-other-way.md)
  decisions 2, 4 and 5). `app-release.yml`'s `apk-sign` job signs the staged APK with **the project's own release key**,
  schemes v2 and v3 alone, and refuses unless every ZIP entry is the staged one's byte for byte and the signer is the
  certificate committed as `src/mobile/android/release-signer.der` (`scripts/apk_sign.py`); the manifest holds the
  signed APK to both once more in the job after it. Until that file exists, an Android release is refused at `check`,
  by name, before it writes anything. This key is the release file's alone: Google Play, later, signs with a key of its
  own and never receives this one (decision 2). **Setting it up — the owner's, once, before the first Android release:**
  1. Make the key on a machine you trust (the JDK's `keytool`; Android ignores a signing certificate's expiry, so it
     outlives every phone; the store and key passwords are one, as PKCS #12 keeps them):
     ```sh
     keytool -genkeypair -keystore veyq-release.p12 -storetype PKCS12 -alias veyq -keyalg RSA -keysize 4096 \
       -validity 18250 -dname 'CN=veyq'
     keytool -exportcert -keystore veyq-release.p12 -alias veyq -file release-signer.der
     ```
  2. Commit `release-signer.der` as `src/mobile/android/release-signer.der` (public: the tree's pin of the signer;
     `python3 scripts/apk_sign.py certificate` prints its subject and the SHA-256 `apksigner verify --print-certs`
     names it by).
  3. Create the environment: GitHub → Settings → Environments → **New environment** `android-signing`; under
     *Deployment branches and tags*, **Selected branches**: `main` and `release/*`; a required reviewer if each signing
     should wait for one.
  4. Its four secrets (environment secrets, never repository ones): `ANDROID_KEYSTORE_BASE64` — the keystore as base64
     (`base64 -i veyq-release.p12`) —, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS` (`veyq`) and
     `ANDROID_KEY_PASSWORD` (the same password).
  5. **Keep `veyq-release.p12` and its password offline in two places** (decision 5), unlike the MSIX's PFX: lost, no
     installed APK can ever be updated again, and `app.veyq` cannot be registered with Google. The environment is the
     one place a release reads it from.
  No key, keystore or password is ever committed. There is no rotation yet: a new key makes every installed APK refuse
  the next one as an update (Android's v3 rotation, which would carry the trust over, is not built), so the key is
  replaced only if it leaks, and then every person reinstalls.
- **Bumping a pin is no part of cutting a release** (ADR 0158 decision 7): Renovate proposes every pin's bump on
  Saturday with what moves with it (`.github/workflows/renovate.yml`, `renovate.json5`), and what is merged by Monday is
  in that week's snapshot. A pull request of Renovate's that stays red is read like any other. A Renovate run is green
  even where a lookup or a branch push failed (ADR 0158 decision 2): it runs three times on Saturday morning for that,
  and a dispatch of `renovate.yml` on `main` retries at once. Its whole log is the run's log archive (`gh api
  repos/<owner>/<repo>/actions/runs/<id>/logs`); `gh run view --log` cuts it short. To have Renovate rebase one of its
  pull requests, tick the box at the end of its description, then dispatch.

**A release promotes a snapshot** (ADR 0091 decision 5, `.github/workflows/release.yml`). Nothing is built: the
images every lane tested get the release's names and a second signature, from `release.yml` — the identity Verify a
release and `veyqctl` accept. Once, before the first release: switch on **immutable releases** in the repository's
settings (ADR 0096 decision 3). Never delete a published release to redo it: GitHub allows deleting an immutable
release, but its tag name can never be used again (GitHub's immutable-releases page, 2026-11-06; not tried here). Then,
per release:

1. **GitHub → Releases → read the draft.** Every Publish on `main` that made a snapshot (the Monday schedule, or a
   dispatch) also writes the draft (`publish.yml` › `release-draft`, cr-release-draft-from-publish): `veyq
   <major>.<minor>` on `snapshot-<major>.<minor>`, its **notes** gathered from the `## Release note` section of every
   pull request merged since the last release — **What is new**, **Fixed**, the updaters' bumps (Renovate's, and
   Dependabot's before it) in one line under **Under the hood**, a pull request without a usable note under **Needs a note**, and **What an operator must act
   on** (*Nothing.* unless a note says otherwise). Read it, edit what needs it (a lede line, a note to fix), **Save
   draft** (never *Publish*). A missing note can instead be written in its pull request: **Actions → Publish → Run
   workflow** on `main` then rewrites the untouched draft of the snapshot already made, publishing nothing. Release
   refuses a draft that still has a **Needs a note** section. An edited draft is never overwritten: a later Publish leaves it, with a notice, until it
   is released or deleted — so a draft from an older week waits for you rather than moving on. A fix release on
   `release/<major>.x`, and the first release of a major, get no draft: write one on their snapshot's tag by hand.
   Leave no other draft of the server lying around: the promotion releases exactly one and refuses when there are
   several. An app's draft beside it is another line's (below).
2. **GitHub → Actions → Release → Run workflow**, on the branch the snapshot came from: `main`, or `release/<major>.x`
   for a fix of a previous major. Tick `unscheduled_major` only for an unscheduled major (ADR 0085 decision 4).
3. **Watch the run.** `check` decides — every refusal names what it saw, and the `refused` job writes it into the
   draft's notes under *Promotion refused*, so the draft page says why. `promote` gives the images `<major>.<minor>`,
   signs them, packages and signs the chart, produces and signs the files. `publish` verifies the files as `veyqctl`
   will, sets the git tag `v<major>.<minor>`, moves the draft onto it with every file and publishes it **last**, then
   removes `snapshot-<major>.<minor>`. `channels` moves `<major>` and, from `main`, `latest`.

```sh
gh workflow run release.yml --ref main                  # step 2 from a terminal, once the draft reads right
gh run watch                                            # step 3
```

**A refused or failed promotion publishes nothing.** The draft stays a draft, back on its snapshot tag, with the
reason in its notes; a `v<major>.<minor>` tag the run had set is removed. Fix the cause (or delete the draft and save
one on another snapshot), delete the *Promotion refused* lines if you like, and run the workflow again: names the run
had already given in the registry (`<major>.<minor>` on the tested digests, the chart, signatures) are this snapshot's,
and the next run accepts and completes them. A `<major>.<minor>` tag that names *another* digest is refused for good —
a release name is never replaced. One case needs your hand: should `promote` report that a release name it just set is
not the tested digest (Buildx copying an index differently from its documentation), delete that `<major>.<minor>` tag
of that package in GHCR before running again.

**An app family's release** ([ADR 0165](../docs/decisions/0165-each-app-family-has-its-own-version-and-release-under-the-platforms-one-major.md);
written, not run yet) goes the same way, apart from the server's and in any order beside it, but **not before a server
release that reads GitHub's release list in pages** (ADR 0097):

1. **Read the family's draft**, `veyq for Linux <version>` on `linux-v<version>`. The same Publish writes it when the
   family changed since its last release, from the items under **The apps** and the family's own heading. **Needs a note**
   means nobody wrote one: write it, or delete the draft if there is nothing to tell. The tag does not exist yet, and the
   draft's target is the snapshot's commit: leave both as they are.
2. **GitHub → Actions → App release → Run workflow**, on `main`, the family.
3. `check` decides and, on a refusal, the draft says why. Windows' MSIX, Android's APK and Apple's DMG are signed, the
   files get their manifest and bundles, the tag is set and the draft is published last, never as GitHub's *latest*.

```sh
gh workflow run app-release.yml --ref main -f family=linux
```

**V1 is `1.0`** (owner 2026-11-10). It was entered the way any first major is: a `0.<n>` release first (v0.2480, the
last of major 0), then one commit setting `VERSION` to `1` **and** the `release:` line of
`scripts/applied_migrations.sha256` to the highest migration that release ships, which also deleted the jar-level
`upgrade-proof`'s `if: false` and the `"skipped"` that `green` tolerated for it (a job retired since, when lanes L2 and
L3 took its place), then the promotion of that commit's snapshot. Since then every commit is upgraded from the newest
`v` tag the commit's parent reaches (lane L2, and the chart upgrade check), and a released migration is never edited ([src/backend/CLAUDE.md](../src/backend/CLAUDE.md) § Migrations).

**The 1 May train** ([ADR 0085](../docs/decisions/0085-one-major-moved-on-a-yearly-train.md) decisions 2, 3 and 10)
leaves only when a removal is pending. A year without one has no major, and an unscheduled major (decision 4) follows
the same steps on its own date:

1. **The clients that speak the new major are published first,** so the apps in the stores speak it before any server
   does. **From major 2 on, the clients also keep speaking the majors the window still holds** (ADR 0085 decision 5):
   each native app and the web client's guest embed of another instance's share (ADR 0121 decision 4) carry the
   adapter of every older major in the window, proved by a CI job against that major's server image, before
   `VERSION` moves. Major 2's train is the first to need one (major 1's adapter); none is built before it (ADR 0085
   § Consequences). The web client and admin-web otherwise ship in the server's image and need nothing here.
   **The docs site needs no step:** the bump's push runs `site.yml`, which builds the old major's docs from its
   newest release tag, keeps them on the branch `site-versions` and serves them under `/v<old>/` beside the new
   major's ([ADR 0087](../docs/decisions/0087-published-docs-are-a-starlight-site-docs-is-for-development.md) decision
   6). Look at that run's **Build the older versions** job: it is the first real version built (inbox #868).
2. **The old major's last release, on the commit before the bump:** promote that commit's snapshot from `main`.
3. **The release branch, cut from that release's tag.** Its own history counts on from it, so its first fix is
   `<old>.<n+1>`. The train ends every branch cut before it, so those get no more releases.
4. **The bump:** one commit setting `VERSION` to the new major, then the promotion of its snapshot. Whatever an
   operator must act on goes into that release's notes.

```sh
git fetch --tags && git branch release/<old>.x v<old>.<n> && git push origin release/<old>.x  # step 3
```

**A fix for the previous major** is one decision 4 keeps inside a major. It never carries a migration. It lands on
`main` first, then on the branch, whose push tests the fix; a dispatch on the branch publishes its snapshot (the weekly
schedule runs on `main` only), and the branch is released **before** the current major's next release, because that
release is the one the new major is entered from after it:

```sh
git switch release/<old>.x && git cherry-pick -x <fix-commit-on-main> && git push   # tested, not published
gh workflow run publish.yml --ref release/<old>.x                                    # snapshot-<old>.<m>
# then promote snapshot-<old>.<m> from release/<old>.x (<old> moves, latest does not), then the current major's release
```

The current major's next release then moves the major entry by itself: every release of major N is proved — the
lane L2's major-entry leg, lane L3 and the chart upgrade check — from the newest release of major N−1 among every tag, the branch's
included, beside its default predecessor, its tools image bakes that release as the one its gate admits a new
major from, and its manifest names it as `majorEntry`, the one `veyqctl` enters the new major from
(`run_stack_upgrade.py --leg major-entry`, `chart_upgrade_check.py --upgrade-major-entry`,
`release_assets.py --major-entry`, `release_assets.produce`: one derivation, ADR 0085 § Consequences). A snapshot
bakes the entry when it is built, so a release of major N promotes a snapshot built **after** that fix release. Until
that release exists, an instance on the fix release cannot enter the new major. Once it is released, `archive.yml`
archives it like every release, and lane L3 restores it as the new major entry (ADR 0096, ADR 0091 decision 6).

**What a run on GitHub has shown, and what it still must,** is inbox #471: the first snapshot (of a push, before
2026-11-07), its signatures and attestations; the dispatched (from 2026-11-07) and the weekly (2026-11-09) snapshot with their tag; the first
promotions, v0.2480 and v1.0 (2026-11-10). What #471 still lists has not run, and a statement above about it is about a
file, held by `scripts/validate_release_identity.py`.

## The migration history starts at three baselines (once per dev database)

Before the first release the Flyway history was folded into one baseline per module —
`V202611070831__core_baseline.sql`, `V202611070832__memories_baseline.sql`, `V202611070833__expenses_baseline.sql`
(`src/backend/CLAUDE.md` § Migrations) — whose schema and seeded rows equal what the history before them built. A
database created before that holds applied versions no file resolves any more, so the backend's validate refuses it at
start (`%dev`'s `repair-at-start` does not rescue it either: the baselines then meet tables that exist). No release held the old history, so nothing is migrated: recreate the dev database and its store — `./gradlew infra:wipe infra:up` (or
`docker compose -f infra/docker/docker-compose.yml down -v` and `up -d` with the store's profile) — then seed again
(§ Seeding the local dev principal). An e2e database is recreated by its own run.

## Running in production

The operator's procedures — verifying a release, setting up a new instance on Docker Compose or Kubernetes,
upgrading, and backup and restore — are the **Run** area of the documentation site
([ADR 0087](../docs/decisions/0087-published-docs-are-a-starlight-site-docs-is-for-development.md)), published at
<https://veyq.app/run/> and written in [`site/src/content/docs/run/`](../site/src/content/docs/run/).
This file keeps the development stack and how a release is cut.

## Seeding the local dev principal

`pnpm run bootstrap:user` (`./gradlew backend:seed`) births one user who is Server Owner **and** owner of a
`*.localhost` tenant with a personal scope, over the real API, and writes its key material back into `.run/.env`
([`src/web/CLAUDE.md`](../src/web/CLAUDE.md) § Prove your work owns the inputs and the cold start):

```sh
./gradlew infra:wipe infra:up
# start the backend (./gradlew backend:run), then:
./gradlew backend:seed
```

It talks to two bases: `VEYQ_BASE` (the public port, default `http://localhost:8080`) for everything a member
does, and `VEYQ_ADMIN_BASE` (the admin listener, default `http://127.0.0.1:8090`) for setup and tenant creation —
which the public port 404s.

It reads the owner invite's secret from `createTenant`'s own response, so it needs no mailbox for the
owner; the second user's invite comes from Mailpit. The tenant's domain is a
`*.localhost` name, never an IP literal: the contract's hostname pattern refuses one, and no seeder writes to the
database to get around it.
