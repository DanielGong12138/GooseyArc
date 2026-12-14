// SPDX-License-Identifier: GPL-3.0-only
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.room) apply false
}

// Shared Android library defaults, applied from each Android library module.
extra["gaCompileSdk"] = libs.versions.compileSdk.get().toInt()
extra["gaMinSdk"] = libs.versions.minSdk.get().toInt()
extra["gaNdk"] = libs.versions.ndk.get()
extra["gaCmake"] = libs.versions.cmake.get()

tasks.register<Exec>("checkIndependence") {
    group = "verification"
    description = "Runs tools/check_independence.py (forbidden binaries, secrets, legacy identifiers)."
    commandLine("python", "tools/check_independence.py")
}
