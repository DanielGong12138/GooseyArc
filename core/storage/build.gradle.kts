// SPDX-License-Identifier: GPL-3.0-only
// E0-S unified user-data storage (docs/expansion/UNIFIED_STORAGE.md): path rules, safe writes into the public
// GooseyArc folder, the sync journal and queue, conflicts, migration and recovery. Plain JVM so every rule runs
// in JVM tests against a directory; the Android side (SAF tree, MediaStore, grant) lives in :core:data.
plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin { jvmToolchain(17) }

dependencies {
    api(project(":core:model"))
    api(project(":core:gamedata"))
    testImplementation(libs.junit)
}
