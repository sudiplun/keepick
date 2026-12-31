import java.io.File
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
}

/** The shared Rust crate, one level above this Android project. */
val coreDir: File = rootProject.projectDir.parentFile.resolve("core")

/** The cargo that has the Android targets. `cargo` on PATH works too. */
val cargo: String =
    System.getenv("CARGO")
        ?: File(System.getProperty("user.home"), ".cargo/bin/cargo").takeIf { it.canExecute() }?.path
        ?: "cargo"

val ndkHome: String =
    System.getenv("ANDROID_NDK_HOME")
        ?: System.getenv("ANDROID_NDK_ROOT")
        ?: File(System.getenv("ANDROID_HOME") ?: System.getenv("ANDROID_SDK_ROOT") ?: "", "ndk/28.2.13676358").path

/**
 * The app version. The release workflow and `./dev` set `VERSION_NAME` from the `android-v*`
 * tag. The code follows from it (1.2.3 is 10203), so a newer tag always installs as an update.
 */
val versionNameValue = System.getenv("VERSION_NAME")?.takeIf { it.isNotBlank() } ?: "0.1.0"
val versionCodeValue = System.getenv("VERSION_CODE")?.toIntOrNull()
    ?: versionNameValue.substringBefore('-').split('.')
        .let { parts -> List(3) { parts.getOrNull(it)?.toInt() ?: 0 } }
        .fold(0) { code, part -> code * 100 + part }

val rustJniLibs: File = layout.buildDirectory.dir("rustJniLibs").get().asFile
val generatedBindings: File = layout.buildDirectory.dir("generated/uniffi").get().asFile

/** Builds `libomakeepick_core.so` for the two ABIs the app ships. */
val cargoNdkBuild = tasks.register<Exec>("cargoNdkBuild") {
    group = "rust"
    description = "Build the Rust core for arm64-v8a and x86_64"
    workingDir = coreDir
    inputs.dir(coreDir.resolve("src"))
    inputs.file(coreDir.resolve("Cargo.toml"))
    outputs.dir(rustJniLibs)
    environment("ANDROID_NDK_HOME", ndkHome)
    commandLine(
        cargo,
        "ndk",
        "-t",
        "arm64-v8a",
        "-t",
        "x86_64",
        "-o",
        rustJniLibs.absolutePath,
        "build",
        "--release",
    )
}

/** Builds the host library whose metadata the binding generator reads. */
val cargoHostBuild = tasks.register<Exec>("cargoHostBuild") {
    group = "rust"
    description = "Build the Rust core for this machine, for the binding generator"
    workingDir = coreDir
    inputs.dir(coreDir.resolve("src"))
    inputs.file(coreDir.resolve("Cargo.toml"))
    outputs.file(coreDir.resolve("target/debug/libomakeepick_core.so"))
    commandLine(cargo, "build", "--quiet", "--lib")
}

/** Generates the Kotlin bindings from the host build of the core. */
val generateUniffiBindings = tasks.register<Exec>("generateUniffiBindings") {
    group = "rust"
    description = "Generate the Kotlin bindings with UniFFI"
    workingDir = coreDir
    inputs.dir(coreDir.resolve("src"))
    inputs.file(coreDir.resolve("Cargo.toml"))
    outputs.dir(generatedBindings)
    dependsOn(cargoHostBuild)
    commandLine(
        cargo,
        "run",
        "--quiet",
        "--features",
        "bindgen",
        "--bin",
        "uniffi-bindgen",
        "--",
        "generate",
        "--library",
        "target/debug/libomakeepick_core.so",
        "--language",
        "kotlin",
        "--no-format",
        "--out-dir",
        generatedBindings.absolutePath,
    )
}

/**
 * Release signing. The values come from `key.properties` in this directory, which is not in
 * git. Without that file a release build is unsigned, so CI can build one without secrets.
 */
val keystoreProperties = Properties().apply {
    val file = rootProject.file("key.properties")
    if (file.isFile) file.inputStream().use { load(it) }
}
val keystoreFile = keystoreProperties.getProperty("storeFile")?.takeIf { it.isNotBlank() }?.let { rootProject.file(it) }
val hasKeystore = keystoreFile?.isFile == true &&
    keystoreProperties.getProperty("storePassword").orEmpty().isNotEmpty() &&
    keystoreProperties.getProperty("keyAlias").orEmpty().isNotEmpty()

android {
    namespace = "sudiplun.keepick"
    compileSdk = 37
    compileSdkMinor = 1
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "com.sudiplun.keepick"
        minSdk = 31
        targetSdk = 36
        versionCode = versionCodeValue
        versionName = versionNameValue

        // Android 12 phones are arm64. The emulator build is x86_64.
        ndk {
            abiFilters += listOf("arm64-v8a", "x86_64")
        }
    }

    signingConfigs {
        if (hasKeystore) {
            create("release") {
                storeFile = keystoreFile
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
            // Screenshots stay possible in a debug build, so the UI can be checked from adb.
            buildConfigField("boolean", "SECURE_WINDOW", "false")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            buildConfigField("boolean", "SECURE_WINDOW", "true")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (hasKeystore) signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    sourceSets["main"].jniLibs.srcDir(rustJniLibs)
    sourceSets["main"].kotlin.srcDir(generatedBindings)

    lint {
        // The app has no Internet permission and no analytics; keep that visible in reports.
        warningsAsErrors = false
        abortOnError = true
    }
}

tasks.named("preBuild") {
    dependsOn(cargoNdkBuild, generateUniffiBindings)
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons)
    // Eye and copy icons for the entry sheet. R8 drops the unused ones in a release build.
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.datastore.preferences)
    // Fingerprint unlock. The platform BiometricPrompt is not in the public SDK here.
    implementation(libs.androidx.biometric)
    implementation(libs.androidx.fragment)
    // UniFFI's Kotlin bindings call into Rust through JNA. The aar carries the Android
    // native dispatch libraries; the plain jar does not.
    implementation("net.java.dev.jna:jna:5.19.1@aar")

    debugImplementation(libs.androidx.compose.ui.tooling)
    implementation(libs.androidx.compose.ui.tooling.preview)

    testImplementation(kotlin("test"))
    testImplementation(libs.kotlinx.coroutines.test)
}
