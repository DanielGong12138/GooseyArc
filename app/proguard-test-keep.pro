# SPDX-License-Identifier: GPL-3.0-only
# ONLY for the instrumentation run of the local "optimized" build (-Pgooseyarc.testOptimized=true), never for the
# release build or the black-box smoke build. The test APK is linked against the app's R8 output (mapping applied),
# so renamed code is fine, but code the app itself never uses is removed from the app and the test APK then fails
# (first run gpq-opt-a16-12100205: NoSuchMethodError kotlin listOfNotNull from GaTestRunner).
# allowobfuscation: names are still obfuscated, so name-dependent mistakes (JNI, enum names) still show up here.
-keep,allowobfuscation class xyz.goosegba.arc.** { *; }
-keep,allowobfuscation class kotlin.** { *; }
-keep,allowobfuscation class kotlinx.** { *; }
# AndroidX as a whole: androidx.test reaches e.g. androidx.tracing.Trace (run gpq-opt-a16-12100210: NoClassDefFoundError)
-keep,allowobfuscation class androidx.** { *; }
