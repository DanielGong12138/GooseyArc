// SPDX-License-Identifier: GPL-3.0-only
plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "xyz.goosegba.arc.core.datastore"
    compileSdk = rootProject.extra["gaCompileSdk"] as Int
    defaultConfig { minSdk = rootProject.extra["gaMinSdk"] as Int }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin { jvmToolchain(17) }

dependencies {
    api(project(":core:model"))
    api(libs.datastore.preferences)
    implementation(libs.coroutines.android)
}
