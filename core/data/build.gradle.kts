// SPDX-License-Identifier: GPL-3.0-only
plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "xyz.goosegba.arc.core.data"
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
    api(project(":core:database"))
    api(project(":core:datastore"))
    api(project(":core:storage"))
    api(project(":core:playstats"))
    api(project(":core:backup"))
    implementation(libs.room.runtime)
    implementation(libs.coroutines.android)
}
