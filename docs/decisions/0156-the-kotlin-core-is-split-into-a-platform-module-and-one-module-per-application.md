# ADR 0156 — The Kotlin core is split into a platform module and one module per application
- Status: Accepted
- Built: yes
- Date: 2026-11-22
- Model: [native-apps](../crosscutting/native-apps.md)

## Context

[ADR 0155](0155-the-web-draws-over-the-kotlin-core-application-by-application-after-a-measured-pilot.md) decision 7.1
(the owner's order, 2026-11-21): before any application's rules move to the web, the apps' Kotlin core — one Gradle
module, ~104k lines — splits as the backend did ([ADR 0079](0079-veyq-is-a-platform-memories-is-its-first-application.md)):
an application may use the platform, never the reverse and never another application. Two reasons. The direction:
the backend and the web hold it by their builds, the core held it only by a list of 18 platform files allowed to name
an application (`validate_mobile_ui_direction.py`'s `CORE_ROOTS`). And the size: one compiled JavaScript module cannot
carry a second façade without the first one's users paying for it (ADR 0155 § Consequences: the search's entry 28,189 →
59,587 B gz with Expenses' façade beside it).

## Decision

1. **Four kinds of module, the backend's directories.** `:core` (`src/mobile/core`) is the platform; `:apps:<application>`
   (`src/mobile/apps/<application>`) one per `ApplicationId`, its code in its own packages
   `me.raddatz.veyq.mobile.<application>` (unchanged, so no Swift, bridge or Android name moved for it) and its generated
   client `…mobile.api.<application>` from every spec of `contracts/api/<application>/`; `:composition`
   (`src/mobile/composition`, package `…mobile.composition`) the one module that names every application; `:testing`
   the test support the modules' tests share. Edges: `:core` none; an application `:core`; the composition `:core` and
   every application, as `api` and exported into the framework; `:testing` `:core`; the clients (`:bridge`, `:android`)
   the composition; a test set may add `:testing`.
2. **`AppKinds` is the platform's one registry, filled once.** Its members and their call sites stay; each answer for an
   application's kind is that application's part (`ApplicationKinds`: `DepotKinds`, `ExpensesKinds`, `MemoriesKinds`), asked
   with the kind, the one non-null answer taken. The composition installs the parts (`AppComposition.install()`) on every
   client's start path — Android's `VeyqApplication`, Apple's `AppModel`, the bridge's `Bridge` — before any session
   opens. A read before the install fails; the same parts again are no change; other parts fail.
3. **What read applications left the platform by one of three moves.** Lifted whole into the composition: the shell's
   model `ShellModel`, the drop, *Add here*, the share sheet, the row details, the queued tray, the picked paths and
   Swift's adapters over several applications. Narrowed into the platform: what the platform read of them (the trash's
   undo and outcomes into `NodeHeaderModel`, the shell as `ShellDoor` for an application's model). Split: the platform
   keeps the mechanism, each application registers its part — the notices' lines, the share sheet's words, the kept reads
   and what the offline store reaches through them (`ApplicationKept`), the guest pages (`GuestPage` open, each
   application's page nested in its door), and Swift's adapters over one application as extensions of the platform's
   object (an Objective-C category: Swift's call sites unchanged). **Since #1215 (entries 73–77) the composition holds
   its root alone** (`AppComposition.kt`, the web's `applications.ts`): what it lifted whole went on to the platform —
   the shell's model `navigation/ShellModel`, the drop and *Add here* over interfaces an application implements
   (`PageIntake`, `blob/LevelUploads`, `OpenCopy`), the received link's Apple door `sharing/AppleSharing` — and each
   application's pages over the shell are its own extensions of `ShellModel` (`<application>/ShellPages.kt`).
4. **What the platform keeps from the clients stays kept.** A member an application or the composition needs of the
   platform's `internal` is `@PlatformApi` — `@RequiresOptIn(ERROR)`, opted into by the core's modules alone — and
   `@HiddenFromObjC`; a constructor is opened only through a hidden `of(…)`. Swift sees what it saw before the split.
5. **One framework, one bridge library, one JavaScript package — each from the composition.** `VeyqCore` keeps its
   name and exports the platform and every application, nothing transitively; the bridge and Android depend on the
   composition; `@veyq/core-js` is the composition's library with Kotlin's per-module output, each module its own file
   (Kotlin's names: the platform's `kotlin_veyq_mobile_core.mjs`, one `.d.mts` for every module's exports), an entry
   mapped to the module file that holds its façade. Every module keeps `js()`; the targets, hierarchy, opt-ins, shared
   dependencies and the generated client are one convention in `src/mobile/build.gradle.kts`.
6. **Tests live where what they test lives.** A test of one application runs in its module, composing it alone
   (`TestApplications.install(<its part>)`, an inert part for every other application); a test across applications, of
   the composition, or of the platform that needs the composed registry runs in `:composition`'s tests.
7. **The build holds the direction.** `scripts/validate_mobile_module_graph.py` reads the settings, the build files
   and the sources: the modules are the settings' and the applications `ApplicationId`'s, the edges run as decision 1
   says, a package lives in one module, the opt-in is the core modules' and every `@PlatformApi` is hidden from
   Objective-C. The compiler refuses every import the graph does not carry.

## Consequences

- **Nothing a client sees changed but what moved.** The Apple framework's header, compared per declaration with the
  one before the split: what moved is renamed (`DerivationDeriver`, `PageMusic`, `DepotGuest.File`, …, Swift renamed in
  seven files), the moved members of `Notices`, `AppleSessions`, `AppleAudio` and `GuestAccess` are categories of the
  same classes, `KeptRead` is a class, and nothing opened by decision 4 shows. The bridge's generated bindings: the same
  types (0 removed, 0 added). Every client built and its tests passed at each step: the JVM tests case for case (1,475
  before, 1,476 after, the one added; a lost contract class caught by that comparison and restored), macOS 1,247, Linux
  1,254, Windows 1,255, the bridge 142, the web's 7,287, `@veyq/core-js`'s 94; three clean JavaScript builds one digest.
- **The search's entry alone, after the split: 27,943 B gz** (27,909 before it; ADR 0155's budget 40,960).
- **Expenses on the split, measured on a throwaway branch** (the parked move of ADR 0155 replayed onto `:apps:expenses`,
  `ecdc90588`, deleted after; the parked method): the search's entry alone **43,091 B gz, over its 40,960**; Expenses'
  net 14,315 B gz, inside its 25,600; `buildLedger` 2.07× and `checkLedger` 1.20× the TypeScript, inside 2.5× and 100 ms.
  The cost moved, not vanished: a bundler drops nothing of a Kotlin module file (its metadata calls run at load), so the
  platform code a façade needs is paid by every entry importing the platform's file — the parked move put its JSON seam
  and money's formats there. **A miss, handed to the owner** (ADR 0155 decision 2's rule); the split stays for its
  direction. Resolved 2026-11-24 (ADR 0155 § Expenses' move): the owner counts that code against the platform module's
  running budget, each entry has a declaration file of its own (a name two façades export is refused), and `:apps:expenses`
  has a conformance compilation of its own for its runners (`dist/conformance/expenses/`).
- **Build time:** a clean `:composition:jsPackage` 30.5 s against 27.0 s before the split (local, fresh processes); the
  CI `frontend` job and the Apple pre-build step were not timed apart.
- **The UI guard's core rules retired into this one**; each platform's UI keeps its own rules. Android's core UI named
  core application packages (inbox #1056, against ADR 0154 decision 3): since 2026-11-22 each application holds what it
  did in a `Holding` it registers, and the UI guard's rule (c) reads those packages (entries 29–37; Apple's is #1066).
- **The registry answers the kinds files** (inbox #1061, 2026-11-22): `:composition`'s `KindsContractTest` reads
  `contracts/platform/kinds/*.json` and asks every kind through what the apps read — `AppKinds.facts` (placement),
  `AppKinds.header` (cover, whether it shares), `AppKinds.guestDoor` per role, the share sheet's roles (`ShareSheet`,
  `LinkRow.mint`), a member's New and the folder sheet's drop box under `ShareLinks.Rules.of` (creation, `createNeeds`),
  `GuestLevel.createsFor` and core's level door with `MovePlan.hereBlock` in a guest's mode (the guest's creates and
  container) — so the core is the third client held to the files, beside the backend's `KindsContractTest` and the web's
  `kindsContract.test.ts`. `guest.writeOnlyCreates` is the backend's alone, as on the web. It found no drift. The core's
  JVM tests run in no CI job (#1085).
- **Left, named:** 82 platform-package tests run in `:composition` rather than over a played kind; the played server's
  application halves are extensions in tests (Memories' banner in its module, Expenses' Pots in `:composition`'s,
  entry 78), its platform half in `:testing`; `validate_mobile_search_names_no_application.py`
  is a second check of what the build now holds; a few kind literals remain in the composition (it may name applications).

## Alternatives considered

- **Friend modules (`-Xfriend-paths`)** for the `internal` crossings: an internal compiler flag without multiplatform
  support, against ADR 0155's rule of no experimental flag.
- **A `when` in the composition instead of a registry:** the platform's own callers (the session, the rotation, the
  offline store) read the tables, and the platform cannot see the composition.
- **A `buildSrc` convention plugin:** a second Kotlin Gradle plugin on the build's classpath beside the catalog's.
- **Keeping the platform's tests over an application's kinds by an application dependency of `:core`'s tests:** the
  platform's tests would compose applications, which is the composition's job.

## Decision log

Kept by the implementer as the decisions were taken (the owner's mandate of 2026-11-21: decided autonomously, written
down so the owner can retrace each one); each entry the question, the options, the choice and why, the evidence
(`measured` with its command, or `remembered`) and what it costs or leaves open. The `scratchpad/cs/tools/` scripts it
names were the implementation session's and are not kept.

1. **2026-11-21 — The substrate and the baseline.** Question: what tree are the "before" copies of `VeyqCore.h` and
   the bridge's bindings taken from? Options: the main checkout (shared, moving), or this worktree before its first
   edit. Chosen: this worktree, branch `claude/core-split` at `d089bffd2`, clean but for nothing (`git status --short`
   empty), copies taken by `./gradlew :core:assembleVeyqCoreDebugXCFramework :bridge:generateBindings` before any
   Kotlin edit. The native libraries (`src/mobile/build/{libsodium,libwebp,utf8proc}`) were copied from another
   checkout's build output, which `build_libsodium.py` and its twins check slice by slice and rebuild where they
   differ. Evidence: measured (the commands above). Cost: none.

2. **2026-11-21 — The registry's shape (decision 2).** Question: how does `AppKinds` reach an application's answer?
   Options: (a) a per-kind descriptor (the web's `KindDescriptor`), each kind one object; (b) one part per application
   (`ApplicationKinds`), every member asked with the kind, the one non-null answer taken; (c) a `when` in the
   composition. Chosen (b): `AppKinds` keeps every member and signature its callers and Swift read, core's own kinds
   (a folder, a kept link) answered inline, the rest `applications.firstNotNullOfOrNull { … }`; (a) would have
   rewritten every call site, (c) the platform cannot see. An application may answer for a platform kind where it acts
   for it (Depot: files shared to a folder, a link guest's upload into a folder). `AppCompositionTest` holds one part
   per `ApplicationId`, no kind owned twice, every queued write sent by one part, every per-kind member answered by at
   most one part. Evidence: measured, `./gradlew :core:jvmTest` 1470 tests, 0 failures (34 skipped live cases).
   Cost: a new per-kind member has to be added to `ApplicationKinds` and `AppKinds` both. Left open: the CR's "every
   `Create` value an application owns is answered" has no registry member to test — a `Create` is dispatched by each
   client to its own dialog, not through `AppKinds`.
3. **2026-11-21 — A second install.** Question: the CR says a second install fails loudly; Android recreates its
   model, the bridge may start twice, and every test class of one JVM installs. Options: fail on any second install;
   no-op on the same parts, fail on different ones. Chosen the second: `AppKinds.install` compares the parts it holds;
   a read before any install fails (`AppKinds read before the applications were installed`). Evidence: measured,
   `AppCompositionTest.aSecondInstallOfOtherPartsFails`. Cost: none known.
4. **2026-11-21 — The platform knew applications beyond the 18 roots.** Question: is the CR's root list the whole
   platform → application knowledge? No: the guard reads package names, not kind literals or shapes. Measured by
   `grep -rnE "\"(MEMORY|CHAPTER|FILE|DEPOT_DROPBOX|EXPENSES_POT)\"" src/mobile/core/src/*Main` outside the
   application packages and by `KeptRead`'s split: `navigation/Library.kt`'s `applicationOf` (a `when` over kind
   literals), `Notices.renameRefused` (`"EXPENSES_POT"`), `ShareWords.of` (a Memory's, a drop box's, a file's and a
   Pot's words) and `AccountOffline`'s pin reach (it walked Memories' media, Depot's files and a Pot's ledger by their
   JSON). Chosen: each becomes a registry member — `objectKinds`/`applicationOf`, `noun`, `shareWords`, `kept`
   (`ApplicationKept` with a `KeptReach` over one scope's kept answers). Cost: `ApplicationKinds` grew five members
   the CR did not list. Left: the literal `"CHAPTER"` in the lifted `QueuedTray` and `"MEMORY"` in the lifted
   `ShareSheet` (composition, which may name applications).
5. **2026-11-21 — Lift, narrow, split (decision 3), re-measured.** Lifted whole into `…mobile.composition`:
   `ShellModel`, `Drop`, `AddHere`, `ShareSheet`, `RowDetails`, `QueuedTray`, native `PickedPaths` and `NodeDownload`
   (an extension of `ShellModel`), Apple's `AppleSharing`, `FileDownloads`, `AppleQueued` (each over several
   applications or the shell). **Deviation:** `LinkForm` is not lifted — only `ShareWords.of` named applications, and it
   splits into the registry (`shareWords`); `LinkForm` stays in `session`. Narrowed: `TRASH_UNDO_MS` into
   `NodeHeaderModel`'s companion (`ShellModel.TRASH_UNDO_MS` aliases it for the clients); `ShellModel.Trashed` and
   `.Renamed` into `NodeHeaderModel` (their only platform reader; no Swift user, `grep -rn` over `apple/`); `PotModel`'s
   `ShellModel` parameter to a platform interface `navigation.ShellDoor` the shell implements (Swift passes the same
   object). Evidence: measured, `/usr/bin/python3 scripts/validate_mobile_ui_direction.py` green with the composition
   package as its only root. Cost: Android's and the bridge's Kotlin imports of the lifted names changed package.
6. **2026-11-21 — Splitting a Swift-facing object without changing Swift: extensions.** Question: how do
   `Notices`' application lines, `AppleSessions`' Pot functions, `AppleAudio`'s track save and WAV wrap and
   `GuestAccess.replace`/`replaceAsking` leave the platform? Options: new objects per application (every Swift, Android
   and bridge call site renamed); extension functions of the platform object in the application's package. Chosen the
   extensions: Kotlin/Native exports them as an Objective-C category of the same class, so Swift's
   `Notices.shared.potRefused(outcome:)` is unchanged (the Apple app compiled, decision 1's evidence below); Kotlin
   callers add one import. `Notices.isMedium` had no caller anywhere (`grep -rn isMedium src/mobile`) and is deleted;
   `uploadProblem`'s Depot codes are `UploadQueue.NAME_TAKEN`/`BUSY` now (server codes, not Depot's). Cost: a header
   diff of categories instead of members (named in entry 9).
7. **2026-11-21 — Platform types that lived in an application.** `MediaUpload.Deriver`/`Derived` (the device's tier
   service, handed to the guest views and the import) move to `media.Derivation`; `GalleryModel.Music` (the player and
   a word) to `audio.PageMusic`. `GuestPage` is no longer sealed (an application's subclass lives in another module):
   `Level` and `NotShown` stay nested, the applications' pages nest in their door objects (`DepotGuest.File`,
   `DepotGuest.DropBox`, `MemoriesGuest.Gallery`, `MemoriesGuest.Uploader`, `PotGuest.Pot`); the bridge's `when` over
   pages gets an `else` (not shown). Cost: Swift renamed in 7 files (`MediaUploadDeriver` → `DerivationDeriver`,
   `GalleryModel.Music` → `PageMusic`, `GuestPage.File` → `DepotGuest.File`, …), Android and the bridge likewise.
8. **2026-11-21 — `@PlatformApi` (decision 4) and Objective-C.** `RequiresOptIn` binds the declaring module too, so
   `:core` opts into its own marker (module-wide `optIn`); the guard's rule (d) therefore allows the platform module as
   well. Every `@PlatformApi` declaration also carries `@HiddenFromObjC`, as do the registry's parts and
   `AppComposition.applications`; `kotlin.experimental.ExperimentalObjCRefinement` is opted into per module (an API
   opt-in, `-opt-in`, not an experimental compiler flag). **Deviation:** phase 1 opens only what the registry needs
   (`QueuedSender`, `AppKinds.kept`); the other `internal` crossings show only once the modules exist and are opened in
   phase 2 from the compiler's list.
9. **2026-11-21 — Phase 1's header and bindings diffs.** Evidence: measured, `scratchpad/cs/tools/hdiff.py` (per
   `@interface`/`@protocol`, members as sets) against the copy of entry 1. Removed: `GalleryModelMusic`,
   `GuestPage{File,Gallery,Pot,DropBox,Uploader}`, `MediaUploadDerived`, `MediaUploadDeriver`,
   `ShellModel{Trashed,Renamed}`, the moved `Notices`/`AppleSessions`/`AppleAudio`/`GuestAccess` members and
   `Notices.isMedium`; `KeptRead` an enum before. Added: `AppComposition`, `ShellDoor` (and `ShellModel`'s conformance
   and its five members), `DerivationDeriver`/`DerivationDerived`, `PageMusic`, the five applications' guest pages,
   `NodeHeaderModel{Trashed,Renamed,Companion}`, the categories `Notices (Extensions)`, `AppleSessions (Extensions)`,
   `AppleAudio (Extensions)`, `GuestAccess (Extensions)`, `AppKinds.applicationOf`/`noun`/`shareWords`,
   `UploadQueue.NAME_TAKEN`/`BUSY`, `KeptRead` a class with its companion. The bridge's `bridge.rs` and `Bridge.g.cs`:
   the same types, only the moved types' package lines and order (`bdiff.py`: 0 removed, 0 added).
10. **2026-11-21 — Each client's start path.** Android: a new `VeyqApplication` (the manifest's `android:name`), since
    WorkManager's workers start a process without an activity; Apple: `AppModel.init` (the app's and the share
    extension's); the bridge: `Bridge`'s first `init`. Tests: each test class that reads the registry installs it
    (`init { AppComposition.install() }`, 62 classes). Evidence: measured, a throwaway `forkEvery = 1` on `:core:jvmTest`
    (one JVM per class, the build file restored after) green, so no class passes only because another installed first.
11. **2026-11-21 — A red that was there before.** `linux/run.py test` and `windows/run.py test` each failed 14
    `ShownVectorsTest` cases ("cannot read src/mobile/words/format-vectors.json"): neither ships that file to the
    container or the VM since the vectors were added. Fixed in both (a file this CR touches). Evidence: measured, before
    14 failed; after, Linux 1248 passed, Windows 1249 passed.
12. **2026-11-21 — The guard's intermediate state.** `validate_mobile_ui_direction.py`'s `CORE_ROOTS` becomes empty and
    the package `…mobile.composition` is the one root: it may name applications, and no other file names it (rule c3).
    Phase 3 retires these rules into the module graph guard.

13. **2026-11-22 — Where the modules' shared targets live (decision 5).** Options: a `buildSrc` convention plugin; a
    convention in `src/mobile/build.gradle.kts`. Chosen the root file: `subprojects { plugins.withId(multiplatform) { … } }`
    for `:core`, `:apps:*`, `:composition`, `:testing` (by path; `:bridge` keeps its own three targets). `buildSrc` would
    put a second Kotlin Gradle plugin on the build's classpath beside the catalog's, and the CR's tie-breaker (what the
    configuration cache accepts) is moot: the build does not enable it (`gradle.properties`, measured by reading). The
    convention declares the eight targets, the hierarchy (`native`/`bridged`/`posix`, `threaded`), the two opt-ins, the
    shared `api` dependencies (coroutines, serialization, Ktor's core, negotiation and JSON — what the platform's API
    hands its applications), the test dependencies, the tests' system properties and `generateApi`. Cost: a reader of a
    module's build file finds its targets in another file (each module's header says where).
14. **2026-11-22 — `generateApi` per module, and the generator's class path.** An application's specs are derived — every
    `contracts/api/<application>/*.openapi.yaml`, into `…mobile.api.<application>` — never listed (the backend's rule);
    the platform keeps its explicit list. The generator writes its `infrastructure`/`auth` packages for every spec; an
    application module deletes its copy and uses the platform's (one class per name on the JVM). **Deviation from the
    obvious:** moving the generator onto the root build script's classpath broke dependency verification — resolved
    beside the Android plugin, `checker-qual` became a 2.5.8 jar no build had verified (measured: `./gradlew
    :core:compileKotlinJvm` → "Dependency verification failed … checker-qual-2.5.8.jar"). The generator now runs from a
    configuration of its own in a class loader of its own (`URLClassLoader` over it, the platform class loader its parent,
    `CodegenConfigurator`/`DefaultGenerator` called reflectively), so neither classpath perturbs the other and every
    artifact was already verified. Cost: twenty lines of reflection in the build script; the CLI artifact
    (`openapi-generator-cli`) would have been a new, unverified dependency.
15. **2026-11-22 — The `internal` crossings (decision 4), from the compiler.** Opened by the compiler's own list
    ("Cannot access …: it is internal in …", "exposes its internal type"), round by round until every module compiled:
    173 declarations of the platform, 39 of the applications (which the composition's code and tests reach), each
    `@PlatformApi` + `@HiddenFromObjC` (`@HiddenFromObjC` dropped where Kotlin/Native's annotation does not exist: JVM and
    JavaScript source sets). An `internal` constructor becomes `@PlatformApi constructor`. Evidence: measured,
    `scratchpad/cs/tools/open_internals.py` over the compile logs; the header diff of entry 21 shows none of them.
16. **2026-11-22 — Where the tests went (decision 6), and a deviation.** The rule applied, by what a test file names: a
    platform test that names an application or the composition, or needs the composed registry, moved to
    `:composition`'s tests (its package kept); an application test that names another application or the composition
    moved there too; an application test that composes only its own application stays and installs its part beside
    inert parts for the others (`:testing`'s `TestApplications.install`) — unless what it asserts depends on another
    application's hook (Depot's `ImportScreenTest` counted 7 nodes of a web download only with every import hook: moved).
    **Deviation:** no platform test was rewritten over a played kind; 82 test files run in `:composition` unchanged,
    rather than being rewritten — behaviour held identical over the move outweighed a cleaner platform test set (left as
    a follow-up). `PlayedTenant` (the played server, which seals Pots and banners) was not split; it and its users are
    composition tests. One assertion moved: the guest doors' check of a Pot's wire view (`PotFixture`, an Expenses test
    helper) is Expenses' `PotViewGuestTest`. Test packages may span modules (tests only; rule (c) of the guard reads main
    sets). Evidence: measured, the JVM test cases of a scratch tree at phase 1's commit against this tree's
    (`testcase` names of every `build/test-results/jvmTest`): 1475 then, 1476 now, the one added `PotViewGuestTest`, none
    lost (a first run had lost the 12 contract cases of `SoftwareDeviceKeysContractTest`, defined in the helper's file;
    they are back in `:core`).
17. **2026-11-22 — `:testing`.** Its `commonMain` holds the old `testDevice` and the helpers every module's tests share
    (moved from `:core`'s test sets: `DeviceKeysContract` and `testPrimitives`, `PlayedImport`, `ImportFixtures`,
    `SizedVolume`, `StoreDirs`, `TestDirs`, `PlayedMapServices`, `QrFixtures`/`RepoFile`, `TestEnv`, `PlayedAudio`, and
    Memories' `AudioFiles`, now `audio.AudioFiles` since it needs nothing of Memories), its `jvmMain` the old `liveTest`;
    their `internal` dropped (support for other modules). Its packages are the platform's, so rule (c) of the guard
    exempts it, and it opts into `PlatformApi` (rule (d) allows it). The bridge's path-based `srcDir` became a
    dependency on it.
18. **2026-11-22 — The JavaScript package from the composition.** `:composition` links the library (per-module
    granularity, Kotlin's default); `:core` keeps only the `conformance` compilation's binary, which `jsPackage` copies
    (`evaluationDependsOn(":core")`). `jsPackage`, `jsPackageDev`, `jsKotlinVersion` and the KT-68281 sort moved whole.
19. **2026-11-22 — Pulled forward from phase 3.** `repo_layout.py`'s constants and helpers (`MOBILE_CORE`, `MOBILE_APPS`,
    `MOBILE_COMPOSITION`, `MOBILE_TESTING`, `MOBILE_SETTINGS`, `mobile_projects`, `mobile_core_modules`,
    `mobile_core_sources`) — `run.py` reads the modules from the settings now — and `validate_mobile_structure.py`'s
    `plan_enums` over every module, because Apple's pre-build `generate_plans.py` reads it and Memories' `TileAction`
    left `core/src`. Linux's and Windows' `run.py test` link and run every core module's test binary but `:testing`'s
    (it has none), the platform's first, the first red one's code the run's.
20. **2026-11-22 — `@HiddenFromObjC` on a subtype.** Kotlin/Native refuses a visible class implementing a hidden
    interface ("Only '@HiddenFromObjC' declaration can be a subtype of …"): `:testing`'s `SizedVolume` (a `DeviceFiles`)
    is hidden too.

21. **2026-11-22 — Phase 2's header and bindings diffs.** Against phase 1's (`hdiff.py`, the same copy of entry 1):
    first two opened constructors (`FileSave`, `OfflineStores`, whose `internal constructor` the compiler listed) showed
    as Objective-C initialisers and four `QueuedNodes` constants as properties — an `@PlatformApi constructor` cannot be
    hidden (`HiddenFromObjC` takes no constructor). Chosen: the constructors stay `internal`, each opened through a
    hidden companion's `of(…)` (Depot's file page and Memories' lightbox, the composition's tests call it); the constants
    carry `@HiddenFromObjC`. After: the semantic diff against the pre-split copy equals phase 1's line for line
    (`diff header-p1.sem header-p2.sem` empty); the bindings: 0 types removed, 0 added. Evidence: measured.
22. **2026-11-22 — The JavaScript package's file names (decision 5), a deviation.** Kotlin's per-module output names a
    dependency's file after its library, not its project: the platform's is `kotlin_veyq_mobile_core.mjs`, each
    application's `kotlin_veyq_mobile_apps_<application>.mjs`, the composition's (an empty shell importing Ktor's client
    for its registration) `veyq-mobile-composition.mjs`, and one `.d.mts` for every module's exports,
    `veyq-mobile-composition.d.mts`. `js { outputModuleName }` on `:core` renames only a binary `:core` links itself, not
    the file the composition's link writes for it (measured: set, rebuilt, unchanged). Chosen: the entry follows
    Kotlin's names — `./search` → `dist/kotlin_veyq_mobile_core.mjs`, its types the one `.d.mts` — rather than a rename
    step after the link (a second rewrite of Kotlin's output beside KT-68281's). The CR's "`./search` stays
    `veyq-mobile-core.mjs`" does not hold; the package's tests name the new files. Cost: an entry's types are the
    whole package's (types only, no bytes).
23. **2026-11-22 — The search alone after the split.** `@veyq/core-js/search` bundled as the web bundles it
    (`src/slice.test.ts`, Node 22.23.3): 27,909 B gz at phase 1's end, 27,943 B gz after the split (+34, per-module
    output), within 40,960; the refine's 28,189 was measured before phase 1. Evidence: measured, `npx vitest run
    src/slice.test.ts` in `src/packages/core-js` after `pnpm run build`.

24. **2026-11-22 — The module graph guard (decision 7).** `scripts/validate_mobile_module_graph.py`, beside the backend's,
    buildless: (a) the settings' includes equal the module directories, and `:apps:*` equals `ApplicationId`'s entries both
    ways; (b) the edges of decision 1, a test edge being one inside a `<set>Test.dependencies { }` block — and, beyond the
    CR, the composition must `api` and `export` the platform and every application (a client would not see one it
    forgot); (c) a package in one module, an application's only in its own, `…composition` only in `:composition`, and a
    file's package its directory's (moved from the UI guard); `:testing` exempt; (d) the opt-in only in the core's
    modules — including the convention's `isCoreModule()`, read for the paths it names; (e), beyond the CR: every
    `@PlatformApi` of a common or native main set carries `@HiddenFromObjC` (decision 4's "hidden from Objective-C", held
    by text where the header diff holds it only per run). Its first run read no edge at all — `kotlin_lexer.mask` blanks
    string literals, and a project's path is one — and a first bite of (d) passed for the same reason: both now match the
    raw text and keep a match only where the masked text still holds its code. Evidence: measured, the bites of entry 25.
25. **2026-11-22 — The bites.** Each planted in the real tree, the guard run, the file restored with `/bin/cp -f` (a planted
    file removed), `git status` clean after (`scratchpad/cs/tools/bite.py`): `implementation(project(":apps:depot"))` in
    `apps/expenses/build.gradle.kts` → (b) "an application uses the platform alone"; `project(":apps:memories")` in
    `core/build.gradle.kts` → (b) "the platform names no other module"; a `package me.raddatz.veyq.mobile.expenses` file
    under `core/src/commonMain` → (c) "is the application `expenses`'s, in :core"; an `ApplicationId` entry `NOTES` → (a)
    "has no module :apps:notes"; `PlatformApi`'s `optIn` in `bridge/build.gradle.kts` → (d) "only the core's modules do";
    `:bridge` added to `isCoreModule()` → (d); `:testing` dropped from the settings → (a) "a build file the settings do
    not include"; `@HiddenFromObjC` removed from `AppKinds.queuedSender` → (e). All eight red (exit 1), each with its
    named message. The eight are pinned as `validate_guard_gaps.py` cases 108–115, so a loosened rule goes red there:
    measured, `/usr/bin/python3 scripts/validate_guard_gaps.py` → "112 pinned case(s) hold".
26. **2026-11-22 — What retired, what stayed.** `validate_mobile_ui_direction.py` loses (c1)–(c3) and `CORE_ROOTS`
    (empty since phase 1) and keeps the platforms' UI rules (a)/(b). `validate_mobile_search_names_no_application.py`
    stays, pointed at `repo_layout.MOBILE_CORE`: it says why before a build does, and docs and an ADR name it; with the
    split it is a second check (follow-up: retire it in a doc sweep). `validate_mobile_structure.py` reads every module's
    main sources but `:testing`, ordered as one tree of source sets (`<set>/kotlin/<path>`), so `generate_plans.py`
    writes the plans in the order it did — measured: `Plans.swift` from phase 1's tree and from this one over the same
    header, `diff` empty (in module-path order Memories' `TileAction` came first).
27. **2026-11-22 — Inbox #1056, decided against ADR 0154 decision 3.** Android's core UI naming a core application's
    package (11 files of `android/core/`, measured) breaks decision 3 — the core UI reaches an application only through
    the platform's registry. Not fixed here (the CR changes no UI; the composition still carries every module to
    Android); routed: the row is `refined`, its next step a CR that moves those holdings behind Android's `apps/`
    registry and widens the UI guard's rule (a) to core application packages, and asks the same of the other platforms.

28. **2026-11-22 — Phase 4: the measurement ADR 0155 waits for.** Substrate: a throwaway branch
    `claude/core-split-p4-measure` from phase 3's `7f4d2f3e3` in a worktree of its own; the parked branch's whole diff
    (`git diff eb1ec9be1 7b8af11cf`, its five commits; none of their files changed on the way to this branch's base) applied
    with its Expenses paths rewritten onto `:apps:expenses` and two moved tests onto `:composition`; conflicts resolved —
    the parked per-file entry writer of `:core:jsPackage` dropped (with modules, an entry is its module's file:
    `./expenses` → `dist/kotlin_veyq_mobile_apps_expenses.mjs`), the slice test kept the parked method (esbuild over
    `export *` of the entries' files, minified ESM, `@noble/*` external, gzip 9, Node 22.23.3); committed there as
    `ecdc90588`, then the branch and its worktree deleted. Measured (`npx vitest run src/slice.test.ts`; the bench
    `scratchpad/p2-gen/bench.mts`, median of 15 after 3 warm-ups, three runs each way):
    - **search alone: 43,091 B gz** (122,812 minified) — **over the 40,960 budget**; it was 27,943 on the split
      without Expenses. The platform's own code in the search's bundle grew from 26,271 to 45,253 B minified: what
      Expenses' façade uses of the platform (the parked move put its JSON seam `json/` and money's formats in `words/Shown`
      into the platform) lives in the platform's file, and a bundler drops nothing of a Kotlin module file (its
      `initMetadataFor…` calls run at load). Per-module output moves the cost from Expenses' file into the platform's.
    - Expenses gross alone 61,619 B gz; search and Expenses together 63,600; **Expenses' net = 63,600 − 43,091 − 6,194 =
      14,315 B gz**, within 25,600.
    - the `.d.mts`: one for every module (`veyq-mobile-composition.d.mts`), all 28 of the façade's `external interface`
      shapes in it — the per-file defect is gone; but with one declaration file the entries share their types, so the
      parked `entries.typetest.ts` (a name of one façade must not resolve through the other's entry) is red.
    - 21 decode cases red: Expenses' decode runner (`jsConformance/…/DecodeRun.kt`) has no conformance compilation in
      `:apps:expenses` (the platform's is the only one); the 384 other package tests, Expenses' vectors through the
      module among them, pass.
    - time: `buildLedger` 79.2–81.6 ms against the TypeScript's 37.5–40.2 (2.07× at the medians), `checkLedger` 4.94–5.06
      against 4.18–4.37 (1.20×), the answers identical (one digest) — within decision 7.3's 2.5× and 100 ms; the read
      into the handle once 40–43 ms.
    - the web's `SearchField.test.ts`: 61 passed — the parked branch's red does not come back.
    The gate misses on the search alone; per the mandate the number goes to the owner and the split stays. What it says
    for Expenses' resumed move: the platform code a façade needs must not sit in the module every other entry imports
    (a module of its own for the JSON seam and the shared formats, or those parts in `:apps:expenses`), the entries need
    a declaration file each, and an application needs a conformance compilation of its own for its runners.

29. **2026-11-22 — Inbox #1056 built (cr-android-core-ui-through-the-registry, harvested here).** Substrate: branch
    `claude/android-coreui` from `961f96c1f`, clean but for nothing of this work; `:android:assembleDebug` green before the
    first edit. A CR or none: the work moved ~1000 lines out of Android's `AppModel` into three applications and added a
    registry member and a guard rule — CR-sized (`docs/ai/README.md` § The pipeline); written, built, harvested into this
    log and ADR 0154's Consequences, deleted. Cost: none beyond the file.
30. **2026-11-22 — The mechanism.** Options: (a) keep `AppModel`'s per-application members, typed through core-UI
    interfaces (the core UI would still build each application's model through the composition and hold it);
    (b) one `AndroidViewModel` per application (its own scope; the tenant's moments would need a bus between view
    models); (c) one `Holding` per application inside the one `AppModel`, registered through the registry
    (`ApplicationUi.holding`, a typed `HoldingKey`), built once in registration order, reached by the application through
    an extension it declares (`model.memories`). Chosen (c): one lifecycle and one scope as before (a rotation keeps the
    same objects), the registry the only edge, the call sites `model.<application>.x`. Evidence: remembered (Apple's
    `AppModelHeld.swift` already keeps Memories' stored state apart, though in core). Cost: `AppModel` opens seven
    members as `internal` (`shellModel` and `tenantSession` read-only, `readRowDetails`, `refreshLists(t)`,
    `appLanguage`, `followLevelView`, `rowDetail`); `held` casts once by its key.
31. **2026-11-22 — The tenant's moments, one hook each.** Question: one "closed" hook or one per moment? The old code
    closed different things at each: a lock closed a Memory's Music view, its dialogs and a profile's section but kept
    the gallery and the uploads; a sign-out closed those and the gallery, the media and Depot's uploads; showing a tenant
    closed the pages first and built the models after the shell. Chosen one hook per moment (`leave`, `shown`, `locked`,
    `signedOut`, `personOpened`, `listsRead`), each closing exactly what its moment closed — measured by reading the
    removed lines against each override (`git show f4e302d59`). Cost: six hooks where one would read simpler.
32. **2026-11-22 — The flows the core asks.** Each preserves its answer: *Add here* and a drop go to the target's
    application (`AddHere.Gallery`/`DropTarget.Gallery` Memories', `AddHere.Level`/`DropTarget.Level`/`Row` Depot's;
    none answering, the composition's drop with no uploads, as before with none built); a drop on the app reaches the open
    object where an application says it takes it (Expenses' `takesDrop`, the old `PotShare.takesDropOn`); the header's
    `closeOpen` is `trashed`; a Pot's copy sheet is Expenses' by its kind, every other kind's the composition's with no
    Pot (the Pot only ever reached `duplicateOpen`, which `AppKinds.copiesByOpenModel` gives a Pot alone — measured by
    reading `MoveSheet.kt:233` and `ExpensesKinds.kt:93`); a row's last line is `rowLines`; a link guest's tiers are the
    registered `deriver`. Level *Add here* says no notice: the old line said Memories' `MediaUploads.notTaken`, but a
    level takes any file (`FolderShare.answer`'s intake is `{ true }`), so its refused count is always 0 — measured by
    reading. "Send a copy" keeps its check at confirm time: the file's header hands the shell a `SendCopy` whose name and
    type are read when the person confirms. Cost: eleven questions on `Holding`, each a default for the applications that
    do not answer.
33. **2026-11-22 — The tray.** Options: the tray's actions on the platform's `UploadQueue` directly (they are
    `queue.cancel`/`retry`/`acknowledge`, `DepotUploads.kt:312–317`); or through Depot. Chosen through Depot's
    `LevelUploads` (`tray`, its actions, New's `upload`/`uploadFolder`): the tray shows a folder being prepared (Depot's
    state) and is hidden while no tenant's uploads exist, as before. Cost: four one-line delegations.
34. **2026-11-22 — The small files.** `AudioEnds` and `MediaDerive` move to `apps/memories/` (their only users Memories'
    music and media; `MediaDerive` follows `MediaUpload`'s spec); a Memory's date text and the world view (`MemoryLocation`'s
    constants) move beside their only callers; the music bar's lengths are `Shown.length` (`MusicQueue.formatLength` is
    exactly that, `MusicQueue.kt:63`); a Depot tab's icon reads the kind literal `"DEPOT_DROPBOX"`, as `kindIcon` beside it
    does (the guard blanks literals: its documented limit); two imports were unused. Nothing in `src/mobile/core/` or
    `src/mobile/apps/` changed: the registry answered every question.
35. **2026-11-22 — One drawing change.** The link bar's per-kind actions are one slot (`KindPage.guestActions`), drawn
    where the file's were, before *Keep*; a Memory's music, after *Keep* before, moves left of it. Options: two slots to
    keep the order; one. Chosen one (the order of two icons on a guest's bar is no plan of the core's). Cost: that icon's
    place.
36. **2026-11-22 — The guard.** `validate_mobile_ui_direction.py` gains rule (c) — no Android core UI file names
    `me.raddatz.veyq.mobile.<application>` or its generated API `…mobile.api.<application>` (read over the masked text, so a
    comment is none) — and its rule (b) reads core application packages too. Bites, each planted in the real tree and
    restored with `/bin/cp -f`: Depot's `DepotUploads` imported into `core/UploadTray.kt` → red (c); a spaced
    `me . raddatz.veyq.mobile.api.expenses` in `MainActivity.kt` → red (c); Expenses' `PotModel` imported into Memories'
    `MemoryScreen.kt` → red (b); the name in a comment → green. On the tree before (`b2656a816`, in a throwaway worktree
    with the new guard) → 104 violations in 11 files, the inbox's 11. `validate_guard_gaps.py` pins cases 116 and 117.
    Limit, documented: a type reached without its name (an inferred `val` of what a composition function returns).
37. **2026-11-22 — The other platforms.** Apple's core UI names the core applications' Kotlin types through the
    framework (`GalleryModel`, `PotModel`, `DepotUploads`, … in 6 files of `Veyq/Core/`, measured by `grep -rlwE` over
    the names); Linux's and Windows' reach applications through the bridge, a composition root, and their core UIs carry
    application-shaped bridge names (10 and 5 files, an unclassified grep). Not this CR's (Android's; Apple's build and
    pass need the Mac): inbox #1066. Cost: Apple's half of decision 3 stays open.
38. **2026-11-22 — Inbox #1066 built (cr-native-core-uis-through-the-registry, harvested here).** Branch `claude/coreui-registry` from `36516924f`, clean but for nothing of
    this work. CR-sized (three platforms, a registry member per platform, a guard rule per platform), so written, built,
    harvested into this log and ADR 0154's Consequences, deleted, as #1056's was. Cost: none beyond the file.
39. **2026-11-22 — The classification.** A read-only sweep (an Explore agent) classified every application-shaped name in
    each core UI: an application's type or wire part the core UI holds or drives (moved), a platform or composition type
    that only sounds applicative (`ShellModel`, `AddHere`, `DropTarget`, `QueuedOpen`, `MusicPlayer`, `MapServices`,
    `UploadQueue` — kept), a kind literal or an action's name (kept: the guard's documented limit, as Android kept
    `"DEPOT_DROPBOX"`). It found what the inbox row did not: `AppleMemories` and `AppleDepot` are application objects
    (`…mobile.memories`, `…mobile.depot`) whose generic helpers (watch a state, a picked file's source) the core UI used
    everywhere, and `AppleSessions.openReceipt`/`AppleAudio.floatWav` are application extensions. Measured with the new
    guard on the tree before (a throwaway worktree of `36516924f` with this CR's guard): **200 violations** — Apple 184 in
    19 files (`AppModel.swift` 118, `AppModelHeld.swift` 20, `GuestLinks.swift` 14, …; 2 of them Depot's UI naming
    Memories' `AppleMemories`, rule (b)), Linux 9 in 4 (`home.rs`, `receipt_viewer.rs`, `said.rs`, `uploads.rs`), Windows 7
    in 3 (`RowDates.cs`, `Uploads.cs`, `ReceivedView.cs`). After: 0.
40. **2026-11-22 — Apple's mechanism.** Options: (a) a base class `Holding` as Android's; (b) a protocol `Holding` with its
    defaults in an extension, each application's an `@Observable final class`, registered as `ApplicationUi.holding: (AppModel)
    -> any Holding`, built once (lazily, at first use) in registration order (`Registry.registered()`), reached by the
    application through an extension it declares (`model.memories`, `model.depot`, `model.expenses`) over `AppModel.held(T.self)`
    — the type as the key, Android's `HoldingKey`. Chosen (b): `@Observable` on a subclass of a plain class is the macro's
    weak spot, and a protocol's requirements dispatch to the conformer as an abstract class's open members do; SwiftUI
    observes each holding's own stored properties, so views redraw as before. Evidence: measured, both Apple builds green.
    Cost: `AppModel` opens `refreshLists`, `readDetails`, `syncInbox`, `galleryMusic`, `Picked`, `levelLabel`, `sharedDir`
    as internal and gains `setRowDetail`, `shareTaken`, `holdingsOpen`, `levelUploads`, `deriver`, `editing`.
41. **2026-11-22 — The tenant's moments on Apple.** Android's hooks, the same names: `leave` (before a tenant is shown:
    Memories closes its gallery and the lightbox windows' galleries, Depot its file page), `shown` (Expenses' `PotModel`,
    Depot's `DepotUploads`, Memories' `MediaUploads` handed over or closed as before), `locked` (Memories' curation dialogs),
    `signedOut` (Depot's uploads and file, Memories' gallery and media; the Pot stays as before), `listsRead` (the file page
    reloads). `show(_:)` now asks `leave` before the shell is built and `shown` after; the maps, the share's handoffs and the
    music, which the old `openMedia` called, are core's and run after every `shown`. The two sign-out blocks are one
    `closeTenant()`. Evidence: measured by reading each removed line against its hook (`git diff` of `AppModel.swift`).
    Cost: an open gallery closes a moment earlier in `show` (before the shell, not after the uploads) — nothing draws between.
42. **2026-11-22 — The flows Apple's core asks.** `addHereTarget` (Memories' gallery on screen, else the level),
    `addHere` (Memories a gallery, Depot a level, each in the app and in the share extension; the holding ends the share
    through `AppModel.shareTaken`), `drop` (Memories a gallery, Depot a level or a row; none answering, the composition's
    drop with no uploads), `pickUp` (a handoff's Memory or folder), `takesDrop` (an open Pot), `moveSheet` (a Pot's copy by
    the open Pot, every other kind's with `pot: nil`, as Android's entry 32 measured), `trashed`, `openQueued` (a held Pot
    entry), `adopt`/`release` (a link's gallery, file and Pot held in the member's place), `editing` (Expenses' editor open
    over a guest's page), `levelUploads` (Depot's tray and New's uploads), `deriver` (Memories' `MediaDeriver`; a Mac's
    Depot import and a link guest's upload ask it). Two answers differ from before by reasoning: a level's *Add here* says
    no `MediaUploads.notTaken` (a level takes any file, `FolderShare.answer`'s intake is `{ true }`, so its refused count is
    0 — Android's entry 32); the handoffs are picked up once the shell is built (`shellModel != nil`) instead of once both
    Memories' and Depot's uploads exist — both are built in `shown`, before any pick-up. Evidence: measured by reading.
43. **2026-11-22 — `ApplePlatform`, the minimum the registry lacked.** The core UI watched states, made a picked file's
    source, read a reader's range, handed derived tiers and walked a dropped folder through `AppleMemories`/`AppleDepot`.
    Options: name them in core through the registry (each a closure — noise for what no application decides); move the
    helpers out of `apps/` (barred: other sessions work there); add them to the composition's `appleMain`. Chosen the
    composition: `composition/…/ApplePlatform.kt` (`watch`, `source`, `urlOf`, `readRange`, `derived`, `found` over its own
    `Entry`/`EntryKind`, so core's folder walk names no Depot enum), held by `ApplePlatformTest` (appleTest). Every Swift
    `CoreState` watch goes through it, an application's too, since `CoreState` takes its `Watch`. Cost: `AppleMemories`'
    `watch`/`source`/`urlOf`/`readRange`/`derived` and `AppleDepot`'s `source`/`found`/`FolderFile` are no longer called
    from Swift — left in `apps/` (not this CR's to touch), a cleanup for whoever next edits those files.
44. **2026-11-22 — What an application presents over the shell.** Depot's uploads' alert (`DepotUploads.said`), "Send a
    Copy…"'s question and share sheet, and a file's Replace picker sat in `ShellView`. Options: core draws them over a
    protocol (it would name Depot's `Said`); the application draws them in a slot. Chosen a slot, `ApplicationUi.shell`,
    drawn in the shell's `.background` (where the uploads' alert already sat on a view of its own); the folder's
    "preparing" overlay and the tray read `LevelUploads.tray` (`TrayShown`, Android's shape). Cost: none seen — an alert
    or a picker presents the same from any view of the window (unclicked, below).
45. **2026-11-22 — The link bar's per-kind actions.** `KindPage.guestActions` (Android's slot): Depot's file download and
    replace (`GuestFileActions`, moved from `GuestLinks.swift`), Memories' music button; drawn where they were, before
    *Keep*, in the same order. Cost: the toolbar group gets them through an `AnyView` (unclicked, below).
46. **2026-11-22 — The small files.** `AppModelHeld.swift` → `Apps/Memories/MemoriesHeld.swift`; `MediaTiers.swift`
    (`MediaUpload`'s spec) and `AssetMeasure` (a Memories protocol) → `Apps/Memories/`, the asset's length staying core's
    `AssetLength` for the debug build's `DevAudio`; `MemoryDateText` and `MapMath.framing` (`MemoryLocation`'s world view) →
    `Apps/Memories/MemoriesFormats.swift`; the Depot tab's icon reads the kind literal `"DEPOT_DROPBOX"` (Android's entry 34).
47. **2026-11-22 — Linux.** The core UI named Memories' dates (`home.rs`, `said.rs`), Depot's Replace (`uploads.rs`) and
    Expenses' receipts (`receipt_viewer.rs`). Moved: a member's and a guest's Replace → `apps/depot/replace.rs` (the guest's
    reached through the page, `Page::act("replace")` on a `GuestFile` wrapper, so `received.rs` names no Depot call); the
    receipt viewer → `apps/expenses/receipt_viewer.rs`, its page rendering staying core's as `core_ui/pdf_render.rs` (a
    file's PDF and the Emergency Kit draw it, with its two tests); a Memory's date text and the ask → `apps/memories/dates.rs`,
    `home.rs` keeping only the rows' lines by node id (`lines_asked`, `lines_arrived`) — Memories' list asked them already
    (`ApplicationList::around`), so no registry member was needed. Left, named: `header::doer`'s action names and kind
    literals (strings, not types — the guard's limit), the generic Refresh's action named `pot-refresh`, the WRITE_ONLY
    upload pages (core kinds, ADR 0154), and `bridge/mod.rs`'s quiet `Answer::PotOpened` (the host's mirror of the whole
    wire, not read). Cost: the dates' stderr line says how many dated, no longer of how many.
48. **2026-11-22 — Windows.** `RowDates` → core's `RowLines` over a new `ApplicationUi.RowLines` (Memories registers
    `MemoryDates.Lines`, which holds the date text); Replace → `Apps/Depot/FileReplace.cs` (`Member`, `Guest`),
    `PageHost.Replace` removed, `GuestHost.Received` and `KindBody.GuestReplace` added so the link's bar asks the page. Left:
    `HeaderPlan.DownloadsByPage`'s kind literals, `ShellView`'s held Pot entry (it holds the composition's `QueuedOpen`
    and calls the page's generic `OpenHeld`), `Words.PotRefresh` as Refresh's label. Cost: the list redraws when a row's
    line differs, no longer when a date's record differs with the same text — nothing visible.
49. **2026-11-22 — The guard.** `validate_mobile_ui_direction.py` rule (c) per platform. Apple: an index of what each
    `src/mobile/apps/<application>` module hands Objective-C (top-level non-private, non-internal classes, interfaces,
    objects, type aliases, a file's `…Kt` facade; top-level extensions as a `.member(` call; `@HiddenFromObjC`/`@PlatformApi`
    none), less the platform's and composition's names; (b) reads it too. Its one exception: `.memories`/`.depot`/`.expenses`
    (an application's holding extension) are `ApplicationId`'s cases as well. Linux and Windows: the wire's serial names,
    owned by prefix (`WIRE_APPLICATIONS`, the rest `WIRE_PLATFORM`; an unclassified dotted prefix is red), read where a file
    names the wire (`wire::`, a variant's `Call::`/`Answer::`/…; on Windows a variant, or a type bare unless the name is a
    prefix alone, which .NET's `File` would match); `ReceiptPages` is shared (`WIRE_SHARED`: Depot's `File.Pages` answers
    with it); Linux's `src/bridge/` is not read. Options for the desktops: the generated bindings' types (no checkout holds
    them: generated at build); the Kotlin bridge's dispatch (names the models, not the hosts' names); the serial names
    (chosen: the wire file is the generator's input). Bites in the real tree, each restored with `/bin/cp -f`: Apple core
    `GalleryModel` → red (c); Apple core `.replaceAsking(` → red (c); Apple Expenses `FileModel` → red (b); Linux core
    `Call::FileChooseReplace` → red (c); Linux core `use wire::{MemoryDateShown, …}` → red (c); Windows core
    `Call.FileChooseReplace` → red (c); `GalleryModel` in a Swift comment → green. Cases 118–125 in
    `validate_guard_gaps.py`. Limits, documented in the docstring: a concatenated nested name (`GalleryModelState`), an
    extension property, a wire type carried from an application's package as a field (`PotView.SettleRow`), a prefix-less
    name starting with a platform prefix (`PersonMemoriesShown`).
50. **2026-11-22 — The checks.** Each measured on the branch: the XCFramework
    (`./gradlew :composition:assembleVeyqCoreDebugXCFramework`, exit 0), `xcodegen` (0), the macOS ad-hoc build
    (`xcodebuild -target Veyq -sdk macosx CODE_SIGNING_ALLOWED=NO`, BUILD SUCCEEDED) and the iOS simulator SDK compile (the
    same with `-sdk iphonesimulator`, the share extension among it, BUILD SUCCEEDED); `:composition:macosArm64Test --tests
    '*ApplePlatformTest*'` (4/4, its two bites red); Linux `run.py build` (clippy `-D warnings`, `cargo test`: 106, exit 0)
    and `run.py test` (exit 0); Windows `run.py build` (the app, Veyq.Drive and both test projects green — 6, 6 and 76
    tests — then exit 3 at PdfWebTest, which needs a registered scheduled task, as expected) and `run.py test` (exit 0);
    `:composition:jvmTest` (458) and `:bridge:jvmTest` (142), 0 failures; every `scripts/validate_*.py` green
    (`validate_mobile_words.py`'s one exception for the Pot create sheet's `currency(code:)` moved with it to
    `ExpensesHolding.swift`); `validate_guard_gaps.py` (122 cases hold). **Not run:** any pass — the Mac and the VM's UI
    are the owner's; what is owed is inbox #1066's row.

51. **2026-11-22 — The kinds held to their files: a test, not generation (inbox #1061).** Options: generate a Kotlin table
    from `contracts/platform/kinds/`; a test over the code as it is. Chosen the test: the facts are not one table in the
    core but answers spread over the registry, the share sheet, the guest level and the move plan — a generated table
    would be read by none of them unless each were rewritten onto it, and the backend and the web chose the same shape.
    Placed in `:composition`'s `jvmTest` (the one module where every application is installed, read by `veyq.repoRoot`
    as `PlansAreTheWebsTest` reads the web's source), not `commonTest`: `readRepoFile` throws on JavaScript and the facts
    are platform-free. `guest.writeOnlyCreates` is not answered — the schema names it the backend's alone, the web does
    not answer it either, and the drop page creates `"FILE"` by a literal in `DepotGuest`. Cost: a fact the core asks
    nowhere has nothing to hold.
52. **2026-11-22 — The kinds files are an input of every `Test` task.** The first bite (the files mutated) ran green:
    Gradle took the test as up to date, since no `Test` task declared the files. `src/mobile/build.gradle.kts` adds
    `contracts/platform/kinds` beside the import cases. Evidence: measured, the same mutation then red.
53. **2026-11-22 — Bitten from both sides.** Measured, `./gradlew :composition:jvmTest --tests '*KindsContractTest*'`:
    green on the files as they are (7 tests); with the files mutated (a chapter without a cover, a guest creating a
    Memory, a folder rooting a WRITE_ONLY link, a kept link nowhere in a folder, a drop box needing nothing) 5 of 7 red,
    each on its fact; with the code mutated (a Pot not at the root, a drop box without a cover, a Memory's sheet without
    its upload link, `MovePlan`'s guest let into any kind) 4 of 7 red, each on its fact. Both restored.
54. **2026-11-22 — No guard and no CI job here.** The core's JVM tests run in no CI job (`grep -n jvmTest
    .github/workflows/*.yml`: none) — wiring the suite in is a decision of its own, filed as #1085; no guard either, the
    test is the check (docs/ai/README.md rule 3).
55. **2026-11-22 — The core's JVM tests are a Checks stage (inbox #1085, the coordinator's yes).** A job of its own,
    `kotlin-core`, in `checks.yml` beside `frontend` and in `green`'s `needs:` (validate_release_identity.py assertion 9
    found it missing when it was dropped: bitten). Options: a step in `frontend` (which already runs src/mobile's Gradle
    for `@veyq/core-js`); a job of its own. Chosen the job: a red core test then reads as the core's, not the web's, and
    the two run in parallel. The tasks are selected by name (`jvmTest`), not listed, so a module added to the build is
    in without a workflow edit; `--continue` so one module's red hides no other's.
56. **2026-11-22 — A JDK alone, on Linux.** `:android` configures with no Android SDK (no `local.properties`, no
    `ANDROID_HOME`): measured, `env -u ANDROID_HOME -u ANDROID_SDK_ROOT ./gradlew jvmTest --dry-run` in a worktree with no
    `local.properties`, BUILD SUCCESSFUL, no `:android` task in the graph — so no SDK setup step, no property to skip
    the module. Without `:bridge` the graph holds no Kotlin/Native task (`… jvmTest -x :bridge:jvmTest --dry-run`: none).
57. **2026-11-22 — The bridge's JVM tests run in `app-inputs`, on macOS.** `:bridge:jvmTest` depends on
    `linkDebugSharedLinuxArm64` and `linkDebugSharedMingwX64` (`BridgeHeaderTest` reads the headers Kotlin/Native writes
    beside them), which need libsodium, utf8proc and libwebp built; `core/sodium/build_libsodium.py` builds Apple's slices
    unconditionally through `xcrun` (read, not run on Linux), so on ubuntu the job would need Xcode. Options: the whole
    job on macOS (ten times a Linux minute, for six modules that need none of it); teaching the libsodium script to skip
    Apple's slices off a Mac as `build_libwebp.py` does (unproved on a Linux host here, and widens this change into the native
    build); the bridge's tests in `app-inputs`, which has just built the same toolchain and libraries. Chosen the last.
    Cost: the bridge's tests wait for `app-inputs`' inputs.
58. **2026-11-22 — What the first run found.** Measured, the job's command through `scripts/run_pipeline.py --job
    kotlin-core` and directly: `UnlockForgetTest` red on this Mac's volume (2.7 % free, under ADR 0140's 5 % floor: every
    queued write refused) — it opened its stores on the host's volume, not on `SizedVolume` as the other offline tests do;
    fixed. Under a load of 12–20 two more were red once and green alone: `QueuedOverlayTest`'s offline mark (#1100) and
    the bridge's `AccountFlowsDispatchTest` 10 s wait (#1101); filed, not waved through. The core's native test tasks
    run in no CI job either (#1102). The job green, measured: `scripts/run_pipeline.py --job kotlin-core` at the
    workflow's commit, 3.9 min, five `jvmTest` tasks executed, every step but the wrapper JAR's check (GitHub's alone);
    `:bridge:jvmTest` alone 1.7 min, green.
59. **2026-11-23 — #1100 was a product race** (cr-native-test-races). `QueuedOverlayTest`'s red was a gallery's marks
    read landing over a mark queued while it was in flight; fixed in `ItemMarks` and harvested into
    [ADR 0153](0153-the-apps-queue-a-persons-own-additions-made-offline-sealed-to-the-device-and-send-them-through-the-online-write-path-expenses-joins-the-store.md)'s
    Consequences, where the offline writes' rules live.
60. **2026-11-23 — #1101 was the test JVM's cold start, not the flows' cost.** Measured (`./gradlew :bridge:jvmTest`,
    load 7–10, a probe around `AccountFlowsDispatchTest.signedIn`, removed after): the class runs first in the JVM, its
    first sign-in took 295 ms, each later one 0 ms, the whole class 2.7 s — Argon2 at the suite's one parameter set
    (`V1.ARGON`, which `decodeKdfParams` holds every wrap to, so a test cannot lower it) and the played flows are well
    inside the budgets, and no wait is on the wall clock but the timeout itself. The bridge runs on `Dispatchers.Default`
    threads over real crypto, so a virtual clock does not apply. Chosen: the JVM's first bridge call (`Drive.kt`'s
    `askWithPayload`, whichever test makes it) waits up to 60 s, every later call keeps its own 10 s — the budget stays a
    hang's detector for an answer and stops charging class loading to it. Rejected: raising every budget (it would hide
    a real hang for six times as long in each of ~140 tests), and a warm-up call per class (it moves the cold start, it
    does not remove it). Not bitten by a test (it is the harness's budget, not a rule); the probe is the measurement.
61. **2026-11-23 — The live tests that keep anything read no host volume.** Seven of `composition`'s live tests
    (`LiveOfflineTest`, `LivePinsTest`, `LiveQueuedTest`, `BannerLiveTest`, `MusicLiveTest`, `PersonProfileLiveTest`,
    `PlacesLiveTest`) opened their device's offline store over the host's volume, so on a machine under 5 % free each
    keep was refused (ADR 0140 decision 8) as `UnlockForgetTest`'s was (#1085); each now sets `offlineFiles` to a
    `SizedVolume`. Found by `grep -rn "offlineRoot" src/mobile/*/src/*Test` — no other test opens a store without one.
62. **2026-11-23 — The core's native tests are Checks stages (inbox #1102).** Each native test task runs where its
    binary can run: `macosArm64Test` in `app-inputs` (macOS, the one host that can, beside the libraries `inputs` has
    just built; `--continue`); the Linux and Windows test binaries are **linked** there too (`linux/run.py test-inputs`,
    `windows/run.py test-inputs`, new verbs: `test`'s link alone) and **run** by two new jobs that need it —
    `kotlin-core-linux`, one leg per architecture on its own runner (`ubuntu-latest`, `ubuntu-24.04-arm`), natively,
    through `linux/run.py test --prebuilt` in the Fedora container a developer uses (Berlin's zone, gnome-keyring's
    Secret Service, the probe without a bus and without libsecret); `kotlin-core-windows` on `windows-latest` through
    `windows/run.py test --prebuilt` with `VEYQ_WINDOWS_SSH=local`, as `msix` builds there. Both are in `green`'s
    `needs:` (validate_release_identity.py assertion 9 derives the list from the file: dropping `kotlin-core-windows`
    from `green` was red, bitten). The pattern is `flatpak`'s and `msix`'s: link once on macOS, hand the binaries over
    as an artifact per host (`core-tests-linux-x86_64`, `core-tests-linux-aarch64`, `core-tests-windows`; 204–246 MB
    each, uncompressed, kept 3 days).
63. **2026-11-23 — Why the Linux binaries are linked on macOS, not on ubuntu.** Options: link and run on each Linux
    runner; link on macOS and run there. Kotlin/Native has no Linux arm64 host (`core/konan_toolchain.py` knows
    macOS and Linux x86-64), so the arm64 leg needs its binary from elsewhere either way; linking x86-64 on ubuntu
    would be a second, never-measured build host (libsodium's `configure` and utf8proc's with Kotlin/Native's clang on
    Linux) for one leg of two. Chosen macOS, whose link is the one every developer runs. Even so,
    `build_libsodium.py` now builds Apple's slices only on a Mac (`sys.platform == "darwin"`, as `build_libwebp.py`
    already did): the one `xcrun` dependency that made a Linux host fail before Kotlin was reached. Unproved on a
    Linux host (none here); on the Mac a no-op (the run below built every slice through it).
64. **2026-11-23 — Windows' zone, and an artifact's lost mode.** `WallClockTest` reads the host's own zone, which
    must be Berlin's; a GitHub runner's is UTC, so `kotlin-core-windows` runs `tzutil /s "W. Europe Standard Time"`
    first, on a GitHub runner only (thrown away after the job). An artifact keeps no file mode (upload-artifact's
    documented limit; remembered, not measured on GitHub), so `linux/run.py test` sets the executable bit on each
    binary before the container runs it — measured: the binaries with `chmod a-x` came out `rwxr-xr-x`.
65. **2026-11-23 — The iOS simulator's task stays out (#1130).** `iosSimulatorArm64Test` runs the same sources as
    `macosArm64Test` (`appleTest`; no module has an `iosTest`) in a simulator, which no machine here boots; it has
    never run. Filed, not wired blind.
66. **2026-11-23 — Measured, and what the first run found.** On the arm64 Mac under a load of 10–17:
    `./gradlew --no-daemon --continue macosArm64Test` from a fresh worktree 23.2 min green (1,339 tests, every library's
    every slice built first), its tests alone again (`--rerun`) 2.7 min; `linux/run.py test-inputs` 7.0 min (both
    architectures), `windows/run.py test-inputs` 2.6 min; `windows/run.py test --prebuilt` against the ARM Windows VM
    (x64 under emulation) 2.7 min, 1,343 tests, one red. `linux/run.py test --prebuilt` was not run: Docker's disk on
    the Mac was full (`no space left on device` at `docker build`), and nothing of the developer's was pruned for it —
    owed to the first CI run or a pass with room. The red, in `macosArm64Test`'s second run and on Windows:
    `GuestDoorsTest.anUnnamedGuestsGalleryOffersAddPhotosAndAsksTheNameAtTheUpload` counted the gallery's own first
    `GET …/media`, landing after the count, as the declined upload's (#1131; the extra request printed by a probe, 2 of
    6 runs red). Fixed in the test: it waits for the gallery's first read (`rows != null`) before counting — 30 of 30
    green after, the Windows VM and the JVM green. A first fix that filtered GETs out raced the list itself
    (`ConcurrentModificationException`, 1 of 20) and was dropped.

67. **2026-11-24 — Inbox #1048 measured against the branch.** The row's 17 `CORE_ROOTS` were gone since entry 26: the
    split moved them into `:composition` (decision 3), and `:core` names no application by the build (measured:
    `validate_mobile_module_graph.py` OK, `grep -rE 'mobile\.(depot|expenses|memories)' src/mobile/core/src` only a KDoc
    line). What the row still meant: the composition was the old allow-list under another name — eleven files beside
    `AppComposition.kt`, not the web's `applications.ts` that only installs. So #1048 became: each composition file that
    spans no two applications leaves it, for its one application or for the platform behind a hook the application
    registers, and a guard holds the rest (entry 72).
68. **2026-11-24 — A directory's walk is the platform's.** `FolderUpload.Found`/`Kind` were Depot's although a directory
    is dropped onto any page (`Dropped.Folder`) and walked by every platform's door; they move to core's
    `blob.DirectoryWalk`, Depot keeps what it keeps of a walk (`FolderUpload.keeps`/`walked`). Then `PickedPaths` (the
    desktops' walk) and `ApplePlatform` (Swift's) name no application and return to core (`blob/` nativeMain,
    appleMain). `FilesTest` moved with `PickedPaths` and asserts the walk by kind; Depot's `FolderUploadTest` holds the
    keep rule. Swift and the bridge see the same members (`DirectoryWalkFound` for `FolderUploadFound`, a name no Swift
    file spells). Alternative rejected: a `typealias` in Depot — Kotlin has no nested type alias.
69. **2026-11-24 — A Pot's Apple download is Expenses'.** `FileDownloads.pot` becomes `AppleSessions.downloadPot`, a
    category in Expenses' `appleMain` beside its `openPot`/`openReceipt` (entry 3's pattern); one Swift call site changed.
70. **2026-11-24 — The rows' details, the tray's lines and the share sheet's shape are hooks.** `RowDetails` reads
    `ApplicationKinds.rowParts` (Depot's files and drop boxes, Expenses' Pots; each part read on its own, a failed part
    keeping its rows as before; its unused `Read.files` dropped). `QueuedTray` asks `ApplicationKinds.queuedShown` for the
    writes that carry an application's content (Expenses' entry: its title, Open, a receipt's save name). `ShareSheet`
    asks `ApplicationKinds.shareShape` (a drop box `WRITE_ONLY`, a Memory and a chapter `UPLOAD_LINK`) — it also replaced
    the literals `"MEMORY"`/`"CHAPTER"` the sheet held — and its door's *Add files only* answers `ShareSheet.Made` (the
    link, or why not), Depot's mapping `DropBoxes.made`. All three now live in core (`navigation/`, `offline/`). Each
    registration a forgotten one could break is held: `RowPartsTest`; `AppKinds.install` refuses a row part's key or a
    tray op claimed twice; `ShareSheetTest`/`KindsContractTest` read the shapes through the composed registry. Behaviour:
    every existing test green unchanged but the doors' return type (entry 72's checks).
71. **2026-11-24 — What stays in the composition, and why.** `ShellModel` (it hands each application's page its model
    over the shell's private state — a gallery, a file page, Depot's and Memories' uploads, a Pot's copy; moving those
    means either opening the shell's state to the applications as `@PlatformApi` or turning ~40 factories into hooks,
    and changes every client's call sites, the desktops' through the bridge); `Drop` and `AddHere` (their targets are a
    level, Depot's upload, and a page, Memories' gallery: a hook needs a platform "page intake" both implement, which
    changes `DropTarget`/`AddHere`'s public shape on every client); `AppleSharing` (Swift's share handoff over Depot's
    file page and Memories' upload); and the wrappers of composition types `AppleQueued`, `FileDownloads.subtree`,
    `NodeDownload`. Each is a design of its own and is handed back (inbox #1215), not forced here.
72. **2026-11-24 — The guard: rule (f) of `validate_mobile_module_graph.py`.** Every main file of `:composition` is
    listed in `COMPOSITION_FILES` with its reason; an unlisted file is red, an entry whose file left is red, a listed file
    naming exactly one application is red ("belongs in :apps:x"), and one naming none unless marked as wrapping a
    composition type. Measured first against the tree before the tray and sheet moved: red on exactly `QueuedTray.kt`
    (expenses alone) and `ShareSheet.kt` (depot alone) — what entry 70 then moved. Pinned as `validate_guard_gaps.py`
    cases 133 (Expenses' `PotExport` imported into `FileDownloads.kt` again), 134 (a new unlisted file), 135 (a listed
    file deleted).
73. **2026-11-24 — #1215 slice 1: `AppleSharing` is the platform's.** Its one Memories reference was an unused import;
    with it gone rule (f) went red on exactly "names depot alone". The received link's Apple door (`AppleSharing`,
    `GuestOpener`, `AppleOpenLink`, `KeychainGuestSessions`) moved to core's `appleMain` (`sharing/`); Depot's two calls
    (`guestUploadFolder`, `saveFile`) are extensions of it in Depot's `AppleDepot.kt` — entry 69's pattern, a category
    Swift calls as before. Apple's `Holding` method of the same name became `uploadFolderAsGuest`: once a Depot symbol
    carried the name, `validate_mobile_ui_direction.py` (c) read the core UI's call of its own holding as naming Depot — a
    collision of names, not a reach (the Depot holding still calls `AppleSharing.shared.guestUploadFolder`).
74. **2026-11-24 — #1215 slice 2: the drop and *Add here* are the platform's, over two interfaces.** `Drop.kt` and
    `AddHere.kt` moved to core's `navigation/`. A page that takes files is a `PageIntake` (Memories' `GalleryModel` and
    `Contributions`): its node, its `answer`, `dropIntake()` (`Takes`, `Refused(notice)`, `NotHere`), `upload`, what it
    says of the folders and of the files its answer left (two calls, so a drop's notices keep their order: folders, the
    unread, the left), `offersShare`/`takeShare` for *Add here*. Named for the interface: `Contributions` already has
    `intake()` with its own enum, which one class cannot hold twice. A level's upload is `blob/LevelUploads`
    (`DepotUploads`; `DepotUploads.Screened` became `LevelUploads.Screened`), a walked folder's name
    `DirectoryWalk.rootName`. Public shape: `DropTarget.Gallery`/`Bucket` → `DropTarget.Page(intake)`, `AddHere.Gallery` →
    `AddHere.Page(intake)`, `ShellModel.addHere(…gallery:)` → `(…page:)`; the phones' Memories holdings claim a `Page`
    whose intake is a `GalleryModel`, the bridge maps `DropOn` in two lines, the wire does not move. Held in core by
    `PageIntakeTest` over a fake page and level; `BucketDropTest` moved to `:apps:memories`.
75. **2026-11-24 — #1215 slice 3: `ShellModel` is the platform's; an application's pages are its extensions.** The
    class moved whole to core's `navigation/` with the wrappers `NodeDownload`, `FileDownloads` and `AppleQueued`. Its 25
    application factories are extensions in `memories/ShellPages.kt` and `depot/ShellPages.kt` with the same names,
    parameters, defaults and overloads (Kotlin callers import them; Swift sees a category). What they read of the shell is
    `@PlatformApi @HiddenFromObjC` — `now`, `readOnly`, `tenantId`, `queues`, `noRoom`, `wallClock`, `queuedMade`,
    `scopeNodesWithQueued`, `madeOffline`, `offlineNow`, `builtMaps`, `mapsLanguage`, nothing a moved page does not read.
    The rest the shell named of an application became the platform's form: a drop box's creation and a found row's page
    are registry hooks (`ApplicationKinds.createDropBox`, Depot; `rowPage`, Memories); a Pot's copy from the move sheet
    goes through `navigation/OpenCopy`, which `PotModel` implements (`moveSheet(…pot:)` → `(…open:)`, two Swift sites).
    No per-shell slot for an application's state: `PlaceNames` holds none, so Memories' `placeNames` derives one per read
    from `builtMaps`, and `mapsOffered` reads `builtMaps != null`. The companion's `galleryAt` is Memories' extension of
    `ShellModel.Companion`. The composition's tests stay where they ran — over the composed registry and its played
    fixtures; that some name one application only is older than this and filed (#1260).
76. **2026-11-24 — The guard: rule (f) is the root alone.** `:composition`'s main sources are `AppComposition.kt`
    (`COMPOSITION_ROOT`); any other main file is red whatever it names, and so is a composition without its root —
    `COMPOSITION_FILES`, its `wraps` flag and the per-file count of applications are gone. Pinned as guard-gaps 133
    (Memories' `ShellPages.kt` copied back), 134 (a new file naming two applications), 135 (the root gone) and 136 (a stub
    naming nothing). An application's import put back into `:core` is the build's to refuse (measured: `:core:compileKotlinJvm`
    red, `Unresolved reference 'memories'`), the edge that would let it compile rule (b)'s (case 109); no text rule beside
    the build, as retired cases 38 and 47 reasoned.
77. **2026-11-24 — Swift's surface is proved by the generated header.** Kotlin/Native exports an extension on a Kotlin
    class as a member of an Objective-C category (`@interface VeyqCoreShellModel (Extensions)`), and renames a clashing
    category member silently, so each slice diffed every `@interface`/`@protocol` member of `VeyqCore.h` (22,922 lines at
    the base) against the one before. The whole diff, base to slice 3: the moved members re-appear with identical
    declarations in their categories (`AppleSharing (Extensions)` 2, `ShellModel (Extensions)` 19 and `placeNames`,
    `ShellModelCompanion (Extensions)` 1); the planned renames (`DropTarget.Page`, `AddHere.Page`, `addHere(…page:)`,
    `moveSheet(…open:)`, `LevelUploadsScreened`, `DirectoryWalk.rootName`), the protocols `PageIntake`, `LevelUploads`,
    `OpenCopy` and their conformance members; no `_`-suffixed selector, no class renamed.
78. **2026-11-24 — The composition's tests that name one application moved to their application (#1260); the guard's rule (g).** Of the
    44 test sources of `:composition` that named exactly one application (rule (g) measured before the move), 37 moved to
    their module with their package kept (Memories 34 — among them the live cases, `AppleQueuedTest` into its
    `appleTest`, `SearchVolumeMeasure` into its `threadedTest`, `PlayedRotation` with `FinishRotationTest` —, Depot's
    `FileModelTest`, Expenses' `LinkFormTest` and `NodeMetaWriteTest`), each composing its application alone
    (`AppComposition.install()` → `TestApplications.install(<its part>)`), one (`PlayedUploads`) to `:testing` and six
    stayed. The played server's platform half went to `:testing` (`offline/PlayedTenant`, `PlayedUploads`), naming no application: a Pot's revision carries its sealed
    bytes, a blob its role, and a field of a node's meta made when served (`Node.metaServed`) takes Memories' banner,
    whose wrap follows the node's key. The application halves are test extensions: Memories' `banner` in its module
    (`offline/PlayedBanners.kt`), Expenses' `pot`/`revise`/`receipt` in `:composition`'s tests (`offline/PlayedPots.kt`),
    because five of its six readers span Expenses and another application and no module both reach may name one.
    **Stayed, each listed in the guard with its reason:** `ImportScreenTest` (entry 16), `ShareSheetTest` and
    `KindsContractTest` (the composed registry, entry 70 and § Consequences), `ScopeRelockLiveTest` (a relock re-seals
    every application's roots, measured 2026-11-23), `GuestReportTest` (moved, then measured red over Memories alone:
    its upload-link case reports a Depot drop box), `OfflinePotTest`, and the new `PlayedPots.kt` beside it (one copy of the Pot half).
    *Alternatives rejected:* a copy of the Pot half in Expenses' tests (two copies of one played server drift); one
    source directory compiled into two modules' tests (IntelliJ keeps a content root in one module only); a test-support
    module per application (three more targets' worth of build for six files). The live cases moved unrun (no
    `VEYQ_LIVE` here): the one failure shape a played kind of another application causes over inert parts is the
    relock's slug rule, and only `ScopeRelockLiveTest` relocks (grep of every moved live case for `Rotation`/`relock`).
    **The guard:** rule (g) of `validate_mobile_module_graph.py` — a `:composition` test source naming exactly one
    application in code is red unless `COMPOSITION_ONE_APPLICATION_TESTS` lists it with a reason; an entry whose file
    left or that no longer names one application alone is red. Pinned as guard-gaps 137 (Memories' `MemoryCopyTest`
    copied back, unlisted), 138 (a listed file gone), 139 (a listed file importing a second application). *Evidence:*
    measured, `./gradlew --continue compileKotlinJs compileTestKotlinJs jvmTest macosArm64Test` exit 0 before and after,
    the executed cases of every `build/test-results/*/*.xml` the same by task, class, name and run/skip — jvmTest 1,808
    (40 skipped), macosArm64Test 1,419 — `:composition` 513 → 360 (JVM) and 473 → 343 (macOS), `:apps:memories` 308 → 433
    and 298 → 407, `:apps:depot` 45 → 60 and 38 → 53, `:apps:expenses` 136 → 149 and 46 → 52.
79. **2026-12-16 — The core's native tests left `app-inputs` for two jobs of their own (amends 57 and 62).** The first
    run on GitHub was 38 min into `app-inputs`' first step when it was cancelled — the Linux half of the packages'
    inputs took 36, about 10 for both halves on the Mac — with the Windows half, the bridge's tests, macOS's, iOS's
    and the links of the test binaries still to come, in a job of 60. Options: a longer budget alone (the packages
    wait for every test, and a red test stops their build); two jobs, inputs and tests (macOS's tests from a fresh
    checkout and the links are 33 min on the Mac before iOS's, so the second would meet the same wall); three. Chosen
    the last: `app-inputs` builds what the packages need and nothing else, **`core-apple`** runs `macosArm64Test` and
    `iosSimulatorArm64Test`, **`core-test-binaries`** links the Linux and Windows test binaries and runs
    `:bridge:jvmTest` beside them, and `kotlin-core-linux` and `kotlin-core-windows` wait for it alone. `green` waits
    on all of them. Cost: three macOS runners at once, each building the C libraries it needs. Each budget is 90 min,
    an estimate until a run has finished.
80. **2026-12-16 — The Linux and Windows halves are built on x86-64 Linux, not on macOS (amends 57, 62 and 79).** In
    two of three runs GitHub had no Mac for `app-inputs` or `core-test-binaries` within its 15 minutes ("not acquired
    by Runner"), so no package was built at all, while every other job of the third was green. Options: wait for Macs
    (nothing here decides when); a Mac runner of our own (a machine to keep, against ADR 0091's hosted runners);
    Linux, which Kotlin/Native names as a host for both targets and which `build_libsodium.py` has allowed for since
    #1102. Chosen the last. Only what Quick Look renders stays on a Mac, Windows' theme with its icons, as a job of
    its own, **`app-icons`** (`windows/run.py theme`; `inputs --without-theme` is the rest), and `core-apple`.
    Measured in an x86-64 container (emulated, capped under 5 GB): the C libraries of all three targets, `:core`
    to `:bridge` compiled for each, a small program and a small shared library linked for each, and the bridge's
    tests, 158 with 151 green: 5 skipped, `BridgeHeaderTest` red for want of the libraries it reads, `MapDispatchTest`
    timed out once and green alone. Not measured there: the links of the real libraries and test binaries, which that
    memory did not hold; their first run on GitHub (16 GB) is the proof. It found two things a Mac never shows: the
    compiler's Linux bundle was in no verification metadata (its SHA-256 now is, the digest JetBrains' GitHub release
    names), and the Kotlin compiler overflowed x86-64 Linux's 1 MB thread stack on the bridge's longest test
    (`-Xss4m`, `gradle.properties`).
81. **2026-12-16 — What the first runs on Linux showed (closes 80's open proof).** `app-inputs` linked the three
    release libraries on GitHub's x86-64 Linux runner, the job 27 minutes of its 90. Both Flatpaks were then built
    there for the first time and failed at `flatpak-builder-lint manifest`: it makes its state directory beside the
    manifest, in a directory the runner's user owns, which root inside the linter's sandbox may not write to and
    Docker Desktop hides. `run.py flatpak` now makes that directory itself; reproduced locally with a foreign owner,
    red without it and green with it, through the repository check, the bundle and the smoke start.
    `core-test-binaries` did not get to its links: Maven Central refused it the Kotlin plugin, the fifth job it threw
    out that day, so both builds ask Google's mirror of it first (ADR 0057 decision 6).
82. **2026-12-16 — The first MSIX and the test binaries on GitHub (continues 81).** The DLL linked on Linux imports
    what the Mac's does, and in the Windows VM the bridge's 7 tests, the app's 90 and the unsigned package were green
    with it. On GitHub the `msix` job was red before it: `run.py package` runs the bridge's tests on its own host
    first, without the DLL, and there that host is the Windows one; it now leaves that run out on Windows.
    `core-test-binaries` linked every test binary (19 and 30 minutes) and then lost its runner twice in the bridge's
    tests, whose two debug links ran beside the idle Gradle daemon of the step before (3.2 and 4.2 GB measured on a
    Mac; that memory was the cause is our reading, the log says only that the runner was shut down); the job now keeps
    no daemon. The macOS and iOS tests were green, 32 minutes.
83. **2026-12-16 — The native tests' data is read from the tests, never listed (amends 62).** The first run of the
    test binaries on GitHub's Linux and Windows hosts was red in the same 24 tests of `:core` on all three: each reads
    a repository file that `run.py test` did not hand over. Both scripts kept a list by hand, and ten of today's
    nineteen paths were in neither; Gradle's runs on a Mac read the whole tree and showed nothing.
    `core/native_test_data.py` now derives the paths from the string literals of the tests Linux and Windows compile,
    for both scripts. Both also run every module's binary and not only up to the first red one, which had hidden the
    other modules' missing files. Measured with GitHub's own binaries: Linux arm64 in the container all five modules
    green (1636 tests); Windows in the VM the 24 green and 9 others red, the cases over DPAPI and the credential
    store, which that run's ssh logon was refused and GitHub's runner passes.
