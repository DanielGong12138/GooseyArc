// SPDX-License-Identifier: GPL-3.0-only
// Expansion Phase 1 (X-LIB-01/02): play-time tracking and statistics. Plain JVM so the clock rules (monotonic time,
// pause / background excluded, checkpoints, clock jumps, crash recovery) are tested with a test clock.
plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin { jvmToolchain(17) }

dependencies {
    api(project(":core:model"))
    testImplementation(libs.junit)
}
