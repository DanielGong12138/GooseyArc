// SPDX-License-Identifier: GPL-3.0-only
plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin { jvmToolchain(17) }

dependencies {
    api(project(":core:model"))
    testImplementation(libs.junit)
}
