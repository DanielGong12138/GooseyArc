// SPDX-License-Identifier: GPL-3.0-only
// E2 (X-SAVE-01/02): the full personal backup container (.gabackup), its safe reader and the restore transaction.
// Plain JVM (java.util.zip, java.io) so every safety rule can be tested on the JVM, including hostile archives.
plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin { jvmToolchain(17) }

dependencies {
    api(project(":core:model"))
    api(project(":core:gamedata"))
    api(project(":core:storage"))
    testImplementation(libs.junit)
}
