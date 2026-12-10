plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "app.ding"
    compileSdk = 36
    ndkVersion = "27.1.12297006"

    defaultConfig {
        applicationId = "app.ding"
        minSdk = 29
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    buildFeatures {
        compose = true
    }

    sourceSets["main"].jniLibs.srcDir(layout.buildDirectory.dir("rust/jniLibs"))
    sourceSets["main"].java.srcDir(layout.buildDirectory.dir("generated/uniffi"))
}

// The Rust core (../../core): cargo-ndk builds it for the phone, then UniFFI generates the
// Kotlin bindings from that same library, so the Kotlin types always match the Rust ones.
val coreDir = rootProject.layout.projectDirectory.dir("../core")
val rustAbis = mapOf("arm64-v8a" to "aarch64-linux-android")

val buildRustCore by tasks.registering(Exec::class) {
    description = "Builds the Rust core for Android with cargo-ndk."
    workingDir = coreDir.asFile
    environment("ANDROID_NDK_HOME", android.ndkDirectory.absolutePath)
    commandLine(
        listOf("cargo", "ndk", "--platform", "29") +
            rustAbis.keys.flatMap { listOf("-t", it) } +
            listOf("-o", layout.buildDirectory.dir("rust/jniLibs").get().asFile.absolutePath, "build", "--release"),
    )
    inputs.dir(coreDir.dir("src"))
    inputs.file(coreDir.file("Cargo.toml"))
    inputs.file(coreDir.file("Cargo.lock"))
    outputs.dir(layout.buildDirectory.dir("rust/jniLibs"))
}

val generateCoreBindings by tasks.registering(Exec::class) {
    description = "Generates the Kotlin bindings for the Rust core with UniFFI."
    dependsOn(buildRustCore)
    workingDir = coreDir.asFile
    val library = coreDir.file("target/${rustAbis.values.first()}/release/libding_core.so").asFile
    commandLine(
        "cargo", "run", "--quiet", "--features", "bindgen", "--bin", "uniffi-bindgen", "--",
        "generate", "--library", library.absolutePath, "--language", "kotlin", "--no-format",
        "--out-dir", layout.buildDirectory.dir("generated/uniffi").get().asFile.absolutePath,
    )
    inputs.file(library)
    inputs.file(coreDir.file("uniffi.toml"))
    outputs.dir(layout.buildDirectory.dir("generated/uniffi"))
}

tasks.named("preBuild") { dependsOn(generateCoreBindings) }

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui.tooling.preview)
    debugImplementation(libs.androidx.compose.ui.tooling)
    implementation("${libs.jna.get()}@aar")

    testImplementation(libs.junit)
}
