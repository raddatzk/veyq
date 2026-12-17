// The native bridge (ADR 0161 decision 5; ADR 0123's Consequences, the bridge): the core as one shared library,
// `libveyq.so` on Linux and `veyq.dll` on Windows, whose only public surface is the six C functions of `bridge.h`. It
// depends on `:composition` (the platform and every application) as an implementation dependency, so the library exports
// none of the core's classes — only the
// `@CName` functions of `src/bridgedMain` (Linux and Windows, as in `:core`; each brings only its HTTP engine). The JVM
// target exists for the tests and for the generator of the Rust and the C# types (`generateBindings`).
import org.jetbrains.kotlin.gradle.ExperimentalKotlinGradlePluginApi
import org.jetbrains.kotlin.gradle.plugin.KotlinHierarchyTemplate

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    jvmToolchain(21)
    jvm()
    @OptIn(ExperimentalKotlinGradlePluginApi::class)
    applyHierarchyTemplate(KotlinHierarchyTemplate.default) {
        group("native") {
            group("bridged") {
                group("linux")
                group("mingw")
            }
        }
    }
    mingwX64 {
        binaries.sharedLib {
            baseName = "veyq"
            // veyq.dll exports what the .def Kotlin/Native writes beside it names — bridge.h's six and veyq_symbols —
            // and nothing else: without a .def, lld exports every symbol of the link (winpthreads', the unwinder's,
            // iconv's; 185 measured 2026-11-10), as a MinGW link does when nothing is marked dllexport.
            // `windows/run.py bridge` reads the export table.
            linkerOpts(outputDirectory.resolve("veyq.def").absolutePath)
        }
    }
    listOf(linuxArm64(), linuxX64()).forEach { target ->
        target.binaries.sharedLib {
            baseName = "veyq"
            // The static libraries linked in (libcurl and its OpenSSL from Ktor's Curl engine, libsodium, utf8proc) stay
            // inside: exported, a host whose libraries load their own libcrypto would bind to ours, or ours
            // to its, whichever loaded first.
            linkerOpts("-Wl,--exclude-libs,ALL")
        }
    }

    sourceSets {
        commonMain.dependencies {
            implementation(project(":composition"))
            implementation(libs.coroutines.core)
            implementation(libs.serialization.json)
            implementation(libs.ktor.client.core)
        }
        linuxMain.dependencies {
            implementation(libs.ktor.client.curl)
        }
        mingwMain.dependencies {
            implementation(libs.ktor.client.winhttp)
        }
        // the desktop's calendar for the gallery filter's day chips (`LocalCalendar`, inbox #989): the zone as core's wall clock reads it
        getByName("bridgedMain").dependencies {
            implementation(libs.kotlinx.datetime)
        }
        jvmTest.dependencies {
            // the core's in-memory device keys (SoftwareDeviceKeys), the fake every flow test runs over, and the live
            // runs' clean-up (LiveRun): the core modules' shared test support
            implementation(project(":testing"))
            implementation(kotlin("test"))
            implementation(libs.coroutines.test)
            implementation(libs.ktor.client.okhttp)
            // a tile server the map tests play (MapDispatchTest): no test calls a real one
            implementation(libs.ktor.client.mock)
        }
    }
}

// The hand-written C surface and where the generated Rust and C# go: never committed (as the theme and the words).
val header = file("bridge.h")
val generatedBridge = rootDir.resolve("build/generated/bridge")

val jvmMain = kotlin.jvm().compilations.getByName("main")
val generateBindings = tasks.register<JavaExec>("generateBindings") {
    group = "veyq"
    description = "Writes bridge.rs and Bridge.g.cs (the Rust and the C# types of the bridge's wire, and its six C functions) into src/mobile/build/generated/bridge."
    dependsOn(jvmMain.compileTaskProvider)
    classpath = files(jvmMain.output.allOutputs, jvmMain.runtimeDependencyFiles)
    mainClass.set("me.raddatz.veyq.mobile.bridge.BindingsKt")
    inputs.file(header).withPropertyName("header")
    outputs.dir(generatedBridge)
    args(header.absolutePath, generatedBridge.absolutePath)
}

// The header test reads the header Kotlin/Native writes beside each library it links, and the samples WireTest writes
// are the Rust and the C# half's input (ADR 0123's Consequences, the bridge: the generated bridge.rs and Bridge.g.cs
// deserialize what the JVM wrote).
tasks.named<Test>("jvmTest") {
    dependsOn("linkDebugSharedLinuxArm64", "linkDebugSharedMingwX64")
    inputs.file(header).withPropertyName("header")
    systemProperty("veyq.bridgeHeader", header.absolutePath)
    // Kotlin/Native's header of each bridged family, which BridgeHeaderTest holds bridge.h against: Linux's and Windows'
    systemProperty(
        "veyq.knHeaders",
        listOf("bin/linuxArm64/debugShared/libveyq_api.h", "bin/mingwX64/debugShared/veyq_api.h")
            .joinToString(File.pathSeparator) { layout.buildDirectory.file(it).get().asFile.absolutePath },
    )
    systemProperty("veyq.samples", generatedBridge.resolve("samples").absolutePath)
    systemProperty("veyq.repoRoot", rootDir.resolve("../..").canonicalPath)
    // the web's Emergency Kit fixtures, which KitDispatchTest reads by path
    inputs.dir(rootDir.resolve("../web/src/features/account/emergencyKit/__fixtures__")).withPropertyName("kitFixtures")
    System.getenv("VEYQ_LIVE")?.let { environment("VEYQ_LIVE", it) }
    System.getenv("VEYQ_ENV_FILE")?.let { environment("VEYQ_ENV_FILE", it) }
    testLogging {
        showStandardStreams = System.getenv("VEYQ_LIVE") != null
        // a failure's whole trace in the log: CI keeps no report, and Gradle's short form named only the exception's class
        // and a frame outside the test (inbox #1451), never the wait that ran out
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
