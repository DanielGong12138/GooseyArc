// SPDX-License-Identifier: GPL-3.0-only
// Shared FC adapter for the website and Play production variants.
plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "xyz.goosegba.arc.cores.fc"
    compileSdk = rootProject.extra["gaCompileSdk"] as Int
    ndkVersion = rootProject.extra["gaNdk"] as String

    defaultConfig {
        minSdk = rootProject.extra["gaMinSdk"] as Int
        externalNativeBuild {
            cmake {
                arguments("-DANDROID_STL=none")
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
