// SPDX-License-Identifier: GPL-3.0-only
plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "xyz.goosegba.arc.feature.game"
    compileSdk = rootProject.extra["gaCompileSdk"] as Int
    defaultConfig { minSdk = rootProject.extra["gaMinSdk"] as Int }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin { jvmToolchain(17) }

dependencies {
    implementation(project(":core:designsystem"))
    implementation(project(":core:data"))
    implementation(project(":engine:api"))
    implementation(project(":engine:runtime"))
    implementation(project(":feature:library"))
    implementation(project(":feature:saves"))
    implementation(project(":core:gamedata"))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.coroutines.android)
    testImplementation(libs.junit)
}
