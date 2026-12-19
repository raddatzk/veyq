// Where `kotlin-dsl` and what it brings resolve from: the plugin portal alone without this, which hands every artifact
// Central hosts on to Central (repo.maven.apache.org) — and Central throttles GitHub's runners (PR #127, 2026-12-18).
pluginManagement {
    repositories {
        maven("https://maven-central.storage-download.googleapis.com/maven2/") // Central's mirror, first: ../gradle.properties says why
        mavenCentral()
        gradlePluginPortal()
    }
}

// The root's version catalog, so `buildSrc` and the backend name every version in one file.
dependencyResolutionManagement {
    versionCatalogs {
        create("libs") { from(files("../gradle/libs.versions.toml")) }
    }
}
