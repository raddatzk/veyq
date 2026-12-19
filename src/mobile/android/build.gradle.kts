// The veyq app for Android (ADR 0123): a native Compose UI on `core`. AGP 9 compiles Kotlin itself (built-in Kotlin),
// so only the Compose compiler plugin is applied beside it.
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// The web's colour roles, the brand mark and the launcher icon as Android resources (ADR 0123 decision 7), generated
// from src/web/src/styles/base.css and src/web/src/assets/brand by src/mobile/theme/generate_theme.py.
abstract class GenerateThemeRes : DefaultTask() {
    @get:InputFile abstract val script: RegularFileProperty
    @get:InputFile abstract val tokens: RegularFileProperty
    @get:InputDirectory abstract val brand: DirectoryProperty
    @get:OutputDirectory abstract val outDir: DirectoryProperty
    @get:javax.inject.Inject abstract val exec: ExecOperations

    @TaskAction
    fun generate() {
        exec.exec { commandLine("python3", script.get().asFile.absolutePath, "--android-res", outDir.get().asFile.absolutePath) }
    }
}

val generateThemeRes = tasks.register<GenerateThemeRes>("generateThemeRes") {
    group = "veyq"
    description = "Generates the theme's Android resources from the web's tokens and brand mark."
    script.set(rootDir.resolve("theme/generate_theme.py"))
    tokens.set(rootDir.resolve("../web/src/styles/base.css"))
    brand.set(rootDir.resolve("../web/src/assets/brand"))
}

// Every word the app shows (ADR 0161 decision 3), generated from src/mobile/words/words.json: the resources under their
// keys, and `Context.words(Msg, …)` for what the core raises. The app writes no word of its own.
abstract class GenerateWords : DefaultTask() {
    @get:InputFile abstract val script: RegularFileProperty
    @get:InputFile abstract val catalog: RegularFileProperty
    @get:OutputDirectory abstract val resDir: DirectoryProperty
    @get:OutputDirectory abstract val kotlinDir: DirectoryProperty
    @get:javax.inject.Inject abstract val exec: ExecOperations

    @TaskAction
    fun generate() {
        exec.exec {
            commandLine(
                "python3", script.get().asFile.absolutePath,
                "--android-res", resDir.get().asFile.absolutePath, "--android-kotlin", kotlinDir.get().asFile.absolutePath,
            )
        }
    }
}

val generateWords = tasks.register<GenerateWords>("generateWords") {
    group = "veyq"
    description = "Generates the app's words from the catalog."
    script.set(rootDir.resolve("words/generate_words.py"))
    catalog.set(rootDir.resolve("words/words.json"))
    resDir.set(layout.buildDirectory.dir("generated/words/res"))
    kotlinDir.set(layout.buildDirectory.dir("generated/words/kotlin"))
}

// The build *About veyq* names (ADR 0165 decision 7): the family, its version and the commit, which is the task's input,
// so a new commit writes it anew. One task per variant: the release variant is the package (ADR 0164 decision 4) and
// names the family's version, a debug build says `dev`, as a desktop's developer build does.
abstract class GenerateStamp : DefaultTask() {
    @get:InputFile abstract val script: RegularFileProperty
    @get:Input abstract val commit: Property<String>
    @get:Input abstract val release: Property<Boolean>
    @get:OutputDirectory abstract val outDir: DirectoryProperty
    @get:javax.inject.Inject abstract val exec: ExecOperations

    @TaskAction
    fun generate() {
        val stamp = outDir.file("BuildStamp.kt").get().asFile.absolutePath
        exec.exec {
            commandLine(listOf("python3", script.get().asFile.absolutePath, "stamp", "android") +
                (if (release.get()) listOf("--release") else emptyList()) + stamp)
        }
    }
}

val familyScript = rootDir.resolve("../../scripts/app_family.py")
val headCommit = providers.exec { commandLine("git", "rev-parse", "HEAD") }.standardOutput.asText

// The release variant's versionName and versionCode (ADR 0164 decision 3): the Android family's `<major>.<minor>` and
// `major × 1 000 000 + minor`, counted from the tree by scripts/app_family.py, the one count. Read only when a release
// task runs, so a shallow checkout (the core's JVM tests) configures this project and fails only a release build, with
// app_family's own refusal.
fun family(verb: String) = providers.exec {
    commandLine("python3", familyScript.absolutePath, verb, "android")
}.standardOutput.asText.map { it.trim() }

androidComponents {
    onVariants { variant ->
        val release = variant.buildType == "release"
        val stamp = tasks.register<GenerateStamp>("generate${variant.name.replaceFirstChar { it.uppercase() }}Stamp") {
            group = "veyq"
            description = "Writes the app's version and commit for About veyq."
            script.set(familyScript)
            commit.set(headCommit)
            this.release.set(release)
            outDir.set(layout.buildDirectory.dir("generated/stamp/${variant.name}/kotlin"))
        }
        variant.sources.kotlin?.addGeneratedSourceDirectory(stamp, GenerateStamp::outDir)
        variant.sources.res?.addGeneratedSourceDirectory(generateThemeRes, GenerateThemeRes::outDir)
        variant.sources.res?.addGeneratedSourceDirectory(generateWords, GenerateWords::resDir)
        variant.sources.kotlin?.addGeneratedSourceDirectory(generateWords, GenerateWords::kotlinDir)
        if (release) {
            variant.outputs.forEach { output ->
                output.versionName.set(family("version"))
                output.versionCode.set(family("build-number").map { it.toInt() })
            }
        }
    }
}

android {
    namespace = "me.raddatz.veyq.mobile.android"
    // The catalog's level, whole (`37`) or minor (`37.1`): Compose 1.13.1 asks for 37.1, AGP 9's `minorApiLevel`.
    compileSdk {
        val level = libs.versions.android.compileSdk.get().split(".").map(String::toInt)
        version = release(level[0]) { minorApiLevel = level.getOrNull(1) }
    }

    defaultConfig {
        applicationId = "app.veyq"
        minSdk = libs.versions.android.minSdk.get().toInt()
        targetSdk = libs.versions.android.targetSdk.get().toInt()
        // a developer's build (ADR 0165 decision 7); the release variant's come from the tree, above
        versionCode = 1
        versionName = "dev"
    }

    buildFeatures {
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    packaging {
        resources.excludes += setOf("META-INF/versions/9/OSGI-INF/MANIFEST.MF", "META-INF/INDEX.LIST", "META-INF/DEPENDENCIES")
    }

    // The JVM tests (`:android:testDebugUnitTest`): Compose's test rule on Robolectric, a layout held without a device
    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
}

// The Android framework Robolectric runs the tests on, for the SDK the tests pin (`@Config(sdk = [37])`): resolved and
// verified by Gradle (gradle/verification-metadata.xml), handed to Robolectric offline — it never fetches a jar itself.
// The version is the one Robolectric's `DefaultSdkProvider` names for that SDK; a Robolectric bump re-reads it.
val robolectricSdk: Configuration by configurations.creating {
    isCanBeConsumed = false
    isTransitive = false
}
val robolectricSdkDir = layout.buildDirectory.dir("robolectric-sdk")
val syncRobolectricSdk = tasks.register<Sync>("syncRobolectricSdk") {
    from(robolectricSdk)
    into(robolectricSdkDir)
}
tasks.withType<Test>().configureEach {
    dependsOn(syncRobolectricSdk)
    inputs.files(robolectricSdk)
    systemProperty("robolectric.offline", "true")
    systemProperty("robolectric.dependency.dir", robolectricSdkDir.get().asFile.absolutePath)
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    implementation(project(":composition"))
    implementation(libs.ktor.client.core)
    implementation(libs.ktor.client.okhttp)
    implementation(libs.coroutines.core)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material3)
    implementation(libs.compose.material3.adaptive.navigation.suite)
    implementation(libs.compose.material.icons)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.core.ktx)
    implementation(libs.camerax.core)
    implementation(libs.camerax.camera2)
    implementation(libs.camerax.lifecycle)
    implementation(libs.camerax.view)
    implementation(libs.work.runtime)
    // the TV form (ADR 0159 decision 1): Compose for TV's Material, drawn by the same APK's TvActivity
    implementation(libs.tv.material)
    testImplementation(libs.robolectric)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    testImplementation(libs.espresso.core)
    debugImplementation(libs.compose.ui.test.manifest)
    robolectricSdk("org.robolectric:android-all-instrumented:17-robolectric-16653203-i7")
}
