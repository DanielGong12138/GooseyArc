// SPDX-License-Identifier: GPL-3.0-only
// MockCore: development test core. Produces a test pattern; runs no games.
plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "xyz.goosegba.arc.cores.mock"
    compileSdk = rootProject.extra["gaCompileSdk"] as Int
    ndkVersion = rootProject.extra["gaNdk"] as String

    defaultConfig {
        minSdk = rootProject.extra["gaMinSdk"] as Int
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
