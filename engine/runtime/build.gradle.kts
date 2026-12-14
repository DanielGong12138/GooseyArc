// SPDX-License-Identifier: GPL-3.0-only
import java.util.Properties

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "xyz.goosegba.arc.engine.runtime"
    compileSdk = rootProject.extra["gaCompileSdk"] as Int
    ndkVersion = rootProject.extra["gaNdk"] as String

    // Library instrumentation is self-targeting. Keep the legacy installation intact.
    val testKey = Properties().apply {
        rootProject.file("release-config/local-signing.properties").takeIf { it.isFile }
            ?.inputStream()?.use { load(it) }
    }
    val isolated = signingConfigs.create("gooseyarcTest") {
        testKey.getProperty("storeFile")?.let { path ->
            storeFile = rootProject.file(path)
            storePassword = testKey.getProperty("storePassword")
            keyAlias = testKey.getProperty("keyAlias")
            keyPassword = testKey.getProperty("keyPassword")
        }
    }
    buildTypes.getByName("debug") { signingConfig = isolated }

    defaultConfig {
        testApplicationId = "xyz.goosegba.arc.engine.runtime.isolated"
        minSdk = rootProject.extra["gaMinSdk"] as Int
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        externalNativeBuild {
            cmake {
                arguments("-DANDROID_STL=c++_static")
                cppFlags("-std=c++17", "-fvisibility=hidden")
            }
        }
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = rootProject.extra["gaCmake"] as String
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin { jvmToolchain(17) }

dependencies {
    api(project(":engine:api"))
    // The mock core's .so must be packaged alongside the runtime; it is loaded via dlopen.
    androidTestImplementation(project(":cores:mock"))
    implementation(libs.coroutines.android)

    // Core Phase 2: the real mGBA core is exercised by the runtime device tests (internal development only).
    androidTestImplementation(project(":cores:mgba"))
    // D-133: the real melonDS core (NDS, internal development only) for MelonDs*Test.
    androidTestImplementation(project(":cores:melonds"))
    androidTestImplementation(libs.junit)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
}

// ---- Core Phase 2 test programs: generated at build time by tools/make_code_test_roms.py (self-made, no game data).
// ROM-type files are never committed (tools/check_independence.py), so the androidTest assets come from here.
val codeTestRoms = layout.buildDirectory.dir("generated/testroms")
val generateCodeTestRoms by tasks.registering(Exec::class) {
    val py = (findProperty("gooseyarc.python") as String?) ?: System.getenv("GOOSEYARC_PYTHON") ?: "python"
    val script = rootProject.file("tools/make_code_test_roms.py")
    inputs.file(script)
    outputs.dir(codeTestRoms)
    commandLine(py, "-I", script.absolutePath, codeTestRoms.get().asFile.absolutePath)
}
// D-133: the self-made NDS test program (tools/make_nds_test_rom.py) is compiled with the project NDK's clang / lld.
val ndsTestRoms = layout.buildDirectory.dir("generated/ndstestroms")
val generateNdsTestRoms by tasks.registering(Exec::class) {
    val py = (findProperty("gooseyarc.python") as String?) ?: System.getenv("GOOSEYARC_PYTHON") ?: "python"
    val script = rootProject.file("tools/make_nds_test_rom.py")
    inputs.file(script)
    outputs.dir(ndsTestRoms)
    commandLine(py, "-I", script.absolutePath, ndsTestRoms.get().asFile.absolutePath, "--ndk", android.ndkDirectory.absolutePath)
}
// MBC5 rising-edge fixture for the real mGBA ABI v2 test. Not an application asset.
val rumbleTestRoms = layout.buildDirectory.dir("generated/rumble-test")
val generateRumbleTestRom by tasks.registering(Exec::class) {
    val py = (findProperty("gooseyarc.python") as String?) ?: System.getenv("GOOSEYARC_PYTHON") ?: "python"
    val script = rootProject.file("tools/make_rumble_test.py")
    val destination = rumbleTestRoms.get().asFile
    inputs.file(script)
    outputs.file(destination.resolve("ga-test-gb-rumble.gb"))
    doFirst { destination.mkdirs() }
    commandLine(py, "-I", script.absolutePath, destination.absolutePath)
}
// Local link cartridges belong only to the instrumentation APK.
val cableTestRoms = layout.buildDirectory.dir("generated/link-cable")
val radioTestRoms = layout.buildDirectory.dir("generated/link-radio")
val generateCableTestRoms by tasks.registering(Exec::class) {
    val py = (findProperty("gooseyarc.python") as String?) ?: System.getenv("GOOSEYARC_PYTHON") ?: "python"
    val script = rootProject.file("tools/local_link/make_pair.py")
    val target = cableTestRoms.get().asFile
    inputs.files(script, rootProject.file("tools/make_code_test_roms.py"))
    outputs.dir(target)
    doFirst { target.mkdirs() }
    commandLine(py, "-IB", script.absolutePath, target.absolutePath)
}
val generateRadioTestRoms by tasks.registering(Exec::class) {
    val py = (findProperty("gooseyarc.python") as String?) ?: System.getenv("GOOSEYARC_PYTHON") ?: "python"
    val script = rootProject.file("tools/local_link/make_wireless.py")
    val target = radioTestRoms.get().asFile
    inputs.files(script, rootProject.file("tools/make_nds_test_rom.py"))
    outputs.dir(target)
    doFirst { target.mkdirs() }
    commandLine(py, "-IB", script.absolutePath, target.absolutePath, android.ndkDirectory.absolutePath)
}
android.sourceSets.getByName("androidTest").assets.srcDir(cableTestRoms)
android.sourceSets.getByName("androidTest").assets.srcDir(radioTestRoms)
android.sourceSets.getByName("androidTest").assets.srcDir(rumbleTestRoms)
android.sourceSets.getByName("androidTest").assets.srcDir(codeTestRoms)
android.sourceSets.getByName("androidTest").assets.srcDir(ndsTestRoms)
tasks.matching { it.name.startsWith("merge") && it.name.contains("AndroidTest") && it.name.endsWith("Assets") }.configureEach { dependsOn(generateCodeTestRoms, generateNdsTestRoms, generateRumbleTestRom, generateCableTestRoms, generateRadioTestRoms) }
