// SPDX-License-Identifier: GPL-3.0-only
// Per-game data that is not the library: SAV, save states, resume point, multi-generation backups,
// slot order, rewind buffer, memory search, cheats. Plain JVM (java.io / java.nio only) so every rule
// of SAVE_SPEC can be tested on the JVM, including injected write failures.
plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin { jvmToolchain(17) }

dependencies {
    api(project(":core:model"))
    testImplementation(libs.junit)
}
