plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ktlint)
    // Reads google-services.json (the Firebase project's public client config).
    alias(libs.plugins.google.services)
}

// Generated UniFFI bindings are not ours to format.
ktlint {
    filter { exclude { it.file.path.contains("/build/") } }
}

// Ding's own signing key, from the builder's ~/.gradle/gradle.properties (never in the
// repository): ding.signing.storeFile, .storePassword, .keyAlias, .keyPassword. With it, every
// build from a laptop has the same identity (which Google sign-in checks); without it (CI),
// builds are signed with the default debug key. See docs/firebase-setup.md.
val dingSigning = listOf("storeFile", "storePassword", "keyAlias", "keyPassword")
    .associateWith { providers.gradleProperty("ding.signing.$it").orNull }
    .takeIf { properties -> properties.values.all { it != null } }
    ?.mapValues { it.value!! }

// How this build has sync (docs/play-billing.md): "free" (the default) for anyone signed in;
// "try-out", the household sync unlock bought from a stand-in store that charges nothing;
// "play", the unlock bought on Google Play.
val syncStore = providers.gradleProperty("ding.sync").orNull ?: "free"
require(syncStore in listOf("free", "try-out", "play")) { "ding.sync must be free, try-out or play, not $syncStore" }

android {
    namespace = "app.ding"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }
    ndkVersion = "27.1.12297006"

    defaultConfig {
        applicationId = "app.ding"
        minSdk = 29
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "SYNC_STORE", "\"$syncStore\"")
    }

    signingConfigs {
        dingSigning?.let { key ->
            create("ding") {
                storeFile = file(key.getValue("storeFile"))
                storePassword = key.getValue("storePassword")
                keyAlias = key.getValue("keyAlias")
                keyPassword = key.getValue("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            signingConfigs.findByName("ding")?.let { signingConfig = it }
        }
        release {
            isMinifyEnabled = false
            signingConfigs.findByName("ding")?.let { signingConfig = it }
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
}

// The Rust core (../../core): cargo-ndk builds it for the phone, then UniFFI generates the
// Kotlin bindings from that same library, so the Kotlin types always match the Rust ones.
// Both tasks feed the variant's sources through the Variant API, so Gradle wires the
// task dependencies itself.
val coreDir = rootProject.layout.projectDirectory.dir("../core")
// Phones are arm64. For an x86_64 emulator, build with -Pding.abis=arm64-v8a,x86_64.
val rustTargets = mapOf("arm64-v8a" to "aarch64-linux-android", "x86_64" to "x86_64-linux-android")
val rustAbis = (providers.gradleProperty("ding.abis").orNull ?: "arm64-v8a")
    .split(",")
    .map(String::trim)
    .associateWith { abi -> rustTargets[abi] ?: error("No Rust target for ABI $abi") }
val coreLibrary = coreDir.file("target/${rustAbis.values.first()}/release/libding_core.so")

/** Builds the Rust core for Android with cargo-ndk into [outputDir] (one folder per ABI). */
abstract class BuildRustCore : Exec() {
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @get:Internal abstract val ndkDirectory: DirectoryProperty
}

/** Generates the Kotlin bindings for the Rust core into [outputDir] with UniFFI. */
abstract class GenerateCoreBindings : Exec() {
    @get:OutputDirectory abstract val outputDir: DirectoryProperty
}

val buildRustCore = tasks.register<BuildRustCore>("buildRustCore") {
    description = "Builds the Rust core for Android with cargo-ndk."
    workingDir = coreDir.asFile
    ndkDirectory.set(androidComponents.sdkComponents.ndkDirectory)
    executable = "cargo"
    argumentProviders.add {
        listOf("ndk", "--platform", "29") +
            rustAbis.keys.flatMap { listOf("-t", it) } +
            listOf("-o", outputDir.get().asFile.absolutePath, "build", "--release")
    }
    doFirst {
        environment("ANDROID_NDK_HOME", ndkDirectory.get().asFile.absolutePath)
        // Only this build's ABIs: a library left from a build for other ABIs would ship too.
        outputDir.get().asFile.deleteRecursively()
    }
    // Which ABIs it builds for decides what it builds: a change of ABIs is a rebuild.
    inputs.property("abis", rustAbis.keys.toList())
    inputs.dir(coreDir.dir("src"))
    inputs.file(coreDir.file("Cargo.toml"))
    inputs.file(coreDir.file("Cargo.lock"))
}

val generateCoreBindings = tasks.register<GenerateCoreBindings>("generateCoreBindings") {
    description = "Generates the Kotlin bindings for the Rust core with UniFFI."
    dependsOn(buildRustCore)
    workingDir = coreDir.asFile
    executable = "cargo"
    argumentProviders.add {
        listOf(
            "run", "--quiet", "--features", "bindgen", "--bin", "uniffi-bindgen", "--",
            "generate", "--library", coreLibrary.asFile.absolutePath, "--language", "kotlin", "--no-format",
            "--out-dir", outputDir.get().asFile.absolutePath
        )
    }
    inputs.file(coreLibrary)
    inputs.file(coreDir.file("uniffi.toml"))
}

androidComponents {
    onVariants { variant ->
        variant.sources.jniLibs?.addGeneratedSourceDirectory(buildRustCore, BuildRustCore::outputDir)
        variant.sources.java?.addGeneratedSourceDirectory(generateCoreBindings, GenerateCoreBindings::outputDir)
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.glance.appwidget)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.material3)
    implementation(libs.reorderable)
    implementation(libs.androidx.compose.ui.tooling.preview)
    debugImplementation(libs.androidx.compose.ui.tooling)
    implementation("${libs.jna.get()}@aar")

    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.auth)
    implementation(libs.firebase.firestore)
    // App Check: the debug provider for debug builds; Play Integrity once the app is on Play.
    debugImplementation(libs.firebase.appcheck.debug)
    releaseImplementation(libs.firebase.appcheck.playintegrity)
    implementation(libs.androidx.credentials)
    implementation(libs.androidx.credentials.play.services)
    implementation(libs.googleid)
    implementation(libs.androidx.work.runtime)
    implementation(libs.kotlinx.coroutines.play.services)
    // The household sync unlock on Google Play, in a build with -Pding.sync=play.
    implementation(libs.billing)
    // Ringing (clips of imported sounds, on a loop) and importing (compressing to Opus).
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.transformer)
    implementation(libs.media3.common)

    testImplementation(libs.junit)
    androidTestImplementation(libs.junit)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.runner)
    // The widgets' content, drawn as the home screen would draw it.
    androidTestImplementation(libs.androidx.glance.appwidget.testing)
    // Compose UI tests of the screens; the manifest gives them an empty activity to draw in.
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}
