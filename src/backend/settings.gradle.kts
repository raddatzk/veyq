// Where a plugin with a version resolves from (`info.solidsoft.pitest`; the others come from `buildSrc`): the plugin
// portal alone without this, which hands every artifact Central hosts on to Central — and Central throttles GitHub's
// runners (PR #127, 2026-12-18).
pluginManagement {
    repositories {
        maven("https://maven-central.storage-download.googleapis.com/maven2/") // Central's mirror, first: gradle.properties says why
        mavenCentral()
        gradlePluginPortal()
    }
}

rootProject.name = "veyq-backend"

// The root `src/backend/` is the composition: the Quarkus application whose `quarkusBuild` produces the one fast-jar.
// A module below it is a project dependency of the root, never deployed on its own (ADR 0079; `buildSrc`'s `veyq.module`).
include(":core")
// The Memories application, the first of them (ADR 0079): depends on `:core`, never the reverse, never on another application.
include(":apps:memories")
// The Depot application, the second (cr-files-application): the same direction — `:core` only, never another application.
include(":apps:depot")
// The Expenses application, the third (cr-expenses-ledger, ADR 0108): `:core` only, never another application.
include(":apps:expenses")
