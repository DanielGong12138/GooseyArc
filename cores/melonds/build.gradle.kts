// SPDX-License-Identifier: GPL-3.0-only
// melonDS 1.1 core adapter (Nintendo DS mode only, interpreter, no JIT). Internal development and local testing only
// (D-133): packaged in debug builds and in `optimized` only with -Pgooseyarc.optRealCore=true; never in a release.
plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "xyz.goosegba.arc.cores.melonds"
    compileSdk = rootProject.extra["gaCompileSdk"] as Int
    ndkVersion = rootProject.extra["gaNdk"] as String

    defaultConfig {
        minSdk = rootProject.extra["gaMinSdk"] as Int
        externalNativeBuild {
            cmake {
                arguments("-DANDROID_STL=c++_static")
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
