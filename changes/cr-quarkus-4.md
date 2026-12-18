---
id: cr-quarkus-4
title: The backend moves to Quarkus 4 — Jackson 3, Hibernate ORM 8, Vert.x 5, Flyway 13
status: in-progress
satisfies: []
adrs: ["0166", "0057", "0078", "0093", "0119", "0158"]
invariants:
  - "operator-blind: the request strictness that answers 400 invalid_request with nothing of the request in it (core/http) holds under Jackson 3"
  - "a link guest's client address and source port, kept as evidence (ADR 0093 § 10), are still read off the PROXY header under Vert.x 5"
  - "lock order and read-committed behaviour (ADR 0078) hold under Hibernate ORM 8's flush order, on MariaDB"
  - "every dependency is checksum-verified from a cold cache (ADR 0057 § 6)"
---

## Goal

Move `src/backend/` from Quarkus 3.40 to Quarkus 4 as one migration on its own branch and pull request. Renovate's
raddatzk/veyq#107 proposes it as a one-line catalog bump and is red on 16 checks. The bump brings four library majors
the backend uses directly: Jackson 2 → 3, Hibernate ORM 7.4 → 8.0, Vert.x 4 → 5 and Flyway 12 → 13. The surface keeps
its behaviour except where § Decisions changes a default on purpose, and every such change is pinned in config, not
left to a library's default.

## Context & constraints

- Substrate of every measurement below: `origin/main` at `a78198fe7` (2026-12-17), #107's head `d837a8f85`, its CI run
  `49038024967` / `49038025050`, and the Quarkus 4.0.2 platform BOM from Maven Central.
- The migration guide read: <https://github.com/quarkusio/quarkus/wiki/Migration-Guide-4.0> (remembered through one
  read on 2026-12-17; its last third was read only as a summary).
- Build inputs: `src/backend/CLAUDE.md` § Prove your work (the cold-home metadata recipe, `quarkusDev` once, the prune,
  `ThirdPartyLicenses`), ADR 0057 § 6, ADR 0158 (Renovate; never push to `renovate/*`).
- Request strictness: [developer styleguide](../docs/crosscutting/developer-styleguide.md) § 7 and `core/http/`.
- Evidence of a guest's address: [cc.privacy.retention](../docs/crosscutting/cc.privacy.retention.md), whose PROXY
  header claim was read in **Vert.x 4.5.27**'s sources.
- Flyway's validation defaults: the styleguide line that names "Flyway 12.0.0 … and Quarkus 3.36" says that a Quarkus
  bump re-reads them.

### Measured scope

| What | Measured | Command |
|---|---|---|
| Why every Gradle job is red | `generateExternalPluginSpecBuilders`: 3 artifacts not in `verification-metadata.xml` (plugin jar + module, `quarkus-bom` POM). It stops every job before compiling, so these jobs measured nothing else. | `gh run view --job 150837440130 --log-failed` |
| The one job that compiled | the cold-cache "Derive" job got as far as `:core:compileKotlin`: **587 errors**, all Jackson | `gh run view --job 150837439847 --log-failed \| grep -c '^e: '` (column-stripped) |
| …of which generated models | 250, all `Unresolved reference 'databind'`, coming from **57** `x-field-extra-annotation` lines in `contracts/api/` and from buildSrc's `NullRefused.ANNOTATION`, which spell `com.fasterxml.jackson.databind.annotation.JsonDeserialize` | `grep -rhoE 'com\.fasterxml[a-zA-Z.]*' contracts/api \| sort \| uniq -c` |
| …of which hand-written `:core` main | 337 in 20 files; the most are in `http/StrictJsonTypes.kt` (100), `terms/PrivacyNoticeText.kt` (36), `validation/NullRefusing.kt` (35), `admin/instance/ReleaseFeed.kt` (30) | same log, grouped by file |
| Not reached by any job | `:core` tests (23 files import Jackson), `:apps:depot` tests (1), root tests (1), and every Hibernate / Vert.x / fabric8 compile break, which can only appear once Jackson compiles | `grep -rl com.fasterxml.jackson --include=*.kt src/backend` |
| Vert.x used directly | 21 files (filters, routes, the admin listener, client address, SMTP) | `grep -rl 'io\.vertx\|io\.quarkus\.vertx' --include=*.kt src/backend` |
| Hibernate beyond annotations | `Session` (3), `StatementInspector` (3), `SessionFactoryImplementor` (2), `AbstractEntityPersister` (1), `LocalDateJdbcType` (1); none of the APIs the guide removes (`LockOptions`, `QueryHints`, `replicate`, `GenericGenerator`) | `grep -rhoE 'import org\.hibernate[a-zA-Z.]*'` |
| Extensions | all 12 the build names exist in the 4.0.2 BOM; the build already uses `quarkus-junit` (not the relocated `-junit5`) | the BOM POM |
| BOM versions (4.0.2) | Jackson **3.1.9** (`tools.jackson.*`; `com.fasterxml.jackson.annotation` stays), Hibernate ORM **8.0.0.CR2**, Hibernate Validator 9.2.0.Final, Flyway 13.12.2, Vert.x 5.2.3, RESTEasy 7.0.5, Netty 4.2.20, fabric8 8.0.0, Kotlin 2.4.20 | `quarkus-bom-4.0.2.pom` |
| Advisory lifts (`liftedAboveBom`) | all three are still above the 4.0.2 BOM (OTel 1.68.0 > 1.67.0, mariadb-jdbc 4.0.0 > 3.5.11, guava 33.8.0 > 33.7.2), so none of them becomes a downgrade | same |
| Hibernate ORM 8 status | **no Final yet**: Maven Central's newest is 8.0.0.CR3 (2026-12-11); Quarkus 4.0.2 and 4.0.2.1 both pin CR2 | `hibernate-core/maven-metadata.xml` |
| MariaDB floor | Quarkus 4 refuses at startup any database older than **11.4**. Every MariaDB image the repository names is 11.4 or newer (the pinned one is 12.3), so no image we ship fails. | `grep -rhoE 'mariadb:[0-9][0-9.]*'` |
| Guide items that do not reach us | OTel defaults (no `quarkus-opentelemetry`), gRPC, OIDC, Brotli (`compressors=gzip,deflate`), `quarkus.package.type` (gone from the Dockerfile already), native image, `import.sql`, Gradle ≥ 9.6 (9.9.2), Java ≥ 21 (25) | `application.properties`, the build scripts |
| Mobile | `src/mobile/build.gradle.kts` removes server annotations by their `@field:` prefix, so a `tools.jackson` annotation is removed too. Its "survived the strip" check, though, looks only for `fasterxml`, `jakarta.` and `me.raddatz.veyq.` | lines 205–215 |

### Measured in phase 1 (Quarkus 4.0.2.1, 2026-12-17)

- **`JsonNode.map` is a member since Jackson 3.1** (`<R> R map(Function<JsonNode, R>)`, which applies the function to the
  node itself). A Kotlin member wins over the `Iterable.map` extension, so `node.map { … }` now compiles to one call on
  the node, not one per element. Where the result type happened to fit, it compiled silently: `KindsContractTest`'s
  `.map { it.asText() }.toSet()` became a `Set<Char>` of one string's letters and was caught only by a declared
  return type. Every site now reads `.values().map`. No compiled class of the backend calls `map(Function)` on any
  `tools.jackson.databind` type: `javap -c` over all 4321 `build/classes/kotlin` classes, a pattern proven against a
  class that calls `JsonNode.values`.
- **`textValue()` is not Jackson 2's under its old name.** Jackson 3's `textValue()` is a deprecated alias of
  `stringValue()`, which **throws** on a missing node or a non-string, where Jackson 2 returned `null`.
  `stringValue(null)` is the exact old behaviour, and every former `textValue()` uses it. `asText()` → `asString()` is
  the same for every scalar; only on an object or array does it now throw where it returned `""`. The sites that call
  it read string fields.
- **Jakarta Persistence 4 deprecates (for removal) running an untyped `Query`.** `executeUpdate()` becomes
  `asStatement().execute()` (or `createStatement` for JPQL), and `singleResult` / `resultList` go through
  `ofType(…)` or a typed `createQuery`. That is 10 sites in `:core` main and 11 in its tests, found by the
  compiler's `-Werror`. The API jar Quarkus 4.0.2.1 resolves is **`jakarta.persistence-api` 4.0.0-M8, a milestone**,
  beside ORM 8.0.0.CR2 (ADR 0166 decision 1).
- REST Assured 6.3.0 deprecates HttpClient 4 parameters: `setParam("http.socket.timeout", …)` becomes
  `readTimeout(Duration)`, which sets the same `SO_TIMEOUT`.
- Quarkus' `ObjectMapperCustomizer` is gone. Core's four customizers (`StrictJsonTypes`, `UnknownFieldsRefused`,
  `NullElementsRefused`, and the date-time and UUID modules inside the first) are `JsonMapperBuilderCustomizer`s on
  the builder. Jackson 3 defaults `FAIL_ON_UNKNOWN_PROPERTIES` to `false`, as Quarkus already did, and
  `FAIL_ON_NUMBERS_FOR_ENUMS` moved to `EnumFeature`.

- **Blocker: Quarkus 4's Gradle plugin drops an application module's extensions** (`:apps:*` and the root; `:core`
  boots). Since 4.0.0 (`getDirectDeploymentDepsProvider`: absent at tag 3.40.1, present at 4.0.0 and 4.0.2; upstream
  commit `fcb5578db9`), `QuarkusComponentVariants.processDependency` computes the deployment classpath in one graph
  walk. That walk marks nodes visited by `ModuleVersionIdentifier`. `project(":core")` and
  `testFixtures(project(":core"))` are one module id (`me.raddatz.veyq:core:unspecified`), so the second is skipped
  together with everything under it. `:apps:expenses`' `quarkusTestRuntimeClasspathConfigurationDeployment` holds
  **16** `*-deployment:4…` modules, and **190** once its `testFixtures` edge is removed (measured with
  `./gradlew -q :apps:expenses:dependencies --configuration …`; the build file was restored afterwards). Every test
  boot of an application then fails with `UnsatisfiedResolutionException` (`EntityManager`, `ObjectMapper`, `Vertx`,
  `SecurityIdentity`). The plugin's legacy path (`-PdisableQuarkusComponentVariants=true`) finds core's main
  extensions but still loses the fixtures' `quarkus-jdbc-h2`. Upstream `main` carries the same code, and no issue
  reports it (searched 2026-12-17). The verification metadata cannot be written before this is resolved: a write now
  would record the 16-module deployment classpath, not the one a fixed build resolves.

### Remembered, to measure in the phase that needs it

- Besides the six features the guide lists, Jackson 3 changes more defaults: alphabetical property order, a
  different exception hierarchy (`JacksonException` is unchecked), and `JsonDeserializer` / `ContextualDeserializer` /
  `BeanDeserializerModifier` merged into `ValueDeserializer` / `ValueDeserializerModifier`. Kotlin module 3 changes its
  null handling. Phase 2 reads each one at the layer that configures it (§ A library's default is read at the layer that
  configures it).
- Five sites build a raw `ObjectMapper()` and write JSON that is **stored**: `HoldSnapshot`, `CaseSnapshots`,
  `GuestWriteRecords` (the evidence and hold copies, ADR 0093), and `ErasureLedger`. `TenantTermsHandler` stores JSON
  through the injected mapper. Rows that Jackson 2 wrote must still read the same under Jackson 3, and new rows must
  keep the same shape.

## Decisions

Settled by the owner on 2026-12-17 and recorded in [ADR 0166](../docs/decisions/0166-the-backend-moves-to-quarkus-4-and-jackson-3-merged-once-hibernate-orm-8-is-final.md):

1. **Build now, merge once a Quarkus 4.0.x ships Hibernate ORM 8.0 Final.** Until then the PR stays open and takes
   Renovate's 4.0.x bumps.
2. **Jackson 3 throughout, on Quarkus 4's defaults.** No `quarkus.jackson.*` line is added. The two refusals that
   matter (an explicit `null` for a required number or boolean, and trailing bytes) are held by a slice test, not by
   config.
3. **Implemented in this session**, as the named exception in `docs/ai/README.md`. The gate is `./gradlew check`, the
   MariaDB race runner and the PR's stack lanes.

## Phases

All phases are commits on one branch (`claude/quarkus-4-…`), merged as one squashed PR. The phases cannot be green one
by one: the version bump and the Jackson rename only compile together, so phase 1 is the first green state.

- [x] **0 decide** — the owner answered § Decisions; ADR 0166 records it. · Done when: the ADR exists and
      `python3 scripts/validate_changes.py` is green.
- [ ] **1 compile** — the catalog goes to Quarkus 4.0.x. `verification-metadata.xml` is written from a cold Gradle home
      on **Linux** (a `temurin:25` container; § A generated pin file is written from the substrate the release builds
      on), then pruned by the recipe. The 57 contract annotations and `NullRefused.ANNOTATION` move to
      `tools.jackson.databind.annotation.JsonDeserialize`; this is a contract edit that changes no wire shape, so the
      contracts guards are its check. Then the 20 `:core` main files, the 25 test files, and whatever Hibernate 8,
      Vert.x 5, RESTEasy 7 and fabric8 8 break next. Mobile's survived-the-strip check also looks for `tools.jackson`.
      · Done when: `./gradlew compileTestKotlin compileTestFixturesKotlin` is green under strict verification, the
      mobile build's API generation is green, and `python3 scripts/validate_request_bounds.py` plus the trust-chain
      job are green.
- [ ] **2 behaviour** — `./gradlew check` is green (about 2730 slice tests pin the request strictness, the 400 shapes
      and the gates). Two slice tests hold the refusals from Decision 2 (an explicit `null` for a required number or
      boolean, and trailing bytes after the body, each answering `400 invalid_request`), so a later default change
      turns red. One test reads a hold, case and ledger payload that Jackson 2 wrote. Flyway 13 / Quarkus 4
      `validate-on-migrate` and `ignore-future-migrations` are re-read in the extension's config mapping, and the
      styleguide line is updated. The `JsonNode.map` scan becomes a permanent guard, because the next Kotlin
      line that maps over a node compiles again (§ Promote one-shot proofs to permanent guards). `python3 scripts/run_backend_races_on_mariadb.py` is green (ORM 8's flush order is
      graph-based). · Done when: those three commands are green and pitest's threshold holds.
- [ ] **3 image and stack** — the cold-home `help check quarkusBuild pitest` runs **without** the write flag (nothing
      pruned is still fetched), `quarkusDev` starts once against the metadata, and `ThirdPartyLicenses` passes (new
      `tools.jackson` jars, dropped Jackson 2 jars and their notices removed). The Vert.x 5 PROXY-header path is
      re-read in its sources for `remoteAddress()` / `localAddress()` and for the closing of a connection that sends
      no header; `cc.privacy.retention`'s Vert.x line is updated to the version read; the stack test's `client port`
      stage is the live proof. · Done when: the PR's CI is green, including both image builds, lane L1, lane L2 (an
      upgrade from the newest release and from the major's entry on the same database: Flyway 13 meets Flyway 12's
      history), web E2E, fuzzing and CodeQL.
- [ ] **4 docs** — `src/backend/CLAUDE.md` and the styleguide, wherever they name a Jackson 2 class; the release note
      (operators: Quarkus 4 refuses a MariaDB below 11.4 at startup, which only touches an external database; API: a
      malformed body with an explicit `null` for a number or a boolean, or with trailing bytes, now answers 400). ·
      Done when: the trust-chain job and `pnpm run check` in `site/` are green (or this phase names why no page moved).

## Definition of done

The PR's CI is green on every job that #107 had red. The ADR from phase 0 exists. #107 is closed as superseded:
Renovate closes it on its own once `main` already holds the version it proposes. If it is still open after Renovate's
next run, it is closed by hand with a link to this PR, never by pushing to `renovate/major-quarkus`. Nothing in this CR
satisfies a use case, so no coverage file moves.

## Retrospective

(filled at close)
